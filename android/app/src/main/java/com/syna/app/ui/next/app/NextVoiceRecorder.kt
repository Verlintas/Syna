package com.syna.app.ui.next.app

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.syna.app.ui.next.state.chat.VoiceRecordingUi
import java.io.File
import java.util.UUID
import kotlin.math.sqrt

/**
 * A real AAC recorder for the new composer.
 *
 * The new composer used to tick a local timer. This controller records with
 * MediaRecorder, feeds the meter from `maxAmplitude`, and returns the actual
 * file path to the repository's existing sendVoice path.
 */
@Stable
class NextVoiceRecorder(private val context: Context) {
    var recording by mutableStateOf<VoiceRecordingUi?>(null)
        private set

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    private var accumulated = 0L
    private var pausedAt = 0L

    fun start(): Boolean {
        if (recording != null) return true
        val target = File(
            context.cacheDir,
            "syna-voice-${UUID.randomUUID()}.m4a",
        )
        val created = runCatching {
            val next = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            next.setAudioSource(MediaRecorder.AudioSource.MIC)
            next.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            next.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            next.setAudioSamplingRate(44_100)
            next.setAudioEncodingBitRate(96_000)
            next.setOutputFile(target.absolutePath)
            next.prepare()
            next.start()
            next
        }.getOrElse {
            runCatching { target.delete() }
            null
        } ?: return false
        recorder = created
        file = target
        startedAt = SystemClock.elapsedRealtime()
        accumulated = 0L
        pausedAt = 0L
        recording = VoiceRecordingUi(
            elapsedMs = 0L,
            amplitudes = emptyList(),
            locked = false,
        )
        return true
    }

    fun tick() {
        val active = recorder ?: return
        val now = SystemClock.elapsedRealtime()
        val elapsed = (accumulated + (now - startedAt)).coerceAtLeast(0L)
        val amplitude = runCatching { active.maxAmplitude }.getOrDefault(0)
        val level = if (amplitude <= 0) {
            0.12f
        } else {
            sqrt((amplitude.toFloat() / 32_767f).coerceIn(0f, 1f))
        }
        val current = recording ?: return
        val nextWave = (current.amplitudes + level).takeLast(40)
        recording = current.copy(
            elapsedMs = elapsed.coerceAtMost(300_000L),
            amplitudes = nextWave,
        )
    }

    fun setLocked(locked: Boolean) {
        recording = recording?.copy(locked = locked)
    }

    fun stop(): RecordedVoice? {
        val active = recorder ?: return null
        val duration = recording?.elapsedMs ?: 0L
        recorder = null
        val target = file
        file = null
        runCatching { active.stop() }
        runCatching { active.release() }
        recording = null
        if (target == null || !target.isFile || target.length() == 0L) {
            runCatching { target?.delete() }
            return null
        }
        if (duration < 500L) {
            runCatching { target.delete() }
            return null
        }
        return RecordedVoice(target, duration)
    }

    fun cancel() {
        val active = recorder ?: return
        recorder = null
        val target = file
        file = null
        runCatching { active.stop() }
        runCatching { active.release() }
        runCatching { target?.delete() }
        recording = null
        accumulated = 0L
        startedAt = 0L
    }

    fun dispose() {
        if (recording != null) cancel()
    }

    private fun pause() {
        pausedAt = SystemClock.elapsedRealtime()
        runCatching { recorder?.pause() }
    }

    private fun resume() {
        if (pausedAt > 0L) {
            accumulated += pausedAt - startedAt
            startedAt = SystemClock.elapsedRealtime()
            pausedAt = 0L
        }
        runCatching { recorder?.resume() }
    }
}

data class RecordedVoice(val file: File, val durationMs: Long)

@Composable
fun rememberNextVoiceRecorder(): NextVoiceRecorder {
    val context = LocalContext.current.applicationContext
    return remember(context) { NextVoiceRecorder(context) }
}
