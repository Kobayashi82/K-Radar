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

data class Account(val userId: Long, val token: String, val ntfyTopic: String, val pairedWith: Long?, val moved: Boolean)
data class Invite(val code: String, val expiresAt: Long)
data class Friend(
    val id: Long,
    val name: String,
    val pairedAt: Long,
    val lastSeen: Long?,
    val distanceM: Double?,
    val bearingDeg: Double?,
    val positionTs: Long?,
    val accuracyM: Double?,
)
data class Settings(val userId: Long, val name: String, val ghost: Boolean)
data class BleKey(val friendId: Long, val key: String)
data class PushConfig(val url: String, val topic: String, val token: String)

/** A friend's last position, for the radar (distance and direction are worked out on the phone). */
data class FriendPosition(val id: Long, val name: String, val lat: Double, val lon: Double, val accuracyM: Double, val ts: Long)
data class ProximityAlert(val friendId: Long, val name: String, val distanceM: Double)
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
            j.optBoolean("moved"),
        )
    }

    suspend fun createInvite(): Invite {
        val j = call("POST", "/invites") as JSONObject
        return Invite(j.getString("code"), j.getLong("expires_at"))
    }

    /** A one-use code to move this account to another phone (entered there instead of an invite). */
    suspend fun createTransfer(): Invite {
        val j = call("POST", "/transfer") as JSONObject
        return Invite(j.getString("code"), j.getLong("expires_at"))
    }

    /** Returns the new friend's name. */
    suspend fun acceptInvite(code: String): String {
        val path = "/invites/" + URLEncoder.encode(code.trim(), "UTF-8") + "/accept"
        return (call("POST", path) as JSONObject).getString("name")
    }

    suspend fun friends(): List<Friend> {
        val a = call("GET", "/friends") as JSONArray
        return (0 until a.length()).map { i ->
            val f = a.getJSONObject(i)
            Friend(
                id = f.getLong("id"),
                name = f.getString("name"),
                pairedAt = f.getLong("paired_at"),
                lastSeen = f.optLongOrNull("last_seen"),
                distanceM = f.optDoubleOrNull("distance_m"),
                bearingDeg = f.optDoubleOrNull("bearing_deg"),
                positionTs = f.optLongOrNull("position_ts"),
                accuracyM = f.optDoubleOrNull("accuracy_m"),
            )
        }
    }

    suspend fun unpair(friendId: Long) {
        call("DELETE", "/friends/$friendId")
    }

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
                ProximityAlert(a.getLong("friend_id"), a.getString("name"), a.getDouble("distance_m"))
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
    suspend fun radarOpen(ids: Collection<Long>) {
        val body = JSONObject().put("ids", JSONArray(ids.toList()))
        call("POST", "/radar/open", body)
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
        else -> "Error del servidor ($status)"
    }
}

private fun JSONObject.optLongOrNull(key: String): Long? = if (isNull(key)) null else getLong(key)
private fun JSONObject.optDoubleOrNull(key: String): Double? = if (isNull(key)) null else getDouble(key)
