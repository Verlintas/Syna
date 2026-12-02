package com.syna.app.ui

import kotlin.math.sqrt

/** Shortest clip Syna will send; shorter captures are treated as accidental taps. */
internal const val VOICE_MIN_RECORDING_MS = 500L

/** Hard ceiling for a recording, matching the sheet's five minute cap. */
internal const val VOICE_MAX_RECORDING_MS = 300_000L

/** Number of bars in the live input meter. */
internal const val VOICE_WAVEFORM_BARS = 20

/** The quiet level kept visible even when the microphone hears silence. */
internal const val VOICE_QUIET_BASELINE = 0.12f

private const val VOICE_MAX_AMPLITUDE = 32_767
private const val VOICE_ATTACK_WEIGHT = 0.6f
private const val VOICE_RELEASE_WEIGHT = 0.22f

/** Clamps a duration to the range Syna can record and send. */
internal fun clampRecordingDuration(durationMs: Long): Long =
    durationMs.coerceIn(0L, VOICE_MAX_RECORDING_MS)

/**
 * Total active recording time: completed segments plus the current segment.
 * A non-positive [activeSinceMs] means the recorder is paused, so only the
 * accumulated time counts.
 */
internal fun recordingDurationMs(
    accumulatedMs: Long,
    activeSinceMs: Long,
    nowMs: Long,
): Long {
    val accumulated = accumulatedMs.coerceAtLeast(0L)
    val active = if (activeSinceMs > 0L) {
        (nowMs - activeSinceMs).coerceAtLeast(0L)
    } else {
        0L
    }
    return clampRecordingDuration(accumulated + active)
}

/** Clock label for the recording timer, clamped to the five minute ceiling. */
internal fun formatRecordingClock(durationMs: Long): String {
    val totalSeconds = clampRecordingDuration(durationMs) / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

/** Whether a recording is long enough to send and not past the hard cap. */
internal fun canSendRecording(durationMs: Long): Boolean =
    durationMs in VOICE_MIN_RECORDING_MS..VOICE_MAX_RECORDING_MS

/**
 * Converts MediaRecorder.maxAmplitude (0..32767) into a 0..1 level.
 * A square root curve makes quiet speech visible while keeping loud input
 * below the clipping ceiling. Never divides by a caller supplied value.
 */
internal fun normalizedAmplitude(maxAmplitude: Int): Float {
    if (maxAmplitude <= 0) return 0f
    val ratio = (maxAmplitude.toFloat() / VOICE_MAX_AMPLITUDE.toFloat()).coerceIn(0f, 1f)
    return sqrt(ratio)
}

/**
 * Eases a meter level toward [target]. Rising input is followed quickly while
 * falling input decays gently, so bars do not flicker between samples.
 */
internal fun smoothAmplitude(previous: Float, target: Float): Float {
    val from = previous.coerceIn(0f, 1f)
    val to = target.coerceIn(0f, 1f)
    val weight = if (to > from) VOICE_ATTACK_WEIGHT else VOICE_RELEASE_WEIGHT
    return (from + (to - from) * weight).coerceIn(0f, 1f)
}

/**
 * Advances the rolling waveform history by one sample. The returned list always
 * has [barCount] entries, growing from silence and keeping the newest sample last.
 */
internal fun advanceWaveformLevels(
    levels: List<Float>,
    level: Float,
    barCount: Int = VOICE_WAVEFORM_BARS,
): List<Float> {
    val count = barCount.coerceAtLeast(1)
    val next = level.coerceIn(0f, 1f)
    val resized = when {
        levels.isEmpty() -> List(count) { 0f }
        levels.size == count -> levels
        levels.size > count -> levels.takeLast(count)
        else -> List(count - levels.size) { 0f } + levels
    }
    return resized.drop(1) + next
}

/** Maps a 0..1 meter level onto a bar height fraction with a visible quiet floor. */
internal fun waveformBarFraction(
    level: Float,
    baseline: Float = VOICE_QUIET_BASELINE,
): Float {
    val quiet = baseline.coerceIn(0f, 1f)
    val loud = level.coerceIn(0f, 1f)
    return (quiet + (1f - quiet) * loud).coerceIn(0f, 1f)
}
