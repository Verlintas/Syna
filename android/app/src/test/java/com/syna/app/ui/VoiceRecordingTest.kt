package com.syna.app.ui

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRecordingTest {
    @Test
    fun recordingDurationExcludesPausedTimeAndClampsToCap() {
        assertEquals(0L, recordingDurationMs(accumulatedMs = 0L, activeSinceMs = 0L, nowMs = 9_000L))
        assertEquals(250L, recordingDurationMs(0L, 1_000L, 1_250L))
        assertEquals(1_250L, recordingDurationMs(1_000L, 2_000L, 2_250L))

        // A non-positive segment start means paused: only accumulated time counts.
        assertEquals(1_000L, recordingDurationMs(1_000L, 0L, 99_000L))
        assertEquals(0L, recordingDurationMs(0L, -50L, 99_000L))

        // Clocks that move backwards do not produce negative active time.
        assertEquals(500L, recordingDurationMs(500L, 2_000L, 1_000L))

        assertEquals(
            VOICE_MAX_RECORDING_MS,
            recordingDurationMs(VOICE_MAX_RECORDING_MS - 100L, 1_000L, 2_000L),
        )
        assertEquals(VOICE_MAX_RECORDING_MS, recordingDurationMs(400_000L, 0L, 0L))
        assertEquals(0L, recordingDurationMs(-500L, -1L, -1L))
    }

    @Test
    fun clockFormattingClampsAndPadsSeconds() {
        assertEquals("0:00", formatRecordingClock(0L))
        assertEquals("0:00", formatRecordingClock(-500L))
        assertEquals("0:00", formatRecordingClock(499L))
        assertEquals("0:00", formatRecordingClock(999L))
        assertEquals("0:01", formatRecordingClock(1_000L))
        assertEquals("0:59", formatRecordingClock(59_999L))
        assertEquals("1:00", formatRecordingClock(60_000L))
        assertEquals("4:59", formatRecordingClock(299_999L))
        assertEquals("5:00", formatRecordingClock(VOICE_MAX_RECORDING_MS))
        assertEquals("5:00", formatRecordingClock(999_999L))
    }

    @Test
    fun minimumDurationRuleRejectsAccidentalTaps() {
        assertFalse(canSendRecording(-1L))
        assertFalse(canSendRecording(0L))
        assertFalse(canSendRecording(499L))
        assertTrue(canSendRecording(VOICE_MIN_RECORDING_MS))
        assertTrue(canSendRecording(1_000L))
        assertTrue(canSendRecording(VOICE_MAX_RECORDING_MS))
        assertFalse(canSendRecording(VOICE_MAX_RECORDING_MS + 1L))
    }

    @Test
    fun amplitudeScalingUsesSquareRootAndHandlesSilence() {
        assertEquals(0f, normalizedAmplitude(0), 0f)
        assertEquals(0f, normalizedAmplitude(-20), 0f)
        assertEquals(1f, normalizedAmplitude(32_767), 0f)
        assertEquals(1f, normalizedAmplitude(65_534), 0f)
        assertEquals(
            sqrt(0.25f),
            normalizedAmplitude(32_767 / 4),
            0.001f,
        )
    }

    @Test
    fun amplitudeSmoothingAttacksFasterThanItReleases() {
        val attack = smoothAmplitude(previous = 0f, target = 1f)
        val release = smoothAmplitude(previous = 1f, target = 0f)

        assertTrue("attack should rise toward the target", attack in 0.5f..0.95f)
        assertTrue("release should fall slowly", release in 0.6f..0.95f)
        assertTrue("release retains more level than attack", release > attack)

        assertEquals(0f, smoothAmplitude(-1f, -1f), 0f)
        assertEquals(1f, smoothAmplitude(2f, 2f), 0f)
        assertEquals(1f, smoothAmplitude(1f, 2f), 0f)
    }

    @Test
    fun waveformHistoryKeepsAStableBarCountAndNewestSampleLast() {
        val empty = advanceWaveformLevels(emptyList(), 0.8f)
        assertEquals(VOICE_WAVEFORM_BARS, empty.size)
        assertTrue(empty.dropLast(1).all { it == 0f })
        assertEquals(0.8f, empty.last(), 0f)

        val existing = List(VOICE_WAVEFORM_BARS) { it / VOICE_WAVEFORM_BARS.toFloat() }
        val advanced = advanceWaveformLevels(existing, 1.4f)
        assertEquals(VOICE_WAVEFORM_BARS, advanced.size)
        assertEquals(existing[1], advanced.first(), 0f)
        assertEquals(1f, advanced.last(), 0f)

        val short = advanceWaveformLevels(listOf(0.1f, 0.2f, 0.3f), 0.4f, barCount = 5)
        assertEquals(listOf(0f, 0.1f, 0.2f, 0.3f, 0.4f), short)

        val oneBar = advanceWaveformLevels(emptyList(), 0.2f, barCount = 0)
        assertEquals(1, oneBar.size)
        assertEquals(0.2f, oneBar.single(), 0f)
    }

    @Test
    fun barHeightKeepsQuietBaselineAndClamps() {
        assertEquals(VOICE_QUIET_BASELINE, waveformBarFraction(0f), 0f)
        assertEquals(VOICE_QUIET_BASELINE, waveformBarFraction(-1f), 0f)
        assertEquals(1f, waveformBarFraction(1f), 0f)
        assertEquals(1f, waveformBarFraction(2f), 0f)

        val half = waveformBarFraction(0.5f)
        assertTrue(half > VOICE_QUIET_BASELINE)
        assertTrue(half < 1f)
        assertEquals(0f, waveformBarFraction(0f, baseline = -1f), 0f)
        assertEquals(1f, waveformBarFraction(0f, baseline = 2f), 0f)
    }
}
