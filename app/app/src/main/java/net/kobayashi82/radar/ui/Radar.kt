package net.kobayashi82.radar.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.drawscope.DrawScope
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
) {
    val stale get() = ageS > Config.RADAR_STALE_S
    val directionUnknown get() = spreadDeg >= 60
}

private fun marks(me: Fix, friends: List<FriendPosition>, colorOf: (Long) -> Color, nowS: Long): List<Mark> = friends.map { f ->
    val d = Geo.distanceM(me.lat, me.lon, f.lat, f.lon)
    val uncertainty = me.accuracyM + f.accuracyM
    val spread = if (d <= uncertainty) 90.0 else Math.toDegrees(asin(min(1.0, uncertainty / d)))
    Mark(f, colorOf(f.id), d, Geo.bearingDeg(me.lat, me.lon, f.lat, f.lon), spread, (nowS - f.ts).coerceAtLeast(0))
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
    val list = if (fix == null) emptyList() else marks(fix, shown, colorOf, nowS)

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

            RadarDial(list, heading?.degrees, Modifier.fillMaxWidth().aspectRatio(1f))

            Spacer(Modifier.height(8.dp))
            val notice = when {
                fix == null -> "Buscando tu ubicación…"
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
            list.sortedBy { it.distance }.forEach { m -> MarkRow(m, heading?.degrees) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun MarkRow(m: Mark, heading: Float?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(m.color.copy(alpha = if (m.stale) 0.4f else 1f), CircleShape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(m.friend.name, style = MaterialTheme.typography.titleMedium)
            val where = when {
                m.directionUnknown -> "Muy cerca: el GPS no da la dirección (±${(m.friend.accuracyM).toInt()} m)"
                heading != null -> relativeDirection(m.bearing - heading)
                else -> "Hacia el ${compassPoint(m.bearing)}"
            }
            Text(where, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    val ring = MaterialTheme.colorScheme.primary
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val onBg = MaterialTheme.colorScheme.onBackground
    Canvas(modifier) {
        val c = Offset(size.width / 2, size.height / 2)
        val radius = min(size.width, size.height) / 2 * 0.92f
        val up = heading ?: 0f

        // -- Rings (log scale) with their distances
        drawCircle(ring.copy(alpha = 0.06f), radius, c)
        RINGS.forEach { (d, name) ->
            val r = radius * scale(d)
            drawCircle(ring.copy(alpha = 0.35f), r, c, style = Stroke(1.dp.toPx()))
            val t = text.measure(name, TextStyle(color = label, fontSize = 10.sp))
            drawText(t, topLeft = Offset(c.x + 4.dp.toPx(), c.y - r - t.size.height))
        }
        drawCircle(ring.copy(alpha = 0.6f), radius, c, style = Stroke(1.5.dp.toPx()))

        // -- North, turning with the phone
        val north = polar(c, radius + 2.dp.toPx(), -up.toDouble())
        val n = text.measure("N", TextStyle(color = Color(0xFFFF8A80), fontSize = 14.sp, fontWeight = FontWeight.Bold))
        drawText(n, topLeft = Offset(north.x - n.size.width / 2, north.y - n.size.height / 2))

        // -- Friends: a fan where the direction is uncertain, a line and a dot
        marks.forEach { m ->
            val alpha = if (m.stale) 0.35f else 1f
            val angle = m.bearing - up
            val r = radius * scale(m.distance)
            if (m.directionUnknown) {
                drawCircle(m.color.copy(alpha = 0.18f * alpha), r.coerceAtLeast(14.dp.toPx()), c)
            } else {
                if (m.spreadDeg > 3) drawFan(c, r, angle, m.spreadDeg, m.color.copy(alpha = 0.16f * alpha))
                val p = polar(c, r, angle)
                drawLine(m.color.copy(alpha = 0.5f * alpha), c, p, strokeWidth = 2.dp.toPx())
                drawCircle(m.color.copy(alpha = alpha), 9.dp.toPx(), p)
                val t = text.measure(m.friend.name.take(1).uppercase(), TextStyle(color = Color(0xFF062018), fontSize = 11.sp, fontWeight = FontWeight.Bold))
                drawText(t, topLeft = Offset(p.x - t.size.width / 2, p.y - t.size.height / 2))
            }
        }

        // -- Me, and where the phone points
        drawLine(onBg.copy(alpha = 0.5f), c, Offset(c.x, c.y - radius * 0.12f), strokeWidth = 2.dp.toPx())
        drawCircle(onBg, 5.dp.toPx(), c)
    }
}

/** A point at [r] from [c], [deg] clockwise from the top. */
private fun polar(c: Offset, r: Float, deg: Double): Offset {
    val a = Math.toRadians(deg)
    return Offset(c.x + r * sin(a).toFloat(), c.y - r * cos(a).toFloat())
}

private fun DrawScope.drawFan(c: Offset, r: Float, deg: Double, spread: Double, color: Color) {
    // -- drawArc: degrees clockwise from 3 o'clock; ours are clockwise from 12
    drawArc(
        color, startAngle = (deg - spread - 90).toFloat(), sweepAngle = (2 * spread).toFloat(), useCenter = true,
        topLeft = Offset(c.x - r, c.y - r), size = Size(2 * r, 2 * r),
    )
}
