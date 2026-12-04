package com.syna.app.ui

import android.annotation.SuppressLint
import android.media.MediaPlayer
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.syna.app.data.ChatMessage
import kotlinx.coroutines.delay

@Composable
fun VoiceContent(
    message: ChatMessage,
    serverId: String,
    onDownload: (String) -> Unit,
) {
    val attachment = message.attachment ?: return
    val visuals = LocalSynaVisuals.current
    val textColor = if (message.outgoing) visuals.outgoingText else visuals.incomingText
    val muted = textColor.copy(alpha = 0.62f)
    val materialized = rememberMaterializedAttachment(
        blobId = attachment.blobId,
        localPath = attachment.localPath,
        serverId = serverId,
    )
    val local = materialized.file
    val opening = materialized.loading && attachment.downloadState == "ready"
    val attachmentDurationMs = attachment.durationMs?.coerceAtLeast(0L) ?: 0L
    val durationLabel = formatVoiceTotal(attachmentDurationMs)

    if (local == null) {
        val unavailable = attachment.downloadState == "ready" && !materialized.loading
        val failed = attachment.downloadState == "failed" || unavailable
        val clickable = !opening && attachment.downloadState != "downloading"
        Row(
            modifier = Modifier
                .width(220.dp)
                .clickable(
                    enabled = clickable,
                    role = Role.Button,
                    onClickLabel = if (failed) "Retry voice message" else "Download voice message",
                ) {
                    if (clickable) onDownload(message.id)
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(muted.copy(alpha = 0.2f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Mic, contentDescription = null, tint = textColor, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Voice message", style = MaterialTheme.typography.bodyMedium, color = textColor)
                Text(
                    when {
                        opening -> "Opening…"
                        attachment.downloadState == "downloading" -> "Downloading…"
                        attachment.downloadState == "failed" -> "Download failed · Tap to retry"
                        unavailable -> "Voice message unavailable · Tap to retry"
                        else -> "$durationLabel · Tap to download"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (failed) visuals.danger else muted,
                    modifier = Modifier.politeLiveRegion(),
                )
            }
        }
        return
    }

    var player by remember(local.absolutePath) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(local.absolutePath) { mutableStateOf(false) }
    var scrubbing by remember(local.absolutePath) { mutableStateOf(false) }
    var positionMs by remember(local.absolutePath) { mutableLongStateOf(0L) }
    var durationMs by remember(local.absolutePath) { mutableLongStateOf(attachmentDurationMs) }
    var speed by remember(local.absolutePath) { mutableFloatStateOf(1f) }
    var playbackError by remember(local.absolutePath) { mutableStateOf<String?>(null) }

    fun clampPosition(value: Long): Long {
        val duration = durationMs
        return if (duration > 0) value.coerceIn(0L, duration) else value.coerceAtLeast(0L)
    }

    val stopPlayback: () -> Unit = remember(local.absolutePath) {
        {
            runCatching { player?.pause() }
            runCatching { player?.release() }
            player = null
            playing = false
            positionMs = 0L
            scrubbing = false
            playbackError = null
        }
    }

    fun failPlayback(failedPlayer: MediaPlayer?) {
        if (failedPlayer != null && player === failedPlayer) player = null
        runCatching { failedPlayer?.release() }
        playing = false
        positionMs = 0L
        scrubbing = false
        playbackError = "Can't play this voice message"
        VoicePlaybackCoordinator.release(stopPlayback)
    }

    fun startPlayback() {
        playbackError = null
        VoicePlaybackCoordinator.claim(stopPlayback)

        val existing = player
        if (existing != null) {
            val resumed = runCatching {
                existing.setVoicePlaybackSpeed(speed)
                existing.seekTo(positionMs.toInt())
                existing.start()
            }
            if (resumed.isSuccess) {
                playing = true
            } else {
                failPlayback(existing)
            }
            return
        }

        val nextPlayer = runCatching { MediaPlayer() }.getOrElse {
            playbackError = "Can't play this voice message"
            VoicePlaybackCoordinator.release(stopPlayback)
            return
        }
        val prepared = runCatching {
            nextPlayer.setDataSource(local.absolutePath)
            nextPlayer.setOnCompletionListener { completed ->
                if (player === completed) {
                    playing = false
                    positionMs = 0L
                    scrubbing = false
                    runCatching { completed.seekTo(0) }
                }
            }
            nextPlayer.setOnErrorListener { failed, _, _ ->
                failPlayback(failed)
                true
            }
            nextPlayer.prepare()
        }
        if (prepared.isFailure) {
            failPlayback(nextPlayer)
            return
        }

        player = nextPlayer
        val actualDuration = runCatching { nextPlayer.duration.toLong() }.getOrDefault(0L)
        if (actualDuration > 0) durationMs = actualDuration
        val started = runCatching {
            nextPlayer.setVoicePlaybackSpeed(speed)
            if (positionMs > 0) nextPlayer.seekTo(positionMs.toInt())
            nextPlayer.start()
        }
        if (started.isSuccess) {
            playing = true
        } else {
            failPlayback(nextPlayer)
        }
    }

    fun pausePlayback() {
        runCatching { player?.pause() }
        playing = false
        val current = player?.let { active -> runCatching { active.currentPosition.toLong() }.getOrNull() }
        if (current != null) positionMs = clampPosition(current)
    }

    fun previewSeek(fraction: Float) {
        if (durationMs <= 0) return
        positionMs = clampPosition((fraction.coerceIn(0f, 1f) * durationMs).toLong())
    }

    fun commitSeek(fraction: Float) {
        if (durationMs <= 0) return
        val target = clampPosition((fraction.coerceIn(0f, 1f) * durationMs).toLong())
        positionMs = target
        runCatching { player?.seekTo(target.toInt()) }
    }

    fun changeSpeed() {
        val next = nextVoiceSpeed(speed)
        speed = next
        if (playing) {
            runCatching { player?.setVoicePlaybackSpeed(next) }
        }
    }

    DisposableEffect(local.absolutePath) {
        onDispose {
            VoicePlaybackCoordinator.release(stopPlayback)
            runCatching { player?.release() }
            player = null
        }
    }

    LaunchedEffect(playing, scrubbing, local.absolutePath) {
        while (playing && !scrubbing) {
            val active = player
            if (active != null) {
                val current = runCatching { active.currentPosition.toLong() }.getOrNull()
                if (current != null && !scrubbing) positionMs = clampPosition(current)
                if (durationMs <= 0) {
                    val actualDuration = runCatching { active.duration.toLong() }.getOrDefault(0L)
                    if (actualDuration > 0) durationMs = actualDuration
                }
            }
            delay(150L)
        }
    }

    val progress = if (durationMs > 0) {
        (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    val canSeek = durationMs > 0
    val elapsedLabel = formatVoiceElapsed(positionMs)
    val totalLabel = formatVoiceTotal(durationMs)

    Column(modifier = Modifier.width(248.dp).padding(horizontal = 5.dp, vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VoicePlayPauseButton(
                playing = playing,
                tint = textColor,
                background = if (message.outgoing) {
                    visuals.outgoingText.copy(alpha = 0.16f)
                } else {
                    visuals.accent.copy(alpha = 0.16f)
                },
                onClick = { if (playing) pausePlayback() else startPlayback() },
            )
            Spacer(Modifier.width(4.dp))
            VoiceSeekSurface(
                seed = attachment.sha256,
                active = playing,
                progress = progress,
                enabled = canSeek,
                elapsedLabel = elapsedLabel,
                totalLabel = totalLabel,
                totalKnown = durationMs > 0,
                color = textColor,
                muted = muted,
                onScrubStateChange = { scrubbing = it },
                onSeekPreview = ::previewSeek,
                onSeekCommit = ::commitSeek,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(2.dp))
            VoiceSpeedButton(
                speed = speed,
                color = textColor,
                muted = muted,
                onClick = ::changeSpeed,
            )
        }
        if (playbackError != null) {
            Text(
                text = playbackError.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = visuals.danger,
                modifier = Modifier
                    .padding(start = 52.dp, top = 2.dp)
                    .politeLiveRegion(),
            )
        }
    }
}

@Composable
private fun VoicePlayPauseButton(
    playing: Boolean,
    tint: Color,
    background: Color,
    onClick: () -> Unit,
) {
    val label = if (playing) "Pause voice message" else "Play voice message"
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .semantics {
                contentDescription = label
                stateDescription = if (playing) "Playing" else "Paused"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(background, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(21.dp),
            )
        }
    }
}

@Composable
private fun VoiceSeekSurface(
    seed: String,
    active: Boolean,
    progress: Float,
    enabled: Boolean,
    elapsedLabel: String,
    totalLabel: String,
    totalKnown: Boolean,
    color: Color,
    muted: Color,
    onScrubStateChange: (Boolean) -> Unit,
    onSeekPreview: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val clampedProgress = progress.coerceIn(0f, 1f)
    val progressDescription = if (totalKnown) {
        "$elapsedLabel elapsed of $totalLabel"
    } else {
        "$elapsedLabel elapsed, total time unknown"
    }
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .then(
                if (enabled) {
                    Modifier.pointerInput(seed, enabled) {
                        awaitEachGesture {
                            val width = size.width.coerceAtLeast(1).toFloat()
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            onScrubStateChange(true)
                            var fraction = (down.position.x / width).coerceIn(0f, 1f)
                            onSeekPreview(fraction)
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                fraction = (change.position.x / width).coerceIn(0f, 1f)
                                onSeekPreview(fraction)
                                val pressed = change.pressed
                                change.consume()
                                if (!pressed) break
                            }
                            onSeekCommit(fraction)
                            onScrubStateChange(false)
                        }
                    }
                } else {
                    Modifier
                },
            )
            .semantics {
                contentDescription = "Voice message progress"
                stateDescription = progressDescription
                if (enabled) {
                    progressBarRangeInfo = ProgressBarRangeInfo(clampedProgress, 0f..1f)
                    setProgress { target ->
                        onSeekCommit(target.coerceIn(0f, 1f))
                        true
                    }
                } else {
                    disabled()
                }
            },
    ) {
        WaveformBars(
            seed = seed,
            active = active,
            progress = clampedProgress,
            color = color,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color.copy(alpha = 0.18f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clampedProgress)
                    .fillMaxHeight()
                    .background(color.copy(alpha = 0.82f)),
            )
        }
        Spacer(Modifier.height(3.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = elapsedLabel,
                style = MaterialTheme.typography.labelSmall,
                color = muted,
                modifier = Modifier.a11yLabel("Elapsed time $elapsedLabel"),
            )
            Text(
                text = totalLabel,
                style = MaterialTheme.typography.labelSmall,
                color = muted,
                modifier = Modifier.a11yLabel(
                    if (totalKnown) "Total time $totalLabel" else "Total time unknown",
                ),
            )
        }
    }
}

@Composable
private fun VoiceSpeedButton(
    speed: Float,
    color: Color,
    muted: Color,
    onClick: () -> Unit,
) {
    val label = formatVoiceSpeed(speed)
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = "Change playback speed",
                onClick = onClick,
            )
            .semantics {
                contentDescription = "Playback speed $label. Tap to change."
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (speed > 1f) color else muted,
            modifier = Modifier
                .background(
                    if (speed > 1f) color.copy(alpha = 0.16f) else muted.copy(alpha = 0.10f),
                    RoundedCornerShape(8.dp),
                )
                .padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun WaveformBars(
    seed: String,
    active: Boolean,
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val bars = remember(seed) {
        val hash = seed.take(32)
        List(26) { index ->
            val code = hash.getOrElse(index % hash.length.coerceAtLeast(1)) { 'a' }.code
            5 + ((code + index * 7) % 15)
        }
    }
    Row(
        modifier = modifier.height(30.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        bars.forEachIndexed { index, height ->
            val played = (index + 0.5f) / bars.size <= progress
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height((if (active) height + 4 else height).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        color.copy(
                            alpha = when {
                                played -> 0.9f
                                active -> 0.6f
                                else -> 0.35f
                            },
                        ),
                    ),
            )
        }
    }
}

/**
 * Keeps a single voice note playing at a time. A bubble claims playback when it
 * starts; claiming stops the previous bubble and resets its UI.
 */
internal object VoicePlaybackCoordinator {
    private var currentStop: (() -> Unit)? = null

    fun claim(stop: () -> Unit) {
        val previous = currentStop
        currentStop = stop
        if (previous != null && previous !== stop) previous()
    }

    fun release(stop: () -> Unit) {
        if (currentStop === stop) currentStop = null
    }
}

@SuppressLint("ObsoleteSdkInt")
private fun MediaPlayer.setVoicePlaybackSpeed(speed: Float) {
    // playbackParams exists from API 23; keep the guard for older builds even
    // though the app currently ships with a higher minSdk.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        playbackParams = playbackParams.setSpeed(speed)
    }
}
