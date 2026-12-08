<#
  K-Radar para Android: compila el APK firmado en app\dist\K-Radar-<versión>.apk y lo publica en
  https://radar.<dominio>/app, de donde lo descargan la página y el actualizador de la propia app.
    powershell -ExecutionPolicy Bypass -File app\compilar.ps1                 compila
    powershell -ExecutionPolicy Bypass -File app\compilar.ps1 -Publicar       compila y publica
    powershell -ExecutionPolicy Bypass -File app\compilar.ps1 -SoloPublicar   publica el último compilado, sin compilar
  Versión nueva: sube app\version.txt (la app instalada solo se actualiza a una versión mayor).
  Hace falta JAVA_HOME (JDK 21) y ANDROID_HOME (SDK con platforms\android-37). Publicar usa «ssh VPS» (con doas).
  La firma (app\keystore\) se crea la primera vez y git no la guarda: guárdala en Vaultwarden. Sin ella no se puede
  actualizar la app instalada (habría que desinstalarla).
#>
param([switch]$Publicar, [switch]$SoloPublicar)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$Version = (Get-Content version.txt -Raw).Trim()
$parts = $Version.Split('.')
$Code = [int]$parts[0] * 10000 + [int]$parts[1] * 100 + [int]$parts[2]
$apk = Join-Path $PSScriptRoot "dist\K-Radar-$Version.apk"

function Run([string]$exe, [string[]]$arguments) {
	& $exe @arguments
	if ($LASTEXITCODE -ne 0) { throw "$exe terminó con código $LASTEXITCODE" }
}

if (-not $SoloPublicar) {
	$env:JAVA_HOME = [Environment]::GetEnvironmentVariable('JAVA_HOME', 'User')
	$env:ANDROID_HOME = [Environment]::GetEnvironmentVariable('ANDROID_HOME', 'User')
	if (-not $env:JAVA_HOME -or -not $env:ANDROID_HOME) { throw 'Faltan JAVA_HOME o ANDROID_HOME (variables de usuario)' }
	if (-not (Test-Path local.properties)) {
		[IO.File]::WriteAllText("$PSScriptRoot\local.properties", "sdk.dir=$($env:ANDROID_HOME.Replace('\', '/'))`n")
	}

	# -- La firma: se crea la primera vez (keystore\k-radar.jks y keystore\keystore.properties)
	$keyDir = Join-Path $PSScriptRoot 'keystore'
	$props = Join-Path $keyDir 'keystore.properties'
	if (-not (Test-Path $props)) {
		New-Item -ItemType Directory -Force $keyDir | Out-Null
		$password = -join ((48..57) + (65..90) + (97..122) | Get-Random -Count 24 | ForEach-Object { [char]$_ })
		Run "$env:JAVA_HOME\bin\keytool.exe" @('-genkeypair', '-keystore', "$keyDir\k-radar.jks", '-alias', 'k-radar',
			'-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-storepass', $password, '-keypass', $password,
			'-dname', 'CN=Kobayashi82, O=K-Radar')
		$text = "storeFile=keystore/k-radar.jks`nstorePassword=$password`nkeyAlias=k-radar`nkeyPassword=$password`n"
		[IO.File]::WriteAllText($props, $text, (New-Object Text.UTF8Encoding $false))
		Write-Host "  Firma nueva en $keyDir : guárdala en Vaultwarden (k-radar.jks y keystore.properties)" -ForegroundColor Yellow
	}

	Write-Host "== K-Radar $Version (código $Code): Gradle ==" -ForegroundColor Cyan
	# -- Lo mismo que gradlew.bat, llamando a Java directamente (gradlew.bat no arranca en algunas consolas)
	Run "$env:JAVA_HOME\bin\java.exe" @('-Dorg.gradle.appname=gradlew', '-classpath', 'gradle\wrapper\gradle-wrapper.jar',
		'org.gradle.wrapper.GradleWrapperMain', ':app:assembleRelease', '--console=plain')

	New-Item -ItemType Directory -Force dist | Out-Null
	Copy-Item app\build\outputs\apk\release\app-release.apk $apk -Force
	Write-Host "Compilado: $apk ($([Math]::Round((Get-Item $apk).Length / 1MB, 1)) MB)" -ForegroundColor Green
}

if ($Publicar -or $SoloPublicar) {
	if (-not (Test-Path $apk)) { throw "No existe ${apk}: compila primero" }
	Write-Host '== Publicar en el VPS (radar.<dominio>/app) ==' -ForegroundColor Cyan
	# -- version.json: lo leen la página de descarga y el actualizador de la app (compara «code»)
	$sha = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLower()
	$info = [ordered]@{ version = $Version; code = $Code; size = (Get-Item $apk).Length; sha256 = $sha; date = (Get-Date).ToString('o') } | ConvertTo-Json -Compress
	$tmp = Join-Path $env:TEMP 'k-radar-version.json'
	[IO.File]::WriteAllText($tmp, $info, (New-Object Text.UTF8Encoding $false))
	scp -q $apk VPS:/tmp/K-Radar.apk
	if ($LASTEXITCODE) { throw 'No se pudo subir el APK' }
	scp -q $tmp VPS:/tmp/k-radar-version.json
	if ($LASTEXITCODE) { throw 'No se pudo subir version.json' }
	# -- assetlinks.json: Android checks it to let the app open the invite links (radar.<dominio>/i/<código>)
	$jdk = [Environment]::GetEnvironmentVariable('JAVA_HOME', 'User')
	$props = Get-Content (Join-Path $PSScriptRoot 'keystore\keystore.properties')
	$storePass = ($props | Where-Object { $_ -like 'storePassword=*' }) -replace '^storePassword=', ''
	$line = & "$jdk\bin\keytool.exe" -list -v -keystore (Join-Path $PSScriptRoot 'keystore\k-radar.jks') -alias k-radar -storepass $storePass |
		Select-String 'SHA256:' | Select-Object -First 1
	if (-not $line) { throw 'No se pudo leer la huella de la firma' }
	$fingerprint = ($line.ToString() -split 'SHA256:')[1].Trim()
	$links = '[{"relation":["delegate_permission/common.handle_all_urls"],"target":{"namespace":"android_app",' +
		'"package_name":"net.kobayashi82.radar","sha256_cert_fingerprints":["' + $fingerprint + '"]}}]'
	$linksTmp = Join-Path $env:TEMP 'k-radar-assetlinks.json'
	[IO.File]::WriteAllText($linksTmp, $links, (New-Object Text.UTF8Encoding $false))
	scp -q $linksTmp VPS:/tmp/k-radar-assetlinks.json
	if ($LASTEXITCODE) { throw 'No se pudo subir assetlinks.json' }
	Remove-Item $linksTmp
	# -- Primero el APK y después version.json: nadie ve la versión nueva antes de que esté su APK
	ssh VPS 'doas install -m 644 /tmp/K-Radar.apk /var/www/k-radar/K-Radar.apk && doas install -m 644 /tmp/k-radar-version.json /var/www/k-radar/version.json && doas install -m 644 /tmp/k-radar-assetlinks.json /var/www/k-radar/assetlinks.json && rm -f /tmp/K-Radar.apk /tmp/k-radar-version.json /tmp/k-radar-assetlinks.json'
	if ($LASTEXITCODE) { throw 'No se pudo instalar en /var/www/k-radar' }
	Remove-Item $tmp
	Write-Host "Publicado: K-Radar $Version en https://radar.kobayashi82.net/app" -ForegroundColor Green
}
