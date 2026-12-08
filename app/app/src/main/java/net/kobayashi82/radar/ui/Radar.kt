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
import androidx.compose.material3.TextButton
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

private val FRIEND_COLORS = listOf(
    Color(0xFFFFCF4A), Color(0xFF6EC8FF), Color(0xFFFF8A80), Color(0xFFC792EA), Color(0xFFA5E075), Color(0xFFFFB36B),
)

/** The radar's distance scale is logarithmic: 10 m at the centre, 2,000 km at the edge. */
private const val SCALE_MIN_M = 10.0
private const val SCALE_MAX_M = 2_000_000.0
private val RINGS = listOf(100.0 to "100 m", 1_000.0 to "1 km", 10_000.0 to "10 km", 100_000.0 to "100 km", 1_000_000.0 to "1.000 km")

private fun scale(d: Double): Float =
    (log10(d.coerceIn(SCALE_MIN_M, SCALE_MAX_M) / SCALE_MIN_M) / log10(SCALE_MAX_M / SCALE_MIN_M)).toFloat()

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadarScreen(vm: AppViewModel, ui: UiState) {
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

    val allFriends = ui.friends
    val colorOf = { id: Long -> FRIEND_COLORS[(allFriends.indexOfFirst { it.id == id }.coerceAtLeast(0)) % FRIEND_COLORS.size] }
    val shown = if (ui.radarIds.isEmpty()) ui.radarFriends else ui.radarFriends.filter { it.id in ui.radarIds }
    val list = if (fix == null) emptyList() else marks(fix, shown, colorOf, nowS, ui.ble)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Radar") },
                navigationIcon = {
                    IconButton(onClick = { vm.go(Screen.Main) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // -- Who is on the radar
            if (allFriends.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    allFriends.forEach { f ->
                        val on = ui.radarIds.isEmpty() || f.id in ui.radarIds
                        FilterChip(
                            selected = on,
                            onClick = {
                                val current = if (ui.radarIds.isEmpty()) allFriends.map { it.id }.toSet() else ui.radarIds
                                val next = if (on) current - f.id else current + f.id
                                vm.setRadarIds(if (next.size == allFriends.size) emptySet() else next.ifEmpty { setOf(f.id) })
                            },
                            label = { Text(f.name) },
                            leadingIcon = { Box(Modifier.size(10.dp).background(colorOf(f.id), CircleShape)) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            HeadingReadout(heading?.degrees)
            RadarDial(list, heading?.degrees, Modifier.fillMaxWidth().aspectRatio(1f))
            if (list.size == 1) BigReadout(list[0], heading?.degrees) { vm.openFind(list[0].friend.id) }

            Spacer(Modifier.height(8.dp))
            val someoneNear = list.any { it.distance < 300 }
            val notice = when {
                fix == null -> "Buscando tu ubicación…"
                someoneNear && ui.bleState.problem != null && ui.ble.isEmpty() ->
                    "Para afinar en los últimos metros: ${ui.bleState.problem.lowercase()}"
                !compass.available -> "Este móvil no tiene brújula: el norte está arriba"
                heading?.unreliable == true -> "Calibra la brújula: mueve el móvil dibujando un ocho"
                else -> "Sostén el móvil plano, con la parte de arriba hacia delante"
            }
            Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))

            if (fix != null && list.isEmpty()) {
                Text(
                    "Nadie a la vista: tus amigos aún no han compartido su ubicación (o están en modo fantasma).",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            list.sortedBy { it.distance }.forEach { m -> MarkRow(m, heading?.degrees) { vm.openFind(m.friend.id) } }
            Spacer(Modifier.height(16.dp))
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

@Composable
private fun MarkRow(m: Mark, heading: Float?, onFind: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(m.color.copy(alpha = if (m.stale) 0.4f else 1f), CircleShape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(m.friend.name, style = MaterialTheme.typography.titleMedium)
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
            Text(formatDistance(m.distance), style = MaterialTheme.typography.titleMedium, color = m.color)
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

@Composable
private fun RadarDial(marks: List<Mark>, heading: Float?, modifier: Modifier) {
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

    Canvas(modifier) {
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

        // -- Rings (logarithmic scale), dashed, with their distances along the 45° line
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()))
        RINGS.forEach { (d, name) ->
            val r = radius * scale(d)
            drawCircle(accent.copy(alpha = 0.22f), r, c, style = Stroke(1.dp.toPx(), pathEffect = dash))
            val t = text.measure(name, TextStyle(color = label.copy(alpha = 0.8f), fontSize = 9.sp))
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

        // -- Friends: fan of uncertainty, halo (pulsing when fresh), dot and a label
        val labels = mutableListOf<Rect>()
        marks.sortedByDescending { it.distance }.forEach { m ->
            val alpha = if (m.stale) 0.4f else 1f
            val angle = m.bearing - up
            val r = radius * scale(m.distance)
            if (m.byBluetooth) {
                // -- Heard over Bluetooth: how near, no direction. A pulsing ring around me at that distance.
                val rr = (radius * scale(m.ble!!.metres)).coerceAtLeast(16.dp.toPx())
                drawCircle(m.color.copy(alpha = 0.10f), rr, c)
                drawCircle(m.color.copy(alpha = 0.35f * (1 - pulse)), rr + 10.dp.toPx() * pulse, c, style = Stroke(2.dp.toPx()))
                drawCircle(m.color, rr, c, style = Stroke(2.5.dp.toPx()))
                val t = text.measure("${m.friend.name} · ${m.ble.label.lowercase()}", TextStyle(color = onBg, fontSize = 11.sp, fontWeight = FontWeight.Medium))
                val box = Rect(Offset(c.x - t.size.width / 2f - 7.dp.toPx(), c.y + rr + 4.dp.toPx()), Size(t.size.width + 14.dp.toPx(), t.size.height + 6.dp.toPx()))
                drawRoundRect(bg.copy(alpha = 0.85f), box.topLeft, box.size, CornerRadius(box.height / 2))
                drawRoundRect(m.color.copy(alpha = 0.7f), box.topLeft, box.size, CornerRadius(box.height / 2), style = Stroke(1.dp.toPx()))
                drawText(t, topLeft = Offset(box.left + 7.dp.toPx(), box.top + 3.dp.toPx()))
                return@forEach
            }
            if (m.directionUnknown) {
                // -- Too close for a direction: a soft ring around me
                val rr = r.coerceAtLeast(18.dp.toPx())
                drawCircle(m.color.copy(alpha = 0.14f * alpha), rr, c)
                drawCircle(m.color.copy(alpha = 0.7f * alpha), rr, c, style = Stroke(2.dp.toPx(), pathEffect = dash))
                return@forEach
            }
            if (m.spreadDeg > 2) {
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
            if (!m.stale && m.ageS < 120) {
                drawCircle(m.color.copy(alpha = 0.35f * (1 - pulse)), 8.dp.toPx() + 14.dp.toPx() * pulse, p)
            }
            drawCircle(
                Brush.radialGradient(listOf(m.color.copy(alpha = 0.45f * alpha), Color.Transparent), p, 20.dp.toPx()),
                20.dp.toPx(), p,
            )
            if (m.stale) {
                drawCircle(m.color.copy(alpha = alpha), 7.dp.toPx(), p, style = Stroke(2.dp.toPx()))
            } else {
                drawCircle(m.color, 7.dp.toPx(), p)
                drawCircle(Color.White.copy(alpha = 0.85f), 2.5.dp.toPx(), p)
            }

            // -- Label: name · distance in a pill, on the side with room, avoiding the others
            val t = text.measure(
                "${m.friend.name} · ${formatDistance(m.distance)}",
                TextStyle(color = onBg.copy(alpha = alpha), fontSize = 11.sp, fontWeight = FontWeight.Medium),
            )
            val padX = 7.dp.toPx()
            val padY = 3.dp.toPx()
            val w = t.size.width + 2 * padX
            val h = t.size.height + 2 * padY
            val right = p.x + 14.dp.toPx() + w < size.width
            var box = Rect(
                Offset(if (right) p.x + 14.dp.toPx() else p.x - 14.dp.toPx() - w, p.y - h / 2), Size(w, h),
            )
            while (labels.any { it.overlaps(box) }) box = box.translate(0f, h + 2.dp.toPx())
            labels.add(box)
            drawRoundRect(bg.copy(alpha = 0.85f), box.topLeft, box.size, CornerRadius(h / 2))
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

/** A point at [r] from [c], [deg] clockwise from the top. */
private fun polar(c: Offset, r: Float, deg: Double): Offset {
    val a = Math.toRadians(deg)
    return Offset(c.x + r * sin(a).toFloat(), c.y - r * cos(a).toFloat())
}
