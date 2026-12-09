package net.kobayashi82.radar.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import net.kobayashi82.radar.AppViewModel
import net.kobayashi82.radar.BuildConfig
import net.kobayashi82.radar.Config
import net.kobayashi82.radar.Friend
import net.kobayashi82.radar.Group
import net.kobayashi82.radar.Screen
import net.kobayashi82.radar.UiState
import net.kobayashi82.radar.tracker.Notifications
import net.kobayashi82.radar.tracker.Tracker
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
            !ui.registered -> RegisterScreen(ui.busy, ui.pendingCode) { name, code -> vm.register(name, code) }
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
private fun RegisterScreen(busy: Boolean, linkCode: String?, onRegister: (String, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    // -- 5 digits normally; a long code when coming from another phone (or the very first user's secret)
    var long by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(linkCode) {
        if (linkCode != null) {
            code = linkCode
            long = !linkCode.all { it.isDigit() }
        }
    }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("K-Radar", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Tus amigos en un radar, y un aviso cuando se acercan. Para entrar necesitas el código de 5 cifras de " +
                "alguien que ya lo use.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
        if (!long) {
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(40) },
                label = { Text("Tu nombre") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = code, onValueChange = { v -> code = v.filter { it.isDigit() }.take(5) },
                label = { Text("Código de invitación") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = 6.sp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
        } else {
            OutlinedTextField(
                value = code, onValueChange = { code = it.trim().uppercase().take(80) },
                label = { Text("Código del móvil antiguo") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "El de Ajustes → «Pasar a otro móvil» en el antiguo: conservas tu nombre, tus amigos y tus grupos.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = { long = !long; code = "" }) {
            Text(if (long) "Tengo un código de invitación" else "¿Vienes de otro móvil?")
        }
        Spacer(Modifier.height(12.dp))
        val ready = if (long) code.isNotBlank() else code.length == 5 && name.isNotBlank()
        Button(
            onClick = { onRegister(if (long) "" else name, code) },
            enabled = !busy && ready,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(if (busy) "Entrando…" else "Entrar") }
    }
}

// ── main: the friends, by group ──────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(vm: AppViewModel, ui: UiState, update: UpdateState, onInstallUpdate: () -> Unit,
                       onAllowLocation: () -> Unit) {
    var accepting by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var friendSheet by remember { mutableStateOf<Long?>(null) }
    var groupSheet by remember { mutableStateOf<Long?>(null) }
    var newRule by remember { mutableStateOf<RuleTarget?>(null) }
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
                Button(onClick = { choosing = true }, enabled = !ui.busy, modifier = Modifier.weight(1f).height(52.dp)) {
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
                item { SetupBanner(ui, onOpen = { vm.go(Screen.Setup) }, onHide = { vm.hideSetupHint() }) }
                item { LocationStatus(ui) }
            }
            if (ui.busy && !ui.friendsLoaded) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (ui.friendsLoaded && ui.friends.isEmpty() && ui.groups.isEmpty()) {
                item {
                    Text(
                        "Aún no tienes a nadie. Pulsa «Invitar» y dile el código a quien quieras (solo contigo o en un " +
                            "grupo), o escribe el que te hayan dado en «Tengo un código».",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 32.dp, horizontal = 8.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            val card = @Composable { f: Friend ->
                FriendCard(f, onClick = { vm.openRadar(setOf(f.id)) }, onMore = { friendSheet = f.id })
            }
            if (ui.groups.isEmpty()) {
                items(ui.friends, key = { it.id }) { card(it) }
            } else {
                ui.groups.forEach { g ->
                    item(key = "g${g.id}") { GroupHeader(g) { groupSheet = g.id } }
                    val members = ui.friends.filter { g.id in it.groups }
                    if (members.isEmpty()) {
                        item(key = "g${g.id}-empty") {
                            Text(
                                "Solo estás tú. Pulsa «Invitar» para meter a alguien.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                    items(members, key = { "g${g.id}-${it.id}" }) { card(it) }
                }
                val direct = ui.friends.filter { it.direct }
                if (direct.isNotEmpty()) {
                    item(key = "others") { SectionTitle("Otros") }
                    items(direct, key = { "d-${it.id}" }) { card(it) }
                }
            }
        }
    }

    if (choosing) {
        InviteChooser(ui.groups, vm.myId, ui.busy, onPick = { groupId, newGroup ->
            choosing = false
            vm.createInvite(groupId, newGroup)
        }) { choosing = false }
    }
    ui.invite?.let {
        CodeDialog(
            it, if (it.groupName != null) "Invitación a «${it.groupName}»" else "Tu código de invitación",
            "Que lo escriba en «Tengo un código» (o al entrar por primera vez en K-Radar). " +
                if (it.groupName != null) "Entrará en el grupo y os veréis todos." else "Os veréis solo vosotros dos.",
            onClose = { vm.closeInvite() },
        )
    }
    val linkCode = ui.pendingCode
    if (accepting || linkCode != null) {
        AcceptDialog(
            busy = ui.busy, initial = linkCode ?: "",
            onAccept = { code -> vm.acceptInvite(code) { accepting = false; vm.codeUsed() } },
        ) {
            accepting = false
            vm.codeUsed()
        }
    }
    friendSheet?.let { id ->
        val f = ui.friends.firstOrNull { it.id == id }
        if (f == null) friendSheet = null
        else FriendDialog(
            f, ui.groups, ui.rules,
            onAddRule = { newRule = RuleTarget(friendId = f.id) },
            onDeleteRule = { vm.deleteRule(it) },
            onUnpair = { friendSheet = null; vm.unpair(f) },
            onClose = { friendSheet = null },
        )
    }
    groupSheet?.let { id ->
        val g = ui.groups.firstOrNull { it.id == id }
        if (g == null) groupSheet = null
        else GroupDialog(
            g, vm.myId, ui.busy,
            onInvite = { groupSheet = null; vm.createInvite(g.id) },
            onRename = { vm.renameGroup(g, it) },
            onOwnerOnly = { vm.setOwnerOnly(g, it) },
            onRemove = { vm.removeMember(g, it) },
            onLeave = { vm.leaveGroup(g) },
            onDelete = { vm.deleteGroup(g) },
            onClose = { groupSheet = null },
        )
    }
    newRule?.let { t ->
        RuleDialog(ui.friends, ui.groups, t, ui.busy, onSave = { f, g, k, d -> vm.addRule(f, g, k, d) }) { newRule = null }
    }
}

@Composable
private fun GroupHeader(g: Group, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(top = 10.dp, start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(g.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(
                if (g.members.size == 1) "Solo tú" else "${g.members.size} personas",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onOpen) { Icon(Icons.Filled.MoreVert, contentDescription = "Grupo") }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 14.dp, start = 4.dp),
    )
}

@Composable
private fun FriendCard(f: Friend, onClick: () -> Unit, onMore: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(f.name.take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.name, style = MaterialTheme.typography.titleMedium)
                    if (f.watching.isNotEmpty()) {
                        // -- Discreet: this friend gets alerts about me (details in the sheet)
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Filled.Notifications, contentDescription = "Tiene avisos sobre ti",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(14.dp),
                        )
                    }
                }
                val seen = f.lastSeen?.let { "Visto ${formatAgo(it)}" } ?: "Sin datos"
                Text(seen, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (f.distanceM != null && f.bearingDeg != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(formatDistance(f.distanceM), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("↑", modifier = Modifier.rotate(f.bearingDeg.toFloat()), color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(4.dp))
                        Text(compassPoint(f.bearingDeg), style = MaterialTheme.typography.bodySmall)
                        f.positionTs?.let {
                            Text(" · ${formatAgo(it)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            IconButton(onClick = onMore) { Icon(Icons.Filled.MoreVert, contentDescription = "Más") }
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

/**
 * «Haz que funcione con la app cerrada»: always while something essential is missing (location all the time,
 * notifications); for the rest, until «No mostrar más» (it stays in Ajustes).
 */
@Composable
private fun SetupBanner(ui: UiState, onOpen: () -> Unit, onHide: () -> Unit) {
    val context = LocalContext.current
    val pending = remember(ui.locationAllowed, ui.tracker.running, ui.sentAt) { SetupSteps.pending(context) }
    val essential = remember(ui.locationAllowed, ui.tracker.running, ui.sentAt) { SetupSteps.essentialPending(context) }
    if (pending == 0 || (essential == 0 && ui.setupHintHidden)) return
    Card(
        onClick = onOpen,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (essential > 0) "Falta algo para que funcione con la app cerrada" else "Haz que funcione mejor con la app cerrada")
                Text(
                    if (pending == 1) "Falta 1 paso" else "Faltan $pending pasos",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onOpen) { Text("Ver") }
            if (essential == 0) {
                IconButton(onClick = onHide) { Icon(Icons.Filled.Close, contentDescription = "No mostrar más") }
            }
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
        ui.sentAt != null -> "Ubicación enviada ${formatAgo(ui.sentAt / 1000, now)} · ${Tracker.serviceText()}"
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

// ── settings ─────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(vm: AppViewModel, ui: UiState, update: UpdateState, onInstallUpdate: () -> Unit) {
    val context = LocalContext.current
    var renaming by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Friend?>(null) }
    var groupSheet by remember { mutableStateOf<Long?>(null) }
    var newRule by remember { mutableStateOf<RuleTarget?>(null) }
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

            item { Section("Avisos") }
            if (ui.rules.isEmpty()) {
                item { Text("Ninguno: no te llegará ningún aviso", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp)) }
            }
            items(ui.rules, key = { "r${it.id}" }) { r ->
                SettingRow(
                    title = "${ruleTarget(r, ui.friends, ui.groups)} ${ruleWhen(r.kind, r.distanceM)}",
                    subtitle = if (r.kind == "far") "Cuando se aleje más de eso" else "Cuando se acerque a menos de eso",
                    trailing = {
                        IconButton(onClick = { vm.deleteRule(r) }, enabled = !ui.busy) {
                            Icon(Icons.Filled.Close, contentDescription = "Quitar aviso")
                        }
                    },
                )
            }
            item { TextButton(onClick = { newRule = RuleTarget() }) { Text("Añadir aviso") } }

            item { Section("Grupos") }
            if (ui.groups.isEmpty()) {
                item {
                    Text(
                        "Ninguno. Se crean desde «Invitar» → «Nuevo grupo».",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp),
                    )
                }
            }
            items(ui.groups, key = { "g${it.id}" }) { g ->
                SettingRow(
                    title = g.name,
                    subtitle = g.members.joinToString(", ") { it.name } + if (g.ownerId == vm.myId) " · lo creaste tú" else "",
                    trailing = { TextButton(onClick = { groupSheet = g.id }) { Text("Ver") } },
                )
            }

            item { Section("Quién puede verme") }
            if (ui.friends.isEmpty()) {
                item { Text("Nadie", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp)) }
            }
            items(ui.friends, key = { "f${it.id}" }) { f ->
                val via = ui.groups.filter { it.id in f.groups }.joinToString(", ") { "«${it.name}»" }
                SettingRow(
                    title = f.name,
                    subtitle = when {
                        f.direct && via.isNotEmpty() -> "Emparejados, y en $via"
                        f.direct -> "Emparejados ${formatAgo(f.pairedAt)}"
                        else -> "Por el grupo $via"
                    },
                    trailing = { if (f.direct) TextButton(onClick = { removing = f }) { Text("Quitar") } },
                )
            }

            item { Section("Funcionamiento") }
            item {
                SettingRow(
                    title = "Con la app cerrada",
                    subtitle = if (ui.tracker.running) "En marcha · ${Tracker.serviceText()}" else "Parado",
                    trailing = { TextButton(onClick = { vm.go(Screen.Setup) }) { Text("Ajustar") } },
                )
            }
            item {
                SettingRow(
                    title = "Notificación fija",
                    subtitle = "Android la exige mientras K-Radar funciona. Puedes ocultarla («Funcionando en segundo " +
                        "plano»): los avisos te seguirán llegando. No desactives todas las de K-Radar.",
                    trailing = {
                        TextButton(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    .putExtra(Settings.EXTRA_CHANNEL_ID, Notifications.CH_SERVICE),
                            )
                        }) { Text("Ocultar") }
                    },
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
                    subtitle = "Un código para entrar en el nuevo con tu nombre, tus amigos y tus grupos; este dejará de funcionar",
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
            "En el móvil nuevo, instala K-Radar, pulsa «¿Vienes de otro móvil?» y escribe este código. Al entrar allí, " +
                "este móvil dejará de funcionar.",
            onClose = { vm.closeTransfer() },
        )
    }
    ui.invite?.let {
        CodeDialog(
            it, if (it.groupName != null) "Invitación a «${it.groupName}»" else "Tu código de invitación",
            "Que lo escriba en «Tengo un código» (o al entrar por primera vez en K-Radar).",
            onClose = { vm.closeInvite() },
        )
    }
    groupSheet?.let { id ->
        val g = ui.groups.firstOrNull { it.id == id }
        if (g == null) groupSheet = null
        else GroupDialog(
            g, vm.myId, ui.busy,
            onInvite = { groupSheet = null; vm.createInvite(g.id) },
            onRename = { vm.renameGroup(g, it) },
            onOwnerOnly = { vm.setOwnerOnly(g, it) },
            onRemove = { vm.removeMember(g, it) },
            onLeave = { vm.leaveGroup(g) },
            onDelete = { vm.deleteGroup(g) },
            onClose = { groupSheet = null },
        )
    }
    newRule?.let { t ->
        RuleDialog(ui.friends, ui.groups, t, ui.busy, onSave = { f, g, k, d -> vm.addRule(f, g, k, d) }) { newRule = null }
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
            text = {
                Text(
                    if (f.groups.isEmpty()) "Dejaréis de veros en el radar y de recibir avisos el uno del otro. Para volver, otro código."
                    else "Dejáis de estar emparejados, pero seguiréis viéndoos por el grupo.",
                )
            },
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
