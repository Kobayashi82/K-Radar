<#
  K-Radar: sube el servidor al VPS (/opt/k-radar), instala sus paquetes de Python con uv y reinicia el servicio.
    powershell -ExecutionPolicy Bypass -File server\desplegar.ps1
  Usa «ssh VPS» (tu usuario, con doas). Lo de alrededor (usuario kradar, servicio k-radar, Caddy en radar.<dominio>,
  /etc/k-radar/k-radar.conf con el secreto de registro, copias) lo pone el install.sh de KobaNet con RADAR=yes
  (KobaNet: docs/RADAR.md).
#>
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

Write-Host '== Tests ==' -ForegroundColor Cyan
uv run --frozen pytest -q
if ($LASTEXITCODE) { throw 'Fallan los tests: no se despliega' }

Write-Host '== Subir ==' -ForegroundColor Cyan
$tar = Join-Path $env:TEMP 'k-radar-server.tar'
# -- El tar de Windows (bsdtar; el de Git Bash no entiende C:\...): solo el código, sin cachés de Python
& "$env:SystemRoot\System32\tar.exe" --exclude '__pycache__' -cf $tar pyproject.toml uv.lock k_radar
if ($LASTEXITCODE) { throw 'No se pudo empaquetar' }
scp -q $tar VPS:/tmp/k-radar-server.tar
if ($LASTEXITCODE) { throw 'No se pudo subir' }
Remove-Item $tar

Write-Host '== Instalar y reiniciar ==' -ForegroundColor Cyan
# -- El venv en /opt/k-radar/.venv con el Python de Alpine; uv solo baja lo que haya cambiado.
$remote = @'
set -e
[ -x /etc/init.d/k-radar ] || { echo 'Falta el servicio k-radar: install.sh de KobaNet con RADAR=yes'; exit 1; }
doas rm -rf /opt/k-radar/k_radar
doas tar -xf /tmp/k-radar-server.tar -C /opt/k-radar --no-same-owner
rm -f /tmp/k-radar-server.tar
doas chown -R root:root /opt/k-radar
doas chmod -R a+rX,go-w /opt/k-radar
doas env UV_PROJECT_ENVIRONMENT=/opt/k-radar/.venv UV_CACHE_DIR=/var/cache/k-radar-uv UV_PYTHON_DOWNLOADS=never \
    uv sync --frozen --no-dev --python /usr/bin/python3 --directory /opt/k-radar -q
doas rc-service k-radar restart >/dev/null
for i in 1 2 3 4 5 6 7 8 9 10; do
    if wget -q -O - http://127.0.0.1:4020/health 2>/dev/null; then echo; exit 0; fi
    sleep 1
done
echo 'K-Radar no contesta: doas tail /var/log/k-radar.log'
exit 1
'@
$b64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(($remote -replace "`r`n", "`n")))
ssh VPS "echo $b64 | base64 -d | sh"
if ($LASTEXITCODE) { throw 'Falló la instalación en el VPS' }
Write-Host 'Desplegado: https://radar.kobayashi82.net' -ForegroundColor Green
