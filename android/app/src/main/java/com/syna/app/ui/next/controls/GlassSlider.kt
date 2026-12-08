package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion
import kotlin.math.roundToInt

/**
 * A continuous or stepped slider built on pointer input. The track is a plain
 * rounded bar; the active portion uses the active accent. The thumb has a
 * 48dp touch target even though its visual size is 20dp.
 */
@Composable
fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    contentDescription: String? = null,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val accentBrush = LocalSynaAccentBrush.current
    val haptics = rememberSynaHaptics()
    val press = rememberSynaPressState(
        enabled = enabled,
        pressHaptic = false,
        releaseHaptic = false,
    )
    val dimAlpha = synaEnabledAlpha(enabled)
    var widthPx by remember { mutableFloatStateOf(1f) }
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val normalized = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    fun valueForX(x: Float): Float {
        val fraction = (x / widthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        var raw = valueRange.start + fraction * span
        if (steps > 0) {
            val stepCount = steps + 1
            val step = span / stepCount
            raw = valueRange.start + ((raw - valueRange.start) / step).roundToInt() * step
        }
        return raw.coerceIn(valueRange.start, valueRange.endInclusive)
    }

    fun stepIndexOf(candidate: Float): Int = if (steps <= 0) {
        0
    } else {
        (((candidate - valueRange.start) / span) * (steps + 1)).roundToInt()
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .alpha(dimAlpha)
            .defaultMinSize(minHeight = sizes.touchTarget)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(enabled, valueRange, steps, widthPx) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pressInteraction = PressInteraction.Press(down.position)
                    press.interactionSource.tryEmit(pressInteraction)
                    var completed = false
                    try {
                        val downValue = valueForX(down.position.x)
                        var lastTickValue = downValue
                        haptics.selectionTick()
                        onValueChange(downValue)
                        down.consume()
                        var event = awaitPointerEvent()
                        while (event.changes.any { it.pressed }) {
                            val change = event.changes.firstOrNull { it.pressed }
                            if (change != null) {
                                val next = valueForX(change.position.x)
                                if (steps > 0 && stepIndexOf(next) != stepIndexOf(lastTickValue)) {
                                    haptics.selectionTick()
                                    lastTickValue = next
                                }
                                onValueChange(next)
                                change.consume()
                            }
                            event = awaitPointerEvent()
                        }
                        completed = true
                    } finally {
                        if (completed) {
                            press.interactionSource.tryEmit(
                                PressInteraction.Release(pressInteraction),
                            )
                            haptics.confirm()
                            onValueChangeFinished?.invoke()
                        } else {
                            press.interactionSource.tryEmit(
                                PressInteraction.Cancel(pressInteraction),
                            )
                        }
                    }
                }
            }
            .semantics {
                contentDescription?.let { this.contentDescription = it }
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = value.coerceIn(valueRange.start, valueRange.endInclusive),
                    range = valueRange,
                    steps = steps,
                )
                setProgress { target ->
                    if (enabled) {
                        onValueChange(target.coerceIn(valueRange.start, valueRange.endInclusive))
                        onValueChangeFinished?.invoke()
                        true
                    } else {
                        false
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(sizes.touchTarget)
                .padding(horizontal = sizes.sliderThumb / 2f),
        ) {
            val trackHeight = sizes.sliderTrack.toPx()
            val top = (this.size.height - trackHeight) / 2f
            val thumbRadius = sizes.sliderThumb.toPx() / 2f
            val usable = (this.size.width - thumbRadius * 2f).coerceAtLeast(1f)
            val thumbX = thumbRadius + usable * normalized
            val trackStart = 0f
            val trackEnd = this.size.width
            val canvasSize = this.size
            val trackRadius = trackHeight / 2f
            drawRoundRect(
                color = colors.surfaceSunken,
                topLeft = Offset(trackStart, top),
                size = Size(trackEnd - trackStart, trackHeight),
                cornerRadius = CornerRadius(trackRadius),
            )
            val activeRight = thumbX.coerceAtLeast(trackStart + trackHeight)
            val activePath = Path().apply {
                addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        left = trackStart,
                        top = top,
                        right = activeRight,
                        bottom = top + trackHeight,
                        radiusX = trackRadius,
                        radiusY = trackRadius,
                    ),
                )
            }
            clipPath(activePath) {
                drawRect(
                    brush = accentBrush,
                    topLeft = Offset(0f, 0f),
                    size = canvasSize,
                )
            }
            if (steps > 0) {
                val stepCount = steps + 1
                for (index in 0..stepCount) {
                    val x = trackStart + (trackEnd - trackStart) * (index.toFloat() / stepCount)
                    drawCircle(
                        color = colors.inkTertiary.copy(alpha = 0.55f),
                        radius = 1.2.dp.toPx(),
                        center = Offset(x, this.size.height / 2f),
                    )
                }
            }
            // The swell is driven by the press glow, which itself settles over
            // SynaMotion.PressMs (release fades over GlintMs) and snaps under
            // reduced motion. No separate snap threshold.
            val swell = 1f + press.glow.value.coerceIn(0f, 1f) * 0.16f
            drawCircle(
                color = colors.glassShadow.copy(alpha = 0.20f),
                radius = thumbRadius * swell + 1.5.dp.toPx(),
                center = Offset(thumbX, this.size.height / 2f),
            )
            drawCircle(
                color = colors.surfaceRaised,
                radius = thumbRadius * swell,
                center = Offset(thumbX, this.size.height / 2f),
            )
            drawCircle(
                color = colors.accent,
                radius = thumbRadius * swell,
                center = Offset(thumbX, this.size.height / 2f),
                style = Stroke(width = sizes.strokeStrong.toPx()),
            )
            drawCircle(
                color = colors.accent,
                radius = sizes.strokeRim.toPx() * 2f,
                center = Offset(thumbX, this.size.height / 2f),
            )
        }
    }
}

/** A labelled slider with a live numeric value on the right. */
@Composable
fun GlassSliderRow(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueText: String? = null,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val type = LocalSynaTypography.current
    val labelColor by animateColorAsState(
        targetValue = if (enabled) colors.ink else colors.inkTertiary,
        animationSpec = tween(SynaMotion.StateMs),
        label = "syna-slider-label-color",
    )
    val valueColor by animateColorAsState(
        targetValue = if (enabled) colors.inkSecondary else colors.inkTertiary.copy(alpha = 0.7f),
        animationSpec = tween(SynaMotion.StateMs),
        label = "syna-slider-value-color",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg, vertical = spacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = type.label,
                color = labelColor,
                modifier = Modifier.weight(1f),
            )
            if (valueText != null) {
                Text(
                    text = valueText,
                    style = type.mono,
                    color = valueColor,
                    modifier = Modifier.padding(start = spacing.sm),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
        ) {
            GlassSlider(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                valueRange = valueRange,
                steps = steps,
                onValueChangeFinished = onValueChangeFinished,
                contentDescription = label,
            )
        }
    }
}
