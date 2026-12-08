package net.kobayashi82.radar.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BleIdsTest {
    private val key = ByteArray(32) { it.toByte() }

    @Test
    fun sameKeySameWindowSameId() {
        assertEquals(BleIds.id(key.copyOf(), 42), BleIds.id(key, 42))
    }

    @Test
    fun changesEveryWindowAndPerKey() {
        assertNotEquals(BleIds.id(key, 42), BleIds.id(key, 43))
        assertNotEquals(BleIds.id(key, 42), BleIds.id(ByteArray(32), 42))
    }

    @Test
    fun windowsAndTolerance() {
        val t = 1_796_754_000_123L
        assertEquals(t / 1000 / 600, BleIds.window(t))
        val accepted = BleIds.accepted(key, t)
        // -- A phone whose clock is a few minutes off still matches
        assertTrue(BleIds.id(key, BleIds.window(t + 5 * 60_000)) in accepted)
        assertTrue(BleIds.id(key, BleIds.window(t - 5 * 60_000)) in accepted)
        assertTrue(BleIds.nextWindowAtMs(t) > t && BleIds.nextWindowAtMs(t) - t <= 600_000)
    }

    @Test
    fun knownVector() {
        // -- HMAC-SHA256(key 00..1f, window 0 as 8 bytes) truncated: computed with Python's hmac, so any other
        // -- implementation can check itself against it
        assertEquals("9f0cd9b9-4097-fe49-2991-8d2b8942b344", BleIds.id(key, 0).toString())
    }
}
