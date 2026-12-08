package net.kobayashi82.radar.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.kobayashi82.radar.AppViewModel
import net.kobayashi82.radar.Compass
import net.kobayashi82.radar.Screen
import net.kobayashi82.radar.UiState
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val BINS = 18 // 20° each

/**
 * «Buscar» (K-Radar.md phase 6): Bluetooth says how near, not where. Holding the phone against the chest and turning
 * slowly, the body blocks the signal from behind: it is strongest facing the friend. This keeps the signal heard in
 * each direction (20° slices) and points to the strongest one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindScreen(vm: AppViewModel, ui: UiState) {
    val context = LocalContext.current
    val id = ui.findId
    val name = ui.friends.firstOrNull { it.id == id }?.name ?: "tu amigo"
    val reading = ui.ble[id]

    val compass = remember { Compass(context) }
    val fix = ui.myFix
    val declination = remember(fix?.lat?.toInt(), fix?.lon?.toInt()) { if (fix == null) 0f else Compass.declinationAt(fix.lat, fix.lon) }
    val heading by produceState<Compass.Heading?>(null, compass, declination) {
        if (compass.available) compass.headings { declination }.collect { value = it }
    }

    // -- Signal per direction (exponential average) and how many samples each slice has
    val bins = remember(id) { DoubleArray(BINS) { Double.NaN } }
    var version by remember(id) { mutableIntStateOf(0) }
    LaunchedEffect(reading?.lastSeenMs, heading?.degrees?.div(20f)?.toInt()) {
        val h = heading?.degrees ?: return@LaunchedEffect
        val r = reading ?: return@LaunchedEffect
        val b = ((h / 20f).toInt() % BINS + BINS) % BINS
        bins[b] = if (bins[b].isNaN()) r.rssi else bins[b] * 0.6 + r.rssi * 0.4
        version++
    }
    val filled = bins.count { !it.isNaN() }
    val best = if (filled >= 6) bins.indices.filter { !bins[it].isNaN() }.maxByOrNull { bins[it] } else null

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Buscar a $name") },
                navigationIcon = {
                    IconButton(onClick = { vm.go(Screen.Radar) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver") }
                },
                actions = { TextButton(onClick = { bins.fill(Double.NaN); version++ }) { Text("Empezar de nuevo") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).navigationBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // -- How near: the label big, a meter and a rough distance
            val strength by animateFloatAsState(reading?.strength ?: 0f, label = "strength")
            Text(
                reading?.label ?: "Sin señal",
                fontSize = 40.sp, fontWeight = FontWeight.Bold,
                color = if (reading != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (reading != null) "unos ${reading.metres.roundToInt()} m · ${reading.rssi.roundToInt()} dBm" else "Acércate o espera unos segundos",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            SignalBars(strength, Modifier.fillMaxWidth(0.7f).height(36.dp))
            Spacer(Modifier.height(16.dp))

            Directions(bins, version, heading?.degrees, best, Modifier.fillMaxWidth().aspectRatio(1f))

            Spacer(Modifier.height(12.dp))
            Text(
                when {
                    heading == null -> "Este móvil no tiene brújula: solo sirve la intensidad de la señal."
                    best == null -> "Sujeta el móvil delante del pecho y gira despacio sobre ti mismo, una vuelta entera."
                    else -> "La señal es más fuerte hacia la flecha. Camina hacia allí y vuelve a girar de vez en cuando."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SignalBars(strength: Float, modifier: Modifier) {
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier) {
        val n = 10
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val h = size.height * (0.3f + 0.7f * (i + 1) / n)
            val lit = strength * n > i
            drawRoundRect(
                if (lit) on else off, Offset(i * (w + gap), size.height - h), Size(w, h),
                androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
            )
        }
    }
}

/** A rose of petals: one per 20° slice, as long as the signal heard facing that way. Turns with the phone. */
@Composable
private fun Directions(bins: DoubleArray, version: Int, heading: Float?, best: Int?, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val onBg = MaterialTheme.colorScheme.onBackground
    Canvas(modifier) {
        if (version < 0) return@Canvas // reading it: a new drawing each time the bins change
        val c = Offset(size.width / 2, size.height / 2)
        val radius = min(size.width, size.height) / 2 * 0.9f
        val up = heading ?: 0f
        drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.12f), Color.Transparent), c, radius), radius, c)
        drawCircle(dim.copy(alpha = 0.3f), radius, c, style = Stroke(1.dp.toPx()))
        drawCircle(dim.copy(alpha = 0.15f), radius / 2, c, style = Stroke(1.dp.toPx()))
        for (i in 0 until BINS) {
            if (bins[i].isNaN()) continue
            val len = (((bins[i] + 100) / 55).coerceIn(0.05, 1.0) * radius).toFloat()
            val a0 = Math.toRadians(i * 20.0 - up)
            val a1 = Math.toRadians((i + 1) * 20.0 - up)
            val p = Path().apply {
                moveTo(c.x, c.y)
                lineTo(c.x + len * sin(a0).toFloat(), c.y - len * cos(a0).toFloat())
                lineTo(c.x + len * sin(a1).toFloat(), c.y - len * cos(a1).toFloat())
                close()
            }
            drawPath(p, (if (i == best) accent else accent.copy(alpha = 0.35f)))
        }
        if (best != null) {
            val a = Math.toRadians(best * 20.0 + 10 - up)
            val tip = Offset(c.x + radius * sin(a).toFloat(), c.y - radius * cos(a).toFloat())
            drawLine(onBg, c, tip, strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(onBg, 7.dp.toPx(), tip)
        }
        // -- Where the phone points
        drawLine(onBg.copy(alpha = 0.6f), Offset(c.x, c.y - radius - 4.dp.toPx()), Offset(c.x, c.y - radius + 12.dp.toPx()), 3.dp.toPx())
        drawCircle(onBg, 5.dp.toPx(), c)
    }
}
