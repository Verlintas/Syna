package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.drawAccentFill
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A switch with a track that fills with the active accent and a knob that
 * swells under the finger. There is no Material Switch anywhere in this tree.
 * The 48dp touch target is independent of the 48×29 visual track.
 */
@Composable
fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    interactive: Boolean = true,
    dimWhenDisabled: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val accentFill = LocalSynaAccentFill.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val press = rememberSynaPressState(
        enabled = enabled,
        pressHaptic = false,
        releaseHaptic = false,
    )
    val interaction = press.interactionSource
    val progress = animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateSlowMs),
        label = "syna-switch-progress",
    )
    val trackWidth = sizes.switchWidth
    val trackHeight = sizes.switchHeight
    val knob = trackHeight - sizes.switchKnobInset * 2f
    val dimAlpha = if (dimWhenDisabled) synaEnabledAlpha(enabled) else 1f
    val toggleModifier = if (interactive) {
        Modifier.toggleable(
            value = checked,
            onValueChange = { next ->
                if (enabled) haptics.toggle(next)
                onCheckedChange(next)
            },
            enabled = enabled,
            role = Role.Switch,
            interactionSource = interaction,
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = sizes.touchTarget, minHeight = sizes.touchTarget)
            .alpha(dimAlpha)
            .then(toggleModifier)
            .semantics {
                contentDescription?.let { this.contentDescription = it }
                stateDescription = if (checked) "On" else "Off"
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .size(trackWidth, trackHeight)
                .graphicsLayer {
                    val s = press.scale.value
                    scaleX = s
                    scaleY = s
                },
        ) {
            val canvasW = this.size.width
            val canvasH = this.size.height
            val radius = canvasH / 2f
            val trackPath = Path().apply {
                addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        left = 0f,
                        top = 0f,
                        right = canvasW,
                        bottom = canvasH,
                        radiusX = radius,
                        radiusY = radius,
                    ),
                )
            }
            drawPath(trackPath, color = colors.surfaceSunken)
            val on = progress.value.coerceIn(0f, 1f)
            if (on > 0.001f) {
                clipPath(trackPath) {
                    drawAccentFill(accentFill, alpha = on)
                }
            }
            drawPath(
                trackPath,
                color = if (on > 0.5f) {
                    colors.onAccent.copy(alpha = 0.12f)
                } else {
                    colors.hairlineStrong
                },
                style = Stroke(width = sizes.switchTrackStroke.toPx()),
            )
            val inset = (canvasH - knob.toPx()) / 2f
            val travel = canvasW - knob.toPx() - inset * 2f
            val centerX = inset + knob.toPx() / 2f + travel * on
            val swell = 1f + press.glow.value.coerceIn(0f, 1f) * 0.09f
            drawCircle(
                color = lerp(colors.ink, colors.onAccent, on),
                radius = knob.toPx() / 2f * swell,
                center = Offset(centerX, canvasH / 2f),
            )
            drawCircle(
                color = colors.glassShadow.copy(alpha = 0.28f),
                radius = knob.toPx() / 2f * swell,
                center = Offset(centerX, canvasH / 2f),
                style = Stroke(width = sizes.strokeHairline.toPx()),
            )
        }
    }
}

/**
 * A labelled switch row. The label and supporting copy get the flexible width;
 * the switch keeps its 48dp target. At 200% font the copy wraps instead of
 * pushing the switch out of the row.
 */
@Composable
fun GlassSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val haptics = rememberSynaHaptics()
    val fontScale = LocalDensity.current.fontScale
    val shape = RoundedCornerShape(radii.md)
    val press = rememberSynaPressState(
        enabled = enabled,
        pressHaptic = false,
        releaseHaptic = false,
    )
    var focused by remember { mutableStateOf(false) }
    val dimAlpha = synaEnabledAlpha(enabled)
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed && enabled) {
            colors.ink.copy(alpha = 0.035f)
        } else {
            colors.transparent
        },
        animationSpec = tween(SynaMotion.StateMs),
        label = "syna-switch-row-press",
    )
    val toggleModifier = Modifier.toggleable(
        value = checked,
        onValueChange = { next ->
            if (enabled) haptics.toggle(next)
            onCheckedChange(next)
        },
        enabled = enabled,
        role = Role.Switch,
        interactionSource = press.interactionSource,
    )
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val stacked = maxWidth < com.syna.app.ui.next.theme.SynaDimens.sizes.stackBreakpoint && fontScale >= 1.45f
        val labelBlock: @Composable RowScope.() -> Unit = {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = type.label,
                    color = colors.ink,
                )
                if (supporting != null) {
                    Text(
                        text = supporting,
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
        }
        if (stacked) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(dimAlpha)
                    .clip(shape)
                    .background(pressTint)
                    .onFocusChanged { focused = it.isFocused }
                    .then(toggleModifier)
                    .synaFocusRing(visible = focused && enabled, shape = shape)
                    .semantics { contentDescription = label }
                    .padding(horizontal = spacing.lg, vertical = spacing.md),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.md),
                ) {
                    if (leadingIcon != null) {
                        androidx.compose.material3.Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = colors.inkSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    labelBlock()
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = spacing.sm),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassSwitch(
                        checked = checked,
                        onCheckedChange = onCheckedChange,
                        enabled = enabled,
                        interactive = false,
                        dimWhenDisabled = false,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(dimAlpha)
                    .clip(shape)
                    .background(pressTint)
                    .onFocusChanged { focused = it.isFocused }
                    .then(toggleModifier)
                    .synaFocusRing(visible = focused && enabled, shape = shape)
                    .semantics { contentDescription = label }
                    .defaultMinSize(minHeight = 56.dp)
                    .padding(horizontal = spacing.lg, vertical = spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                if (leadingIcon != null) {
                    androidx.compose.material3.Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(19.dp),
                    )
                }
                labelBlock()
                GlassSwitch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    enabled = enabled,
                    interactive = false,
                    dimWhenDisabled = false,
                )
            }
        }
    }
}

/** A compact inline switch used where the label is already rendered. */
@Composable
fun GlassSwitchInline(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    GlassSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
    )
}
