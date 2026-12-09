package com.syna.app.ui.next.screens.settings

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassDialogTone
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.state.chat.LinkedDeviceUi
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * Linked devices. This is the one place where the current device is visually
 * distinct from the others.
 *
 * Trust has one treatment: a verified device shows a static "Verified" badge
 * that is not a button, and an unverified device shows exactly one "Verify"
 * action. Re-verifying an already verified device is not offered, so there is
 * never a fake button that repeats the same operation.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevicesSettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    var pendingRemove by remember { mutableStateOf<LinkedDeviceUi?>(null) }
    val current = state.devices.firstOrNull { it.current }
    val others = state.devices.filter { !it.current }
    LaunchedEffect(visible) {
        if (visible) pendingRemove = null
    }
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Linked devices",
        description = "Every device receives its own session keys. Remove devices you " +
            "no longer use.",
    ) {
        if (current != null) {
            DeviceCard(device = current, currentDevice = true, actions = actions)
        } else {
            Text(
                text = "This device is not listed. Refresh device state before linking another.",
                style = type.bodySmall,
                color = colors.inkSecondary,
            )
        }
        Spacer(Modifier.height(spacing.md))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            Text(
                text = "Other devices",
                style = type.label,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            GlassBadge(
                text = if (others.isEmpty()) "None" else pluralize(others.size, "linked device"),
                tone = GlassBadgeTone.NEUTRAL,
                icon = Icons.Rounded.Devices,
            )
        }
        if (others.isEmpty()) {
            Text(
                text = "No other devices. Syna v0.1 keeps one active device per identity; " +
                    "multi-device linking is not part of this release.",
                style = type.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.padding(vertical = spacing.md),
            )
        } else {
            others.forEach { device ->
                DeviceCard(
                    device = device,
                    currentDevice = false,
                    actions = actions,
                    onRemove = { pendingRemove = device },
                )
            }
        }
        Row(
            modifier = Modifier.padding(top = spacing.sm),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Rounded.Verified,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(LocalSynaSizes.current.iconXs),
            )
            Text(
                text = "Verify a device after linking it. Unverified devices can read " +
                    "new messages but are marked in conversations.",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(start = spacing.xs),
            )
        }
    }

    GlassDialog(
        visible = visible && pendingRemove != null,
        onDismissRequest = { pendingRemove = null },
        title = "Remove ${pendingRemove?.name.orEmpty()}?",
        body = "That device loses its session and must be linked again. It cannot " +
            "read new messages after removal.",
        icon = Icons.Rounded.Delete,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Keep device",
                onClick = { pendingRemove = null },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Remove",
                onClick = {
                    pendingRemove?.let { actions.onRemoveDevice(it) }
                    pendingRemove = null
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(
    device: LinkedDeviceUi,
    currentDevice: Boolean,
    actions: SettingsActions,
    onRemove: (() -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val desktop = device.platform.contains("desktop", ignoreCase = true) ||
        device.platform.contains("mac", ignoreCase = true) ||
        device.platform.contains("windows", ignoreCase = true)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = spacing.sm)
            .clip(RoundedCornerShape(radii.md))
            .background(
                if (currentDevice) colors.accentSoft else colors.surfaceRaised,
            )
            .padding(spacing.md),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(sizes.avatarMd)
                    .clip(CircleShape)
                    .background(
                        if (currentDevice) colors.accent.copy(alpha = 0.18f)
                        else colors.surface,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (desktop) Icons.Rounded.Computer else Icons.Rounded.PhoneAndroid,
                    contentDescription = null,
                    tint = if (currentDevice) colors.accent else colors.inkSecondary,
                    modifier = Modifier.size(sizes.iconMd),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = spacing.sm),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(spacing.xxs),
                ) {
                    Text(
                        text = device.name,
                        style = type.label,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (currentDevice) {
                        GlassBadge(
                            text = "This device",
                            tone = GlassBadgeTone.ACCENT,
                        )
                    }
                }
                Text(
                    text = "${device.platform} · Last active ${formatLastActive(device.lastActiveMs)}",
                    style = type.caption,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = device.location,
                    style = type.micro,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!currentDevice) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                DeviceTrustStatus(device = device, onVerify = { actions.onVerifyDevice(device) })
                if (onRemove != null) {
                    GlassIconButton(
                        icon = Icons.Rounded.Delete,
                        contentDescription = "Remove ${device.name}",
                        onClick = onRemove,
                        size = sizes.controlSmall,
                        iconSize = sizes.iconSm,
                        tone = SynaIconTone.GLASS,
                    )
                }
            }
        }
    }
}

/**
 * The one trust treatment. Verified is informational and has no click target;
 * unverified has a single explicit action.
 */
@Composable
private fun DeviceTrustStatus(
    device: LinkedDeviceUi,
    onVerify: () -> Unit,
) {
    if (device.verified) {
        GlassBadge(
            text = "Verified",
            tone = GlassBadgeTone.SUCCESS,
            icon = Icons.Rounded.Verified,
        )
    } else {
        GlassButton(
            text = "Verify",
            onClick = onVerify,
            variant = SynaButtonVariant.GHOST,
            size = SynaButtonSize.SMALL,
        )
    }
}

/**
 * Coarse last-active text. [DateUtils] supplies the locale-aware relative form
 * so this screen never hardcodes "Today"/"Yesterday" in English.
 */
fun formatLastActive(lastActiveMs: Long, nowMs: Long = System.currentTimeMillis()): String =
    DateUtils.getRelativeTimeSpanString(
        lastActiveMs,
        nowMs,
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
