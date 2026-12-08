package net.kobayashi82.radar.tracker

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the tracker did, on this phone only (Ajustes → Diagnóstico): reports, modes, geofence exits (how far past the
 * edge, to measure Android's latency, K-Radar.md phase 4), pushes and connection drops. No coordinates.
 */
object DiagLog {
    private const val KEEP = 400
    private val format = SimpleDateFormat("dd/MM HH:mm:ss", Locale.forLanguageTag("es-ES"))
    private var file: File? = null
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        file = File(context.filesDir, "diagnostico.log").also { f ->
            if (f.exists()) lines.addAll(f.readLines().takeLast(KEEP))
        }
    }

    @Synchronized
    fun add(text: String) {
        val line = "${format.format(Date())}  $text"
        lines.addLast(line)
        while (lines.size > KEEP) lines.removeFirst()
        val f = file ?: return
        try {
            if (lines.size == KEEP && f.length() > 200_000) f.writeText(lines.joinToString("\n", postfix = "\n"))
            else f.appendText(line + "\n")
        } catch (_: Exception) {
        }
    }

    /** Newest first. */
    @Synchronized
    fun read(): List<String> = lines.reversed()

    @Synchronized
    fun clear() {
        lines.clear()
        try {
            file?.writeText("")
        } catch (_: Exception) {
        }
    }
}
