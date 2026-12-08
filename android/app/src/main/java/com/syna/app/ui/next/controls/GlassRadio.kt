package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
 * A radio with a filled accent ring and a swelling dot. The target is 48dp;
 * the mark is 23dp. Selection animation is a draw-phase state read.
 */
@Composable
fun GlassRadio(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    interactive: Boolean = true,
    dimWhenDisabled: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val haptics = rememberSynaHaptics()
    val press = rememberSynaPressState(
        enabled = enabled,
        pressHaptic = false,
        releaseHaptic = false,
    )
    val dimAlpha = if (dimWhenDisabled) synaEnabledAlpha(enabled) else 1f
    val selectModifier = if (interactive) {
        Modifier.selectable(
            selected = selected,
            onClick = {
                if (enabled) {
                    if (selected) haptics.tap() else haptics.toggle(true)
                }
                onClick()
            },
            enabled = enabled,
            role = Role.RadioButton,
            interactionSource = press.interactionSource,
        )
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = sizes.touchTarget, minHeight = sizes.touchTarget)
            .alpha(dimAlpha)
            .then(selectModifier)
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
            },
        contentAlignment = Alignment.Center,
    ) {
        GlassRadioIndicator(
            selected = selected,
            modifier = Modifier.synaPress(press),
            enabled = enabled,
        )
    }
}

/** The non-interactive mark, for use inside a row that owns the selection. */
@Composable
fun GlassRadioIndicator(
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val progress = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs, easing = SynaMotion.Emphasized),
        label = "syna-radio-indicator-progress",
    )
    Canvas(modifier = modifier.size(sizes.radio)) {
        val amount = progress.value.coerceIn(0f, 1f)
        val radius = this.size.minDimension / 2f
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val outline = when {
            !enabled -> colors.inkTertiary.copy(alpha = 0.4f)
            amount > 0.4f -> colors.accent
            else -> colors.hairlineStrong
        }
        if (amount > 0.001f) {
            drawCircle(color = colors.accent.copy(alpha = 0.18f * amount), radius = radius)
        }
        drawCircle(
            color = outline,
            radius = radius,
            style = Stroke(width = sizes.strokeRim.toPx()),
        )
        if (amount > 0.02f) {
            drawCircle(
                color = colors.accent,
                radius = radius * 0.54f * amount,
                center = center,
            )
        }
    }
}

/** A labelled radio row. */
@Composable
fun GlassRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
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
        label = "syna-radio-row-press",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(dimAlpha)
            .clip(shape)
            .background(pressTint)
            .onFocusChanged { focused = it.isFocused }
            .selectable(
                selected = selected,
                onClick = {
                    if (enabled) {
                        if (selected) haptics.tap() else haptics.toggle(true)
                    }
                    onClick()
                },
                enabled = enabled,
                role = Role.RadioButton,
                interactionSource = press.interactionSource,
            )
            .synaFocusRing(visible = focused && enabled, shape = shape)
            .semantics { contentDescription = label }
            .defaultMinSize(minHeight = 52.dp)
            .padding(horizontal = spacing.lg, vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        GlassRadio(
            selected = selected,
            onClick = onClick,
            enabled = enabled,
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

/**
 * A group that wraps instead of overflowing. It is not a Material RadioGroup:
 * selection is application state, passed in and out explicitly.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> GlassRadioGroup(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(LocalSynaSpacing.current.sm),
        verticalArrangement = Arrangement.spacedBy(LocalSynaSpacing.current.xs),
    ) {
        val haptics = rememberSynaHaptics()
        val radii = LocalSynaRadii.current
        options.forEachIndexed { index, option ->
            val isSelected = option == selected
            val press = rememberSynaPressState(
                enabled = true,
                pressHaptic = false,
                releaseHaptic = false,
            )
            var focused by remember { mutableStateOf(false) }
            val shape = RoundedCornerShape(radii.xs)
            val pressTint by animateColorAsState(
                targetValue = if (press.pressed) {
                    LocalSynaColors.current.ink.copy(alpha = 0.035f)
                } else {
                    LocalSynaColors.current.transparent
                },
                animationSpec = tween(SynaMotion.StateMs),
                label = "syna-radio-group-press-$index",
            )
            Row(
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(shape)
                    .background(pressTint)
                    .synaPress(press)
                    .onFocusChanged { focused = it.isFocused }
                    .selectable(
                        selected = isSelected,
                        onClick = {
                            if (isSelected) haptics.tap() else haptics.toggle(true)
                            onSelect(option)
                        },
                        role = Role.RadioButton,
                        interactionSource = press.interactionSource,
                    )
                    .synaFocusRing(visible = focused, shape = shape)
                    .padding(end = LocalSynaSpacing.current.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassRadioIndicator(selected = isSelected)
                Text(
                    text = label(option),
                    style = LocalSynaTypography.current.label,
                    color = LocalSynaColors.current.ink,
                    modifier = Modifier.padding(start = LocalSynaSpacing.current.sm),
                )
            }
        }
    }
}
