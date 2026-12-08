package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.drawAccentFill
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A checkbox with an animated tick. The tick is a draw-only path: the state
 * object is read inside the Canvas, not during composition. The box is 23dp,
 * the target is 48dp.
 */
@Composable
fun GlassCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    indeterminate: Boolean = false,
    contentDescription: String? = null,
    interactive: Boolean = true,
    dimWhenDisabled: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val radii = LocalSynaRadii.current
    val accentFill = LocalSynaAccentFill.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val press = rememberSynaPressState(
        enabled = enabled,
        pressHaptic = false,
        releaseHaptic = false,
    )
    val progress = animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs, easing = SynaMotion.Emphasized),
        label = "syna-checkbox-progress",
    )
    val state = when {
        indeterminate -> "Mixed"
        checked -> "Checked"
        else -> "Not checked"
    }
    val dimAlpha = if (dimWhenDisabled) synaEnabledAlpha(enabled) else 1f
    val toggleModifier = if (interactive) {
        Modifier.toggleable(
            value = checked,
            onValueChange = { next ->
                if (enabled) haptics.toggle(next)
                onCheckedChange(next)
            },
            enabled = enabled,
            role = Role.Checkbox,
            interactionSource = press.interactionSource,
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = sizes.touchTarget, minHeight = sizes.touchTarget)
            .alpha(dimAlpha)
            .then(toggleModifier)
            .drawBehind {
                val g = press.glow.value.coerceIn(0f, 1f)
                if (g > 0.01f) {
                    drawCircle(
                        color = colors.accent.copy(alpha = 0.14f * g),
                        radius = size.minDimension * 0.40f,
                    )
                }
            }
            .semantics {
                contentDescription?.let { this.contentDescription = it }
                stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .size(sizes.checkbox)
                .synaPress(press),
        ) {
            val box = this.size
            val shape = Path().apply {
                addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        left = 0f,
                        top = 0f,
                        right = box.width,
                        bottom = box.height,
                        radiusX = radii.xs.toPx(),
                        radiusY = radii.xs.toPx(),
                    ),
                )
            }
            val amount = progress.value.coerceIn(0f, 1f)
            if (indeterminate) {
                drawRoundRect(
                    color = colors.accent,
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(radii.xs.toPx()),
                    size = box,
                )
                drawLine(
                    color = colors.onAccent,
                    start = Offset(box.width * 0.26f, box.height * 0.5f),
                    end = Offset(box.width * 0.74f, box.height * 0.5f),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            } else {
                if (amount > 0.002f) {
                    clipPath(shape) {
                        drawAccentFill(accentFill, alpha = amount)
                    }
                }
                drawRoundRect(
                    color = if (amount > 0.5f) colors.onAccent.copy(alpha = 0.18f) else colors.hairlineStrong,
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(radii.xs.toPx()),
                    size = box,
                    style = Stroke(width = sizes.strokeRim.toPx()),
                )
                val p0 = Offset(box.width * 0.24f, box.height * 0.53f)
                val p1 = Offset(box.width * 0.43f, box.height * 0.72f)
                val p2 = Offset(box.width * 0.78f, box.height * 0.30f)
                if (amount > 0.05f) {
                    val first = (amount / 0.52f).coerceIn(0f, 1f)
                    drawLine(
                        color = colors.onAccent,
                        start = p0,
                        end = Offset(
                            p0.x + (p1.x - p0.x) * first,
                            p0.y + (p1.y - p0.y) * first,
                        ),
                        strokeWidth = sizes.strokeStrong.toPx(),
                        cap = StrokeCap.Round,
                    )
                    if (amount > 0.52f) {
                        val second = ((amount - 0.52f) / 0.48f).coerceIn(0f, 1f)
                        drawLine(
                            color = colors.onAccent,
                            start = p1,
                            end = Offset(
                                p1.x + (p2.x - p1.x) * second,
                                p1.y + (p2.y - p1.y) * second,
                            ),
                            strokeWidth = sizes.strokeStrong.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
        }
    }
}

/** A labelled checkbox row with the same responsive contract as switch rows. */
@Composable
fun GlassCheckboxRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    indeterminate: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val haptics = rememberSynaHaptics()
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
        label = "syna-checkbox-row-press",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(dimAlpha)
            .clip(shape)
            .background(pressTint)
            .onFocusChanged { focused = it.isFocused }
            .toggleable(
                value = checked,
                onValueChange = { next ->
                    if (enabled) haptics.toggle(next)
                    onCheckedChange(next)
                },
                enabled = enabled,
                role = Role.Checkbox,
                interactionSource = press.interactionSource,
            )
            .synaFocusRing(visible = focused && enabled, shape = shape)
            .semantics { contentDescription = label }
            .defaultMinSize(minHeight = 52.dp)
            .padding(horizontal = spacing.lg, vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        GlassCheckbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            indeterminate = indeterminate,
            interactive = false,
            dimWhenDisabled = false,
        )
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
}
