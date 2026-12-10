package net.kobayashi82.radar

import android.content.Context
import androidx.core.content.edit

data class StoredFence(val lat: Double, val lon: Double, val radiusM: Double, val setAt: Long)

/** This phone's account (token from /register) and small app state. Private storage, excluded from backups. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("k-radar", Context.MODE_PRIVATE)

    val token: String? get() = prefs.getString("token", null)
    val userId: Long get() = prefs.getLong("user_id", 0)
    val ntfyTopic: String? get() = prefs.getString("ntfy_topic", null)

    var lastUpdateCheck: Long
        get() = prefs.getLong("last_update_check", 0)
        set(value) = prefs.edit { putLong("last_update_check", value) }

    /** Ghost mode, as last known: nothing is sent while on (the server is the authority, this avoids sending). */
    var ghost: Boolean
        get() = prefs.getBoolean("ghost", false)
        set(value) = prefs.edit { putBoolean("ghost", value) }

    /** The last ntfy message seen, to get what was missed after a reconnection. */
    var pushLastId: String?
        get() = prefs.getString("push_last_id", null)
        set(value) = prefs.edit { putString("push_last_id", value) }

    /** The geofence in force (survives the process): centre, radius and when it was set. */
    fun saveFence(lat: Double, lon: Double, radiusM: Double) = prefs.edit {
        putString("fence", "$lat,$lon,$radiusM,${System.currentTimeMillis()}")
    }

    fun clearFence() = prefs.edit { remove("fence") }

    val fence: StoredFence?
        get() = prefs.getString("fence", null)?.split(",")?.let {
            runCatching { StoredFence(it[0].toDouble(), it[1].toDouble(), it[2].toDouble(), it[3].toLong()) }.getOrNull()
        }

    /** «No mostrar más» on the setup hint of the main screen (also while something essential is missing). */
    var setupHintHidden: Boolean
        get() = prefs.getBoolean("setup_hint_hidden", false)
        set(value) = prefs.edit { putBoolean("setup_hint_hidden", value) }

    /** The radar as it was left: who it shows («all», «group:3», «others», «person:7»). */
    var radarFilter: String
        get() = prefs.getString("radar_filter", "all") ?: "all"
        set(value) = prefs.edit { putString("radar_filter", value) }

    /** People taken off the radar by hand (they stay in the list). */
    var radarHidden: Set<Long>
        get() = prefs.getStringSet("radar_hidden", emptySet())?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
        set(value) = prefs.edit { putStringSet("radar_hidden", value.map { it.toString() }.toSet()) }

    /** The radar's reach set by hand, in metres (0 = fitted to whoever is shown). */
    var radarRange: Double
        get() = prefs.getFloat("radar_range", 0f).toDouble()
        set(value) = prefs.edit { putFloat("radar_range", value.toFloat()) }

    /** Sections of Personas opened by hand («g3», «others»); folded by default. */
    var peopleOpen: Set<String>
        get() = prefs.getStringSet("people_open", emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit { putStringSet("people_open", value) }

    /** Colours chosen by hand for people (friend id → #RRGGBB); the rest get a fixed one from their id. */
    var friendColors: Map<Long, String>
        get() = prefs.getStringSet("friend_colors", emptySet())?.mapNotNull { e ->
            val (id, hex) = e.split("=", limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            id.toLongOrNull()?.let { it to hex }
        }?.toMap() ?: emptyMap()
        set(value) = prefs.edit { putStringSet("friend_colors", value.map { (id, hex) -> "$id=$hex" }.toSet()) }

    /** Personas by groups (false) or one list of everyone by name (true). */
    var peopleByName: Boolean
        get() = prefs.getBoolean("people_by_name", false)
        set(value) = prefs.edit { putBoolean("people_by_name", value) }

    /** «radar» or «list». */
    var radarView: String
        get() = prefs.getString("radar_view", "radar") ?: "radar"
        set(value) = prefs.edit { putString("radar_view", value) }

    /** Xiaomi: the user says autostart is on (Android can't tell). */
    var autostartDone: Boolean
        get() = prefs.getBoolean("autostart_done", false)
        set(value) = prefs.edit { putBoolean("autostart_done", value) }

    fun saveAccount(userId: Long, token: String, ntfyTopic: String) = prefs.edit {
        putLong("user_id", userId)
        putString("token", token)
        putString("ntfy_topic", ntfyTopic)
    }

    fun clearAccount() = prefs.edit {
        remove("user_id")
        remove("token")
        remove("ntfy_topic")
        remove("push_last_id")
        remove("fence")
        remove("ghost")
    }
}
