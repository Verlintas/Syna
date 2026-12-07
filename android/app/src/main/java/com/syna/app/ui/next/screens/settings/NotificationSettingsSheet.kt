package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassRadioRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.state.chat.NotificationLevel
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * Notifications are a policy, not a permission prompt. The relay push state is
 * shown as a status badge so a "notifications are on" switch never hides a
 * broken registration.
 */
@Composable
fun NotificationSettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val notifications = state.notifications
    GlassSheet(
        visible = true,
        onDismissRequest = onDismiss,
        title = "Notifications",
        description = "Choose what reaches you when Syna is in the background.",
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = spacing.md),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassBadge(
                text = notifications.pushStatus,
                tone = if (notifications.pushHealthy) {
                    GlassBadgeTone.SUCCESS
                } else {
                    GlassBadgeTone.WARNING
                },
                icon = if (notifications.pushHealthy) {
                    Icons.Rounded.NotificationsActive
                } else {
                    Icons.Rounded.NotificationsOff
                },
            )
        }
        GlassSwitchRow(
            label = "Enable notifications",
            checked = notifications.enabled,
            onCheckedChange = actions.onNotificationsEnabledChange,
            supporting = "Master switch for message and group notifications.",
            leadingIcon = Icons.Rounded.Notifications,
        )
        Spacer(Modifier.height(spacing.sm))
        Text(
            text = "Direct messages",
            style = type.label,
            color = colors.ink,
            modifier = Modifier.padding(horizontal = spacing.xs),
        )
        NotificationLevel.entries.forEach { level ->
            GlassRadioRow(
                label = level.label,
                selected = notifications.messageLevel == level,
                onClick = { actions.onMessageLevelChange(level) },
                supporting = when (level) {
                    NotificationLevel.ALL -> "Every new message"
                    NotificationLevel.MENTIONS -> "Only messages that mention you"
                    NotificationLevel.NOTHING -> "No direct message notifications"
                },
            )
        }
        Spacer(Modifier.height(spacing.sm))
        Text(
            text = "Groups",
            style = type.label,
            color = colors.ink,
            modifier = Modifier.padding(horizontal = spacing.xs),
        )
        NotificationLevel.entries.forEach { level ->
            GlassRadioRow(
                label = level.label,
                selected = notifications.groupLevel == level,
                onClick = { actions.onGroupLevelChange(level) },
                supporting = when (level) {
                    NotificationLevel.ALL -> "Every group message"
                    NotificationLevel.MENTIONS -> "Only mentions and replies"
                    NotificationLevel.NOTHING -> "Nothing from groups"
                },
            )
        }
        Spacer(Modifier.height(spacing.md))
        GlassSwitchRow(
            label = "Show message previews",
            checked = notifications.previews,
            onCheckedChange = actions.onPreviewsChange,
            supporting = "When off, notifications say only who sent a message.",
        )
        GlassSwitchRow(
            label = "Sound",
            checked = notifications.sound,
            onCheckedChange = actions.onSoundChange,
            leadingIcon = Icons.Rounded.VolumeUp,
        )
        GlassSwitchRow(
            label = "Vibration",
            checked = notifications.vibration,
            onCheckedChange = actions.onVibrationChange,
            leadingIcon = Icons.Rounded.Vibration,
        )
        GlassSwitchRow(
            label = "Quiet hours",
            checked = notifications.quietHoursEnabled,
            onCheckedChange = actions.onQuietHoursChange,
            supporting = "${notifications.quietStart} – ${notifications.quietEnd}. " +
                "Calls from verified contacts still ring.",
            leadingIcon = Icons.Rounded.Bedtime,
        )
        Text(
            text = "Quiet hours follow this device's clock. Changing the time is part " +
                "of the notification schedule settings in milestone 4.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}
