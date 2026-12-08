package net.kobayashi82.radar.ble

import java.nio.ByteBuffer
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The rotating Bluetooth IDs of K-Radar.md phase 6: for each pair, HMAC-SHA256(pair key, window) truncated to 16
 * bytes, used directly as a 128-bit service UUID. The window is floor(unix time / 600) as an 8-byte big-endian
 * number. Both phones of a pair advertise the same ID, so each one hears the other; nobody else can link two IDs.
 */
object BleIds {
    const val WINDOW_S = 600L

    fun window(unixMs: Long): Long = Math.floorDiv(unixMs / 1000, WINDOW_S)

    fun id(key: ByteArray, window: Long): UUID {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val digest = mac.doFinal(ByteBuffer.allocate(8).putLong(window).array())
        val b = ByteBuffer.wrap(digest, 0, 16)
        return UUID(b.long, b.long)
    }

    /** What to listen for: the previous, current and next window (clocks of two phones may differ a little). */
    fun accepted(key: ByteArray, unixMs: Long): List<UUID> {
        val w = window(unixMs)
        return listOf(id(key, w - 1), id(key, w), id(key, w + 1))
    }

    /** When the next window starts (to change the advertised ID then). */
    fun nextWindowAtMs(unixMs: Long): Long = (window(unixMs) + 1) * WINDOW_S * 1000
}
