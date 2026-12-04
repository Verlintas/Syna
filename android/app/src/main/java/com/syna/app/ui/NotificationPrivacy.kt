package com.syna.app.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.syna.app.data.Settings

/**
 * App-level notification privacy surface.
 *
 * The Profile row opens this instead of jumping straight to Android settings.
 * It shows the app's own content-hiding switch, the lock-screen preview state
 * Android reports, and a link to the system page. Syna never puts message text
 * in a notification.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationPrivacySheet(
    settings: Settings,
    onSettingsChange: (Settings) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val notificationsEnabled = remember(context) {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val lockScreenPreview = remember(context) { readLockScreenPreview(context) }
    val keyguard = remember(context) { context.getSystemService(KeyguardManager::class.java) }
    val deviceSecure = keyguard?.isDeviceSecure == true
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 26.dp),
        ) {
            Text(
                "Notifications",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Syna notifications never include message text. Names and conversation titles " +
                    "can still appear unless you hide details.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(18.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = visuals.raised,
                border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    StatusLine(
                        title = "App notifications",
                        value = if (notificationsEnabled) "Allowed" else "Blocked by Android",
                        detail = if (notificationsEnabled) {
                            "New messages can notify you."
                        } else {
                            "Open Android settings to allow notifications."
                        },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
                    StatusLine(
                        title = "Lock-screen previews",
                        value = lockScreenPreview,
                        detail = "Reported by Android. The lock-screen setting is controlled " +
                            "by the system, not by Syna.",
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
                    StatusLine(
                        title = "Device screen lock",
                        value = if (deviceSecure) "Set" else "Missing",
                        detail = if (deviceSecure) {
                            "App lock can require this credential before Syna opens."
                        } else {
                            "Set a device screen lock before enabling App lock."
                        },
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hide notification details", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Show only “Syna” and “New message” instead of the sender or " +
                            "conversation name. Message content is never shown.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                }
                Switch(
                    checked = settings.hideNotificationDetails,
                    onCheckedChange = {
                        onSettingsChange(settings.copy(hideNotificationDetails = it))
                    },
                    modifier = Modifier.a11yLabel("Hide notification details"),
                )
            }
            if (settings.appLockEnabled) {
                Spacer(Modifier.height(14.dp))
                InlineNotice(
                    text = "App lock is on. While Syna is locked, notification details and reply " +
                        "actions are hidden as well.",
                    tone = NoticeTone.NEUTRAL,
                )
            }
            Spacer(Modifier.height(18.dp))
            TextButton(
                onClick = {
                    val intent = Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text("Open Android notification settings", color = visuals.accent)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Android decides whether previews appear on the lock screen. Use the system " +
                    "setting to block them entirely; use the switch above to hide Syna's " +
                    "conversation details everywhere.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(16.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = visuals.accent.copy(alpha = 0.08f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Reply actions are suppressed while Syna is locked. Dismissing or opening a " +
                        "notification still follows App lock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                    modifier = Modifier.padding(12.dp),
                )
            }
            Spacer(Modifier.height(18.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Close", color = visuals.accent)
            }
        }
    }
}

@Composable
private fun StatusLine(title: String, value: String, detail: String) {
    val visuals = LocalSynaVisuals.current
    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(2.dp))
        Text(
            value,
            style = MaterialTheme.typography.labelMedium,
            color = visuals.accent,
        )
        Spacer(Modifier.height(2.dp))
        Text(detail, style = MaterialTheme.typography.bodySmall, color = visuals.mutedText)
    }
}

internal fun readLockScreenPreview(context: Context): String {
    val show = runCatching {
        AndroidSettings.Secure.getInt(
            context.contentResolver,
            "lock_screen_show_notifications",
        )
    }.getOrNull()
    val allowPrivate = runCatching {
        AndroidSettings.Secure.getInt(
            context.contentResolver,
            "lock_screen_allow_private_notifications",
        )
    }.getOrNull()
    return lockScreenPreviewLabel(show, allowPrivate)
}

/** Pure mapping for the hidden Android lock-screen preview flags. */
internal fun lockScreenPreviewLabel(showNotifications: Int?, allowPrivate: Int?): String = when {
    showNotifications == 0 -> "Blocked by Android"
    showNotifications == 1 && allowPrivate == 0 -> "Show, but hide content"
    showNotifications == 1 && allowPrivate == 1 -> "Show content"
    else -> "Controlled by Android"
}
