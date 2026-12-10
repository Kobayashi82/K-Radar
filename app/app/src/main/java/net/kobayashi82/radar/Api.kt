package net.kobayashi82.radar

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A failed call, with a message for the user (Spanish) and the HTTP status (0 = no connection). */
class ApiException(val status: Int, message: String) : Exception(message)

data class Account(
    val userId: Long, val token: String, val ntfyTopic: String, val pairedWith: Long?, val groupName: String?, val moved: Boolean,
)
/** A one-use code: an invite (5 digits; to me, or to [groupName]) or the transfer to another phone. */
data class Invite(val code: String, val expiresAt: Long, val groupId: Long? = null, val groupName: String? = null)
data class Joined(val inviterName: String, val groupName: String?)
/** A rule a friend has about me: they are told when I am nearer ([kind] near) or farther than [distanceM]. */
data class Watch(val kind: String, val distanceM: Double)
/** Not a person: a GPS (the car), only ever seen by its owner. [watch]: alert if it moves without me. */
data class TrackerInfo(
    val icon: String, val color: String, val watch: Boolean, val moving: Boolean, val battery: Int?, val speedKmh: Double?,
    val lat: Double?, val lon: Double?,
)
data class Friend(
    val id: Long,
    val name: String,
    val pairedAt: Long,
    /** Paired directly (not only through a group): only then «Quitar» makes sense. */
    val direct: Boolean,
    val groups: List<Long>,
    val watching: List<Watch>,
    val lastSeen: Long?,
    val distanceM: Double?,
    val bearingDeg: Double?,
    val positionTs: Long?,
    val accuracyM: Double?,
    val tracker: TrackerInfo? = null,
)
data class Settings(val userId: Long, val name: String, val ghost: Boolean)
data class Member(val id: Long, val name: String)
data class Group(
    val id: Long, val name: String, val ownerId: Long?, val ownerOnly: Boolean, val members: List<Member>,
    /** Asked to join, not answered yet. */
    val pending: List<Member>,
    /** My vehicles' group: always there, only renamed (nobody joins, leaves or deletes it). */
    val vehicles: Boolean = false,
)
/** Someone asks me to join one of their groups (I'd be seen by everyone there). */
data class GroupRequest(val groupId: Long, val groupName: String, val byName: String, val members: Int, val memberNames: List<String> = emptyList())
/** One of my alert rules: about [friendId], or everyone in [groupId], or (both null) everyone. */
data class AlertRule(val id: Long, val friendId: Long?, val groupId: Long?, val kind: String, val distanceM: Double)
data class BleKey(val friendId: Long, val key: String)
data class PushConfig(val url: String, val topic: String, val token: String)

/** A friend's last position, for the radar (distance and direction are worked out on the phone). */
data class FriendPosition(val id: Long, val name: String, val lat: Double, val lon: Double, val accuracyM: Double, val ts: Long)
data class ProximityAlert(val friendId: Long, val name: String, val distanceM: Double, val kind: String, val thresholdM: Double)
/** The server's answer to a position: how to behave from now on (K-Radar.md §5) and the alerts for this phone. */
data class LocationResult(
    val mode: String,
    val fenceLat: Double?,
    val fenceLon: Double?,
    val fenceRadiusM: Double?,
    val intervalS: Int,
    val highAccuracy: Boolean,
    val alerts: List<ProximityAlert>,
)

/** The K-Radar server (server/ in this repo). [token] null = not registered yet. */
class Api(private val token: () -> String?) {

    suspend fun register(name: String, invite: String?, secret: String?): Account {
        val body = JSONObject().put("name", name.trim())
        if (!invite.isNullOrBlank()) body.put("invite", invite.trim())
        if (!secret.isNullOrBlank()) body.put("secret", secret.trim())
        val j = call("POST", "/register", body) as JSONObject
        return Account(
            j.getLong("user_id"), j.getString("token"), j.getString("ntfy_topic"),
            if (j.isNull("paired_with")) null else j.getLong("paired_with"),
            j.optStringOrNull("group_name"),
            j.optBoolean("moved"),
        )
    }

    /** To pair with me (no arguments), to one of my groups, or to a group made now with that name. */
    suspend fun createInvite(groupId: Long? = null, newGroup: String? = null): Invite {
        val body = JSONObject()
        if (groupId != null) body.put("group_id", groupId)
        if (newGroup != null) body.put("new_group", newGroup.trim())
        val j = call("POST", "/invites", body) as JSONObject
        return Invite(j.getString("code"), j.getLong("expires_at"), j.optLongOrNull("group_id"), j.optStringOrNull("group_name"))
    }

    /** A one-use code to move this account to another phone (entered there instead of an invite). */
    suspend fun createTransfer(): Invite {
        val j = call("POST", "/transfer") as JSONObject
        return Invite(j.getString("code"), j.getLong("expires_at"))
    }

    suspend fun acceptInvite(code: String): Joined {
        val path = "/invites/" + URLEncoder.encode(code.trim(), "UTF-8") + "/accept"
        val j = call("POST", path) as JSONObject
        return Joined(j.getString("name"), j.optStringOrNull("group_name"))
    }

    suspend fun friends(): List<Friend> {
        val a = call("GET", "/friends") as JSONArray
        return (0 until a.length()).map { i ->
            val f = a.getJSONObject(i)
            Friend(
                id = f.getLong("id"),
                name = f.getString("name"),
                pairedAt = f.getLong("paired_at"),
                direct = f.optBoolean("direct"),
                groups = f.optJSONArray("groups")?.let { g -> (0 until g.length()).map { g.getLong(it) } } ?: emptyList(),
                watching = f.optJSONArray("watching")?.let { w ->
                    (0 until w.length()).map { w.getJSONObject(it).let { x -> Watch(x.getString("kind"), x.getDouble("distance_m")) } }
                } ?: emptyList(),
                lastSeen = f.optLongOrNull("last_seen"),
                distanceM = f.optDoubleOrNull("distance_m"),
                bearingDeg = f.optDoubleOrNull("bearing_deg"),
                positionTs = f.optLongOrNull("position_ts"),
                accuracyM = f.optDoubleOrNull("accuracy_m"),
                tracker = f.optJSONObject("tracker")?.let { t ->
                    TrackerInfo(
                        t.getString("icon"), t.getString("color"), t.optBoolean("watch"), t.optBoolean("moving"),
                        if (t.isNull("battery")) null else t.optInt("battery"), t.optDoubleOrNull("speed_kmh"),
                        t.optDoubleOrNull("lat"), t.optDoubleOrNull("lon"),
                    )
                },
            )
        }
    }

    suspend fun unpair(friendId: Long) {
        call("DELETE", "/friends/$friendId")
    }

    // ── groups ──

    suspend fun groups(): List<Group> {
        val a = call("GET", "/groups") as JSONArray
        return (0 until a.length()).map { i ->
            val g = a.getJSONObject(i)
            parseGroup(g)
        }
    }

    private fun parseGroup(g: JSONObject): Group {
        fun members(key: String) = g.optJSONArray(key)?.let { m ->
            (0 until m.length()).map { m.getJSONObject(it).let { x -> Member(x.getLong("id"), x.getString("name")) } }
        } ?: emptyList()
        return Group(g.getLong("id"), g.getString("name"), g.optLongOrNull("owner_id"), g.getBoolean("owner_only"),
            members("members"), members("pending"), g.optBoolean("vehicles"))
    }

    /** A group with just me: people come in by code or by request ([addMembers]). */
    suspend fun createGroup(name: String): Group = parseGroup(call("POST", "/groups", JSONObject().put("name", name.trim())) as JSONObject)

    /** Asks people I already see to join (each accepts or refuses). */
    suspend fun addMembers(groupId: Long, userIds: Collection<Long>) {
        call("POST", "/groups/$groupId/requests", JSONObject().put("user_ids", JSONArray(userIds.toList())))
    }

    suspend fun groupRequests(): List<GroupRequest> {
        val a = call("GET", "/group-requests") as JSONArray
        return (0 until a.length()).map { i ->
            a.getJSONObject(i).let {
                GroupRequest(it.getLong("group_id"), it.getString("group_name"), it.getString("by_name"), it.getInt("members"),
                    it.optJSONArray("member_names")?.let { n -> (0 until n.length()).map { k -> n.getString(k) } } ?: emptyList())
            }
        }
    }

    suspend fun answerGroupRequest(groupId: Long, accept: Boolean) {
        if (accept) call("POST", "/group-requests/$groupId/accept") else call("DELETE", "/group-requests/$groupId")
    }

    suspend fun editGroup(id: Long, name: String? = null, ownerOnly: Boolean? = null) {
        val body = JSONObject()
        if (name != null) body.put("name", name.trim())
        if (ownerOnly != null) body.put("owner_only", ownerOnly)
        call("PUT", "/groups/$id", body)
    }

    /** Name, icon (car, van, moto), colour (#RRGGBB) and theft alert of one of my trackers. */
    suspend fun editTracker(id: Long, name: String? = null, icon: String? = null, color: String? = null, watch: Boolean? = null) {
        val body = JSONObject()
        if (name != null) body.put("name", name.trim())
        if (icon != null) body.put("icon", icon)
        if (color != null) body.put("color", color)
        if (watch != null) body.put("watch", watch)
        call("PUT", "/trackers/$id", body)
    }

    suspend fun deleteGroup(id: Long) {
        call("DELETE", "/groups/$id")
    }

    /** Leave (my own id) or, the owner, put someone out. */
    suspend fun removeMember(groupId: Long, memberId: Long) {
        call("DELETE", "/groups/$groupId/members/$memberId")
    }

    // ── alert rules ──

    suspend fun alertRules(): List<AlertRule> {
        val a = call("GET", "/alerts") as JSONArray
        return (0 until a.length()).map { i -> parseRule(a.getJSONObject(i)) }
    }

    suspend fun addAlertRule(friendId: Long?, groupId: Long?, kind: String, distanceM: Double): AlertRule {
        val body = JSONObject().put("kind", kind).put("distance_m", distanceM)
        if (friendId != null) body.put("friend_id", friendId)
        if (groupId != null) body.put("group_id", groupId)
        return parseRule(call("POST", "/alerts", body) as JSONObject)
    }

    suspend fun deleteAlertRule(id: Long) {
        call("DELETE", "/alerts/$id")
    }

    private fun parseRule(j: JSONObject) =
        AlertRule(j.getLong("id"), j.optLongOrNull("friend_id"), j.optLongOrNull("group_id"), j.getString("kind"), j.getDouble("distance_m"))

    suspend fun settings(): Settings = parseSettings(call("GET", "/settings") as JSONObject)

    suspend fun updateSettings(name: String? = null, ghost: Boolean? = null): Settings {
        val body = JSONObject()
        if (name != null) body.put("name", name)
        if (ghost != null) body.put("ghost", ghost)
        return parseSettings(call("PUT", "/settings", body) as JSONObject)
    }

    suspend fun sendLocation(lat: Double, lon: Double, accuracyM: Float): LocationResult {
        val body = JSONObject().put("lat", lat).put("lon", lon).put("accuracy_m", accuracyM.toDouble().coerceAtLeast(1.0))
        val j = call("POST", "/location", body) as JSONObject
        val alerts = j.getJSONArray("alerts")
        return LocationResult(
            mode = j.getString("mode"),
            fenceLat = j.optJSONObject("fence")?.getDouble("lat"),
            fenceLon = j.optJSONObject("fence")?.getDouble("lon"),
            fenceRadiusM = j.optJSONObject("fence")?.getDouble("radius_m"),
            intervalS = j.getInt("interval_s"),
            highAccuracy = j.optBoolean("high_accuracy"),
            alerts = (0 until alerts.length()).map { i ->
                val a = alerts.getJSONObject(i)
                ProximityAlert(a.getLong("friend_id"), a.getString("name"), a.getDouble("distance_m"),
                    a.optString("kind", "near"), a.optDouble("threshold_m", 300.0))
            },
        )
    }

    /** The Bluetooth key of each pair (phase 6). */
    suspend fun bleKeys(): List<BleKey> {
        val a = call("GET", "/ble-keys") as JSONArray
        return (0 until a.length()).map { i -> a.getJSONObject(i).let { BleKey(it.getLong("friend_id"), it.getString("key")) } }
    }

    /** Where to listen for pushes (ntfy), or null if the server has none. */
    suspend fun pushConfig(): PushConfig? {
        val j = call("GET", "/push") as? JSONObject ?: return null
        return PushConfig(j.getString("url"), j.getString("topic"), j.getString("token"))
    }

    /** The radar is open on these friends: the server wakes them as needed (K-Radar.md §5.4). */
    /** True if someone was only woken (one report): worth asking again soon, they may turn out to be near. */
    suspend fun radarOpen(ids: Collection<Long>): Boolean {
        val body = JSONObject().put("ids", JSONArray(ids.toList()))
        val r = call("POST", "/radar/open", body) as? JSONObject ?: return false
        return (r.optJSONArray("woken")?.length() ?: 0) > 0
    }

    suspend fun radar(ids: Collection<Long>): List<FriendPosition> {
        val a = call("GET", "/radar?ids=" + ids.joinToString(",")) as JSONArray
        return (0 until a.length()).map { i ->
            val f = a.getJSONObject(i)
            FriendPosition(f.getLong("id"), f.getString("name"), f.getDouble("lat"), f.getDouble("lon"),
                f.getDouble("accuracy_m"), f.getLong("ts"))
        }
    }

    private fun parseSettings(j: JSONObject) = Settings(j.getLong("user_id"), j.getString("name"), j.getBoolean("ghost"))

    private suspend fun call(method: String, path: String, body: JSONObject? = null): Any? = withContext(Dispatchers.IO) {
        val c = URL(Config.SERVER_URL + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = Config.HTTP_CONNECT_TIMEOUT_MS
            c.readTimeout = Config.HTTP_READ_TIMEOUT_MS
            c.setRequestProperty("Accept", "application/json")
            token()?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (status >= 400) throw ApiException(status, messageFor(status, path))
            when {
                text.isBlank() || text.trim() == "null" -> null
                text.trimStart().startsWith("[") -> JSONArray(text)
                else -> JSONObject(text)
            }
        } catch (e: IOException) {
            throw ApiException(0, "Sin conexión con el servidor")
        } finally {
            c.disconnect()
        }
    }

    private fun messageFor(status: Int, path: String): String = when {
        status == 429 -> "Demasiados intentos. Espera unos minutos"
        status == 401 -> "Este móvil ya no está registrado"
        path == "/register" && status == 403 -> "El código no vale (o ha caducado)"
        path == "/register" && status == 422 -> "Escribe tu nombre (máximo 40 letras)"
        path.startsWith("/invites/") && status == 404 -> "El código no vale o ha caducado"
        path.startsWith("/invites/") && status == 400 -> "Ese código es tuyo: dáselo a tu amigo"
        path == "/invites" && status == 403 -> "En ese grupo solo invita quien lo creó"
        path == "/invites" && status == 409 -> "Tienes demasiados grupos"
        path == "/invites" && status == 422 -> "Ponle un nombre al grupo (máximo 40 letras)"
        path.startsWith("/groups") && path.endsWith("/requests") && status == 403 -> "En ese grupo solo añade gente quien lo creó"
        path.startsWith("/groups") && status == 409 -> "Tienes demasiados grupos"
        path.startsWith("/groups") && status == 422 -> "Ponle un nombre al grupo (máximo 40 letras)"
        path.startsWith("/group-requests") && status == 404 -> "Esa invitación ya no existe"
        path.startsWith("/groups") && status == 403 -> "Eso solo lo puede hacer quien creó el grupo"
        path.startsWith("/groups") && status == 404 -> "Ya no estás en ese grupo"
        path.startsWith("/alerts") && status == 409 -> "Tienes demasiados avisos"
        path.startsWith("/alerts") && status == 422 -> "Esa distancia no vale (de 100 m a 1.000 km)"
        else -> "Error del servidor ($status)"
    }
}

private fun JSONObject.optLongOrNull(key: String): Long? = if (!has(key) || isNull(key)) null else getLong(key)
private fun JSONObject.optStringOrNull(key: String): String? = if (!has(key) || isNull(key)) null else getString(key)
private fun JSONObject.optDoubleOrNull(key: String): Double? = if (isNull(key)) null else getDouble(key)
