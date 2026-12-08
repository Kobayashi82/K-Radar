package net.kobayashi82.radar.tracker

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.kobayashi82.radar.PushConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * One long connection to ntfy (radar.<domain>/push), inside the foreground service: K-Radar.md §2. ntfy sends a
 * keepalive every few minutes (config/ntfy/server.yml in KobaNet); if nothing arrives for longer, the connection is
 * taken as dead and opened again. Reconnects wait longer each time (5 s … 5 min).
 */
class PushClient(
    private val scope: CoroutineScope,
    private val config: suspend () -> PushConfig?,
    private val lastId: () -> String?,
    private val onMessage: (id: String, time: Long, message: JSONObject) -> Unit,
    private val onConnected: (Boolean) -> Unit,
) {
    private var job: Job? = null
    @Volatile private var connection: HttpURLConnection? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) { loop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        connection?.disconnect()
        onConnected(false)
    }

    private suspend fun CoroutineScope.loop() {
        var backoff = 5_000L
        while (isActive) {
            val cfg = try {
                config()
            } catch (e: Exception) {
                null
            }
            if (cfg == null) {
                delay(30 * 60_000L)
                continue
            }
            val opened = System.currentTimeMillis()
            try {
                listen(cfg)
            } catch (e: Exception) {
                if (!isActive) return
                DiagLog.add("Push: conexión perdida (${e.javaClass.simpleName})")
            }
            onConnected(false)
            // -- A connection that lasted is not a failure: start again from the shortest wait
            if (System.currentTimeMillis() - opened > 10 * 60_000L) backoff = 5_000L
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(5 * 60_000L)
        }
    }

    private fun listen(cfg: PushConfig) {
        val since = lastId()?.let { "?since=" + URLEncoder.encode(it, "UTF-8") } ?: ""
        val c = URL("${cfg.url}/${cfg.topic}/json$since").openConnection() as HttpURLConnection
        connection = c
        c.connectTimeout = 20_000
        // -- Longer than ntfy's keepalive (4 min): silence beyond this = dead connection
        c.readTimeout = 6 * 60_000
        c.setRequestProperty("Authorization", "Bearer ${cfg.token}")
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    val j = JSONObject(line)
                    when (j.optString("event")) {
                        "open" -> {
                            onConnected(true)
                            DiagLog.add("Push: conectado")
                        }
                        "message" -> {
                            val message = runCatching { JSONObject(j.optString("message")) }.getOrNull() ?: continue
                            onMessage(j.getString("id"), j.optLong("time"), message)
                        }
                    }
                }
            }
            throw IllegalStateException("cerrada por el servidor")
        } finally {
            c.disconnect()
            connection = null
        }
    }
}
