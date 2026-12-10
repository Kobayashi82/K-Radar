package net.kobayashi82.radar.ui

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import net.kobayashi82.radar.RadarView
import kotlinx.coroutines.delay
import net.kobayashi82.radar.AppViewModel
import net.kobayashi82.radar.Compass
import net.kobayashi82.radar.Config
import net.kobayashi82.radar.Fix
import net.kobayashi82.radar.FriendPosition
import net.kobayashi82.radar.Geo
import net.kobayashi82.radar.Screen
import net.kobayashi82.radar.UiState
import net.kobayashi82.radar.ble.Ble
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.text.style.TextAlign
import net.kobayashi82.radar.RadarFilter
import net.kobayashi82.radar.update.UpdateState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

private val FRIEND_COLORS = listOf(
    Color(0xFFFFCF4A), Color(0xFF6EC8FF), Color(0xFFFF8A80), Color(0xFFC792EA), Color(0xFFA5E075), Color(0xFFFFB36B),
)

/** How far the radar reaches (its edge): zoom with two fingers or the buttons; «Ajustar» fits everyone shown. */
private const val RANGE_MIN_M = 50.0
private const val RANGE_MAX_M = 20_000_000.0
private val RING_STEPS = listOf(1.0, 2.0, 5.0).let { s -> (1..7).flatMap { e -> s.map { it * Math.pow(10.0, e.toDouble()) } } }

/**
 * The distance scale: logarithmic from [minM] at the centre to [maxM] at the edge (some 3 decades), so near and far
 * friends both fit. Beyond [maxM] a friend sits on the edge, with an arrow outwards.
 */
private class Scale(val maxM: Double) {
    val minM = (maxM / 2000).coerceAtLeast(5.0)
    fun of(d: Double): Float = (log10(d.coerceIn(minM, maxM) / minM) / log10(maxM / minM)).toFloat()

    /** Up to 4 round distances for the rings, well apart. */
    val rings: List<Double> = buildList {
        RING_STEPS.filter { it > minM * 2 && it < maxM * 0.97 }.sortedDescending().forEach { d ->
            if (size < 4 && all { abs(of(it) - of(d)) > 0.17f }) add(d)
        }
    }
}

/** A range that shows everyone in [marks] with some room (10 km if there is nobody). */
private fun fitRange(marks: List<Mark>): Double =
    ((marks.maxOfOrNull { it.distance } ?: 8_000.0) * 1.25).coerceIn(200.0, RANGE_MAX_M)

/** A friend on the radar, worked out from my fix. */
private data class Mark(
    val friend: FriendPosition,
    val color: Color,
    val distance: Double,
    val bearing: Double,
    /** Half the angle the direction may be off by, from both accuracies (90 = no idea). */
    val spreadDeg: Double,
    val ageS: Long,
    /** Heard over Bluetooth now (phase 6): how near, without a direction. */
    val ble: Ble.Reading? = null,
    /** A tracker (the car): drawn as its vehicle, not as a dot. */
    val vehicle: String? = null,
) {
    /** Near enough that Bluetooth says more than GPS. */
    val byBluetooth get() = ble != null && (directionUnknown || distance < 80)
    val stale get() = ageS > Config.RADAR_STALE_S
    val directionUnknown get() = spreadDeg >= 60
}

private fun marks(me: Fix, friends: List<FriendPosition>, colorOf: (Long) -> Color, nowS: Long, ble: Map<Long, Ble.Reading>): List<Mark> = friends.map { f ->
    val d = Geo.distanceM(me.lat, me.lon, f.lat, f.lon)
    val uncertainty = me.accuracyM + f.accuracyM
    val spread = if (d <= uncertainty) 90.0 else Math.toDegrees(asin(min(1.0, uncertainty / d)))
    Mark(f, colorOf(f.id), d, Geo.bearingDeg(me.lat, me.lon, f.lat, f.lon), spread, (nowS - f.ts).coerceAtLeast(0), ble[f.id])
}

/**
 * The home: who it shows (everyone, a group, those in no group, one person), as a radar or as a list by distance
 * (where people are taken off the radar or put back). All of it is remembered. Inviting and entering a code from the
 * icon at the top; the people and groups in their own screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadarScreen(vm: AppViewModel, ui: UiState, update: UpdateState, onInstallUpdate: () -> Unit, onAllowLocation: () -> Unit) {
    val context = LocalContext.current
    val compass = remember { Compass(context) }
    val fix = ui.myFix
    val declination = remember(fix?.lat?.toInt(), fix?.lon?.toInt()) {
        if (fix == null) 0f else Compass.declinationAt(fix.lat, fix.lon)
    }
    val heading by produceState<Compass.Heading?>(null, compass, declination) {
        if (compass.available) compass.headings { declination }.collect { value = it }
    }
    var nowS by remember { mutableStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000)
            nowS = System.currentTimeMillis() / 1000
        }
    }
    var menu by remember { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var accepting by rememberSaveable { mutableStateOf(false) }

    val allFriends = ui.friends
    val vehicles = allFriends.mapNotNull { f -> f.tracker?.let { f.id to it } }.toMap()
    val colorOf = { id: Long ->
        vehicles[id]?.let { parseColor(it.color) }
            ?: FRIEND_COLORS[(allFriends.indexOfFirst { it.id == id }.coerceAtLeast(0)) % FRIEND_COLORS.size]
    }
    val ids = ui.radarIds
    val inFilter = if (ids == null) ui.radarFriends else ui.radarFriends.filter { it.id in ids }
    // -- Everyone in the filter with a position (the list), and those of them not taken off the radar (the dial)
    val all = if (fix == null) emptyList() else marks(fix, inFilter, colorOf, nowS, ui.ble)
        .map { m -> vehicles[m.friend.id]?.let { m.copy(vehicle = it.icon) } ?: m }.sortedBy { it.distance }
    val list = all.filter { it.friend.id !in ui.radarHidden }
    val hiddenHere = all.filter { it.friend.id in ui.radarHidden }.map { it.friend.id }
    val filter = ui.radarFilter

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("K-Radar", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                actions = {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.PersonAdd, contentDescription = "Invitar o meter un código") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Invitar con un código") }, onClick = { menu = false; choosing = true })
                            DropdownMenuItem(text = { Text("Tengo un código") }, onClick = { menu = false; accepting = true })
                        }
                    }
                    IconButton(onClick = { vm.go(Screen.People) }) { Icon(Icons.Filled.Groups, contentDescription = "Personas y grupos") }
                    IconButton(onClick = { vm.go(Screen.Alerts) }) { Icon(Icons.Filled.Notifications, contentDescription = "Avisos") }
                    IconButton(onClick = { vm.go(Screen.Settings) }) { Icon(Icons.Filled.Settings, contentDescription = "Ajustes") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).navigationBarsPadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HomeBanners(vm, ui, update, onInstallUpdate, onAllowLocation)

            // -- Who is on the radar: by group (scales to many people), those in no group, or the one picked. The
            // -- chosen one goes first so it is always in sight; the rest scroll sideways, and with many groups a
            // -- button at the end lists them all.
            val others = allFriends.any { it.groups.isEmpty() } && ui.groups.isNotEmpty()
            if (ui.groups.isNotEmpty() || filter.kind == RadarFilter.Kind.Person) {
                GroupChips(vm, ui, others, colorOf)
            }

            // -- Radar or list: each with the whole screen
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    ui.radarView == RadarView.Radar, { vm.setRadarView(RadarView.Radar) },
                    SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("Radar") }
                SegmentedButton(
                    ui.radarView == RadarView.List, { vm.setRadarView(RadarView.List) },
                    SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text(if (all.isEmpty()) "Lista" else "Lista (${all.size})") }
            }

            if (ui.radarView == RadarView.Radar) {
                HeadingReadout(heading?.degrees)
                // -- null = fitted to whoever is shown (follows them as they move); a number once zoomed by hand
                val manualRange = ui.radarRange
                val range = manualRange ?: fitRange(list)
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    RadarDial(
                        list, heading?.degrees, Scale(range),
                        onZoom = { factor -> vm.setRadarRange((range / factor).coerceIn(RANGE_MIN_M, RANGE_MAX_M)) },
                        modifier = Modifier.size(min(maxWidth.value, maxHeight.value).dp),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.setRadarRange((range * 2).coerceAtMost(RANGE_MAX_M)) }) { Text("−", fontSize = 22.sp) }
                    Text(
                        "Hasta ${formatDistance(range)}", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    TextButton(onClick = { vm.setRadarRange((range / 2).coerceAtLeast(RANGE_MIN_M)) }) { Text("+", fontSize = 22.sp) }
                    TextButton(enabled = manualRange != null, onClick = { vm.setRadarRange(null) }) { Text("Ajustar") }
                }
                if (list.size == 1) BigReadout(list[0], heading?.degrees) { vm.openFind(list[0].friend.id) }
                else list.firstOrNull { it.ble != null }?.let { near ->
                    // -- Several on the radar: «Buscar» for whoever is heard over Bluetooth, without going to the list
                    TextButton(onClick = { vm.openFind(near.friend.id) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text("Buscar a ${near.friend.name} (Bluetooth)")
                    }
                }
                val empty = emptyNotice(ui, fix != null, all, ids)
                when {
                    empty != null -> EmptyNotice(empty, ui) { choosing = true }
                    else -> {
                        val notice = radarNotice(ui, list, compass.available, heading?.unreliable == true)
                        val off = if (hiddenHere.isEmpty()) "" else " · ${hiddenHere.size} quitado" + (if (hiddenHere.size > 1) "s" else "") + " (en la lista)"
                        Text(notice + off, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(4.dp))
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    item {
                        val empty = emptyNotice(ui, fix != null, all, ids)
                        if (empty != null) EmptyNotice(empty, ui) { choosing = true }
                        else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "En el radar: ${list.size} de ${all.size} · toca para quitar o poner",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (hiddenHere.isNotEmpty()) TextButton(onClick = { vm.showAllOnRadar(hiddenHere) }) { Text("Todos") }
                        }
                    }
                    items(all, key = { it.friend.id }) { m ->
                        val on = m.friend.id !in ui.radarHidden
                        MarkRow(m, heading?.degrees, on, onToggle = { vm.setOnRadar(m.friend.id, !on) }) { vm.openFind(m.friend.id) }
                    }
                    item { Column {
                        // -- In the filter but without a position (never shared, or in ghost mode)
                        val missing = allFriends.filter { (ids == null || it.id in ids) && all.none { m -> m.friend.id == it.id } }
                        if (missing.isNotEmpty() && all.isNotEmpty()) {
                            Text(
                                "Sin ubicación: " + missing.joinToString(", ") { it.name },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                    } }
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
    ui.invite?.let { InviteCodeDialog(it) { vm.closeInvite() } }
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
}

/** The phone's heading, big: «NE 42°». */
@Composable
private fun HeadingReadout(heading: Float?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.Bottom) {
        if (heading == null) {
            Text("Sin brújula", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(compassPoint(heading.toDouble()), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("${heading.toInt()}°", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One friend on the radar: their distance huge, and an arrow that points at them. */
@Composable
private fun BigReadout(m: Mark, heading: Float?, onFind: () -> Unit) {
    if (m.byBluetooth) {
        val ble = m.ble!!
        Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(ble.label, fontSize = 40.sp, fontWeight = FontWeight.Bold, color = m.color, lineHeight = 42.sp)
            Text("${m.friend.name} · unos ${ble.metres.toInt()} m por Bluetooth", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Button(onClick = onFind) { Text("Buscar") }
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (!m.directionUnknown && heading != null) {
            val turn by animateFloatAsState((m.bearing - heading).toFloat(), label = "arrow")
            Text("↑", fontSize = 40.sp, color = m.color, modifier = Modifier.rotate(turn))
            Spacer(Modifier.width(12.dp))
        }
        Column {
            Text(formatDistance(m.distance), fontSize = 44.sp, fontWeight = FontWeight.Bold, color = m.color, lineHeight = 46.sp)
            Text(
                if (m.directionUnknown) "Muy cerca · el GPS no da la dirección" else "${m.friend.name} · ${formatAgo(m.friend.ts)}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val NO_FRIENDS = "-"

/** What to say instead of the radar or the list when there is nobody to show (null: there is someone). */
private fun emptyNotice(ui: UiState, hasFix: Boolean, all: List<Mark>, ids: Set<Long>?): String? = when {
    ui.friendsLoaded && ui.friends.isEmpty() -> NO_FRIENDS
    !hasFix -> "Buscando tu ubicación…"
    all.isEmpty() -> if (ids != null && ids.isEmpty()) "Aquí no hay nadie más que tú." else
        "Nadie a la vista: aún no han compartido su ubicación (o están en modo fantasma)."
    else -> null
}

@Composable
private fun EmptyNotice(text: String, ui: UiState, onInvite: () -> Unit) {
    if (text != NO_FRIENDS) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            "Aún no tienes a nadie. Pulsa el icono de arriba para invitar con un código, o para escribir el que te hayan dado.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(onClick = onInvite, enabled = !ui.busy, modifier = Modifier.fillMaxWidth()) { Text("Invitar") }
    }
}

/** One line under the radar: how to hold the phone, or what is missing. */
private fun radarNotice(ui: UiState, list: List<Mark>, hasCompass: Boolean, unreliable: Boolean): String = when {
    list.isEmpty() -> "Has quitado a todos del radar: ponlos desde la lista"
    list.any { it.distance < 300 } && ui.bleState.problem != null && ui.ble.isEmpty() ->
        "Para afinar en los últimos metros: ${ui.bleState.problem.lowercase()}"
    !hasCompass -> "Este móvil no tiene brújula: el norte está arriba"
    unreliable -> "Calibra la brújula: mueve el móvil dibujando un ocho"
    else -> "Sostén el móvil plano, con la parte de arriba hacia delante"
}

/** On the radar or not, in the friend's colour: a full disc with a tick, or an empty ring. */
@Composable
private fun RadarToggle(color: Color, on: Boolean) {
    val fill by animateColorAsState(if (on) color else Color.Transparent, label = "toggle")
    val ring by animateColorAsState(if (on) color else color.copy(alpha = 0.5f), label = "ring")
    Box(Modifier.padding(start = 4.dp).size(26.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(24.dp).background(fill, CircleShape).border(2.dp, ring, CircleShape), contentAlignment = Alignment.Center) {
            if (on) Icon(Icons.Filled.Check, contentDescription = "En el radar", tint = Color.Black.copy(alpha = 0.75f), modifier = Modifier.size(16.dp))
        }
    }
}

/** Todos, the groups (the chosen one first), Sin grupo; a sideways row, plus a list of all of them when there are many. */
@Composable
private fun GroupChips(vm: AppViewModel, ui: UiState, others: Boolean, colorOf: (Long) -> Color) {
    val filter = ui.radarFilter
    val scroll = rememberScrollState()
    LaunchedEffect(filter) { scroll.animateScrollTo(0) }
    val groups = ui.groups.sortedByDescending { filter.kind == RadarFilter.Kind.Group && filter.id == it.id }
    var all by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(filter.kind == RadarFilter.Kind.All, { vm.setRadarFilter(RadarFilter()) }, { Text("Todos") })
            if (filter.kind == RadarFilter.Kind.Person) {
                val name = ui.friends.firstOrNull { it.id == filter.id }?.name ?: "…"
                FilterChip(
                    true, { vm.setRadarFilter(RadarFilter()) }, { Text(name) },
                    leadingIcon = { Box(Modifier.size(10.dp).background(colorOf(filter.id ?: 0), CircleShape)) },
                    trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "Ver a todos", Modifier.size(16.dp)) },
                )
            }
            if (others && filter.kind == RadarFilter.Kind.Others) {
                FilterChip(true, { vm.setRadarFilter(RadarFilter(RadarFilter.Kind.Others)) }, { Text("Sin grupo") })
            }
            groups.forEach { g ->
                FilterChip(
                    filter.kind == RadarFilter.Kind.Group && filter.id == g.id,
                    { vm.setRadarFilter(RadarFilter(RadarFilter.Kind.Group, g.id)) }, { Text(g.name) },
                )
            }
            if (others && filter.kind != RadarFilter.Kind.Others) {
                FilterChip(false, { vm.setRadarFilter(RadarFilter(RadarFilter.Kind.Others)) }, { Text("Sin grupo") })
            }
        }
        if (ui.groups.size >= 3) {
            Box {
                IconButton(onClick = { all = true }) { Icon(Icons.Filled.ExpandMore, contentDescription = "Todos los grupos") }
                DropdownMenu(expanded = all, onDismissRequest = { all = false }) {
                    val pick = { f: RadarFilter -> all = false; vm.setRadarFilter(f) }
                    DropdownMenuItem(text = { Text("Todos") }, onClick = { pick(RadarFilter()) })
                    ui.groups.sortedBy { it.name.lowercase() }.forEach { g ->
                        DropdownMenuItem(
                            text = { Text(g.name, fontWeight = if (filter.kind == RadarFilter.Kind.Group && filter.id == g.id) FontWeight.Bold else null) },
                            onClick = { pick(RadarFilter(RadarFilter.Kind.Group, g.id)) },
                        )
                    }
                    if (others) DropdownMenuItem(text = { Text("Sin grupo") }, onClick = { pick(RadarFilter(RadarFilter.Kind.Others)) })
                }
            }
        }
    }
}

/** A row of the list: tapping it takes them off the radar or puts them back ([onRadar]). */
@Composable
private fun MarkRow(m: Mark, heading: Float?, onRadar: Boolean, onToggle: () -> Unit, onFind: () -> Unit) {
    val dim = if (onRadar) 1f else 0.45f
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadarToggle(m.color, onRadar)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.friend.name, style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = dim))
                if (m.vehicle != null) {
                    Spacer(Modifier.width(6.dp))
                    Canvas(Modifier.size(width = 22.dp, height = 16.dp)) {
                        drawVehicle(m.vehicle, center, size.width, m.color.copy(alpha = dim))
                    }
                }
            }
            val where = when {
                m.byBluetooth -> "Bluetooth: ${m.ble!!.label.lowercase()} (unos ${m.ble.metres.toInt()} m)"
                m.directionUnknown -> "Muy cerca: el GPS no da la dirección (±${(m.friend.accuracyM).toInt()} m)"
                heading != null -> relativeDirection(m.bearing - heading)
                else -> "Hacia el ${compassPoint(m.bearing)}"
            }
            Text(where, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (m.ble != null) {
            TextButton(onClick = onFind) { Text("Buscar") }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(formatDistance(m.distance), style = MaterialTheme.typography.titleMedium, color = m.color.copy(alpha = dim))
            Text(
                formatAgo(m.friend.ts), style = MaterialTheme.typography.labelSmall,
                color = if (m.stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** «De frente», «a tu derecha»… from the angle between where the phone points and the friend. */
private fun relativeDirection(deg: Double): String {
    val a = ((deg % 360) + 360) % 360
    return when {
        a < 22.5 || a >= 337.5 -> "De frente"
        a < 67.5 -> "Delante, a la derecha"
        a < 112.5 -> "A tu derecha"
        a < 157.5 -> "Detrás, a la derecha"
        a < 202.5 -> "Detrás de ti"
        a < 247.5 -> "Detrás, a la izquierda"
        a < 292.5 -> "A tu izquierda"
        else -> "Delante, a la izquierda"
    }
}

/** Two fingers on the dial: zoom. One finger is left alone (the screen scrolls). */
private fun Modifier.pinchZoom(onZoom: (Float) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            if (event.changes.count { it.pressed } >= 2) {
                val zoom = event.calculateZoom()
                if (zoom != 1f) onZoom(zoom)
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

@Composable
private fun RadarDial(marks: List<Mark>, heading: Float?, scale: Scale, onZoom: (Float) -> Unit, modifier: Modifier) {
    val text = rememberTextMeasurer()
    val accent = MaterialTheme.colorScheme.primary
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val onBg = MaterialTheme.colorScheme.onBackground
    val bg = MaterialTheme.colorScheme.background

    // -- The dial turns smoothly, the short way round (359° → 1° is 2°)
    val unwrapped = remember { floatArrayOf(heading ?: 0f) }
    val target = heading ?: 0f
    unwrapped[0] += ((target - unwrapped[0] % 360f + 540f) % 360f) - 180f
    val up by animateFloatAsState(unwrapped[0], animationSpec = tween(250, easing = LinearEasing), label = "heading")

    val infinite = rememberInfiniteTransition(label = "radar")
    val sweep by infinite.animateFloat(
        0f, 360f, infiniteRepeatable(tween(4000, easing = LinearEasing), RepeatMode.Restart), label = "sweep",
    )
    val pulse by infinite.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "pulse",
    )
    // -- Where each label went last frame (friend → spot): it stays there while the spot is free, so labels don't
    // -- jump between two equally good spots as the compass trembles
    val spots = remember { mutableMapOf<Long, Int>() }

    Canvas(modifier.pinchZoom(onZoom)) {
        val c = Offset(size.width / 2, size.height / 2)
        val outer = min(size.width, size.height) / 2
        val radius = outer * 0.80f // the scale; the compass crown goes outside it

        // -- Background: a soft glow in the middle
        drawCircle(
            Brush.radialGradient(listOf(accent.copy(alpha = 0.16f), accent.copy(alpha = 0.04f), bg), c, outer),
            outer, c,
        )

        // -- Sweep with its afterglow (turns on its own, independent of the compass)
        rotate(sweep, c) {
            drawArc(
                Brush.sweepGradient(
                    0.00f to Color.Transparent, 0.80f to Color.Transparent,
                    0.97f to accent.copy(alpha = 0.22f), 1.0f to accent.copy(alpha = 0.40f), center = c,
                ),
                startAngle = 0f, sweepAngle = 360f, useCenter = true,
                topLeft = Offset(c.x - radius, c.y - radius), size = Size(2 * radius, 2 * radius),
            )
            drawLine(accent.copy(alpha = 0.55f), c, Offset(c.x + radius, c.y), strokeWidth = 1.5.dp.toPx())
        }

        // -- Rings (logarithmic scale), dashed, with their distances along the 135° line
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()))
        scale.rings.forEach { d ->
            val r = radius * scale.of(d)
            drawCircle(accent.copy(alpha = 0.22f), r, c, style = Stroke(1.dp.toPx(), pathEffect = dash))
            val t = text.measure(formatDistance(d), TextStyle(color = label.copy(alpha = 0.8f), fontSize = 9.sp))
            val at = polar(c, r, 135.0)
            drawText(t, topLeft = Offset(at.x + 3.dp.toPx(), at.y + 1.dp.toPx()))
        }
        drawCircle(accent.copy(alpha = 0.55f), radius, c, style = Stroke(1.5.dp.toPx()))

        // -- Crosshair, turning with the compass
        rotate(-up, c) {
            drawLine(accent.copy(alpha = 0.10f), Offset(c.x, c.y - radius), Offset(c.x, c.y + radius), 1.dp.toPx())
            drawLine(accent.copy(alpha = 0.10f), Offset(c.x - radius, c.y), Offset(c.x + radius, c.y), 1.dp.toPx())
        }

        // -- Compass crown: a tick every 10°, longer every 30°, and N E S O (N red)
        for (deg in 0 until 360 step 10) {
            val a = deg - up.toDouble()
            val long = deg % 30 == 0
            val r1 = radius + 6.dp.toPx()
            val r2 = r1 + if (long) 9.dp.toPx() else 5.dp.toPx()
            drawLine(
                label.copy(alpha = if (long) 0.8f else 0.4f), polar(c, r1, a), polar(c, r2, a),
                strokeWidth = if (long) 1.5.dp.toPx() else 1.dp.toPx(), cap = StrokeCap.Round,
            )
        }
        listOf(0 to "N", 90 to "E", 180 to "S", 270 to "O").forEach { (deg, name) ->
            val north = deg == 0
            val t = text.measure(
                name,
                TextStyle(color = if (north) Color(0xFFFF6B6B) else onBg, fontSize = if (north) 16.sp else 13.sp, fontWeight = FontWeight.Bold),
            )
            val p = polar(c, radius + 27.dp.toPx(), deg - up.toDouble())
            drawText(t, topLeft = Offset(p.x - t.size.width / 2, p.y - t.size.height / 2))
        }

        // -- Where the phone points: a fixed notch at the top
        val notch = Path().apply {
            moveTo(c.x, c.y - radius + 1.dp.toPx())
            lineTo(c.x - 7.dp.toPx(), c.y - radius - 11.dp.toPx())
            lineTo(c.x + 7.dp.toPx(), c.y - radius - 11.dp.toPx())
            close()
        }
        drawPath(notch, onBg)

        // -- Friends, first the drawings (farthest first) and then their labels on top, placed where they fit
        val minR = 24.dp.toPx() // nobody on top of me: the nearest still leave the centre clear
        val obstacles = mutableListOf(Rect(c, 20.dp.toPx()))
        val pending = mutableListOf<Triple<Mark, Offset, Float>>() // mark, anchor, how far the label starts from it
        marks.sortedByDescending { it.distance }.forEach { m ->
            val alpha = if (m.stale) 0.4f else 1f
            val angle = m.bearing - up
            if (m.byBluetooth) {
                // -- Heard over Bluetooth: how near, no direction. A pulsing ring around me at that distance.
                val rr = (radius * scale.of(m.ble!!.metres)).coerceAtLeast(minR)
                drawCircle(m.color.copy(alpha = 0.10f), rr, c)
                drawCircle(m.color.copy(alpha = 0.35f * (1 - pulse)), rr + 10.dp.toPx() * pulse, c, style = Stroke(2.dp.toPx()))
                drawCircle(m.color, rr, c, style = Stroke(2.5.dp.toPx()))
                pending += Triple(m, Offset(c.x, c.y + rr), 6.dp.toPx())
                return@forEach
            }
            if (m.directionUnknown) {
                // -- Too close for a direction: a soft ring around me
                val rr = (radius * scale.of(m.distance)).coerceAtLeast(minR)
                drawCircle(m.color.copy(alpha = 0.14f * alpha), rr, c)
                drawCircle(m.color.copy(alpha = 0.7f * alpha), rr, c, style = Stroke(2.dp.toPx(), pathEffect = dash))
                pending += Triple(m, Offset(c.x, c.y + rr), 6.dp.toPx())
                return@forEach
            }
            val beyond = m.distance > scale.maxM
            val r = max(radius * scale.of(m.distance), minR)
            if (m.spreadDeg > 2 && !beyond) {
                drawArc(
                    Brush.radialGradient(listOf(m.color.copy(alpha = 0.0f), m.color.copy(alpha = 0.22f * alpha)), c, r.coerceAtLeast(1f)),
                    startAngle = (angle - m.spreadDeg - 90).toFloat(), sweepAngle = (2 * m.spreadDeg).toFloat(), useCenter = true,
                    topLeft = Offset(c.x - r, c.y - r), size = Size(2 * r, 2 * r),
                )
            }
            val p = polar(c, r, angle)
            drawLine(
                Brush.linearGradient(listOf(m.color.copy(alpha = 0f), m.color.copy(alpha = 0.6f * alpha)), c, p),
                c, p, strokeWidth = 2.dp.toPx(),
            )
            if (beyond) {
                // -- Out of range: an arrow on the edge, pointing out
                val tip = polar(c, r + 9.dp.toPx(), angle)
                val l = polar(c, r - 3.dp.toPx(), angle - 6)
                val rgt = polar(c, r - 3.dp.toPx(), angle + 6)
                drawPath(Path().apply { moveTo(tip.x, tip.y); lineTo(l.x, l.y); lineTo(rgt.x, rgt.y); close() }, m.color.copy(alpha = alpha))
            } else {
                if (!m.stale && m.ageS < 120) {
                    drawCircle(m.color.copy(alpha = 0.35f * (1 - pulse)), 8.dp.toPx() + 14.dp.toPx() * pulse, p)
                }
                drawCircle(
                    Brush.radialGradient(listOf(m.color.copy(alpha = 0.45f * alpha), Color.Transparent), p, 20.dp.toPx()),
                    20.dp.toPx(), p,
                )
                if (m.vehicle != null) {
                    // -- The car: its silhouette on a disc of the background, ringed in its colour
                    drawCircle(bg, 12.dp.toPx(), p)
                    drawCircle(m.color.copy(alpha = alpha), 12.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
                    drawVehicle(m.vehicle, p, 17.dp.toPx(), m.color.copy(alpha = alpha), bg)
                } else if (m.stale) {
                    drawCircle(m.color.copy(alpha = alpha), 7.dp.toPx(), p, style = Stroke(2.dp.toPx()))
                } else {
                    drawCircle(m.color, 7.dp.toPx(), p)
                    drawCircle(Color.White.copy(alpha = 0.85f), 2.5.dp.toPx(), p)
                }
            }
            obstacles += Rect(p, 10.dp.toPx())
            pending += Triple(m, p, 12.dp.toPx())
        }

        // -- Labels: name · distance in a pill, in the first free spot around its point (never over the centre,
        // -- another point or another label, nor off the dial); if it has to go further, a thin line joins them.
        val bounds = Rect(Offset.Zero, size)
        pending.sortedBy { it.first.distance }.forEach { (m, anchor, gap) ->
            val alpha = if (m.stale) 0.4f else 1f
            val caption = when {
                m.byBluetooth -> "${m.friend.name} · ${m.ble!!.label.lowercase()}"
                m.directionUnknown -> "${m.friend.name} · muy cerca"
                else -> "${m.friend.name} · ${formatDistance(m.distance)}"
            }
            val t = text.measure(caption, TextStyle(color = onBg.copy(alpha = alpha), fontSize = 11.sp, fontWeight = FontWeight.Medium))
            val padX = 7.dp.toPx()
            val padY = 3.dp.toPx()
            val w = t.size.width + 2 * padX
            val h = t.size.height + 2 * padY
            val (box, spot) = placeLabel(anchor, c, w, h, gap, obstacles, bounds, spots[m.friend.id])
            spots[m.friend.id] = spot
            obstacles += box
            val nearest = Offset(anchor.x.coerceIn(box.left, box.right), anchor.y.coerceIn(box.top, box.bottom))
            if (hypot(nearest.x - anchor.x, nearest.y - anchor.y) > gap * 1.6f) {
                drawLine(m.color.copy(alpha = 0.5f * alpha), anchor, nearest, strokeWidth = 1.dp.toPx())
            }
            drawRoundRect(bg.copy(alpha = 0.88f), box.topLeft, box.size, CornerRadius(h / 2))
            drawRoundRect(m.color.copy(alpha = 0.7f * alpha), box.topLeft, box.size, CornerRadius(h / 2), style = Stroke(1.dp.toPx()))
            drawText(t, topLeft = Offset(box.left + padX, box.top + padY))
        }

        // -- Me
        drawCircle(onBg.copy(alpha = 0.15f), 12.dp.toPx(), c)
        val me = Path().apply {
            moveTo(c.x, c.y - 9.dp.toPx())
            lineTo(c.x - 6.dp.toPx(), c.y + 6.dp.toPx())
            lineTo(c.x, c.y + 3.dp.toPx())
            lineTo(c.x + 6.dp.toPx(), c.y + 6.dp.toPx())
            close()
        }
        drawPath(me, onBg)
    }
}

/**
 * Where a label of [w]×[h] goes near [anchor]: around it in 8 directions, at [gap] and then further, preferring the
 * side away from the centre [c]. The first spot that touches nothing in [taken] and stays inside [bounds]; if none,
 * the one that overlaps least. [previous] (the spot of the last frame) wins while it is still free. Returns the box
 * and its spot.
 */
private fun placeLabel(
    anchor: Offset, c: Offset, w: Float, h: Float, gap: Float, taken: List<Rect>, bounds: Rect, previous: Int?,
): Pair<Rect, Int> {
    val out = Offset(anchor.x - c.x, anchor.y - c.y).let { v ->
        val len = hypot(v.x, v.y)
        if (len < 1f) Offset(0f, 1f) else Offset(v.x / len, v.y / len)
    }
    val rings = listOf(1f, 2.4f, 4f, 6f)
    fun box(spot: Int): Rect {
        val d = gap * rings[spot / 8]
        val dd = d * 0.7f
        val topLeft = when (spot % 8) {
            0 -> Offset(anchor.x + d, anchor.y - h / 2)
            1 -> Offset(anchor.x - d - w, anchor.y - h / 2)
            2 -> Offset(anchor.x - w / 2, anchor.y - d - h)
            3 -> Offset(anchor.x - w / 2, anchor.y + d)
            4 -> Offset(anchor.x + dd, anchor.y - dd - h)
            5 -> Offset(anchor.x + dd, anchor.y + dd)
            6 -> Offset(anchor.x - dd - w, anchor.y - dd - h)
            else -> Offset(anchor.x - dd - w, anchor.y + dd)
        }
        return Rect(topLeft, Size(w, h))
    }
    fun clash(b: Rect): Float {
        val overlap = taken.sumOf { o -> o.intersect(b).let { if (it.isEmpty) 0.0 else (it.width * it.height).toDouble() } }.toFloat()
        val outside = w * h - bounds.intersect(b).let { if (it.isEmpty) 0f else it.width * it.height }
        return overlap + outside * 4
    }
    if (previous != null && previous in 0 until rings.size * 8) {
        val b = box(previous)
        if (clash(b) == 0f) return b to previous
    }
    var best = 0
    var bestCost = Float.MAX_VALUE
    for (spot in 0 until rings.size * 8) {
        val b = box(spot)
        val toward = Offset(b.center.x - anchor.x, b.center.y - anchor.y)
        val inward = if (toward.x * out.x + toward.y * out.y < 0) 1f else 0f
        val cost = clash(b) * 100 + (spot / 8) * 10 + inward * 3
        if (cost < bestCost) {
            bestCost = cost
            best = spot
        }
        // -- A whole ring tried and something free in it: no need to look further out
        if (spot % 8 == 7 && bestCost < 100) break
    }
    return box(best) to best
}

/** A point at [r] from [c], [deg] clockwise from the top. */
private fun polar(c: Offset, r: Float, deg: Double): Offset {
    val a = Math.toRadians(deg)
    return Offset(c.x + r * sin(a).toFloat(), c.y - r * cos(a).toFloat())
}
