package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Storage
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassLinearProgress
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.state.chat.StorageUsageUi
import com.syna.app.ui.next.state.chat.formatFileSize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * Storage is reported in four categories that match the repository's own
 * boundaries. Clearing cache never touches messages or keys; that distinction is
 * repeated at the confirmation step.
 */
@Composable
fun StorageSettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val storage = state.storage
    var clearOpen by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) clearOpen = false
    }
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Storage",
        description = "What this device stores for messages, media and files.",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = formatFileSize(storage.totalBytes),
                    style = type.display,
                    color = colors.ink,
                )
                Text(
                    text = "${storage.attachmentCount} attachments on this device",
                    style = type.caption,
                    color = colors.inkSecondary,
                )
            }
            GlassBadgeStorage()
        }
        Spacer(Modifier.height(spacing.md))
        if (storage.totalBytes > 0L) {
            StorageBar(
                storage = storage,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp),
            )
            Spacer(Modifier.height(spacing.md))
            StorageLegend(storage = storage)
        } else {
            Text(
                text = "Nothing cached yet. Media you open will appear here.",
                style = type.body,
                color = colors.inkSecondary,
                modifier = Modifier.padding(vertical = spacing.lg),
            )
        }
        Spacer(Modifier.height(spacing.md))
        GlassListRow(
            title = "Android app storage",
            subtitle = "Open the system app info page for this build",
            onClick = actions.onManageStorage,
            leading = {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier
                        .padding(horizontal = spacing.xs)
                        .size(sizes.listIcon),
                )
            },
        )
        GlassListRow(
            title = "Clear cache",
            subtitle = "Preview images and temporary files · ${formatFileSize(storage.cacheBytes)}",
            onClick = { if (storage.cacheBytes > 0L) clearOpen = true },
            enabled = storage.cacheBytes > 0L && !state.storageAction.clearing,
            leading = {
                Icon(
                    imageVector = Icons.Rounded.CleaningServices,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier
                        .padding(horizontal = spacing.xs)
                        .size(sizes.listIcon),
                )
            },
        )
        if (state.storageAction.clearing) {
            Column(modifier = Modifier.padding(top = spacing.xs)) {
                GlassLinearProgress(
                    progress = state.storageAction.progress.takeIf { it > 0f },
                    contentDescription = "Clearing cache",
                )
                Text(
                    text = state.storageAction.message ?: "Clearing temporary files…",
                    style = type.caption,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(top = spacing.xs),
                )
            }
        } else if (state.storageAction.message != null) {
            Text(
                text = state.storageAction.message,
                style = type.caption,
                color = colors.success,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
        Text(
            text = "Messages, media and keys are never deleted by clearing the cache. " +
                "Use Reset local data to remove the account from this device.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }

    GlassDialog(
        visible = visible && clearOpen,
        onDismissRequest = { clearOpen = false },
        title = "Clear the cache?",
        body = "Temporary previews, downloaded media thumbnails and logs are removed. " +
            "Your messages, attachments and encryption keys stay intact.",
        icon = Icons.Rounded.Delete,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { clearOpen = false },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Clear cache",
                onClick = {
                    clearOpen = false
                    actions.onClearCache()
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
}

@Composable
private fun GlassBadgeStorage() {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(LocalSynaRadii.current.pill))
            .background(colors.surfaceRaised)
            .padding(horizontal = spacing.sm, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Storage,
            contentDescription = null,
            tint = colors.inkSecondary,
            modifier = Modifier.size(LocalSynaSizes.current.badgeIcon),
        )
        Text(
            text = "Local",
            style = type.caption,
            color = colors.inkSecondary,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
private fun StorageBar(
    storage: StorageUsageUi,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val segments = listOf(
        storage.messagesBytes to colors.success,
        storage.mediaBytes to colors.accent,
        storage.filesBytes to colors.warning,
        storage.cacheBytes to colors.inkTertiary,
    )
    Canvas(modifier = modifier) {
        val radius = size.height / 2f
        drawRoundRect(
            color = colors.surfaceSunken,
            cornerRadius = CornerRadius(radius),
        )
        var left = 0f
        segments.forEach { (value, color) ->
            val width = size.width * storage.fraction(value)
            if (width > 0f) {
                drawRect(
                    color = color,
                    topLeft = Offset(left, 0f),
                    size = Size(width, size.height),
                )
                left += width
            }
        }
        drawRoundRect(
            color = colors.transparent,
            cornerRadius = CornerRadius(radius),
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = sizes.strokeHairline.toPx(),
            ),
        )
    }
}

@Composable
private fun StorageLegend(
    storage: StorageUsageUi,
) {
    val colors = LocalSynaColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        LegendRow("Messages and metadata", storage.messagesBytes, storage.messageFraction, colors.success)
        LegendRow("Media", storage.mediaBytes, storage.mediaFraction, colors.accent)
        LegendRow("Files", storage.filesBytes, storage.filesFraction, colors.warning)
        LegendRow("Cache", storage.cacheBytes, storage.cacheFraction, colors.inkTertiary)
    }
}

@Composable
private fun LegendRow(
    label: String,
    bytes: Long,
    fraction: Float,
    color: Color,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.xs),
        )
        Text(
            text = "${(fraction * 100).toInt()}%",
            style = type.micro,
            color = colors.inkTertiary,
            modifier = Modifier.padding(end = spacing.sm),
        )
        Text(
            text = formatFileSize(bytes),
            style = type.mono,
            color = colors.ink,
        )
    }
}
