package com.syna.app.ui.next.screens.media

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassLinearProgress
import com.syna.app.ui.next.controls.GlassMenu
import com.syna.app.ui.next.controls.GlassMenuItem
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.media.rememberAttachmentImage
import com.syna.app.ui.next.screens.chat.PhotoArtwork
import com.syna.app.ui.next.screens.chat.mimeLabel
import com.syna.app.ui.next.state.chat.MediaItemKind
import com.syna.app.ui.next.state.chat.MediaItemUi
import com.syna.app.ui.next.state.chat.MediaTransferState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import com.syna.app.ui.next.state.chat.MediaTransferUi
import com.syna.app.ui.next.state.chat.MediaViewerActions
import com.syna.app.ui.next.state.chat.MediaViewerUiState
import com.syna.app.ui.next.state.chat.formatDateTime
import com.syna.app.ui.next.state.chat.formatDuration
import com.syna.app.ui.next.state.chat.formatFileSize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * The media viewer.
 *
 * Photos can be zoomed and panned; videos and files share the same chrome but
 * show their own centre content. The footer is the only place that owns transfer
 * state, so a download cannot be "finished" in one place and still running in
 * another. It grows with text and wraps its actions at 320dp/200%.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaViewerScreen(
    state: MediaViewerUiState,
    actions: MediaViewerActions = MediaViewerActions(),
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    var menuOpen by remember { mutableStateOf(false) }
    val haptics = rememberSynaHaptics()
    val pagerState = rememberPagerState(
        initialPage = state.initialPage,
        pageCount = { state.items.size.coerceAtLeast(1) },
    )
    LaunchedEffect(pagerState.currentPage) {
        if (state.items.isNotEmpty()) actions.onPageChange(pagerState.currentPage)
    }
    LaunchedEffect(pagerState) {
        var previous = pagerState.settledPage
        snapshotFlow { pagerState.settledPage }.collect { settled ->
            if (settled != previous) {
                previous = settled
                haptics.selectionTick()
            }
        }
    }
    val current = state.items.getOrNull(pagerState.currentPage)
    val transfer = current?.let(state::transferFor)
    SynaScaffold(
        modifier = modifier,
        header = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.canvas.copy(alpha = 0.94f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.sm, vertical = spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        onClick = actions.onBack,
                        size = sizes.touchTarget,
                        iconSize = sizes.iconLg,
                        tone = SynaIconTone.GLASS,
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = spacing.xs),
                    ) {
                        Text(
                            text = current?.title ?: state.title,
                            style = type.title,
                            color = colors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (state.items.isEmpty()) {
                                "No media"
                            } else {
                                "${pagerState.currentPage + 1} of ${state.items.size} · " +
                                    (current?.let { mimeLabel(it.mime) } ?: state.title)
                            },
                            style = type.caption,
                            color = colors.inkSecondary,
                            maxLines = 1,
                        )
                    }
                    if (current != null) {
                        GlassIconButton(
                            icon = if (state.isFavorite(current)) {
                                Icons.Rounded.Favorite
                            } else {
                                Icons.Rounded.FavoriteBorder
                            },
                            contentDescription = if (state.isFavorite(current)) {
                                "Remove from favourites"
                            } else {
                                "Add to favourites"
                            },
                            onClick = { actions.onToggleFavorite(current) },
                            size = sizes.controlSmall,
                            iconSize = sizes.iconSm,
                            tone = SynaIconTone.GLASS,
                            selected = state.isFavorite(current),
                        )
                        GlassMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            items = buildList {
                                if (state.canShare) {
                                    add(
                                        GlassMenuItem(
                                            label = "Share",
                                            icon = Icons.Rounded.Share,
                                            onClick = {
                                                menuOpen = false
                                                actions.onShare(current)
                                            },
                                        ),
                                    )
                                }
                                add(
                                    GlassMenuItem(
                                        label = "Save to device",
                                        icon = Icons.Rounded.SaveAlt,
                                        enabled = transfer?.canSave == true,
                                        onClick = {
                                            menuOpen = false
                                            actions.onSave(current)
                                        },
                                    ),
                                )
                                if (state.canDelete) {
                                    add(
                                        GlassMenuItem(
                                            label = "Delete",
                                            icon = Icons.Rounded.Delete,
                                            destructive = true,
                                            onClick = {
                                                menuOpen = false
                                                actions.onDelete(current)
                                            },
                                        ),
                                    )
                                }
                            },
                            anchor = {
                                GlassIconButton(
                                    icon = Icons.Rounded.MoreHoriz,
                                    contentDescription = "More media actions",
                                    onClick = { menuOpen = true },
                                    size = sizes.controlSmall,
                                    iconSize = sizes.iconMd,
                                    tone = SynaIconTone.GLASS,
                                )
                            },
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(sizes.strokeHairline)
                        .background(colors.hairline),
                )
            }
        },
        bottomBar = {
            if (current != null && transfer != null) {
                MediaFooter(
                    item = current,
                    transfer = transfer,
                    favorite = state.isFavorite(current),
                    actions = actions,
                )
            }
        },
    ) { contentModifier ->
        Box(
            modifier = contentModifier
                .fillMaxSize()
                .background(colors.surfaceSunken),
            contentAlignment = Alignment.Center,
        ) {
            when {
                state.loading -> MediaLoadingState()
                state.isEmpty -> MediaEmptyState(onBack = actions.onBack)
                state.error != null -> MediaErrorState(
                    message = state.error,
                    onBack = actions.onBack,
                )

                else -> {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        pageSpacing = spacing.xs,
                    ) { page ->
                        val item = state.items[page]
                        when (item.kind) {
                            MediaItemKind.PHOTO -> ZoomablePhoto(item = item)
                            MediaItemKind.VIDEO -> VideoPage(item = item)
                            MediaItemKind.FILE -> FilePage(item = item)
                        }
                    }
                    if (state.items.size > 1) {
                        GlassBadge(
                            text = "${pagerState.currentPage + 1} / ${state.items.size}",
                            tone = GlassBadgeTone.NEUTRAL,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = spacing.md),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomablePhoto(
    item: MediaItemUi,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val press = rememberSynaPressState(enabled = true, pressHaptic = false)
    val pressScale by animateFloatAsState(
        targetValue = if (press.pressed) 0.992f else 1f,
        animationSpec = if (reduced) snap() else tween(SynaMotion.PressMs),
        label = "media-photo-press",
    )
    val scope = rememberCoroutineScope()
    var scale by remember(item.id) { mutableFloatStateOf(1f) }
    var offset by remember(item.id) { mutableStateOf(Offset.Zero) }
    var zoomJob by remember(item.id) { mutableStateOf<Job?>(null) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        zoomJob?.cancel()
        scale = (scale * zoomChange).coerceIn(1f, 4f)
        offset = if (scale <= 1f) {
            Offset.Zero
        } else {
            offset + panChange
        }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clipToBounds()
            .transformable(transformState)
            .pointerInput(item.id) {
                detectTapGestures(
                    onPress = { pressPosition ->
                        val interaction = PressInteraction.Press(pressPosition)
                        press.interactionSource.emit(interaction)
                        val released = tryAwaitRelease()
                        press.interactionSource.emit(
                            if (released) {
                                PressInteraction.Release(interaction)
                            } else {
                                PressInteraction.Cancel(interaction)
                            },
                        )
                    },
                    onDoubleTap = {
                        haptics.tap()
                        zoomJob?.cancel()
                        val target = if (scale > 1.01f) 1f else 2.4f
                        if (reduced) {
                            scale = target
                            if (target <= 1.01f) offset = Offset.Zero
                        } else {
                            zoomJob = scope.launch {
                                animate(
                                    initialValue = scale,
                                    targetValue = target,
                                    animationSpec = spring(
                                        dampingRatio = 0.86f,
                                        stiffness = 360f,
                                    ),
                                ) { value, _ ->
                                    scale = value
                                }
                                if (target <= 1.01f) offset = Offset.Zero
                            }
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = rememberAttachmentImage(item.blobId, item.serverId)
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
        } else {
            PhotoArtwork(
                seed = item.seed,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
        }
        Text(
            text = if (scale > 1.01f) "Double-tap to fit" else "Double-tap to zoom",
            style = LocalSynaTypography.current.micro,
            color = colors.ink.copy(alpha = 0.55f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(LocalSynaSpacing.current.md),
        )
    }
}

@Composable
private fun VideoPage(
    item: MediaItemUi,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(spacing.md),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
                .clip(RoundedCornerShape(LocalSynaRadii.current.lg)),
            contentAlignment = Alignment.Center,
        ) {
            PhotoArtwork(seed = item.seed, modifier = Modifier.fillMaxSize())
            // No video player is wired here. The artwork is a static placeholder,
            // so there is no play control that could only toggle a local boolean.
            Column(
                modifier = Modifier
                    .padding(spacing.md)
                    .clip(RoundedCornerShape(LocalSynaRadii.current.md))
                    .background(colors.surface.copy(alpha = 0.94f))
                    .padding(horizontal = spacing.md, vertical = spacing.sm),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Video preview unavailable",
                    style = type.label,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = if (item.availableLocally) {
                        "Open it from the footer to play it in your system viewer."
                    } else {
                        "Download it from the footer to play it in your system viewer."
                    },
                    style = type.caption,
                    color = colors.inkSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            GlassBadge(
                text = item.durationMs?.let(::formatDuration) ?: "Video",
                tone = GlassBadgeTone.NEUTRAL,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(spacing.xs),
            )
        }
    }
}

@Composable
private fun FilePage(
    item: MediaItemUi,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(RoundedCornerShape(radii.lg))
                .background(colors.surface)
                .padding(spacing.md),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(sizes.iconLg),
            )
        }
        Text(
            text = item.title,
            style = type.title,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.md),
        )
        Text(
            text = "${formatFileSize(item.bytes)} · ${mimeLabel(item.mime)}",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.xs),
        )
        Text(
            text = "This file is opened by the device's own viewer. Syna never renders " +
                "document contents in the chat process.",
            style = type.caption,
            color = colors.inkTertiary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .widthIn(max = 320.dp)
                .padding(top = spacing.md),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaFooter(
    item: MediaItemUi,
    transfer: MediaTransferUi,
    favorite: Boolean,
    actions: MediaViewerActions,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.sheet)
            .padding(horizontal = spacing.lg, vertical = spacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${item.senderName} · ${formatDateTime(item.timestampMs)}",
                    style = type.caption,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${formatFileSize(item.bytes)} · ${mimeLabel(item.mime)}",
                    style = type.micro,
                    color = colors.inkTertiary,
                    maxLines = 1,
                )
            }
            GlassBadge(
                text = when (transfer.state) {
                    MediaTransferState.READY -> "On device"
                    MediaTransferState.IDLE -> "Remote"
                    MediaTransferState.DOWNLOADING -> "Downloading"
                    MediaTransferState.SAVING -> "Saving"
                    MediaTransferState.SAVED -> "Saved"
                    MediaTransferState.FAILED -> "Failed"
                },
                tone = when (transfer.state) {
                    MediaTransferState.FAILED -> GlassBadgeTone.DANGER
                    MediaTransferState.SAVED, MediaTransferState.READY -> GlassBadgeTone.SUCCESS
                    else -> GlassBadgeTone.NEUTRAL
                },
            )
        }
        if (transfer.busy) {
            GlassLinearProgress(
                progress = transfer.progress.takeIf { it > 0f },
                modifier = Modifier.padding(top = spacing.xs),
                contentDescription = "Transfer progress",
            )
        }
        if (transfer.message != null) {
            Text(
                text = transfer.message,
                style = type.caption,
                color = if (transfer.isError) colors.danger else colors.inkSecondary,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            when (transfer.state) {
                MediaTransferState.IDLE -> GlassButton(
                    text = "Download",
                    onClick = { actions.onDownload(item) },
                    variant = SynaButtonVariant.PRIMARY,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.Download,
                )

                MediaTransferState.DOWNLOADING, MediaTransferState.SAVING -> GlassButton(
                    text = if (transfer.state == MediaTransferState.SAVING) "Saving…" else "Downloading…",
                    onClick = {},
                    enabled = false,
                    variant = SynaButtonVariant.SECONDARY,
                    size = SynaButtonSize.SMALL,
                )

                MediaTransferState.FAILED -> GlassButton(
                    text = "Try again",
                    onClick = { actions.onRetry(item) },
                    variant = SynaButtonVariant.DANGER,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.Refresh,
                )

                MediaTransferState.READY, MediaTransferState.SAVED -> {
                    GlassButton(
                        text = "Open",
                        onClick = { actions.onOpen(item) },
                        variant = SynaButtonVariant.PRIMARY,
                        size = SynaButtonSize.SMALL,
                        leadingIcon = Icons.Rounded.OpenInNew,
                    )
                    if (transfer.canSave) {
                        GlassButton(
                            text = if (transfer.state == MediaTransferState.SAVED) "Saved" else "Save",
                            onClick = { actions.onSave(item) },
                            variant = SynaButtonVariant.SECONDARY,
                            size = SynaButtonSize.SMALL,
                            leadingIcon = Icons.Rounded.SaveAlt,
                            enabled = transfer.state != MediaTransferState.SAVED,
                        )
                    }
                }
            }
            GlassIconButton(
                icon = if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = if (favorite) "Remove from favourites" else "Add to favourites",
                onClick = { actions.onToggleFavorite(item) },
                size = sizes.controlSmall,
                iconSize = sizes.iconSm,
                tone = SynaIconTone.GLASS,
                selected = favorite,
            )
            GlassIconButton(
                icon = Icons.Rounded.Share,
                contentDescription = "Share ${item.title}",
                onClick = { actions.onShare(item) },
                size = sizes.controlSmall,
                iconSize = sizes.iconSm,
                tone = SynaIconTone.GLASS,
            )
        }
    }
}

@Composable
fun MediaLoadingState(modifier: Modifier = Modifier) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(LocalSynaSpacing.current.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        GlassLinearProgress(
            progress = null,
            modifier = Modifier.widthIn(max = 180.dp),
            contentDescription = "Loading media",
        )
        Text(
            text = "Opening media…",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = LocalSynaSpacing.current.sm),
        )
    }
}

@Composable
fun MediaEmptyState(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(sizes.avatarXl)
                .clip(CircleShape)
                .background(colors.surface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(sizes.iconLg),
            )
        }
        Text(
            text = "No media here",
            style = type.heading,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.md),
        )
        Text(
            text = "Photos, videos and files shared in this conversation will appear here.",
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.xs),
        )
        GlassButton(
            text = "Back to conversation",
            onClick = onBack,
            variant = SynaButtonVariant.SECONDARY,
            size = SynaButtonSize.SMALL,
            modifier = Modifier.padding(top = spacing.lg),
        )
    }
}

@Composable
fun MediaErrorState(
    message: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(sizes.avatarXl)
                .clip(CircleShape)
                .background(colors.danger.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                tint = colors.danger,
                modifier = Modifier.size(sizes.iconLg),
            )
        }
        Text(
            text = "Media unavailable",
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
            text = "Back to conversation",
            onClick = onBack,
            variant = SynaButtonVariant.SECONDARY,
            size = SynaButtonSize.SMALL,
            modifier = Modifier.padding(top = spacing.lg),
        )
    }
}
