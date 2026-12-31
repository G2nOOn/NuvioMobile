package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerTelemetryTest {
    @Test
    fun formatBitrateHandlesUnavailableAndRanges() {
        assertNull(formatBitrate(0L))
        assertNull(formatBitrate(-1L))
        assertNull(formatBitrate(500L))
        assertEquals("850 Kbps", formatBitrate(850_000L))
        assertEquals("1.0 Mbps", formatBitrate(1_000_000L))
        assertEquals("4.8 Mbps", formatBitrate(4_820_000L))
        assertEquals("12.4 Mbps", formatBitrate(12_360_000L))
    }

    @Test
    fun computeBufferedProgressPercentPrefersExplicitEnginePercent() {
        assertEquals(42, computeBufferedProgressPercent(bufferPercent = 42, bufferedPositionMs = 1_000L, durationMs = 10_000L))
        assertEquals(50, computeBufferedProgressPercent(bufferPercent = -1, bufferedPositionMs = 5_000L, durationMs = 10_000L))
        assertEquals(100, computeBufferedProgressPercent(bufferPercent = -1, bufferedPositionMs = 15_000L, durationMs = 10_000L))
        assertNull(computeBufferedProgressPercent(bufferPercent = -1, bufferedPositionMs = 5_000L, durationMs = 0L))
    }

    @Test
    fun computeBitrateTrendAppliesHysteresis() {
        assertEquals(BitrateTrend.NONE, computeBitrateTrend(0L, 2_000_000L))
        assertEquals(BitrateTrend.NONE, computeBitrateTrend(4_000_000L, 4_100_000L))
        assertEquals(BitrateTrend.UP, computeBitrateTrend(4_000_000L, 5_000_000L))
        assertEquals(BitrateTrend.DOWN, computeBitrateTrend(5_000_000L, 3_500_000L))
    }

    @Test
    fun throttlerEmitsBufferingImmediatelyAndThrottlesBitrate() {
        val throttler = PlayerTelemetryThrottler(minIntervalMs = 1_250L)

        val initial = throttler.onSnapshot(
            PlayerPlaybackSnapshot(
                durationMs = 100_000L,
                bufferedPositionMs = 20_000L,
                bitrateBps = 4_000_000L,
                isBuffering = false,
            ),
            nowEpochMs = 1_000L,
        )
        assertFalse(initial.isBuffering)
        assertEquals(4_000_000L, initial.bitrateBps)
        assertEquals(BitrateTrend.NONE, initial.bitrateTrend)

        // Within throttle window: bitrate change is held back.
        val held = throttler.onSnapshot(
            PlayerPlaybackSnapshot(
                durationMs = 100_000L,
                bufferedPositionMs = 25_000L,
                bitrateBps = 6_000_000L,
                isBuffering = false,
            ),
            nowEpochMs = 1_500L,
        )
        assertEquals(4_000_000L, held.bitrateBps)

        // Real buffering transition passes through immediately even inside throttle window.
        val buffering = throttler.onSnapshot(
            PlayerPlaybackSnapshot(
                durationMs = 100_000L,
                bufferedPositionMs = 25_000L,
                bitrateBps = 6_000_000L,
                isBuffering = true,
                bufferPercent = 37,
            ),
            nowEpochMs = 1_600L,
        )
        assertTrue(buffering.isBuffering)
        assertEquals(37, buffering.bufferPercent)
        assertEquals(4_000_000L, buffering.bitrateBps)

        // After interval elapses: bitrate and upward trend update.
        val updated = throttler.onSnapshot(
            PlayerPlaybackSnapshot(
                durationMs = 100_000L,
                bufferedPositionMs = 40_000L,
                bitrateBps = 6_000_000L,
                isBuffering = false,
            ),
            nowEpochMs = 2_400L,
        )
        assertFalse(updated.isBuffering)
        assertNull(updated.bufferPercent)
        assertEquals(6_000_000L, updated.bitrateBps)
        assertEquals(BitrateTrend.UP, updated.bitrateTrend)
    }
}
