package com.syna.app.ui.glass

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * A light, quick haptic for taps. Send and primary actions use a heavier
 * confirm tick. These are view-level haptics, so no vibration permission is
 * required.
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
 * Spring press feedback shared by tappable controls. It scales at draw time so
 * translucent glass does not need an extra offscreen layer.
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

/**
 * Neutral circular action. Header controls are deliberately not glass: only
 * the floating navigation, composer, search, relay status and sheet use the
 * optical material.
 */
@Composable
fun NeutralIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 40.dp,
    iconSize: androidx.compose.ui.unit.Dp = 19.dp,
    tint: Color = LocalGlassColors.current.inkSecondary,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = LocalGlassColors.current
    val interaction = remember { MutableInteractionSource() }
    val haptic = rememberGlassHaptic()
    Box(
        modifier = modifier
            .size(size)
            .glassPress(interaction)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(CircleShape)
            .background(if (selected) colors.surfaceRaised else colors.surface.copy(alpha = 0.72f))
            .border(1.dp, colors.hairline, CircleShape)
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
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

/** Solid coral primary action, used sparingly (sheet confirmation). */
@Composable
fun AccentButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val colors = LocalGlassColors.current
    val interaction = remember { MutableInteractionSource() }
    val haptic = rememberGlassHaptic()
    Row(
        modifier = modifier
            .glassPress(interaction, pressedScale = 0.965f)
            .alpha(if (enabled) 1f else 0.45f)
            .heightIn(min = 52.dp)
            .clip(CircleShape)
            .background(colors.accent)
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
            .padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.onAccent,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = text,
            style = LocalGlassType.current.button,
            color = colors.onAccent,
            modifier = Modifier.padding(start = if (icon == null) 0.dp else 8.dp),
        )
    }
}

/** Sun/moon control; always sits in the top-right of every preview screen. */
@Composable
fun GlassThemeToggle(
    dark: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NeutralIconButton(
        icon = if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
        contentDescription = if (dark) "Switch to light mode" else "Switch to dark mode",
        onClick = onToggle,
        modifier = modifier,
        tint = LocalGlassColors.current.inkSecondary,
    )
}
