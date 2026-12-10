package net.kobayashi82.radar.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import net.kobayashi82.radar.AlertRule
import net.kobayashi82.radar.Friend
import net.kobayashi82.radar.Group
import net.kobayashi82.radar.Invite
import net.kobayashi82.radar.Member

/** Who an alert rule is about: one friend, everyone in a group, or anyone. */
fun ruleTarget(rule: AlertRule, friends: List<Friend>, groups: List<Group>): String = when {
    rule.friendId != null -> friends.firstOrNull { it.id == rule.friendId }?.name ?: "Alguien"
    rule.groupId != null -> "Alguien de «${groups.firstOrNull { it.id == rule.groupId }?.name ?: "un grupo"}»"
    else -> "Cualquiera"
}

/** «a menos de 2 km» / «a más de 5 km». */
fun ruleWhen(kind: String, distanceM: Double): String =
    "a ${if (kind == "far") "más" else "menos"} de ${formatDistance(distanceM)}"

fun canInvite(group: Group, myId: Long) = !group.vehicles && (!group.ownerOnly || group.ownerId == myId)

// ── invites ──────────────────────────────────────────────────────────

/** «Invitar»: to me only, to one of my groups, or to a new group (made now). */
@Composable
fun InviteChooser(groups: List<Group>, myId: Long, busy: Boolean, onPick: (Long?, String?) -> Unit, onClose: () -> Unit) {
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Invitar") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(
                    "Se le dará un código de 5 cifras. ¿A qué le invitas?",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Choice("Solo conmigo", "Os veréis solo vosotros dos") { onPick(null, null) }
                groups.filter { canInvite(it, myId) }.forEach { g ->
                    val others = g.members.size - 1
                    Choice(
                        "Al grupo «${g.name}»",
                        if (others == 0) "Por ahora solo estás tú" else "Verá a los ${g.members.size} del grupo, y ellos a él",
                    ) { onPick(g.id, null) }
                }
                if (!naming) {
                    Choice("Nuevo grupo…", "Lo creas ahora y entra en él") { naming = true }
                } else {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = name, onValueChange = { name = it.take(40) }, singleLine = true,
                        label = { Text("Nombre del grupo") }, placeholder = { Text("Familia, Trabajo…") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            if (naming) {
                TextButton(enabled = !busy && name.isNotBlank(), onClick = { onPick(null, name) }) { Text("Crear e invitar") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}

@Composable
private fun Choice(title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A one-use code, big, with its countdown: an invite (5 digits) or the transfer to another phone. */
@Composable
fun CodeDialog(invite: Invite, title: String, explanation: String, onClose: () -> Unit) {
    var left by remember { mutableStateOf(invite.expiresAt - System.currentTimeMillis() / 1000) }
    LaunchedEffect(invite) {
        while (left > 0) {
            delay(1000)
            left = invite.expiresAt - System.currentTimeMillis() / 1000
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(
                    formatCode(invite.code), fontFamily = FontFamily.Monospace, fontSize = 44.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = 6.sp,
                    color = if (left > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    if (left > 0) "Vale una vez durante ${left / 60}:${"%02d".format(left % 60)}" else "Ha caducado: pide otro",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    explanation, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Hecho") } },
    )
}

/** «Tengo un código»: 5 digits; it goes as soon as the fifth is typed. */
@Composable
fun AcceptDialog(busy: Boolean, initial: String, onAccept: (String) -> Unit, onClose: () -> Unit) {
    var code by rememberSaveable(initial) { mutableStateOf(initial.filter { it.isDigit() }.take(5)) }
    var sent by remember { mutableStateOf(false) }
    LaunchedEffect(code) {
        if (code.length == 5 && !sent) {
            sent = true
            onAccept(code)
        }
        if (code.length < 5) sent = false
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Tengo un código") },
        text = {
            Column {
                OutlinedTextField(
                    value = code, onValueChange = { v -> code = v.filter { it.isDigit() }.take(5) },
                    singleLine = true, label = { Text("Las 5 cifras") },
                    textStyle = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 6.sp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Te lo da quien te invita. Vale 15 minutos y una sola vez.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && code.length == 5, onClick = { onAccept(code) }) { Text("Entrar") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}

// ── a friend ─────────────────────────────────────────────────────────

/**
 * A bin, not an ✕ (an ✕ reads as «close this»), and it asks first: deleting an alert by mistake is easy, noticing it
 * isn't.
 */
@Composable
fun DeleteRuleButton(what: String, enabled: Boolean = true, onDelete: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    IconButton(onClick = { asking = true }, enabled = enabled) {
        Icon(Icons.Outlined.Delete, contentDescription = "Borrar aviso", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("¿Borrar este aviso?") },
            text = { Text(what) },
            confirmButton = {
                TextButton(onClick = { asking = false; onDelete() }) { Text("Borrar", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancelar") } },
        )
    }
}

/** A friend's sheet: where you share them from, your alerts about them, theirs about you (discreetly), «Quitar». */
@Composable
fun FriendDialog(
    f: Friend, groups: List<Group>, rules: List<AlertRule>, color: androidx.compose.ui.graphics.Color,
    onColor: (String) -> Unit,
    onAddRule: () -> Unit, onDeleteRule: (AlertRule) -> Unit, onUnpair: () -> Unit, onClose: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(f.name) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                // -- How we see each other, each way with its own button: «Quitar» alone at the bottom read like
                // -- removing an alert, or putting them out of a group
                Text("Cómo os veis", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (f.direct) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Emparejados con código", Modifier.weight(1f))
                        TextButton(onClick = { confirming = true }) { Text("Desemparejar", color = MaterialTheme.colorScheme.error) }
                    }
                }
                groups.filter { it.id in f.groups }.forEach { g ->
                    Text("En el grupo «${g.name}»", Modifier.padding(vertical = 8.dp))
                }
                Spacer(Modifier.height(14.dp))
                Text("Tus avisos sobre ${f.name}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                val own = rules.filter { it.friendId == f.id }
                val general = rules.filter { it.friendId == null && (it.groupId == null || it.groupId in f.groups) }
                if (own.isEmpty() && general.isEmpty()) {
                    Text("Ninguno", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
                }
                own.forEach { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Cuando esté ${ruleWhen(r.kind, r.distanceM)}", Modifier.weight(1f))
                        DeleteRuleButton("Cuando esté ${ruleWhen(r.kind, r.distanceM)}") { onDeleteRule(r) }
                    }
                }
                general.forEach { r ->
                    Text(
                        "${ruleTarget(r, emptyList(), groups)} ${ruleWhen(r.kind, r.distanceM)} (en Ajustes)",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                TextButton(onClick = onAddRule) { Text("Añadir aviso") }
                Spacer(Modifier.height(6.dp))
                Text("Su color", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(
                    "En el radar y en las listas de este móvil",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ColorPicker(PERSON_COLORS, color, onPick = onColor)
                if (f.watching.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(8.dp))
                    f.watching.forEach { w ->
                        Text(
                            "${f.name} recibe un aviso cuando estás ${ruleWhen(w.kind, w.distanceM)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(if (f.groups.isEmpty()) "¿Quitar a ${f.name}?" else "¿Desemparejarte de ${f.name}?") },
            text = {
                Text(
                    if (f.groups.isEmpty()) "Dejaréis de veros en el radar y de recibir avisos el uno del otro. Para volver, otro código."
                    else "Dejáis de estar emparejados, pero seguiréis viéndoos por el grupo. Para dejar de veros, sal del grupo.",
                )
            },
            confirmButton = { TextButton(onClick = { confirming = false; onUnpair() }) { Text(if (f.groups.isEmpty()) "Quitar" else "Desemparejar") } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancelar") } },
        )
    }
}

// ── alert rules ──────────────────────────────────────────────────────

private val DISTANCES = listOf(200.0, 500.0, 1_000.0, 2_000.0, 5_000.0, 10_000.0, 50_000.0, 100_000.0)

/** Who a new rule is about: [friendId], everyone in [groupId], or anyone (both null). */
data class RuleTarget(val friendId: Long? = null, val groupId: Long? = null)

/** A new alert: about whom, nearer or farther, and how far. */
@Composable
fun RuleDialog(
    friends: List<Friend>, groups: List<Group>, initial: RuleTarget, busy: Boolean,
    onSave: (Long?, Long?, String, Double) -> Unit, onClose: () -> Unit,
) {
    @Suppress("NAME_SHADOWING") val friends = friends.filter { it.tracker == null } // the car has its own alert
    @Suppress("NAME_SHADOWING") val groups = groups.filter { !it.vehicles }
    var target by remember { mutableStateOf(initial) }
    var kind by rememberSaveable { mutableStateOf("near") }
    var distance by rememberSaveable { mutableStateOf(500.0) }
    var custom by rememberSaveable { mutableStateOf("") }
    val customM = custom.replace(',', '.').toDoubleOrNull()?.times(1000)
    val chosen = customM ?: distance
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Nuevo aviso") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text("Sobre", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(target == RuleTarget(), { target = RuleTarget() }, { Text("Cualquiera") })
                    groups.forEach { g ->
                        FilterChip(target.groupId == g.id, { target = RuleTarget(groupId = g.id) }, { Text("«${g.name}»") })
                    }
                    friends.forEach { f ->
                        FilterChip(target.friendId == f.id, { target = RuleTarget(friendId = f.id) }, { Text(f.name) })
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Cuando esté", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(kind == "near", { kind = "near" }, { Text("a menos de") })
                    FilterChip(kind == "far", { kind = "far" }, { Text("a más de") })
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DISTANCES.forEach { d ->
                        FilterChip(customM == null && distance == d, { distance = d; custom = "" }, { Text(formatDistance(d)) })
                    }
                }
                OutlinedTextField(
                    value = custom, onValueChange = { v -> custom = v.filter { it.isDigit() || it == ',' || it == '.' }.take(7) },
                    singleLine = true, label = { Text("Otra distancia (km)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                val who = when {
                    target.friendId != null -> friends.firstOrNull { it.id == target.friendId }?.name ?: "Alguien"
                    target.groupId != null -> "alguien de «${groups.firstOrNull { it.id == target.groupId }?.name}»"
                    else -> "cualquiera"
                }
                Text(
                    "Te avisará una vez cuando ${who.replaceFirstChar { it.lowercase() }} esté ${ruleWhen(kind, chosen)}; " +
                        "para volver a avisarte tiene que ${if (kind == "far") "acercarse" else "alejarse"} bastante antes.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && chosen in 100.0..1_000_000.0, onClick = {
                onSave(target.friendId, target.groupId, kind, chosen)
                onClose()
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}

// ── a group ──────────────────────────────────────────────────────────

/** A group's sheet: members, invite, and for its owner: name, «solo yo invito», put out, delete. */
@Composable
fun GroupDialog(
    g: Group, myId: Long, busy: Boolean,
    onInvite: () -> Unit, onAdd: () -> Unit, onRename: (String) -> Unit, onOwnerOnly: (Boolean) -> Unit,
    onRemove: (Member) -> Unit, onLeave: () -> Unit, onDelete: () -> Unit, onClose: () -> Unit,
) {
    val owner = g.ownerId == myId
    var renaming by remember { mutableStateOf(false) }
    var name by rememberSaveable(g.id) { mutableStateOf(g.name) }
    var confirm by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            if (renaming) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            } else {
                Text("«${g.name}»")
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(
                    if (g.vehicles) "Tus vehículos. Solo los ves tú; el grupo siempre está, solo se le cambia el nombre."
                    else "Todos los del grupo os veis entre vosotros. Nadie de fuera ve el grupo.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                g.members.filter { !g.vehicles || it.id != myId }.forEach { m ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val tags = listOfNotNull(if (m.id == myId) "tú" else null, if (m.id == g.ownerId) "lo creó" else null)
                        Text(m.name + if (tags.isEmpty()) "" else " (${tags.joinToString(", ")})", Modifier.weight(1f).padding(vertical = 8.dp))
                        if (owner && m.id != myId && !g.vehicles) {
                            TextButton(enabled = !busy, onClick = { confirm = "echar:${m.id}" }) { Text("Sacar") }
                        }
                    }
                }
                g.pending.forEach { m ->
                    Text(
                        "${m.name} (pendiente de aceptar)", color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                if (owner && !g.vehicles) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Solo yo puedo invitar")
                            Text(
                                "Si no, cualquiera del grupo puede meter a alguien",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = g.ownerOnly, enabled = !busy, onCheckedChange = onOwnerOnly)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (canInvite(g, myId)) {
                        TextButton(onClick = onAdd) { Text("Añadir personas") }
                        TextButton(onClick = onInvite) { Text("Código") }
                    }
                    if (owner) {
                        if (renaming) TextButton(enabled = name.isNotBlank(), onClick = { onRename(name); renaming = false }) { Text("Guardar nombre") }
                        else TextButton(onClick = { renaming = true }) { Text("Cambiar nombre") }
                    }
                }
                if (!g.vehicles) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { confirm = "salir" }) { Text("Salir del grupo", color = MaterialTheme.colorScheme.error) }
                    if (owner) TextButton(onClick = { confirm = "borrar" }) { Text("Borrar", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
    confirm?.let { what ->
        val member = what.removePrefix("echar:").toLongOrNull()?.let { id -> g.members.firstOrNull { it.id == id } }
        val (title, text) = when {
            member != null -> "¿Sacar a ${member.name}?" to "Dejará de ver a los del grupo (salvo a quien vea por otro lado), y ellos a él."
            what == "salir" -> "¿Salir de «${g.name}»?" to
                ("Dejarás de ver a los del grupo, salvo a quien veas por otro lado." +
                    if (owner && g.members.size > 1) " El grupo pasa al más antiguo." else "")
            else -> "¿Borrar «${g.name}»?" to "Nadie del grupo seguirá viendo a los demás por él."
        }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    when {
                        member != null -> onRemove(member)
                        what == "salir" -> { onLeave(); onClose() }
                        else -> { onDelete(); onClose() }
                    }
                }) { Text("Sí") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancelar") } },
        )
    }
}

/** Pick people I already see to join [g]: each gets a request and decides (they'd be seen by the whole group). */
@Composable
fun AddMembersDialog(g: Group, friends: List<Friend>, busy: Boolean, onAdd: (Set<Long>) -> Unit, onClose: () -> Unit) {
    val inside = g.members.map { it.id }.toSet() + g.pending.map { it.id }
    val candidates = friends.filter { it.id !in inside && it.tracker == null }.sortedBy { it.name.lowercase() }
    var picked by remember { mutableStateOf(setOf<Long>()) }
    var query by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Añadir a «${g.name}»") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (candidates.isEmpty()) {
                    Text(
                        "Todos los de tu lista ya están (o pendientes). A alguien nuevo, invítale con un código.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "Les llegará la invitación y cada uno decide si entra.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (candidates.size > 8) {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it.take(40) }, singleLine = true,
                            placeholder = { Text("Buscar") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        )
                    }
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 6.dp)) {
                        candidates.filter { query.isBlank() || it.name.lowercase().contains(query.trim().lowercase()) }.forEach { f ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    picked = if (f.id in picked) picked - f.id else picked + f.id
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = f.id in picked, onCheckedChange = { on -> picked = if (on) picked + f.id else picked - f.id })
                                Text(f.name)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && picked.isNotEmpty(), onClick = { onAdd(picked); onClose() }) {
                Text(if (picked.size > 1) "Añadir a ${picked.size}" else "Añadir")
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}
