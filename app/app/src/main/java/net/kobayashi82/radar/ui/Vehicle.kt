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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import net.kobayashi82.radar.Friend
import net.kobayashi82.radar.FriendPosition

/** The icons a tracker can have, with their names in the app. */
val VEHICLE_ICONS = listOf("car" to "Coche", "van" to "Furgoneta", "moto" to "Moto")

/** The colours a tracker can have (the first, the red of the car). */
val VEHICLE_COLORS = listOf(
    "#E53935", "#FB8C00", "#FDD835", "#43A047", "#00ACC1", "#1E88E5", "#8E24AA", "#ECEFF1",
)

fun parseColor(hex: String): Color = try {
    Color(android.graphics.Color.parseColor(hex))
} catch (_: IllegalArgumentException) {
    Color(0xFFE53935)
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

/** The vehicle in a small round badge (lists and the radar's list). */
@Composable
fun VehicleBadge(kind: String, color: Color, modifier: Modifier = Modifier, size: Int = 34, dim: Float = 1f) {
    val bg = MaterialTheme.colorScheme.surfaceVariant
    Box(
        modifier.size(size.dp).background(bg, CircleShape).border(1.5.dp, color.copy(alpha = 0.8f * dim), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size((size * 0.72f).dp)) {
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
    f: Friend, position: FriendPosition?, busy: Boolean,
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
                if (position != null) {
                    TextButton(onClick = {
                        val uri = Uri.parse("geo:${position.lat},${position.lon}?q=${position.lat},${position.lon}(${Uri.encode(f.name)})")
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
                    VEHICLE_ICONS.forEach { (kind, label) ->
                        FilterChip(
                            selected = t.icon == kind, enabled = !busy, onClick = { onEdit(null, kind, null, null) },
                            label = { Text(label) },
                            leadingIcon = {
                                Canvas(Modifier.size(18.dp)) { drawVehicle(kind, center, size.width, parseColor(t.color)) }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))

                Text("Color", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VEHICLE_COLORS.forEach { hex ->
                        val chosen = hex.equals(t.color, ignoreCase = true)
                        Box(
                            Modifier.size(26.dp)
                                .background(parseColor(hex), CircleShape)
                                .border(if (chosen) 3.dp else 1.dp,
                                    if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                                    CircleShape)
                                .clickable(enabled = !busy && !chosen) { onEdit(null, null, hex, null) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
}
