package net.kobayashi82.radar.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import net.kobayashi82.radar.AppViewModel
import net.kobayashi82.radar.BuildConfig
import net.kobayashi82.radar.Config
import net.kobayashi82.radar.Friend
import net.kobayashi82.radar.Invite
import net.kobayashi82.radar.Screen
import net.kobayashi82.radar.UiState
import net.kobayashi82.radar.update.UpdateState
import net.kobayashi82.radar.update.Updater

@Composable
fun App(vm: AppViewModel, ui: UiState, update: UpdateState, onInstallUpdate: () -> Unit, onAllowLocation: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(ui.message) {
        ui.message?.let {
            vm.messageShown()
            snackbar.showSnackbar(it)
        }
    }
    LaunchedEffect(update) {
        if (update is UpdateState.Failed) {
            Updater.dismissError()
            snackbar.showSnackbar(update.message)
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            !ui.registered -> RegisterScreen(ui.busy, ui.pendingCode, onScanError = { vm.say(it) }) { name, code -> vm.register(name, code) }
            ui.screen == Screen.Radar -> RadarScreen(vm, ui)
            ui.screen == Screen.Setup -> SetupScreen(vm)
            ui.screen == Screen.Diagnostics -> DiagnosticsScreen(vm, ui)
            ui.screen == Screen.Find -> FindScreen(vm, ui)
            ui.screen == Screen.Settings -> SettingsScreen(vm, ui, update, onInstallUpdate)
            else -> MainScreen(vm, ui, update, onInstallUpdate, onAllowLocation)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
    }
}

// ── registration ─────────────────────────────────────────────────────

@Composable
private fun RegisterScreen(busy: Boolean, linkCode: String?, onScanError: (String) -> Unit, onRegister: (String, String) -> Unit) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(linkCode) { if (linkCode != null) code = linkCode }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("K-Radar", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Tus amigos en un radar, y un aviso cuando están cerca. Para entrar necesitas el código de " +
                "invitación de alguien que ya lo use.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(
            value = name, onValueChange = { name = it.take(40) },
            label = { Text("Tu nombre") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        )
        Spacer(Modifier.height(12.dp))
        CodeField(code, { code = it }, "Código de invitación", onScan = { scanQr(context, { code = it }, onScanError) })
        Spacer(Modifier.height(6.dp))
        Text(
            "¿Vienes de otro móvil? Escribe aquí el código de «Pasar a otro móvil» (Ajustes del antiguo): " +
                "conservas tu nombre y tus amigos.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = { onRegister(name, code) },
            enabled = !busy && code.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(if (busy) "Entrando…" else "Entrar") }
    }
}

/** A code field with a button to read it from a QR. */
@Composable
private fun CodeField(value: String, onChange: (String) -> Unit, label: String, onScan: () -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = { onChange(it.trim().uppercase().take(40)) },
        label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
        trailingIcon = { TextButton(onClick = onScan) { Text("QR") } },
    )
}

// ── main: the friends ────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(vm: AppViewModel, ui: UiState, update: UpdateState, onInstallUpdate: () -> Unit,
                       onAllowLocation: () -> Unit) {
    var accepting by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("K-Radar", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                actions = {
                    IconButton(onClick = { vm.openRadar(emptySet()) }, enabled = ui.friends.isNotEmpty()) {
                        Icon(Icons.Filled.LocationOn, contentDescription = "Radar")
                    }
                    IconButton(onClick = { vm.refresh() }, enabled = !ui.busy) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Actualizar")
                    }
                    IconButton(onClick = { vm.go(Screen.Settings) }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Ajustes")
                    }
                },
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(onClick = { vm.createInvite() }, enabled = !ui.busy, modifier = Modifier.weight(1f).height(52.dp)) {
                    Text("Invitar")
                }
                OutlinedButton(onClick = { accepting = true }, modifier = Modifier.weight(1f).height(52.dp)) {
                    Text("Tengo un código")
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { UpdateBanner(update, onInstallUpdate) }
            if (ui.settings?.ghost == true) item { GhostBanner { vm.setGhost(false) } }
            else if (ui.locationAllowed == false) item { LocationBanner(onAllowLocation) }
            else {
                item { SetupBanner(ui) { vm.go(Screen.Setup) } }
                item { LocationStatus(ui) }
            }
            if (ui.busy && !ui.friendsLoaded) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (ui.friendsLoaded && ui.friends.isEmpty()) {
                item {
                    Text(
                        "Aún no tienes a nadie. Pulsa «Invitar» y pásale el código a un amigo, o escribe el que te " +
                            "haya dado él.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 32.dp, horizontal = 8.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            items(ui.friends, key = { it.id }) { FriendCard(it) { vm.openRadar(setOf(it.id)) } }
        }
    }

    ui.invite?.let {
        CodeDialog(
            it, "Tu código de invitación",
            "Que lo escanee o lo escriba en «Tengo un código». Si aún no tiene la app, el QR o el enlace le llevan a " +
                "descargarla, con el código a la vista.",
            share = { code -> "Únete a mi K-Radar: ${inviteLink(it.code)} (código $code, vale 10 minutos)" },
            onClose = { vm.closeInvite() },
        )
    }
    val linkCode = ui.pendingCode
    if (accepting || linkCode != null) {
        AcceptDialog(
            busy = ui.busy, initial = linkCode ?: "",
            onAccept = { code -> vm.acceptInvite(code) { accepting = false; vm.codeUsed() } },
            onScanError = { vm.say(it) },
        ) {
            accepting = false
            vm.codeUsed()
        }
    }
}

@Composable
private fun FriendCard(f: Friend, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(f.name.take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, style = MaterialTheme.typography.titleMedium)
                val seen = f.lastSeen?.let { "Visto ${formatAgo(it)}" } ?: "Sin datos"
                Text(seen, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (f.distanceM != null && f.bearingDeg != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(formatDistance(f.distanceM), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    f.positionTs?.let {
                        Text(formatAgo(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // -- Relative to true north for now; the radar (phase 5) turns with the phone's compass.
                        Text("↑", modifier = Modifier.rotate(f.bearingDeg.toFloat()), color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(4.dp))
                        Text(compassPoint(f.bearingDeg), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateBanner(update: UpdateState, onInstall: () -> Unit) {
    val text: String
    var progress: Float? = null
    var action = false
    when (update) {
        is UpdateState.Available -> { text = "Hay una versión nueva: ${update.release.version}"; action = true }
        is UpdateState.Downloading -> { text = "Descargando ${update.release.version}…"; progress = update.progress }
        UpdateState.Installing -> text = "Instalando… (Android te pedirá confirmarlo)"
        else -> return
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onPrimaryContainer)
                if (action) Button(onClick = onInstall) { Text("Actualizar") }
            }
            progress?.let {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun LocationBanner(onAllow: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Para ver a qué distancia están tus amigos, y que ellos te vean, K-Radar necesita tu ubicación.")
            Spacer(Modifier.height(10.dp))
            Button(onClick = onAllow) { Text("Permitir la ubicación") }
        }
    }
}

/** «Faltan N pasos» for working with the app closed (Setup), while any is pending. */
@Composable
private fun SetupBanner(ui: UiState, onOpen: () -> Unit) {
    val context = LocalContext.current
    val pending = remember(ui.locationAllowed, ui.tracker.running, ui.sentAt) { SetupSteps.pending(context) }
    if (pending == 0) return
    Card(
        onClick = onOpen,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Haz que funcione con la app cerrada")
                Text(
                    if (pending == 1) "Falta 1 paso" else "Faltan $pending pasos",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onOpen) { Text("Ver") }
        }
    }
}

/** One line: when this phone last sent its position and what the service is doing. */
@Composable
private fun LocationStatus(ui: UiState) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }
    val text = when {
        ui.locationProblem != null -> ui.locationProblem
        ui.sentAt != null -> "Ubicación enviada ${formatAgo(ui.sentAt / 1000, now)} · ${net.kobayashi82.radar.tracker.Tracker.serviceText()}"
        else -> "Buscando tu ubicación…"
    }
    Text(
        text, style = MaterialTheme.typography.bodySmall,
        color = if (ui.locationProblem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun GhostBanner(onTurnOff: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Modo fantasma: nadie te ve", Modifier.weight(1f))
            TextButton(onClick = onTurnOff) { Text("Quitar") }
        }
    }
}

/** A one-use code with its QR and countdown: an invite, or the transfer to another phone. */
@Composable
private fun CodeDialog(invite: Invite, title: String, explanation: String, share: (String) -> String, onClose: () -> Unit) {
    val context = LocalContext.current
    var left by remember { mutableStateOf(invite.expiresAt - System.currentTimeMillis() / 1000) }
    LaunchedEffect(invite) {
        while (left > 0) {
            delay(1000)
            left = invite.expiresAt - System.currentTimeMillis() / 1000
        }
    }
    val code = formatCode(invite.code)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            ) {
                if (left > 0) QrCode(inviteLink(invite.code), 180.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    code, fontFamily = FontFamily.Monospace, fontSize = 32.sp, fontWeight = FontWeight.Bold,
                    color = if (left > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    if (left > 0) "Vale una vez durante ${left / 60}:${"%02d".format(left % 60)}" else "Ha caducado: pide otro",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    explanation, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = left > 0, onClick = {
                context.startActivity(
                    Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, share(code)), null),
                )
            }) {
                Icon(Icons.Filled.Share, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Compartir")
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
}

@Composable
private fun AcceptDialog(busy: Boolean, initial: String, onAccept: (String) -> Unit, onScanError: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var code by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Código de un amigo") },
        text = { CodeField(code, { code = it }, "Código", onScan = { scanQr(context, { code = it }, onScanError) }) },
        confirmButton = {
            TextButton(enabled = !busy && code.isNotBlank(), onClick = { onAccept(codeFrom(code)) }) { Text("Emparejar") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}

// ── settings ─────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(vm: AppViewModel, ui: UiState, update: UpdateState, onInstallUpdate: () -> Unit) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Friend?>(null) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Ajustes") },
                navigationIcon = {
                    IconButton(onClick = { vm.go(Screen.Main) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Section("Tú") }
            item {
                SettingRow(
                    title = ui.settings?.name ?: "…",
                    subtitle = "Tu nombre, como te ven los demás",
                    trailing = { TextButton(onClick = { renaming = true }) { Text("Cambiar") } },
                )
            }
            item {
                SettingRow(
                    title = "Modo fantasma",
                    subtitle = "Dejas de compartir tu posición: nadie te ve en su radar ni recibe avisos tuyos",
                    trailing = {
                        Switch(checked = ui.settings?.ghost == true, enabled = !ui.busy && ui.settings != null,
                            onCheckedChange = { vm.setGhost(it) })
                    },
                )
            }

            item { Section("Quién puede verme") }
            if (ui.friends.isEmpty()) {
                item { Text("Nadie", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp)) }
            }
            items(ui.friends, key = { it.id }) { f ->
                SettingRow(
                    title = f.name,
                    subtitle = "Emparejados ${formatAgo(f.pairedAt)}",
                    trailing = { TextButton(onClick = { removing = f }) { Text("Quitar") } },
                )
            }

            item { Section("Funcionamiento") }
            item {
                SettingRow(
                    title = "Con la app cerrada",
                    subtitle = if (ui.tracker.running) "En marcha · ${net.kobayashi82.radar.tracker.Tracker.serviceText()}" else "Parado",
                    trailing = { TextButton(onClick = { vm.go(Screen.Setup) }) { Text("Ajustar") } },
                )
            }
            item {
                SettingRow(
                    title = "Diagnóstico",
                    subtitle = "Qué hace K-Radar y cuándo (para medir batería y retrasos)",
                    trailing = { TextButton(onClick = { vm.go(Screen.Diagnostics) }) { Text("Ver") } },
                )
            }

            item {
                SettingRow(
                    title = "Pasar a otro móvil",
                    subtitle = "Un código para entrar en el nuevo con tu nombre y tus amigos; este dejará de funcionar",
                    trailing = { TextButton(onClick = { vm.createTransfer() }, enabled = !ui.busy) { Text("Código") } },
                )
            }

            item { Section("La app") }
            item {
                val status = when (update) {
                    is UpdateState.Available -> "Hay una versión nueva: ${update.release.version}"
                    is UpdateState.Downloading, UpdateState.Installing -> "Actualizando…"
                    else -> "Se actualiza sola desde ${Config.SERVER_URL.removePrefix("https://")}/app"
                }
                SettingRow(
                    title = "Versión ${BuildConfig.VERSION_NAME}",
                    subtitle = status,
                    trailing = {
                        if (update is UpdateState.Available) Button(onClick = onInstallUpdate) { Text("Actualizar") }
                        else TextButton(onClick = { vm.checkUpdate(force = true) }) { Text("Buscar") }
                    },
                )
            }
        }
    }

    ui.transfer?.let {
        CodeDialog(
            it, "Pasar a otro móvil",
            "En el móvil nuevo, instala K-Radar y escribe este código (o escanea el QR) donde pide el código de " +
                "invitación. Al entrar allí, este móvil dejará de funcionar.",
            share = { code -> "Mi código para pasar K-Radar al móvil nuevo: $code" },
            onClose = { vm.closeTransfer() },
        )
    }

    if (renaming) {
        var name by rememberSaveable { mutableStateOf(ui.settings?.name ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Tu nombre") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { vm.rename(name); renaming = false }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancelar") } },
        )
    }
    removing?.let { f ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("¿Quitar a ${f.name}?") },
            text = { Text("Dejaréis de veros en el radar y de recibir avisos el uno del otro. Para volver, otro código.") },
            confirmButton = { TextButton(onClick = { vm.unpair(f); removing = null }) { Text("Quitar") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun Section(title: String) {
    Column(Modifier.padding(top = 18.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun SettingRow(title: String, subtitle: String, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}
