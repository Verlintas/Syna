package com.syna.app.ui.next.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.media.rememberAvatarImage
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.state.chat.WallpaperStyle
import com.syna.app.ui.next.state.chat.WallpaperUi
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * Chat wallpaper. The swatches are drawn from theme tokens, never from a
 * bundled image, so switching accent changes the tint of every non-neutral
 * wallpaper as well. The pattern is static; there is no parallax while scrolling.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WallpaperSettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val wallpaper = state.wallpaper
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Chat background",
        description = "A quiet backdrop behind every conversation. Patterns stay still.",
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 190.dp)
                .clip(RoundedCornerShape(LocalSynaRadii.current.lg))
                .background(colors.canvas),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                WallpaperBackground(
                    wallpaper = wallpaper,
                    modifier = Modifier.fillMaxSize(),
                )
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(spacing.md),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(210.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.bubbleIncoming)
                            .padding(spacing.sm),
                    ) {
                        Text(
                            text = "The background never competes with a message.",
                            style = type.bodySmall,
                            color = colors.bubbleIncomingInk,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = spacing.xs),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(170.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.bubbleOutgoing)
                                .padding(spacing.sm),
                        ) {
                            Text(
                                text = "Read receipts stay readable.",
                                style = type.bodySmall,
                                color = colors.bubbleOutgoingInk,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(spacing.md))
        Text(
            text = "Pattern",
            style = type.label,
            color = colors.ink,
        )
        // Same adaptive rule as the canvas swatches: derive the tile width from
        // the sheet instead of pinning 96dp, which clipped the selected border
        // and label at 320dp/200%.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
        ) {
            val fontScale = LocalDensity.current.fontScale
            val columns = if (fontScale >= 1.45f || maxWidth < 300.dp) 2 else 3
            val gap = spacing.xs
            val itemWidth = ((maxWidth - gap * (columns - 1)) / columns)
                .coerceAtLeast(LocalSynaSizes.current.touchTarget * 1.5f)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
                maxItemsInEachRow = columns,
            ) {
                // CUSTOM has no picker or persistence path yet, so it is not offered.
                // Legacy custom paths still render in WallpaperBackground above.
                WallpaperStyle.entries
                    .filterNot { it == WallpaperStyle.CUSTOM }
                    .forEach { style ->
                        WallpaperChoice(
                            style = style,
                            selected = wallpaper.style == style,
                            intensity = wallpaper.intensity,
                            width = itemWidth,
                            onClick = {
                                actions.onWallpaperChange(wallpaper.copy(style = style))
                            },
                        )
                    }
            }
        }
        Spacer(Modifier.height(spacing.md))
        if (!wallpaper.isNone) {
            GlassButton(
                text = "Remove background",
                onClick = { actions.onWallpaperChange(WallpaperUi()) },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                modifier = Modifier.padding(top = spacing.xs),
            )
        } else {
            Row(
                modifier = Modifier.padding(top = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Wallpaper,
                    contentDescription = null,
                    tint = colors.inkTertiary,
                    modifier = Modifier.size(LocalSynaSizes.current.iconXs),
                )
                Text(
                    text = "No pattern: the pure canvas shows through.",
                    style = type.caption,
                    color = colors.inkTertiary,
                    modifier = Modifier.padding(start = spacing.xs),
                )
            }
        }
    }
}

@Composable
private fun WallpaperChoice(
    style: WallpaperStyle,
    selected: Boolean,
    intensity: Float,
    width: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.sm)
    val haptics = rememberSynaHaptics()
    val press = rememberSynaPressState(
        enabled = true,
        pressHaptic = false,
        releaseHaptic = false,
    )
    var focused by remember { mutableStateOf(false) }
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 2.dp else 0.8.dp,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "wallpaper-choice-border-width",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) colors.accent else colors.hairline,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "wallpaper-choice-border-color",
    )
    Column(
        modifier = Modifier
            .width(width)
            .clip(shape)
            .synaPress(press)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClickLabel = "Use ${style.label} background",
                onClick = {
                    if (!selected) haptics.toggle(true)
                    onClick()
                },
            )
            .synaFocusRing(visible = focused, shape = shape)
            .semantics { this.selected = selected }
            .padding(spacing.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .clip(RoundedCornerShape(radii.xs))
                .border(
                    width = borderWidth,
                    color = borderColor,
                    shape = RoundedCornerShape(radii.xs),
                ),
        ) {
            WallpaperBackground(
                wallpaper = WallpaperUi(style, intensity, seed = style.ordinal),
                modifier = Modifier.fillMaxSize(),
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = selected,
                enter = fadeIn(tween(if (reduced) 1 else SynaMotion.StateMs)) +
                    scaleIn(
                        initialScale = 0.8f,
                        animationSpec = tween(if (reduced) 1 else SynaMotion.StateMs),
                    ),
                exit = fadeOut(tween(if (reduced) 1 else SynaMotion.StateMs)) +
                    scaleOut(
                        targetScale = 0.8f,
                        animationSpec = tween(if (reduced) 1 else SynaMotion.StateMs),
                    ),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = colors.onAccent,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Text(
            text = style.label,
            style = type.micro,
            color = if (selected) colors.ink else colors.inkSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * The shared wallpaper paint. It is also used by the chat preview so the sheet
 * cannot show a pattern the actual conversation will not render.
 */
@Composable
fun WallpaperBackground(
    wallpaper: WallpaperUi,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    if (wallpaper.style == WallpaperStyle.NONE) {
        Box(modifier = modifier.background(colors.canvas))
        return
    }
    val customImage = rememberAvatarImage(
        wallpaper.path.takeIf { wallpaper.style == WallpaperStyle.CUSTOM },
        maxPx = 2048,
    )
    if (customImage != null) {
        Image(
            bitmap = customImage,
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = modifier,
        )
        return
    }
    val stops = colors.accentStops.ifEmpty { listOf(colors.accent) }
    val canvas by animateColorAsState(
        targetValue = colors.canvas,
        animationSpec = tween(SynaMotion.ScreenMs),
        label = "syna-wallpaper-canvas",
    )
    Canvas(modifier = modifier) {
        drawRect(color = canvas)
        val intensity = wallpaper.intensity.coerceIn(0.1f, 1f)
        val warm = colors.warning
        val cool = colors.onlineEnd
        val sage = colors.success
        val primary = when (wallpaper.style) {
            WallpaperStyle.WARM -> warm
            WallpaperStyle.COOL -> cool
            WallpaperStyle.SAGE -> sage
            WallpaperStyle.MIDNIGHT -> stops.getOrElse(1) { colors.accent }
            WallpaperStyle.CUSTOM -> stops.first()
            WallpaperStyle.NONE -> colors.accent
        }
        val secondary = when (wallpaper.style) {
            WallpaperStyle.WARM -> stops.getOrElse(4) { colors.accent }
            WallpaperStyle.COOL -> stops.first()
            WallpaperStyle.SAGE -> colors.onlineStart
            WallpaperStyle.MIDNIGHT -> cool
            WallpaperStyle.CUSTOM -> stops.getOrElse(2) { colors.onlineEnd }
            WallpaperStyle.NONE -> colors.onlineEnd
        }
        val radius = size.maxDimension * 0.55f
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    primary.copy(alpha = 0.22f * intensity),
                    colors.transparent,
                ),
                center = Offset(size.width * 0.18f, size.height * 0.16f),
                radius = radius,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    secondary.copy(alpha = 0.16f * intensity),
                    colors.transparent,
                ),
                center = Offset(size.width * 0.86f, size.height * 0.84f),
                radius = radius * 0.9f,
            ),
        )
        if (wallpaper.style != WallpaperStyle.MIDNIGHT) {
            val step = 28f
            var x = step / 2f
            while (x < size.width) {
                var y = step / 2f
                while (y < size.height) {
                    drawCircle(
                        color = colors.ink.copy(alpha = 0.035f * intensity),
                        radius = 1.1f,
                        center = Offset(x, y),
                    )
                    y += step
                }
                x += step
            }
        }
    }
}
