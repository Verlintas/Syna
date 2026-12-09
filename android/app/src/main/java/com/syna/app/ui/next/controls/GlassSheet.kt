package com.syna.app.ui.next.controls

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A bottom sheet built from a full-width Dialog and a solid sheet panel.
 *
 * The scrim is ours, the drag handle is ours, the close control is the glass
 * icon button, and the actions use the new action buttons. There is no
 * Material BottomSheet or sheet action.
 *
 * The dialog is retained for the exit transition: when [visible] turns false the
 * panel fades, slides down and is removed only after the 260ms exit completes.
 * While that happens the whole overlay is non-interactive, so a fading sheet can
 * never swallow a tap meant for the screen underneath.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    actions: (@Composable FlowRowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduced = LocalSynaReducedMotion.current
    val progress = remember { Animatable(0f) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var dragArmed by remember { mutableStateOf(false) }
    val currentVisible by rememberUpdatedState(visible)
    val haptics = rememberSynaHaptics()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 96.dp.toPx() }
    val velocityThresholdPx = with(density) { 800.dp.toPx() }

    LaunchedEffect(visible, reduced) {
        if (visible) {
            dragOffsetPx = 0f
            dragArmed = false
        }
        if (reduced) {
            progress.snapTo(if (visible) 1f else 0f)
            if (!visible) dragOffsetPx = 0f
        } else {
            progress.animateTo(
                targetValue = if (visible) 1f else 0f,
                animationSpec = tween(
                    durationMillis = if (visible) SynaMotion.SheetMs else SynaMotion.StateMs,
                    easing = if (visible) SynaMotion.Standard else SynaMotion.Accelerate,
                ),
            )
            if (!visible) dragOffsetPx = 0f
        }
    }
    if (!visible && progress.value <= 0f) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val shape = RoundedCornerShape(topStart = radii.sheet, topEnd = radii.sheet)
    val contentSizeSpec = tween<androidx.compose.ui.unit.IntSize>(
        durationMillis = if (reduced) 1 else SynaMotion.StateMs,
        easing = SynaMotion.Standard,
    )
    val dragState = rememberDraggableState { delta ->
        if (visible) {
            dragOffsetPx = (dragOffsetPx + delta).coerceAtLeast(0f)
            if (!dragArmed && dragOffsetPx > dismissThresholdPx) {
                dragArmed = true
                haptics.longPress()
            }
        }
    }

    Dialog(
        onDismissRequest = { if (visible) onDismissRequest() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            // Consume back during the exit, but only a visible overlay dismisses.
            dismissOnBackPress = true,
            dismissOnClickOutside = visible,
        ),
    ) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .imePadding(),
        ) {
            val panelMaxHeight = maxHeight * 0.92f
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        colors.scrim.copy(alpha = colors.scrim.alpha * progress.value),
                    )
                    .clickable(
                        indication = null,
                        interactionSource = null,
                        enabled = visible,
                        onClickLabel = "Dismiss sheet",
                        onClick = onDismissRequest,
                    ),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = sizes.sheetMaxWidth)
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = progress.value
                        translationY = with(density) {
                            (48.dp * (1f - progress.value)).toPx()
                        } + dragOffsetPx
                    }
                    .navigationBarsPadding()
                    .clip(shape)
                    .background(colors.sheet)
                    .animateContentSize(contentSizeSpec)
                    .heightIn(max = panelMaxHeight)
                    .padding(bottom = spacing.sm)
                    .semantics { paneTitle = title },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .draggable(
                            state = dragState,
                            orientation = Orientation.Vertical,
                            enabled = visible,
                            onDragStopped = { velocity ->
                                val dismiss = dragOffsetPx > dismissThresholdPx ||
                                    velocity > velocityThresholdPx
                                if (dismiss) {
                                    val startOffset = dragOffsetPx
                                    onDismissRequest()
                                    // A caller may refuse dismissal while it is
                                    // busy. Give recomposition a frame, then snap
                                    // back instead of leaving the panel pulled down.
                                    withFrameNanos { }
                                    withFrameNanos { }
                                    if (currentVisible && dragOffsetPx > 0f) {
                                        haptics.release()
                                        if (reduced) {
                                            dragOffsetPx = 0f
                                        } else {
                                            animate(
                                                initialValue = startOffset,
                                                targetValue = 0f,
                                                animationSpec = tween(
                                                    durationMillis = SynaMotion.StateMs,
                                                    easing = SynaMotion.Standard,
                                                ),
                                            ) { value, _ ->
                                                dragOffsetPx = value
                                            }
                                        }
                                    }
                                } else {
                                    haptics.release()
                                    if (reduced) {
                                        dragOffsetPx = 0f
                                    } else {
                                        animate(
                                            initialValue = dragOffsetPx,
                                            targetValue = 0f,
                                            animationSpec = tween(
                                                durationMillis = SynaMotion.StateMs,
                                                easing = SynaMotion.Standard,
                                            ),
                                        ) { value, _ ->
                                            dragOffsetPx = value
                                        }
                                    }
                                }
                                dragArmed = false
                            },
                        ),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = spacing.sm, bottom = spacing.xs),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(
                                    width = sizes.sheetHandleWidth,
                                    height = sizes.sheetHandleHeight,
                                )
                                .clip(CircleShape)
                                .background(colors.inkTertiary.copy(alpha = 0.45f)),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = spacing.xl, vertical = spacing.sm),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = type.heading,
                                color = colors.ink,
                                modifier = Modifier.semantics { heading() },
                            )
                            if (description != null) {
                                Text(
                                    text = description,
                                    style = type.bodySmall,
                                    color = colors.inkSecondary,
                                    modifier = Modifier.padding(top = spacing.xs),
                                )
                            }
                        }
                        GlassIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Close",
                            onClick = onDismissRequest,
                            size = sizes.controlSmall,
                            iconSize = sizes.iconSm,
                            tone = SynaIconTone.GLASS,
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .animateContentSize(contentSizeSpec)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = spacing.xl, vertical = spacing.sm),
                    content = content,
                )
                if (actions != null) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(contentSizeSpec)
                            .padding(horizontal = spacing.xl, vertical = spacing.md),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        content = actions,
                    )
                }
            }
            if (!visible) {
                // Input shield for the exit window: the panel keeps its last
                // content for the fade but cannot receive taps or focus.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            indication = null,
                            interactionSource = null,
                            onClick = {},
                        )
                        .clearAndSetSemantics {},
                )
            }
        }
    }
}

/**
 * Tone for a centered dialog. A destructive prompt tints its icon with the
 * danger token so a delete confirmation cannot look like an ordinary notice.
 */
enum class GlassDialogTone { NEUTRAL, DANGER }

/**
 * A centered glass dialog. The body scrolls when the window is short; actions
 * wrap onto extra rows instead of overflowing at 200% font.
 *
 * Like [GlassSheet] the dialog stays composed through the exit so dismissal is a
 * 260ms fade/scale instead of a one-frame pop.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    tone: GlassDialogTone = GlassDialogTone.NEUTRAL,
    actions: (@Composable FlowRowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val reduced = LocalSynaReducedMotion.current
    val progress = remember { Animatable(0f) }
    LaunchedEffect(visible, reduced) {
        if (reduced) {
            progress.snapTo(if (visible) 1f else 0f)
        } else {
            progress.animateTo(
                targetValue = if (visible) 1f else 0f,
                animationSpec = tween(
                    durationMillis = SynaMotion.StateMs,
                    easing = if (visible) SynaMotion.Standard else SynaMotion.Accelerate,
                ),
            )
        }
    }
    if (!visible && progress.value <= 0f) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val shape = RoundedCornerShape(radii.xl)
    val contentSizeSpec = tween<androidx.compose.ui.unit.IntSize>(
        durationMillis = if (reduced) 1 else SynaMotion.StateMs,
        easing = SynaMotion.Standard,
    )

    Dialog(
        onDismissRequest = { if (visible) onDismissRequest() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            // Consume back during the exit, but only a visible overlay dismisses.
            dismissOnBackPress = true,
            dismissOnClickOutside = visible,
        ),
    ) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .imePadding(),
        ) {
            val panelMaxHeight = maxHeight * 0.88f
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        colors.scrim.copy(alpha = colors.scrim.alpha * progress.value),
                    )
                    .clickable(
                        indication = null,
                        interactionSource = null,
                        enabled = visible,
                        onClickLabel = "Dismiss dialog",
                        onClick = onDismissRequest,
                    ),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = sizes.dialogMaxWidth)
                    .fillMaxWidth(0.92f)
                    .graphicsLayer {
                        alpha = progress.value
                        scaleX = 0.96f + 0.04f * progress.value
                        scaleY = 0.96f + 0.04f * progress.value
                    }
                    .clip(shape)
                    .background(colors.sheet)
                    .animateContentSize(contentSizeSpec)
                    .heightIn(max = panelMaxHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(spacing.xl)
                    .semantics { paneTitle = title },
            ) {
                if (icon != null) {
                    val destructive = tone == GlassDialogTone.DANGER
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .size(sizes.circularProgressSize)
                            .clip(CircleShape)
                            .background(
                                if (destructive) {
                                    colors.danger.copy(alpha = if (colors.isDark) 0.20f else 0.12f)
                                } else {
                                    colors.accentSoft
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.material3.Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (destructive) colors.danger else colors.accent,
                            modifier = Modifier.size(sizes.iconMd),
                        )
                    }
                    androidx.compose.foundation.layout.Spacer(Modifier.height(spacing.md))
                }
                Text(
                    text = title,
                    style = type.heading,
                    color = colors.ink,
                    modifier = Modifier.semantics { heading() },
                )
                if (body != null) {
                    Text(
                        text = body,
                        style = type.body,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(top = spacing.sm),
                    )
                }
                if (content != null) {
                    Column(modifier = Modifier.padding(top = spacing.md)) {
                        content()
                    }
                }
                if (actions != null) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(contentSizeSpec)
                            .padding(top = spacing.xl),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        content = actions,
                    )
                }
            }
            if (!visible) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            indication = null,
                            interactionSource = null,
                            onClick = {},
                        )
                        .clearAndSetSemantics {},
                )
            }
        }
    }
}
