package net.kobayashi82.radar

import android.content.Context
import androidx.core.content.edit

/** This phone's account (token from /register) and small app state. Private storage, excluded from backups. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("k-radar", Context.MODE_PRIVATE)

    val token: String? get() = prefs.getString("token", null)
    val userId: Long get() = prefs.getLong("user_id", 0)
    val ntfyTopic: String? get() = prefs.getString("ntfy_topic", null)

    var lastUpdateCheck: Long
        get() = prefs.getLong("last_update_check", 0)
        set(value) = prefs.edit { putLong("last_update_check", value) }

    fun saveAccount(userId: Long, token: String, ntfyTopic: String) = prefs.edit {
        putLong("user_id", userId)
        putString("token", token)
        putString("ntfy_topic", ntfyTopic)
    }

    fun clearAccount() = prefs.edit {
        remove("user_id")
        remove("token")
        remove("ntfy_topic")
    }
}
