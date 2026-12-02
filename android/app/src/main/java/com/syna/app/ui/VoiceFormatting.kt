package com.syna.app.ui

import kotlin.math.absoluteValue

internal const val VOICE_UNKNOWN_DURATION = "--:--"

/** Clock label for the part of a voice note that has already played. */
internal fun formatVoiceElapsed(durationMs: Long): String = formatVoiceClock(durationMs)

/** Clock label for the full length of a voice note, or a stable fallback while unknown. */
internal fun formatVoiceTotal(durationMs: Long): String =
    if (durationMs > 0) formatVoiceClock(durationMs) else VOICE_UNKNOWN_DURATION

internal fun formatVoiceSpeed(speed: Float): String = when {
    (speed - 1.5f).absoluteValue < VOICE_SPEED_EPSILON -> "1.5x"
    (speed - 2f).absoluteValue < VOICE_SPEED_EPSILON -> "2x"
    else -> "1x"
}

/** Cycles playback speed through 1x, 1.5x and 2x. */
internal fun nextVoiceSpeed(speed: Float): Float = when {
    (speed - 1f).absoluteValue < VOICE_SPEED_EPSILON -> 1.5f
    (speed - 1.5f).absoluteValue < VOICE_SPEED_EPSILON -> 2f
    else -> 1f
}

private fun formatVoiceClock(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    val secondPart = seconds.toString().padStart(2, '0')
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}:$secondPart"
    } else {
        "$minutes:$secondPart"
    }
}

private const val VOICE_SPEED_EPSILON = 0.01f
