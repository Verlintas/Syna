package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassChip
import com.syna.app.ui.next.controls.GlassChipVariant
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
 * Privacy controls that map one-to-one onto repository settings.
 *
 * Screenshot protection is shown as always on because the activity installs
 * FLAG_SECURE before any Compose content exists. Features the protocol does not
 * have (link previews, presence sharing, default disappearing) are not offered
 * as dead switches.
 */
private val LockTimeouts = listOf(
    "Immediately" to 0L,
    "30 seconds" to 30_000L,
    "1 minute" to 60_000L,
    "5 minutes" to 300_000L,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrivacySettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val privacy = state.privacy
    GlassSheet(
        visible = true,
        onDismissRequest = onDismiss,
        title = "Privacy and security",
        description = "Choose what other people can see and what this device keeps.",
    ) {
        PrivacySection("Visibility")
        GlassSwitchRow(
            label = "Read receipts",
            checked = privacy.readReceipts,
            onCheckedChange = actions.onReadReceiptsChange,
            supporting = "Let contacts know when you have read a message.",
        )
        GlassSwitchRow(
            label = "Typing indicators",
            checked = privacy.typingIndicators,
            onCheckedChange = actions.onTypingIndicatorsChange,
            supporting = "Share when you are composing a message. Nothing is sent " +
                "until you press send.",
        )
        Spacer(Modifier.height(spacing.md))
        PrivacySection("Device protection")
        GlassListRow(
            title = "Screenshot protection",
            subtitle = "Always on. Syna uses FLAG_SECURE, so chats are hidden from screenshots " +
                "and the system recents preview.",
            leading = { PrivacyLead(Icons.Rounded.Screenshot) },
        )
        GlassSwitchRow(
            label = "App lock",
            checked = privacy.appLockEnabled,
            onCheckedChange = actions.onAppLockChange,
            enabled = privacy.deviceSecure,
            supporting = if (privacy.deviceSecure) {
                "Ask Android to confirm this device's screen lock before opening Syna."
            } else {
                "Set a device screen lock in Android settings before enabling App lock."
            },
            leadingIcon = Icons.Rounded.Lock,
        )
        Text(
            text = "Lock after",
            style = type.label,
            color = colors.ink,
            modifier = Modifier.padding(start = spacing.xs, end = spacing.xs, top = spacing.sm),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            LockTimeouts.forEach { (label, value) ->
                GlassChip(
                    label = label,
                    onClick = { actions.onAppLockTimeoutChange(value) },
                    selected = privacy.appLockTimeoutMs == value,
                    enabled = privacy.appLockEnabled,
                    variant = GlassChipVariant.FILTER,
                    leadingIcon = Icons.Rounded.Timer,
                )
            }
        }
        Spacer(Modifier.height(spacing.md))
        PrivacySection("Conversations")
        GlassListRow(
            title = "Blocked contacts",
            subtitle = "${privacy.blockedCount} blocked on this account",
            onClick = actions.onOpenBlockedContacts,
            leading = { PrivacyLead(Icons.Rounded.Block) },
        )
        Row(
            modifier = Modifier.padding(top = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(sizes.strokeStrong)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
            Text(
                text = "Read receipts and typing state are shared with contacts. Turning one off " +
                    "stops future updates; it cannot retract old receipts.",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(start = spacing.xs),
            )
        }
    }
}

@Composable
private fun PrivacyLead(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    Box(
        modifier = Modifier
            .size(sizes.listIconDisc)
            .clip(CircleShape)
            .background(colors.surfaceRaised),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.inkSecondary,
            modifier = Modifier.size(sizes.listIcon),
        )
    }
}

@Composable
private fun PrivacySection(label: String) {
    val type = LocalSynaTypography.current
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    Text(
        text = label,
        style = type.caption,
        color = colors.inkTertiary,
        modifier = Modifier.padding(horizontal = spacing.xs, vertical = spacing.xs),
    )
}
