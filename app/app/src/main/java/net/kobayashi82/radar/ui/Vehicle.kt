package net.kobayashi82.radar.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import net.kobayashi82.radar.Friend

/** The icons a tracker can have, with their names in the app. */
val VEHICLE_ICONS = listOf("car" to "Coche", "van" to "Furgoneta", "moto" to "Moto")

/** The colours a tracker can have (the first, the car's soft red): as soft as the people's. */
val VEHICLE_COLORS = listOf(
    "#EF6F6C", "#FFB36B", "#FFD966", "#A5E075", "#4DD0C4", "#6EC8FF", "#C792EA", "#ECEFF1",
)

fun parseColor(hex: String): Color = try {
    Color(android.graphics.Color.parseColor(hex))
} catch (_: IllegalArgumentException) {
    Color(0xFFEF6F6C)
}

/**
 * A vehicle seen from the side, facing right, filling a box [w] wide centred on [c]: a car (a people carrier, like
 * the Scénic), a van or a motorbike. Plain shapes, readable at 16 dp.
 */
fun DrawScope.drawVehicle(kind: String, c: Offset, w: Float, color: Color, hub: Color = Color.White) {
    val u = w / 2f // one unit: half the width
    fun p(x: Float, y: Float) = Offset(c.x + x * u, c.y + y * u)
    fun shape(vararg pts: Pair<Float, Float>) = Path().apply {
        pts.forEachIndexed { i, (x, y) -> val o = p(x, y); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
        close()
    }
    when (kind) {
        "moto" -> {
            val stroke = Stroke(0.13f * u)
            drawCircle(color, 0.32f * u, p(-0.6f, 0.25f), style = stroke)
            drawCircle(color, 0.32f * u, p(0.62f, 0.25f), style = stroke)
            drawPath(shape(-0.6f to 0.25f, -0.15f to -0.12f, 0.35f to -0.12f, 0.1f to 0.25f), color)
            drawPath(shape(-0.45f to -0.12f, -0.4f to -0.3f, 0.1f to -0.3f, 0.2f to -0.12f), color)
            drawLine(color, p(0.35f, -0.12f), p(0.62f, 0.25f), 0.13f * u)
            drawLine(color, p(0.3f, -0.45f), p(0.42f, -0.12f), 0.11f * u)
        }
        "van" -> {
            drawPath(shape(-0.97f to 0.22f, -0.97f to -0.5f, 0.38f to -0.5f, 0.72f to -0.1f, 0.97f to -0.02f, 0.97f to 0.22f), color)
            drawPath(shape(0.18f to -0.4f, 0.36f to -0.4f, 0.6f to -0.12f, 0.18f to -0.12f), hub.copy(alpha = 0.75f))
            wheels(p(-0.55f, 0.24f), p(0.6f, 0.24f), u, color, hub)
        }
        else -> {
            // -- A people carrier: one long sloping line from the roof to the bonnet
            drawPath(
                Path().apply {
                    val a = p(-0.97f, 0.22f); moveTo(a.x, a.y)
                    p(-0.97f, -0.12f).let { lineTo(it.x, it.y) }
                    p(-0.9f, -0.42f).let { b -> p(-0.75f, -0.44f).let { e -> quadraticTo(b.x, b.y, e.x, e.y) } }
                    p(0.12f, -0.44f).let { lineTo(it.x, it.y) }
                    p(0.62f, -0.06f).let { lineTo(it.x, it.y) }
                    p(0.95f, 0.0f).let { lineTo(it.x, it.y) }
                    p(0.97f, 0.22f).let { lineTo(it.x, it.y) }
                    close()
                },
                color,
            )
            drawPath(shape(-0.78f to -0.33f, 0.08f to -0.33f, 0.42f to -0.1f, -0.8f to -0.1f), hub.copy(alpha = 0.75f))
            wheels(p(-0.55f, 0.24f), p(0.58f, 0.24f), u, color, hub)
        }
    }
}

private fun DrawScope.wheels(a: Offset, b: Offset, u: Float, color: Color, hub: Color) {
    for (o in listOf(a, b)) {
        drawCircle(hub, 0.27f * u, o)
        drawCircle(color, 0.21f * u, o)
        drawCircle(hub, 0.08f * u, o)
    }
}

/** The vehicle on its own, in the space of a person's initial (lists). */
@Composable
fun VehicleBadge(kind: String, color: Color, modifier: Modifier = Modifier, size: Int = 34, dim: Float = 1f) {
    val bg = MaterialTheme.colorScheme.background
    Box(modifier.size(size.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size.dp)) {
            drawVehicle(kind, center, this.size.width, color.copy(alpha = dim), bg)
        }
    }
}

/**
 * A tracker's sheet (only its owner sees it): how it is (parked or moving, battery, last position), the map, and its
 * name, icon, colour and theft alert.
 */
@Composable
fun TrackerDialog(
    f: Friend, busy: Boolean,
    onEdit: (name: String?, icon: String?, color: String?, watch: Boolean?) -> Unit, onClose: () -> Unit,
) {
    val t = f.tracker ?: return
    val context = LocalContext.current
    var name by remember(f.id) { mutableStateOf(f.name) }
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VehicleBadge(t.icon, parseColor(t.color), size = 40)
                Spacer(Modifier.width(12.dp))
                Text(f.name)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                val state = when {
                    t.moving && (t.speedKmh ?: 0.0) >= 3 -> "En marcha, a ${t.speedKmh!!.toInt()} km/h"
                    t.moving -> "En marcha"
                    else -> "Aparcado"
                }
                Text(state, style = MaterialTheme.typography.titleMedium)
                val details = buildList {
                    f.positionTs?.let { add("posición de ${formatAgo(it)}") }
                    f.distanceM?.let { add("a ${formatDistance(it)} de ti") }
                    t.battery?.let { add("batería del GPS: $it %") }
                }
                if (details.isNotEmpty()) {
                    Text(
                        details.joinToString(" · ").replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (t.lat != null && t.lon != null) {
                    TextButton(onClick = {
                        val uri = Uri.parse("geo:${t.lat},${t.lon}?q=${t.lat},${t.lon}(${Uri.encode(f.name)})")
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    }) { Text("Ver en el mapa") }
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(8.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Avisarme si se mueve sin mí", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Por la app y por Telegram, con dónde está. Apágalo si se lo dejas a alguien.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = t.watch, enabled = !busy, onCheckedChange = { onEdit(null, null, null, it) })
                }
                Spacer(Modifier.height(12.dp))

                Text("Nombre", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it.take(40) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !busy && name.isNotBlank() && name.trim() != f.name,
                        onClick = { onEdit(name.trim(), null, null, null) },
                    ) { Text("Guardar") }
                }
                Spacer(Modifier.height(10.dp))

                Text("Icono", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // -- Just the drawings, no names
                    VEHICLE_ICONS.forEach { (kind, label) ->
                        FilterChip(
                            selected = t.icon == kind, enabled = !busy, onClick = { onEdit(null, kind, null, null) },
                            label = {
                                Canvas(Modifier.padding(vertical = 6.dp).size(width = 34.dp, height = 22.dp).semantics { contentDescription = label }) {
                                    drawVehicle(kind, center, size.width, parseColor(t.color))
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))

                Text("Color", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                ColorPicker(VEHICLE_COLORS, parseColor(t.color), enabled = !busy) { onEdit(null, null, it, null) }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
}

/** People's colours: each person keeps one, from their id, unless I choose another in their sheet. */
val PERSON_COLORS = listOf("#FFCF4A", "#6EC8FF", "#FF8A80", "#C792EA", "#A5E075", "#FFB36B", "#4DD0C4", "#F48FB1")

/** Someone's colour everywhere (radar, list, chips): a tracker's own, the one I chose, or the fixed one of their id. */
fun colorFor(id: Long, ui: net.kobayashi82.radar.UiState): Color {
    ui.friends.firstOrNull { it.id == id }?.tracker?.let { return parseColor(it.color) }
    ui.friendColors[id]?.let { return parseColor(it) }
    return parseColor(PERSON_COLORS[(id % PERSON_COLORS.size).toInt()])
}

/** A row of colour dots: tap one to pick it. */
@Composable
fun ColorPicker(colors: List<String>, chosen: Color, enabled: Boolean = true, onPick: (String) -> Unit) {
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        colors.forEach { hex ->
            val c = parseColor(hex)
            val on = c == chosen
            Box(
                Modifier.size(26.dp)
                    .background(c, CircleShape)
                    .border(if (on) 3.dp else 1.dp,
                        if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .clickable(enabled = enabled && !on) { onPick(hex) },
            )
        }
    }
}
