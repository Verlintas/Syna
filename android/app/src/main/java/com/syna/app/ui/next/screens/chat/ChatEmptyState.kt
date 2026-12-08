package com.syna.app.ui.next.screens.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VoiceChat
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.state.chat.ChatEmptyKind
import com.syna.app.ui.next.state.chat.ChatEmptyUi
import com.syna.app.ui.next.state.chat.ChatSearchHit
import com.syna.app.ui.next.state.chat.MessageKind
import com.syna.app.ui.next.state.chat.formatDateTime
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * Empty and search states for a conversation.
 *
 * The art is drawn from the active palette, so changing the accent changes the
 * empty state too; no illustration is a static baked asset.
 */
@Composable
fun ChatEmptyState(
    empty: ChatEmptyUi,
    modifier: Modifier = Modifier,
    onAction: () -> Unit = {},
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            EmptyConversationArtwork(kind = empty.kind)
            Spacer(Modifier.height(spacing.xl))
            Text(
                text = empty.title,
                style = type.heading,
                color = colors.ink,
                textAlign = TextAlign.Center,
            )
            Text(
                text = empty.body,
                style = type.body,
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(max = 340.dp)
                    .padding(top = spacing.sm),
            )
            if (empty.actionLabel != null) {
                GlassButton(
                    text = empty.actionLabel,
                    onClick = onAction,
                    variant = SynaButtonVariant.SECONDARY,
                    size = SynaButtonSize.MEDIUM,
                    leadingIcon = Icons.AutoMirrored.Rounded.Chat,
                    modifier = Modifier
                        .padding(top = spacing.xl)
                        .widthIn(min = 160.dp),
                )
            }
            RowOfPrivacyNotes(
                modifier = Modifier.padding(top = spacing.xxl),
            )
        }
    }
}

@Composable
private fun RowOfPrivacyNotes(modifier: Modifier = Modifier) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val sizes = LocalSynaSizes.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = colors.inkTertiary,
            modifier = Modifier.size(sizes.iconXs),
        )
        Text(
            text = "End-to-end encrypted · only you two hold the keys",
            style = type.caption,
            color = colors.inkTertiary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(start = spacing.xs),
        )
    }
}

@Composable
private fun EmptyConversationArtwork(
    kind: ChatEmptyKind,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val icon = when (kind) {
        ChatEmptyKind.NEW_CONVERSATION -> Icons.AutoMirrored.Rounded.Chat
        ChatEmptyKind.SEARCH_EMPTY -> Icons.Rounded.Search
        ChatEmptyKind.LOAD_FAILED -> Icons.Rounded.ErrorOutline
        ChatEmptyKind.READ_ONLY -> Icons.Rounded.Lock
    }
    Box(
        modifier = modifier.size(sizes.avatarXl + 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stops = colors.accentStops.ifEmpty { listOf(colors.accent) }
            repeat(3) { ring ->
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            stops[ring % stops.size].copy(alpha = 0.20f),
                            colors.transparent,
                        ),
                        center = center,
                        radius = size.minDimension * 0.5f,
                    ),
                    radius = size.minDimension * (0.48f - ring * 0.12f),
                )
            }
            drawCircle(
                color = colors.hairlineStrong,
                radius = size.minDimension * 0.44f,
                style = Stroke(width = sizes.strokeHairline.toPx()),
            )
            drawArc(
                brush = Brush.sweepGradient(stops),
                startAngle = 205f,
                sweepAngle = 130f,
                useCenter = false,
                topLeft = Offset(size.width * 0.16f, size.height * 0.16f),
                size = Size(size.width * 0.68f, size.height * 0.68f),
                style = Stroke(width = sizes.strokeRim.toPx()),
            )
        }
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(sizes.iconLg),
        )
    }
}

/** Search results replace the timeline but keep the search header mounted. */
@Composable
fun ChatSearchResults(
    hits: List<ChatSearchHit>,
    query: String,
    onSelect: (ChatSearchHit) -> Unit,
    modifier: Modifier = Modifier,
    onClear: () -> Unit = {},
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    if (query.isBlank()) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(LocalSynaSizes.current.iconLg),
            )
            Text(
                text = "Search this conversation",
                style = type.heading,
                color = colors.ink,
                modifier = Modifier.padding(top = spacing.sm),
            )
            Text(
                text = "Find text, file names, captions and voice transcripts.",
                style = type.body,
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
        return
    }
    if (hits.isEmpty()) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(LocalSynaSizes.current.avatarXl)
                    .clip(CircleShape)
                    .background(colors.surfaceRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = colors.inkTertiary,
                    modifier = Modifier.size(LocalSynaSizes.current.iconLg),
                )
            }
            Text(
                text = "No messages found",
                style = type.heading,
                color = colors.ink,
                modifier = Modifier.padding(top = spacing.md),
            )
            Text(
                text = "Nothing in this conversation matches “$query”.",
                style = type.body,
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = spacing.xs),
            )
            GlassButton(
                text = "Clear search",
                onClick = onClear,
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.SMALL,
                modifier = Modifier.padding(top = spacing.lg),
            )
        }
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = spacing.md,
            end = spacing.md,
            top = spacing.xs,
            bottom = spacing.xl,
        ),
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        items(items = hits, key = { it.messageId }) { hit ->
            GlassListRow(
                title = hit.senderName,
                subtitle = hit.snippet,
                onClick = { onSelect(hit) },
                leading = {
                    Box(
                        modifier = Modifier
                            .size(LocalSynaSizes.current.listIconDisc)
                            .clip(RoundedCornerShape(radii.sm))
                            .background(colors.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when (hit.kind) {
                                MessageKind.VOICE -> Icons.Rounded.VoiceChat
                                MessageKind.IMAGE, MessageKind.MEDIA -> Icons.Rounded.Image
                                else -> Icons.AutoMirrored.Rounded.Chat
                            },
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(LocalSynaSizes.current.listIcon),
                        )
                    }
                },
                trailing = {
                    Text(
                        text = formatDateTime(hit.timestampMs),
                        style = type.micro,
                        color = colors.inkTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

/** Failure state for a timeline load, with a retry action that never lies. */
@Composable
fun ChatLoadFailure(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(LocalSynaSizes.current.avatarXl)
                .clip(CircleShape)
                .background(colors.danger.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = colors.danger,
                modifier = Modifier.size(LocalSynaSizes.current.iconLg),
            )
        }
        Text(
            text = "Conversation unavailable",
            style = type.heading,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.md),
        )
        Text(
            text = message,
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.xs),
        )
        GlassButton(
            text = "Try again",
            onClick = onRetry,
            variant = SynaButtonVariant.SECONDARY,
            size = SynaButtonSize.SMALL,
            modifier = Modifier.padding(top = spacing.lg),
        )
    }
}
