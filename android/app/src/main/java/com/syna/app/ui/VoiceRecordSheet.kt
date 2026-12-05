package com.syna.app.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceRecordSheet(
    onDismiss: () -> Unit,
    onRecorded: (path: String, durationMs: Long) -> Unit,
) {
    val context = LocalContext.current
    val visuals = LocalSynaVisuals.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = remember(context) { context.findRecordingActivity() }
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionAsked by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
        permissionAsked = true
        error = null
    }

    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var outputFile by remember { mutableStateOf<File?>(null) }
    var accumulatedMs by remember { mutableLongStateOf(0L) }
    var activeSinceMs by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var isPaused by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var pausedForDiscardPrompt by remember { mutableStateOf(false) }
    var sendAttemptedTooSoon by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var levels by remember { mutableStateOf(List(VOICE_WAVEFORM_BARS) { 0f }) }

    val canAskAgain = !permissionAsked || activity == null ||
        ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.RECORD_AUDIO,
        )

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted =
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                permissionGranted = granted
                if (granted) error = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestPermission() {
        permissionAsked = true
        error = null
        runCatching { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            .onFailure { error = "Microphone permission could not be requested." }
    }

    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { error = "App settings are not available on this device." }
    }

    fun liveDuration(): Long =
        recordingDurationMs(accumulatedMs, activeSinceMs, SystemClock.elapsedRealtime())

    fun pauseRecording() {
        val current = recorder ?: return
        if (isPaused) return
        try {
            current.pause()
            accumulatedMs = liveDuration()
            activeSinceMs = 0L
            elapsed = accumulatedMs
            isPaused = true
            error = null
        } catch (_: SecurityException) {
            error = "Pausing needs microphone permission."
        } catch (_: IllegalStateException) {
            error = "The recording could not be paused."
        }
    }

    fun resumeRecording() {
        val current = recorder ?: return
        if (!isPaused) return
        try {
            current.resume()
            activeSinceMs = SystemClock.elapsedRealtime()
            isPaused = false
            error = null
        } catch (_: SecurityException) {
            error = "Resuming needs microphone permission."
        } catch (_: IllegalStateException) {
            error = "The recording could not be resumed."
        }
    }

    fun startRecording() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionGranted = false
            requestPermission()
            return
        }
        permissionGranted = true
        error = null
        confirmDiscard = false
        pausedForDiscardPrompt = false
        sendAttemptedTooSoon = false
        accumulatedMs = 0L
        elapsed = 0L
        isPaused = false
        level = 0f
        levels = List(VOICE_WAVEFORM_BARS) { 0f }
        val file = File(context.cacheDir, "voice-" + UUID.randomUUID() + ".m4a")
        try {
            val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder = created
            created.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64_000)
                setAudioSamplingRate(44_100)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            outputFile = file
            activeSinceMs = SystemClock.elapsedRealtime()
        } catch (failure: SecurityException) {
            runCatching { recorder?.release() }
            recorder = null
            outputFile = null
            runCatching { file.delete() }
            permissionGranted = false
            permissionAsked = true
            activeSinceMs = 0L
            error = "Microphone permission is required to record."
        } catch (failure: IllegalStateException) {
            runCatching { recorder?.release() }
            recorder = null
            outputFile = null
            runCatching { file.delete() }
            activeSinceMs = 0L
            error = "The microphone is busy. Close other recording apps and try again."
        } catch (failure: Exception) {
            runCatching { recorder?.release() }
            recorder = null
            outputFile = null
            runCatching { file.delete() }
            activeSinceMs = 0L
            error = failure.message ?: "Recording could not start."
        }
    }

    fun detachRecorder(): File? {
        val current = recorder
        val file = outputFile
        recorder = null
        outputFile = null
        activeSinceMs = 0L
        accumulatedMs = 0L
        elapsed = 0L
        isPaused = false
        pausedForDiscardPrompt = false
        confirmDiscard = false
        sendAttemptedTooSoon = false
        level = 0f
        levels = List(VOICE_WAVEFORM_BARS) { 0f }
        runCatching { current?.stop() }
        runCatching { current?.release() }
        return file
    }

    fun finish(send: Boolean, auto: Boolean = false) {
        if (recorder == null) return
        val duration = liveDuration()
        if (send && !auto && !canSendRecording(duration)) {
            // Keep the sheet open so the notice below the timer stays visible.
            sendAttemptedTooSoon = true
            return
        }
        val file = detachRecorder()
        if (!send || file == null) {
            runCatching { file?.delete() }
            onDismiss()
            return
        }
        onRecorded(file.absolutePath, clampRecordingDuration(duration))
        onDismiss()
    }

    fun discardRecording() {
        val file = detachRecorder()
        runCatching { file?.delete() }
        onDismiss()
    }

    fun showDiscardPrompt() {
        if (recorder == null || confirmDiscard) return
        if (!isPaused) {
            pauseRecording()
            pausedForDiscardPrompt = isPaused
        }
        confirmDiscard = true
    }

    fun keepRecording() {
        confirmDiscard = false
        if (pausedForDiscardPrompt) {
            pausedForDiscardPrompt = false
            resumeRecording()
        }
        scope.launch {
            if (sheetState.isVisible) sheetState.expand() else sheetState.show()
        }
    }

    fun requestDismiss() {
        if (recorder != null) {
            showDiscardPrompt()
            scope.launch {
                if (sheetState.isVisible) sheetState.expand() else sheetState.show()
            }
        } else {
            onDismiss()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val current = recorder
            recorder = null
            runCatching { current?.stop() }
            runCatching { current?.release() }
            outputFile?.delete()
            outputFile = null
        }
    }

    LaunchedEffect(recorder) {
        while (recorder != null) {
            val duration = liveDuration()
            elapsed = duration
            if (duration >= VOICE_MAX_RECORDING_MS) {
                finish(send = true, auto = true)
                break
            }
            delay(80)
        }
    }

    LaunchedEffect(recorder, isPaused) {
        while (recorder != null && !isPaused) {
            val amplitude = try {
                recorder?.maxAmplitude ?: 0
            } catch (_: SecurityException) {
                0
            } catch (_: IllegalStateException) {
                0
            }
            val next = smoothAmplitude(level, normalizedAmplitude(amplitude))
            level = next
            levels = advanceWaveformLevels(levels, next)
            delay(75)
        }
    }

    val clock = formatRecordingClock(elapsed)
    val holdLonger = recorder != null && !canSendRecording(elapsed)
    val sendReady = recorder != null && canSendRecording(elapsed)
    val statusText = when {
        !permissionGranted -> "Microphone access is needed to record"
        recorder == null -> "Tap the microphone to start"
        isPaused -> "Paused · resume when you're ready"
        else -> "Recording · up to 5 minutes"
    }
    val timerDescription = if (isPaused) {
        "Paused at $clock of 5 minutes"
    } else {
        "Elapsed $clock of 5 minutes"
    }

    ModalBottomSheet(
        onDismissRequest = { requestDismiss() },
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetDismissSemantics { requestDismiss() }
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 26.dp),
        ) {
            // The status content scrolls independently so the record actions
            // stay pinned inside the sheet when large font, errors, or the IME
            // leave less room.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "Voice message",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.headingSemantics(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                    modifier = Modifier.politeLiveRegion(),
                )
                Spacer(Modifier.height(18.dp))
                WaveformPreview(
                    levels = if (recorder == null) idleWaveformLevels else levels,
                    active = recorder != null,
                    paused = isPaused,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    clock,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isPaused) visuals.mutedText else visuals.text,
                    modifier = Modifier.a11yLabel(timerDescription),
                )
                Text(
                    "of 5:00 max",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                if (holdLonger) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            isPaused -> "Resume and hold a little longer to send"
                            sendAttemptedTooSoon -> "Too short to send. Hold a little longer."
                            else -> "Hold a little longer to send"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.accent,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error.orEmpty(),
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
                if (!permissionGranted) {
                    Spacer(Modifier.height(20.dp))
                    MicrophonePermissionNotice(
                        canAskAgain = canAskAgain,
                        onAllow = { requestPermission() },
                        onOpenSettings = { openAppSettings() },
                    )
                }
            }
            if (permissionGranted) {
                Spacer(Modifier.height(20.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(
                        16.dp,
                        Alignment.CenterHorizontally,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (recorder == null) {
                        RecordAction(
                            label = "Record",
                            icon = Icons.Filled.Mic,
                            tint = visuals.onAccent,
                            emphasized = true,
                            contentDescription = "Start recording",
                            onClick = { startRecording() },
                        )
                    } else {
                        RecordAction(
                            label = "Cancel",
                            icon = Icons.Filled.Close,
                            tint = visuals.mutedText,
                            contentDescription = "Cancel recording",
                            onClick = { showDiscardPrompt() },
                        )
                        RecordAction(
                            label = if (isPaused) "Resume" else "Pause",
                            icon = if (isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            tint = visuals.text,
                            contentDescription = if (isPaused) {
                                "Resume recording"
                            } else {
                                "Pause recording"
                            },
                            onClick = {
                                if (isPaused) resumeRecording() else pauseRecording()
                            },
                        )
                        RecordAction(
                            label = "Send",
                            icon = Icons.AutoMirrored.Outlined.Send,
                            tint = visuals.onAccent,
                            emphasized = true,
                            dimmed = !sendReady,
                            contentDescription = if (sendReady) {
                                "Send voice message"
                            } else {
                                "Send voice message, hold a little longer"
                            },
                            onClick = { finish(send = true) },
                        )
                        RecordAction(
                            label = "Stop",
                            icon = Icons.Filled.Close,
                            tint = visuals.danger,
                            contentDescription = "Stop and send voice message",
                            onClick = { finish(send = true) },
                        )
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { keepRecording() },
            title = { Text("Discard voice message?") },
            text = {
                Text(
                    "Your recording will be deleted and won't be sent.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
            },
            confirmButton = {
                TextButton(onClick = { discardRecording() }) {
                    Text("Discard", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { keepRecording() }) { Text("Keep recording") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MicrophonePermissionNotice(
    canAskAgain: Boolean,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        color = visuals.raised,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Filled.Mic,
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (canAskAgain) {
                    "Syna needs microphone access to record voice messages."
                } else {
                    "Microphone access is turned off. Enable it in Settings to record voice messages."
                },
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
                textAlign = TextAlign.Center,
                modifier = Modifier.politeLiveRegion(),
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(
                    8.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (canAskAgain) {
                    TextButton(
                        onClick = onAllow,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Allow microphone")
                    }
                }
                TextButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Open settings", color = visuals.mutedText)
                }
            }
        }
    }
}

@Composable
private fun RecordAction(
    label: String,
    icon: ImageVector,
    tint: Color,
    emphasized: Boolean = false,
    dimmed: Boolean = false,
    contentDescription: String = label,
    onClick: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val circleSize = if (emphasized) 68.dp else 48.dp
    val iconSize = if (emphasized) 25.dp else 19.dp
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(circleSize)
                .clip(CircleShape)
                .background(if (emphasized && !dimmed) visuals.accent else visuals.raised)
                .clickable(role = Role.Button, onClick = onClick)
                .a11yLabel(contentDescription)
                .alpha(if (dimmed) 0.55f else 1f),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = when {
                    dimmed -> visuals.mutedText
                    emphasized -> visuals.onAccent
                    else -> tint
                },
                modifier = Modifier.size(iconSize),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (dimmed) visuals.mutedText.copy(alpha = 0.7f) else visuals.mutedText,
        )
    }
}

@Composable
private fun WaveformPreview(
    levels: List<Float>,
    active: Boolean,
    paused: Boolean,
) {
    val visuals = LocalSynaVisuals.current
    val barColor = when {
        paused -> visuals.accent.copy(alpha = 0.45f)
        active -> visuals.accent
        else -> visuals.outline
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp),
    ) {
        levels.forEach { level ->
            val fraction = waveformBarFraction(level)
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((6f + fraction * 42f).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor),
            )
        }
    }
}

private val idleWaveformLevels = listOf(
    0.25f, 0.54f, 0.38f, 0.75f, 0.46f,
    0.88f, 0.62f, 0.38f, 0.71f, 0.50f,
    0.29f, 0.58f, 0.42f, 0.79f, 0.33f,
    0.54f, 0.25f, 0.67f, 0.46f, 0.38f,
)

private fun Context.findRecordingActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findRecordingActivity()
    else -> null
}

/** Converts a cache file into a content URI accepted by the repository. */
fun voiceFileUri(context: Context, path: String): Uri =
    FileProvider.getUriForFile(context, context.packageName + ".files", File(path))
