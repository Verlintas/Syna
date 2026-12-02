package com.syna.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceFormattingTest {
    @Test
    fun elapsedTimeUsesClockLabels() {
        assertEquals("0:00", formatVoiceElapsed(0L))
        assertEquals("0:00", formatVoiceElapsed(-500L))
        assertEquals("0:05", formatVoiceElapsed(5_900L))
        assertEquals("1:05", formatVoiceElapsed(65_000L))
        assertEquals("59:59", formatVoiceElapsed(3_599_000L))
        assertEquals("1:00:00", formatVoiceElapsed(3_600_000L))
    }

    @Test
    fun unknownDurationUsesStableFallback() {
        assertEquals(VOICE_UNKNOWN_DURATION, formatVoiceTotal(0L))
        assertEquals(VOICE_UNKNOWN_DURATION, formatVoiceTotal(-1L))
        assertEquals("0:01", formatVoiceTotal(1_000L))
        assertEquals("12:34", formatVoiceTotal(754_000L))
    }

    @Test
    fun speedCyclesOneOnePointFiveTwo() {
        assertEquals(1.5f, nextVoiceSpeed(1f), 0f)
        assertEquals(2f, nextVoiceSpeed(1.5f), 0f)
        assertEquals(1f, nextVoiceSpeed(2f), 0f)
        assertEquals(1f, nextVoiceSpeed(0f), 0f)
    }

    @Test
    fun speedLabelsAreCompact() {
        assertEquals("1x", formatVoiceSpeed(1f))
        assertEquals("1.5x", formatVoiceSpeed(1.5f))
        assertEquals("2x", formatVoiceSpeed(2f))
    }
}
