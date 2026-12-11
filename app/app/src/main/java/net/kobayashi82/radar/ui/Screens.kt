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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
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
import net.kobayashi82.radar.Invite
import net.kobayashi82.radar.RadarFilter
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
            ui.screen == Screen.People -> PeopleScreen(vm, ui)
            ui.screen == Screen.Alerts -> AlertsScreen(vm, ui)
            ui.screen == Screen.Setup -> SetupScreen(vm)
            ui.screen == Screen.Diagnostics -> DiagnosticsScreen(vm, ui)
            ui.screen == Screen.Find -> FindScreen(vm, ui)
            ui.screen == Screen.Settings -> SettingsScreen(vm, ui, update, onInstallUpdate)
            else -> RadarScreen(vm, ui, update, onInstallUpdate, onAllowLocation)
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
    val firstUser = long && code.replace("-", "").replace(" ", "").length > 10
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
            // -- Longer than a transfer code: the server's secret (the very first user), a new account that needs a name
            if (firstUser) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(40) },
                    label = { Text("Tu nombre") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
                Spacer(Modifier.height(12.dp))
            }
            OutlinedTextField(
                value = code, onValueChange = { code = it.trim().take(80) },
                label = { Text("Código del móvil antiguo") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (firstUser) "Clave del servidor: se crea una cuenta nueva con este nombre."
                else "El de Ajustes → «Pasar a otro móvil» en el antiguo: conservas tu nombre, tus amigos y tus grupos.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = { long = !long; code = "" }) {
            Text(if (long) "Tengo un código de invitación" else "¿Vienes de otro móvil?")
        }
        Spacer(Modifier.height(12.dp))
        val ready = when {
            !long -> code.length == 5 && name.isNotBlank()
            firstUser -> name.isNotBlank()
            else -> code.isNotBlank()
        }
        Button(
            onClick = { onRegister(if (!long || firstUser) name else "", code) },
            enabled = !busy && ready,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(if (busy) "Entrando…" else "Entrar") }
    }
}

// ── the home's banners (above the radar) ──────────────────────────────

/** Update, ghost mode, location, setup, groups I'm asked to join, and when my position last went. */
@Composable
fun HomeBanners(vm: AppViewModel, ui: UiState, update: UpdateState, onInstallUpdate: () -> Unit, onAllowLocation: () -> Unit) {
    UpdateBanner(update, onInstallUpdate)
    ui.requests.forEach { r ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("${r.byName} te añade a «${r.groupName}»", color = MaterialTheme.colorScheme.onPrimaryContainer)
                if (r.memberNames.isNotEmpty()) {
                    Text(
                        "Están: " + r.memberNames.joinToString(", "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Text(
                    "Si entras, os veréis los ${r.members + 1} del grupo, también quien no conozcas.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !ui.busy, onClick = { vm.answerRequest(r, false) }) { Text("Rechazar") }
                    Button(enabled = !ui.busy, onClick = { vm.answerRequest(r, true) }) { Text("Entrar") }
                }
            }
        }
    }
    when {
        ui.settings?.ghost == true -> GhostBanner { vm.setGhost(false) }
        ui.locationAllowed == false -> LocationBanner(onAllowLocation)
        else -> {
            SetupBanner(ui, onOpen = { vm.go(Screen.Setup) }, onHide = { vm.hideSetupHint() })
            LocationStatus(ui)
        }
    }
}

/** The 5-digit code just made, for a group or for me. */
@Composable
fun InviteCodeDialog(invite: Invite, onClose: () -> Unit) {
    CodeDialog(
        invite, if (invite.groupName != null) "Invitación a «${invite.groupName}»" else "Tu código de invitación",
        "Que lo escriba en «Tengo un código» (o al entrar por primera vez en K-Radar). " +
            if (invite.groupName != null) "Entrará en el grupo y os veréis todos." else "Os veréis solo vosotros dos.",
        onClose = onClose,
    )
}

// ── people: everyone, by group, made for many ─────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeopleScreen(vm: AppViewModel, ui: UiState) {
    var query by rememberSaveable { mutableStateOf("") }
    var friendSheet by remember { mutableStateOf<Long?>(null) }
    var groupSheet by remember { mutableStateOf<Long?>(null) }
    var adding by remember { mutableStateOf<Long?>(null) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var newRule by remember { mutableStateOf<RuleTarget?>(null) }
    val q = query.trim().lowercase()
    val match = { f: Friend -> q.isEmpty() || f.name.lowercase().contains(q) }
    val sorted = ui.friends.sortedWith(compareBy(nullsLast()) { it.distanceM })
    // -- Trackers (the car) in their own section, first: they are not people and are in no group
    val people = sorted.filter { it.tracker == null }
    val vehicles = sorted.filter { it.tracker != null }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Personas") },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(onClick = { naming = true }, enabled = !ui.busy, modifier = Modifier.weight(1f).height(52.dp)) {
                    Icon(Icons.Filled.GroupAdd, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Nuevo grupo")
                }
                OutlinedButton(onClick = { choosing = true }, enabled = !ui.busy, modifier = Modifier.weight(1f).height(52.dp)) {
                    Text("Invitar con código")
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            // -- By groups (folding sections) or everyone in one list by name
            if (ui.groups.isNotEmpty()) {
                item(key = "view") {
                    Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!ui.peopleByName, { vm.setPeopleByName(false) }, { Text("Grupos") })
                        FilterChip(ui.peopleByName, { vm.setPeopleByName(true) }, { Text("Personas") })
                    }
                }
            }
            if (ui.friends.size > 6) {
                item(key = "search") {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it.take(40) }, singleLine = true,
                        placeholder = { Text("Buscar") }, leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    )
                }
            }
            if (ui.friendsLoaded && ui.friends.isEmpty() && ui.groups.isEmpty()) {
                item {
                    Text(
                        "Aún no tienes a nadie. Invita desde el icono de arriba en el radar, o crea un grupo con el botón " +
                            "de esta pantalla.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 8.dp),
                    )
                }
            }
            if (ui.peopleByName && ui.groups.isNotEmpty()) {
                items(people.filter(match).sortedBy { it.name.lowercase() }, key = { "name-${it.id}" }) { f ->
                    PersonRow(f, colorFor(f.id, ui), onClick = { vm.setRadarFilter(RadarFilter(RadarFilter.Kind.Person, f.id)) }, onMore = { friendSheet = f.id })
                }
            }
            // -- The vehicles group first (only its vehicles: not me), then the groups of people
            val sections = if (ui.peopleByName) emptyList() else ui.groups.sortedByDescending { it.vehicles }.map { g ->
                Triple("g${g.id}", g, if (g.vehicles) vehicles.filter { g.id in it.groups } else people.filter { g.id in it.groups })
            } +
                listOf(Triple("others", null, people.filter { it.groups.isEmpty() }))
            sections.forEach { (key, g, people) ->
                if (g == null && (people.isEmpty() || ui.groups.isEmpty())) return@forEach
                val shown = people.filter(match)
                if (q.isNotEmpty() && shown.isEmpty()) return@forEach
                val open = key in ui.peopleOpen || q.isNotEmpty()
                item(key = key) {
                    PeopleHeader(
                        title = g?.name ?: "Sin grupo",
                        subtitle = when {
                            g == null -> "Emparejados contigo, fuera de los grupos"
                            g.vehicles -> if (people.size == 1) "1 vehículo" else "${people.size} vehículos"
                            g.members.size == 1 -> "Solo tú" + if (g.pending.isNotEmpty()) " · ${g.pending.size} pendiente" + (if (g.pending.size > 1) "s" else "") else ""
                            else -> "${g.members.size} personas" + if (g.pending.isNotEmpty()) " · ${g.pending.size} pendiente" + (if (g.pending.size > 1) "s" else "") else ""
                        },
                        open = open,
                        onToggle = { vm.togglePeopleSection(key) },
                        onRadar = if (g != null) ({ vm.setRadarFilter(RadarFilter(RadarFilter.Kind.Group, g.id)) })
                        else ({ vm.setRadarFilter(RadarFilter(RadarFilter.Kind.Others)) }),
                        onMore = g?.let { { groupSheet = it.id } },
                    )
                }
                if (open) {
                    items(shown, key = { "$key-${it.id}" }) { f ->
                        PersonRow(f, colorFor(f.id, ui), onClick = { vm.setRadarFilter(RadarFilter(RadarFilter.Kind.Person, f.id)) }, onMore = { friendSheet = f.id })
                    }
                    if (g != null && canInvite(g, vm.myId) && q.isEmpty()) {
                        item(key = "$key-add") {
                            TextButton(onClick = { adding = g.id }) {
                                Icon(Icons.Filled.PersonAdd, contentDescription = null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (people.isEmpty()) "Añadir personas a «${g.name}»" else "Añadir más")
                            }
                        }
                    }
                }
            }
            // -- No groups yet: just everyone
            if (ui.groups.isEmpty()) {
                items(people.filter(match), key = { "all-${it.id}" }) { f ->
                    PersonRow(f, colorFor(f.id, ui), onClick = { vm.setRadarFilter(RadarFilter(RadarFilter.Kind.Person, f.id)) }, onMore = { friendSheet = f.id })
                }
            }
        }
    }

    if (naming) {
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Nuevo grupo") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it.take(40) }, singleLine = true,
                        label = { Text("Nombre") }, placeholder = { Text("Familia, Trabajo…") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Luego añades a gente de tu lista (cada uno acepta) o invitas con un código.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && !ui.busy, onClick = {
                    naming = false
                    vm.createGroup(name) { g -> if (ui.friends.isNotEmpty()) adding = g.id }
                }) { Text("Crear") }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancelar") } },
        )
    }
    if (choosing) {
        InviteChooser(ui.groups, vm.myId, ui.busy, onPick = { groupId, newGroup ->
            choosing = false
            vm.createInvite(groupId, newGroup)
        }) { choosing = false }
    }
    ui.invite?.let { InviteCodeDialog(it) { vm.closeInvite() } }
    friendSheet?.let { id ->
        val f = ui.friends.firstOrNull { it.id == id }
        if (f == null) friendSheet = null
        else if (f.tracker != null) TrackerDialog(
            f, ui.busy,
            onEdit = { name, icon, color, watch -> vm.editTracker(f, name, icon, color, watch) },
            onClose = { friendSheet = null },
        )
        else FriendDialog(
            f, ui.groups, ui.rules, colorFor(f.id, ui), onColor = { vm.setFriendColor(f.id, it) },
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
            onAdd = { adding = g.id },
            onRename = { vm.renameGroup(g, it) },
            onOwnerOnly = { vm.setOwnerOnly(g, it) },
            onRemove = { vm.removeMember(g, it) },
            onLeave = { vm.leaveGroup(g) },
            onDelete = { vm.deleteGroup(g) },
            onClose = { groupSheet = null },
        )
    }
    adding?.let { id ->
        val g = ui.groups.firstOrNull { it.id == id }
        if (g == null) adding = null
        else AddMembersDialog(g, ui.friends, ui.busy, onAdd = { vm.addMembers(g, it) }, onClose = { adding = null })
    }
    newRule?.let { t ->
        RuleDialog(ui.friends, ui.groups, t, ui.busy, onSave = { f, g, k, d -> vm.addRule(f, g, k, d) }) { newRule = null }
    }
}

@Composable
private fun PeopleHeader(title: String, subtitle: String, open: Boolean, onToggle: () -> Unit, onRadar: () -> Unit, onMore: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(top = 12.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (open) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = if (open) "Plegar" else "Desplegar", tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onRadar) { Icon(Icons.Filled.Radar, contentDescription = "Ver en el radar") }
        if (onMore != null) IconButton(onClick = onMore) { Icon(Icons.Filled.MoreVert, contentDescription = "Grupo") }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** One person, compact: initial, name (and a small bell if they have alerts about me), distance and how fresh. */
@Composable
private fun PersonRow(f: Friend, color: Color, onClick: () -> Unit, onMore: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val t = f.tracker
        if (t != null) {
            VehicleBadge(t.icon, parseColor(t.color))
        } else Box(
            Modifier.size(34.dp).background(color, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(f.name.take(1).uppercase(), color = Color.Black.copy(alpha = 0.8f), fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                if (f.watching.isNotEmpty()) {
                    // -- Discreet: this person gets alerts about me (details in their sheet)
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.Notifications, contentDescription = "Tiene avisos sobre ti",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(13.dp),
                    )
                }
            }
            val where = when {
                t != null && t.moving -> "En marcha" + (f.distanceM?.let { " · " + formatDistance(it) } ?: "") +
                    (f.positionTs?.let { " · " + formatAgo(it) } ?: "")
                f.distanceM != null -> formatDistance(f.distanceM) + (f.bearingDeg?.let { " " + compassPoint(it) } ?: "") +
                    (f.positionTs?.let { " · " + formatAgo(it) } ?: "")
                f.lastSeen != null -> "Sin ubicación · visto ${formatAgo(f.lastSeen)}"
                else -> "Sin ubicación"
            }
            Text(where, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        IconButton(onClick = onMore) { Icon(Icons.Filled.MoreVert, contentDescription = "Más") }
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
        UpdateState.Installing -> { text = "Instalando… (Android te pedirá confirmarlo)"; action = true }
        else -> return
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onPrimaryContainer)
                if (action) Button(onClick = onInstall) { Text(if (update == UpdateState.Installing) "Otra vez" else "Actualizar") }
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
 * «Haz que funcione con la app cerrada»: until «No mostrar más», also when something essential is missing (location
 * all the time, notifications): whoever doesn't want those steps decides. Everything stays in Ajustes.
 */
@Composable
private fun SetupBanner(ui: UiState, onOpen: () -> Unit, onHide: () -> Unit) {
    val context = LocalContext.current
    val pending = remember(ui.locationAllowed, ui.tracker.running, ui.sentAt) { SetupSteps.pending(context) }
    val essential = remember(ui.locationAllowed, ui.tracker.running, ui.sentAt) { SetupSteps.essentialPending(context) }
    if (pending == 0 || ui.setupHintHidden) return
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
            IconButton(onClick = onHide) { Icon(Icons.Filled.Close, contentDescription = "No mostrar más") }
        }
    }
}

/**
 * One short line, only when it tells something: a location problem, a position that hasn't gone out for a while, or
 * someone else watching us on their radar. «Enviada ahora» or «tienes el radar abierto» are obvious: nothing then.
 */
@Composable
private fun LocationStatus(ui: UiState) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }
    val sent = ui.sentAt
    val (text, bad) = when {
        ui.locationProblem != null -> ui.locationProblem to true
        sent != null && now - sent > 45 * 60_000L && ui.mode != "FENCE" -> "Tu ubicación no sale desde ${formatAgo(sent / 1000, now)}" to true
        now < ui.tracker.othersUntil -> "Alguien te tiene en su radar" to false
        else -> return
    }
    Text(
        text, style = MaterialTheme.typography.bodySmall,
        color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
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
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Ajustes") },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) {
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
                        if (update is UpdateState.Available || update == UpdateState.Installing) {
                            Button(onClick = onInstallUpdate) { Text("Actualizar") }
                        }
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

// ── alerts ───────────────────────────────────────────────────────────

/** My alert rules (add, remove) and, discreetly, who gets alerts about me. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlertsScreen(vm: AppViewModel, ui: UiState) {
    var newRule by remember { mutableStateOf<RuleTarget?>(null) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Avisos") },
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            Button(
                onClick = { newRule = RuleTarget() }, enabled = !ui.busy,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).height(52.dp),
            ) { Text("Añadir aviso") }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (ui.rules.isEmpty()) {
                item {
                    Text(
                        "Ninguno: no te llegará ningún aviso.", color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp, horizontal = 4.dp),
                    )
                }
            }
            items(ui.rules, key = { "r${it.id}" }) { r ->
                val title = "${ruleTarget(r, ui.friends, ui.groups)} ${ruleWhen(r.kind, r.distanceM)}"
                SettingRow(
                    title = title,
                    subtitle = if (r.kind == "far") "Te avisa cuando se aleje más de eso" else "Te avisa cuando se acerque a menos de eso",
                    trailing = { DeleteRuleButton(title, enabled = !ui.busy) { vm.deleteRule(r) } },
                )
            }
            val watchers = ui.friends.filter { it.watching.isNotEmpty() }
            if (watchers.isNotEmpty()) {
                item { Section("Quién recibe avisos sobre ti") }
                items(watchers, key = { "w${it.id}" }) { f ->
                    Text(
                        "${f.name}: " + f.watching.joinToString(", ") { ruleWhen(it.kind, it.distanceM) },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
                    )
                }
            }
        }
    }
    newRule?.let { t ->
        RuleDialog(ui.friends, ui.groups, t, ui.busy, onSave = { f, g, k, d -> vm.addRule(f, g, k, d) }) { newRule = null }
    }
}
