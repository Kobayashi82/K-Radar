package net.kobayashi82.radar.ui

import java.util.Locale
import kotlin.math.roundToInt

private val ES = Locale.forLanguageTag("es-ES")

/** 350 m · 3,4 km · 125 km */
fun formatDistance(m: Double): String = when {
    m < 1000 -> "${(m / 10).roundToInt() * 10} m"
    m < 10_000 -> String.format(ES, "%.1f km", m / 1000)
    else -> String.format(ES, "%,d km", (m / 1000).roundToInt())
}

/** N, NE, E… from a bearing in degrees. */
fun compassPoint(deg: Double): String {
    val points = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
    return points[(((deg % 360) + 360) % 360 / 45.0).roundToInt() % 8]
}

/** «ahora», «hace 5 min», «hace 3 h», «hace 2 días» from a unix time in seconds. */
fun formatAgo(unixSeconds: Long, nowMs: Long = System.currentTimeMillis()): String {
    val s = (nowMs / 1000 - unixSeconds).coerceAtLeast(0)
    return when {
        s < 60 -> "ahora"
        s < 3600 -> "hace ${s / 60} min"
        s < 86_400 -> "hace ${s / 3600} h"
        s < 2 * 86_400 -> "hace 1 día"
        else -> "hace ${s / 86_400} días"
    }
}

/** ABCDEFGH -> ABCD-EFGH (a transfer code, easier to read aloud); invites (5 digits) stay as they are. */
fun formatCode(code: String): String = if (code.length == 8) code.substring(0, 4) + "-" + code.substring(4) else code

/** The code from a link (…/i/48213) or the text itself. */
fun codeFrom(text: String): String {
    val t = text.trim()
    val m = Regex("/i/([A-Za-z0-9-]{4,12})/?$").find(t)
    return (m?.groupValues?.get(1) ?: t).uppercase()
}
