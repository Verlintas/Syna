package com.syna.app.ui.next.controls

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
    if (!visible) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val scrimAlpha by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(if (reduced) 1 else SynaMotion.SheetMs),
        label = "syna-sheet-scrim",
    )
    val panelProgress by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(if (reduced) 1 else SynaMotion.SheetMs),
        label = "syna-sheet-panel",
    )
    val density = LocalDensity.current
    val shape = RoundedCornerShape(topStart = radii.sheet, topEnd = radii.sheet)

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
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
                    .background(colors.scrim.copy(alpha = colors.scrim.alpha * scrimAlpha))
                    .clickable(
                        indication = null,
                        interactionSource = null,
                        onClick = onDismissRequest,
                    ),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = sizes.sheetMaxWidth)
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = panelProgress
                        translationY = with(density) {
                            (48.dp * (1f - panelProgress)).toPx()
                        }
                    }
                    .navigationBarsPadding()
                    .clip(shape)
                    .background(colors.sheet)
                    .heightIn(max = panelMaxHeight)
                    .padding(bottom = spacing.sm),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = spacing.sm, bottom = spacing.xs),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = sizes.sheetHandleWidth, height = sizes.sheetHandleHeight)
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = spacing.xl, vertical = spacing.sm),
                    content = content,
                )
                if (actions != null) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = spacing.xl, vertical = spacing.md),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        content = actions,
                    )
                }
            }
        }
    }
}

/**
 * A centered glass dialog. The body scrolls when the window is short; actions
 * wrap onto extra rows instead of overflowing at 200% font.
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
    actions: (@Composable FlowRowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    if (!visible) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val scrimAlpha by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(if (reduced) 1 else SynaMotion.StateSlowMs),
        label = "syna-dialog-scrim",
    )
    val panelProgress by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(if (reduced) 1 else SynaMotion.RevealMs),
        label = "syna-dialog-panel",
    )
    val shape = RoundedCornerShape(radii.xl)

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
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
                    .background(colors.scrim.copy(alpha = colors.scrim.alpha * scrimAlpha))
                    .clickable(
                        indication = null,
                        interactionSource = null,
                        onClick = onDismissRequest,
                    ),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = sizes.dialogMaxWidth)
                    .fillMaxWidth(0.92f)
                    .graphicsLayer {
                        alpha = panelProgress
                        scaleX = 0.96f + 0.04f * panelProgress
                        scaleY = 0.96f + 0.04f * panelProgress
                    }
                    .clip(shape)
                    .background(colors.sheet)
                    .heightIn(max = panelMaxHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(spacing.xl),
            ) {
                if (icon != null) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .size(sizes.circularProgressSize)
                            .clip(CircleShape)
                            .background(colors.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.material3.Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(sizes.iconMd),
                        )
                    }
                    androidx.compose.foundation.layout.Spacer(Modifier.height(spacing.md))
                }
                Text(
                    text = title,
                    style = type.heading,
                    color = colors.ink,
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
                            .padding(top = spacing.xl),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        content = actions,
                    )
                }
            }
        }
    }
}
