package com.syna.app.ui.glass

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A light, quick haptic for taps. Button sends use a heavier confirm tick.
 * These are view-level haptics, so no vibration permission is required.
 */
@Composable
fun rememberGlassHaptic(): GlassHaptic {
    val view = LocalView.current
    return remember(view) { GlassHaptic(view) }
}

class GlassHaptic internal constructor(private val view: View) {
    fun tap() {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    fun confirm() {
        val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(feedback)
    }
}

/**
 * Spring press feedback shared by every tappable glass element. The spring is
 * intentionally under-damped on the way down and calm on release, which gives
 * the surface a little liquid weight.
 */
@Composable
fun Modifier.glassPress(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.955f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) GlassMotion.Press else GlassMotion.Release,
        label = "glass-press",
    )
    return this.drawWithContent {
        if (scale == 1f) {
            drawContent()
        } else {
            scale(scaleX = scale, scaleY = scale, pivot = center) {
                this@drawWithContent.drawContent()
            }
        }
    }
}

/** Circular glass action button, used in headers, the composer and nav. */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    iconSize: Dp = 20.dp,
    tint: Color = LocalGlassColors.current.coral,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = LocalGlassColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = rememberGlassHaptic()
    val illumination by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = GlassMotion.Press,
        label = "icon-illumination",
    )
    Box(
        modifier = modifier
            .size(size)
            .glassPress(interaction)
            .alpha(if (enabled) 1f else 0.45f),
    ) {
        GlassSurface(
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            tint = tint,
            secondaryTint = colors.cyan,
            intensity = if (selected) 1.25f else 0.9f,
            elevated = true,
        ) {}
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = {
                        haptic.tap()
                        onClick()
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.22f * illumination),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (selected) colors.ink else colors.inkSecondary,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/** Primary (luminous) or secondary (neutral glass) action pill. */
@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    prominent: Boolean = true,
    enabled: Boolean = true,
    fillWidth: Boolean = false,
) {
    val colors = LocalGlassColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = rememberGlassHaptic()
    val illumination by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = GlassMotion.Press,
        label = "button-illumination",
    )
    val containerModifier = modifier
        .glassPress(interaction, pressedScale = 0.965f)
        .alpha(if (enabled) 1f else 0.5f)

    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = {
                        haptic.confirm()
                        onClick()
                    },
                )
                .heightIn(min = 52.dp)
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalArrangement = if (fillWidth) {
                Arrangement.Center
            } else {
                Arrangement.spacedBy(9.dp)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (prominent) colors.onLuminous else colors.ink,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = text,
                style = LocalGlassType.current.button,
                color = if (prominent) colors.onLuminous else colors.ink,
            )
        }
    }

    if (prominent) {
        LuminousGlassSurface(
            modifier = containerModifier,
            shape = CircleShape,
        ) {
            content()
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.16f * illumination),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
        }
    } else {
        GlassSurface(
            modifier = containerModifier,
            shape = CircleShape,
            tint = colors.cyan,
        ) {
            content()
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.16f * illumination),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
        }
    }
}

/** Sun/moon control; always sits in the top-right of every preview screen. */
@Composable
fun GlassThemeToggle(
    dark: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    GlassIconButton(
        icon = if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
        contentDescription = if (dark) "Switch to light mode" else "Switch to dark mode",
        onClick = onToggle,
        modifier = modifier,
        tint = if (dark) colors.peach else colors.violet,
    )
}
