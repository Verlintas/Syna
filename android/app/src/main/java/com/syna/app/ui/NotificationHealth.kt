package com.syna.app.ui

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syna.app.MESSAGE_NOTIFICATION_CHANNEL_ID
import com.syna.app.data.PushRegistrationPhase
import com.syna.app.data.PushRegistrationStatus

/** How the app currently stands with the system notification settings. */
enum class NotificationHealthState {
    UNKNOWN,
    ENABLED,
    DISABLED,
    PERMISSION_DENIED,
    CHANNEL_BLOCKED,
}

/** Platform-independent mirror of the Android notification-channel importance levels. */
enum class NotificationChannelImportance {
    UNKNOWN,
    NONE,
    MIN,
    LOW,
    DEFAULT,
    HIGH,
    ;

    companion object {
        /**
         * Maps `NotificationManager.IMPORTANCE_*` values without referencing Android classes,
         * which keeps classification testable on the JVM.
         */
        fun fromPlatformValue(value: Int?): NotificationChannelImportance = when {
            value == null -> UNKNOWN
            value < 0 -> UNKNOWN
            value == 0 -> NONE
            value == 1 -> MIN
            value == 2 -> LOW
            value == 3 -> DEFAULT
            else -> HIGH
        }
    }
}

/** Raw observations used by [NotificationHealth]; pure so it can be unit tested. */
data class NotificationHealthSignals(
    val notificationsEnabled: Boolean?,
    val permissionDenied: Boolean,
    val permissionPermanentlyDenied: Boolean,
    val channelPresent: Boolean,
    val channelBlocked: Boolean,
    val channelImportance: NotificationChannelImportance,
)

/** Snapshot shown in Settings. */
data class NotificationHealthReport(
    val state: NotificationHealthState,
    val notificationsEnabled: Boolean?,
    val permissionDenied: Boolean,
    val permissionPermanentlyDenied: Boolean,
    val channelPresent: Boolean,
    val channelBlocked: Boolean,
    val channelImportance: NotificationChannelImportance,
    val needsAppSettings: Boolean,
) {
    val title: String
        get() = when (state) {
            NotificationHealthState.ENABLED -> "Notifications on"
            NotificationHealthState.CHANNEL_BLOCKED -> "Message channel blocked"
            else -> "Notifications off"
        }

    val explanation: String
        get() = when (state) {
            NotificationHealthState.ENABLED ->
                if (channelPresent && channelImportance in quietImportance) {
                    "Message alerts are allowed, but the Messages channel is quieted."
                } else {
                    "New message alerts are allowed."
                }
            NotificationHealthState.CHANNEL_BLOCKED ->
                "The Messages channel is blocked. Allow it in system settings."
            NotificationHealthState.PERMISSION_DENIED ->
                if (permissionPermanentlyDenied) {
                    "Android is blocking Syna notifications. Allow them in system settings."
                } else {
                    "Android has not allowed Syna notifications yet."
                }
            NotificationHealthState.DISABLED ->
                "Notifications are turned off for Syna. Allow them in system settings."
            NotificationHealthState.UNKNOWN ->
                "Notification status could not be read."
        }

    private companion object {
        val quietImportance = setOf(
            NotificationChannelImportance.MIN,
            NotificationChannelImportance.LOW,
        )
    }
}

/**
 * Reads notification health from the system and classifies it for the Settings sheet.
 *
 * The app requests POST_NOTIFICATIONS when it becomes ready, so a missing rationale on
 * Android 13+ means the permission was already denied twice (or with "don't ask again")
 * and the only repair path left is the system app-notification settings screen.
 */
object NotificationHealth {
    fun classify(signals: NotificationHealthSignals): NotificationHealthState = when {
        signals.notificationsEnabled == null -> NotificationHealthState.UNKNOWN
        signals.permissionDenied -> NotificationHealthState.PERMISSION_DENIED
        !signals.notificationsEnabled -> NotificationHealthState.DISABLED
        signals.channelPresent && signals.channelBlocked -> NotificationHealthState.CHANNEL_BLOCKED
        else -> NotificationHealthState.ENABLED
    }

    fun needsAppSettings(signals: NotificationHealthSignals): Boolean =
        when (classify(signals)) {
            NotificationHealthState.PERMISSION_DENIED -> signals.permissionPermanentlyDenied
            NotificationHealthState.DISABLED,
            NotificationHealthState.CHANNEL_BLOCKED,
            NotificationHealthState.UNKNOWN,
            -> true
            NotificationHealthState.ENABLED -> false
        }

    fun report(signals: NotificationHealthSignals): NotificationHealthReport {
        val state = classify(signals)
        return NotificationHealthReport(
            state = state,
            notificationsEnabled = signals.notificationsEnabled,
            permissionDenied = signals.permissionDenied,
            permissionPermanentlyDenied = signals.permissionPermanentlyDenied,
            channelPresent = signals.channelPresent,
            channelBlocked = signals.channelBlocked,
            channelImportance = signals.channelImportance,
            needsAppSettings = needsAppSettings(signals),
        )
    }

    fun read(context: Context): NotificationHealthReport {
        val appContext = context.applicationContext
        val enabled = runCatching {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }.getOrNull()

        val permissionDenied = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED

        val activity = context.findActivity()
        val canRequestPermission = permissionDenied && activity != null && runCatching {
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        }.getOrDefault(false)
        val permissionPermanentlyDenied = permissionDenied && !canRequestPermission

        val channel = runCatching {
            (appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.getNotificationChannel(MESSAGE_NOTIFICATION_CHANNEL_ID)
        }.getOrNull()
        val channelBlocked = channel != null &&
            channel.importance == NotificationManager.IMPORTANCE_NONE

        return report(
            NotificationHealthSignals(
                notificationsEnabled = enabled,
                permissionDenied = permissionDenied,
                permissionPermanentlyDenied = permissionPermanentlyDenied,
                channelPresent = channel != null,
                channelBlocked = channelBlocked,
                channelImportance = NotificationChannelImportance.fromPlatformValue(channel?.importance),
            ),
        )
    }
}

/**
 * Compact notification health row for the Settings sheet.
 *
 * Requests POST_NOTIFICATIONS when Android can still show the prompt, otherwise opens the
 * app notification settings. The status refreshes after the permission prompt and whenever
 * the screen resumes (for example after returning from system settings).
 */
@Composable
fun NotificationSettingsSection() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val visuals = LocalSynaVisuals.current
    var report by remember(context) { mutableStateOf(NotificationHealth.read(context)) }
    val pushState by PushRegistrationStatus.state.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        report = NotificationHealth.read(context)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                report = NotificationHealth.read(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val statusColor = when (report.state) {
        NotificationHealthState.ENABLED -> visuals.accent
        NotificationHealthState.CHANNEL_BLOCKED,
        NotificationHealthState.PERMISSION_DENIED,
        -> visuals.danger
        NotificationHealthState.DISABLED,
        NotificationHealthState.UNKNOWN,
        -> visuals.mutedText
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(
                    Modifier
                        .size(8.dp)
                        .background(statusColor, CircleShape),
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    text = report.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = statusColor,
                    modifier = Modifier
                        .weight(1f)
                        .politeLiveRegion(),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = report.explanation,
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = pushState.settingsMessage,
                style = MaterialTheme.typography.bodySmall,
                color = if (pushState.phase == PushRegistrationPhase.ACTIVE) {
                    visuals.accent
                } else {
                    visuals.mutedText
                },
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "Lock-screen privacy settings may still hide message details.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
            if (report.state != NotificationHealthState.ENABLED) {
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = {
                        if (report.needsAppSettings) {
                            openAppNotificationSettings(context)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .a11yLabel("Enable notifications"),
                ) {
                    Text("Enable notifications")
                }
            }
        }
    }
}

private fun openAppNotificationSettings(context: Context) {
    val intent = Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
