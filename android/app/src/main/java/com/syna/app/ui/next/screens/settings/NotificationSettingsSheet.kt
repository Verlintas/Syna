package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * Notifications that Syna actually owns.
 *
 * Push delivery and the master Android permission are reported honestly. Syna
 * persists preview privacy; system sound, vibration and quiet hours remain
 * Android channel settings, so there is exactly one "Open system settings" row
 * that links to them instead of pretending to store a second copy.
 *
 * While Android blocks notifications the preview switch is disabled and dimmed
 * (the shared switch row applies [com.syna.app.ui.next.glass.synaEnabledAlpha])
 * and the supporting copy says why.
 */
@Composable
fun NotificationSettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val notifications = state.notifications
    val allowed = notifications.enabled
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Notifications",
        description = "What reaches this device when Syna is in the background.",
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
            modifier = Modifier.padding(bottom = spacing.md),
        )
        GlassSwitchRow(
            label = "Show message previews",
            checked = notifications.previews,
            onCheckedChange = actions.onPreviewsChange,
            enabled = allowed,
            supporting = if (allowed) {
                "When off, a notification names the sender but hides the message text."
            } else {
                "Previews stay off while Android blocks notifications. Enable notifications " +
                    "in system settings first."
            },
        )
        Spacer(Modifier.height(spacing.sm))
        // The single system-settings action: a list row, not a row plus a button.
        GlassListRow(
            title = "Open system settings",
            subtitle = "Permission, sound, vibration and channels are controlled by this device.",
            leading = { NotificationLead() },
            onClick = actions.onOpenSystemNotifications,
            showDivider = false,
        )
        Text(
            text = if (allowed) {
                "Android currently allows Syna notifications. Messages are delivered through " +
                    "UnifiedPush while the app is closed; per-conversation mutes are set in each chat."
            } else {
                "Android is blocking Syna notifications. Enable the permission in system settings " +
                    "to receive messages while the app is closed."
            },
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.md),
        )
    }
}

@Composable
private fun NotificationLead() {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    Icon(
        imageVector = Icons.Rounded.NotificationsActive,
        contentDescription = null,
        tint = colors.inkSecondary,
        modifier = Modifier.size(sizes.iconMd),
    )
}
