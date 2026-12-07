package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * Notifications that Syna actually owns.
 *
 * Push delivery and the master Android permission are reported honestly. Syna
 * persists preview privacy; system sound, vibration and quiet hours remain
 * Android channel settings, so this sheet links to them instead of pretending to
 * store a second copy.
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
        description = "What reaches this device when Syna is in the background.",
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = spacing.md),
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
            label = "Show message previews",
            checked = notifications.previews,
            onCheckedChange = actions.onPreviewsChange,
            supporting = "When off, a notification names the sender but hides the message text.",
        )
        Spacer(Modifier.height(spacing.sm))
        GlassListRow(
            title = "Android notification settings",
            subtitle = "Permission, sound, vibration and channels are controlled by this device.",
            leading = { NotificationLead() },
            onClick = actions.onOpenSystemNotifications,
        )
        GlassButton(
            text = "Open system settings",
            onClick = actions.onOpenSystemNotifications,
            variant = SynaButtonVariant.SECONDARY,
            size = SynaButtonSize.SMALL,
            leadingIcon = Icons.Rounded.OpenInNew,
            modifier = Modifier.padding(top = spacing.xs),
        )
        Text(
            text = if (notifications.enabled) {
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
    val sizes = com.syna.app.ui.next.theme.LocalSynaSizes.current
    androidx.compose.material3.Icon(
        imageVector = Icons.Rounded.NotificationsActive,
        contentDescription = null,
        tint = colors.inkSecondary,
        modifier = Modifier.padding(sizes.iconSm),
    )
}
