package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhonelinkLock
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Visibility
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

private val LockTimeouts = listOf(
    "Immediately" to 0L,
    "After 1 min" to 60_000L,
    "After 5 min" to 300_000L,
    "After 1 hour" to 3_600_000L,
)

private val DisappearingOptions = listOf(
    "Off" to 0L,
    "24 hours" to 86_400_000L,
    "7 days" to 604_800_000L,
    "30 days" to 2_592_000_000L,
)

/**
 * Privacy and security controls. Every toggle is a real callback; the sheet
 * never pretends a security preference was saved locally.
 */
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
        GlassSwitchRow(
            label = "Share last seen",
            checked = privacy.shareLastSeen,
            onCheckedChange = actions.onShareLastSeenChange,
            supporting = "Uses a coarse presence state, never an exact location.",
        )
        GlassSwitchRow(
            label = "Link previews",
            checked = privacy.linkPreviews,
            onCheckedChange = actions.onLinkPreviewsChange,
            supporting = "When off, links are never fetched until you open them.",
        )
        Spacer(Modifier.height(spacing.md))
        PrivacySection("Device protection")
        GlassSwitchRow(
            label = "Screenshot protection",
            checked = privacy.screenshotProtection,
            onCheckedChange = actions.onScreenshotProtectionChange,
            supporting = "Protects open chats from screenshots and the recents preview.",
            leadingIcon = Icons.Rounded.Screenshot,
        )
        GlassSwitchRow(
            label = "App lock",
            checked = privacy.appLockEnabled,
            onCheckedChange = actions.onAppLockChange,
            supporting = "Ask for your device lock before opening Syna.",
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
        GlassSwitchRow(
            label = "Block unknown senders",
            checked = privacy.blockUnknown,
            onCheckedChange = actions.onBlockUnknownChange,
            supporting = "Only people you have added can start a new conversation.",
            leadingIcon = Icons.Rounded.DoNotDisturbOn,
        )
        Text(
            text = "Default disappearing messages",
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
            DisappearingOptions.forEach { (label, value) ->
                GlassChip(
                    label = label,
                    onClick = { actions.onDisappearingDefaultChange(value) },
                    selected = privacy.disappearingDefaultMs == value,
                    variant = GlassChipVariant.FILTER,
                )
            }
        }
        Spacer(Modifier.height(spacing.md))
        GlassListRow(
            title = "Blocked contacts",
            subtitle = "${privacy.blockedCount} blocked on this account",
            onClick = actions.onOpenBlockedContacts,
            leading = {
                Row(
                    modifier = Modifier
                        .size(sizes.listIconDisc)
                        .clip(CircleShape)
                        .background(colors.surfaceRaised),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Block,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(sizes.listIcon),
                    )
                }
            },
        )
        GlassListRow(
            title = "Safety number",
            subtitle = "Verify encryption on both devices",
            onClick = actions.onOpenProfile,
            leading = {
                Row(
                    modifier = Modifier
                        .size(sizes.listIconDisc)
                        .clip(CircleShape)
                        .background(colors.accentSoft),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhonelinkLock,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(sizes.listIcon),
                    )
                }
            },
        )
        Row(
            modifier = Modifier.padding(top = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Visibility,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(sizes.iconXs),
            )
            Text(
                text = "Visibility settings are shared with contacts. Turning one off " +
                    "stops future updates; it cannot retract old receipts.",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(start = spacing.xs),
            )
        }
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
