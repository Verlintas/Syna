package com.syna.app.ui.next.controls

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.drawAccentFill
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A linear progress bar. A null [progress] is indeterminate; the moving segment
 * is a draw-only phase and freezes under reduced motion. The determinate fill is
 * clipped from the same rounded path so it cannot grow square corners.
 */
@Composable
fun GlassLinearProgress(
    progress: Float?,
    modifier: Modifier = Modifier,
    height: Dp = LocalSynaSizes.current.progressHeight,
    contentDescription: String? = null,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val accentFill = LocalSynaAccentFill.current
    val accentBrush = LocalSynaAccentBrush.current
    val reduced = LocalSynaReducedMotion.current
    val phase: State<Float> = if (progress == null && !reduced) {
        val transition = rememberInfiniteTransition(label = "syna-linear-progress")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(SynaMotion.ProgressMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "syna-linear-progress-phase",
        )
    } else {
        remember { androidx.compose.runtime.mutableFloatStateOf(0.42f) }
    }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .semantics {
                contentDescription?.let { this.contentDescription = it }
                progressBarRangeInfo = if (progress != null) {
                    ProgressBarRangeInfo(
                        current = progress.coerceIn(0f, 1f),
                        range = 0f..1f,
                    )
                } else {
                    ProgressBarRangeInfo.Indeterminate
                }
            },
    ) {
        val canvasWidth = this.size.width
        val canvasHeight = this.size.height
        val radius = canvasHeight / 2f
        drawRoundRect(
            color = colors.surfaceSunken,
            topLeft = Offset.Zero,
            size = this.size,
            cornerRadius = CornerRadius(radius),
        )
        if (progress != null) {
            val fraction = progress.coerceIn(0f, 1f)
            if (fraction > 0f) {
                val activeWidth = (canvasWidth * fraction).coerceAtLeast(canvasHeight)
                val path = Path().apply {
                    addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            left = 0f,
                            top = 0f,
                            right = activeWidth,
                            bottom = canvasHeight,
                            radiusX = radius,
                            radiusY = radius,
                        ),
                    )
                }
                clipPath(path) {
                    if (accentFill != null) {
                        drawAccentFill(accentFill)
                    } else {
                        drawRect(brush = accentBrush)
                    }
                }
            }
        } else {
            val travel = canvasWidth * 1.45f
            val segment = canvasWidth * 0.32f
            val start = -segment + travel * phase.value
            val left = start.coerceAtLeast(-segment)
            val right = (start + segment).coerceAtMost(canvasWidth + segment)
            if (right > left) {
                val clipLeft = left.coerceAtLeast(0f)
                val clipRight = right.coerceAtMost(canvasWidth)
                if (clipRight > clipLeft) {
                    val path = Path().apply {
                        addRoundRect(
                            androidx.compose.ui.geometry.RoundRect(
                                left = clipLeft,
                                top = 0f,
                                right = clipRight,
                                bottom = canvasHeight,
                                radiusX = radius,
                                radiusY = radius,
                            ),
                        )
                    }
                    clipPath(path) {
                        if (accentFill != null) {
                            drawAccentFill(accentFill)
                        } else {
                            drawRect(brush = accentBrush)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A circular progress mark. Indeterminate rotation is draw-only and freezes
 * when reduced motion is on.
 */
@Composable
fun GlassCircularProgress(
    progress: Float?,
    modifier: Modifier = Modifier,
    size: Dp = LocalSynaSizes.current.circularProgressSize,
    strokeWidth: Dp = LocalSynaSizes.current.circularProgressStroke,
    contentDescription: String? = null,
) {
    val colors = LocalSynaColors.current
    val accentBrush = LocalSynaAccentBrush.current
    val accentFill = LocalSynaAccentFill.current
    val reduced = LocalSynaReducedMotion.current
    val angle: State<Float> = if (progress == null && !reduced) {
        val transition = rememberInfiniteTransition(label = "syna-circular-progress")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(SynaMotion.LoadingMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "syna-circular-progress-angle",
        )
    } else {
        remember { androidx.compose.runtime.mutableFloatStateOf(-90f) }
    }
    Canvas(
        modifier = modifier
            .size(size)
            .semantics {
                contentDescription?.let { this.contentDescription = it }
                progressBarRangeInfo = if (progress != null) {
                    ProgressBarRangeInfo(
                        current = progress.coerceIn(0f, 1f),
                        range = 0f..1f,
                    )
                } else {
                    ProgressBarRangeInfo.Indeterminate
                }
            },
    ) {
        val inset = strokeWidth.toPx() / 2f
        val arcSize = Size(
            (this.size.width - inset * 2f).coerceAtLeast(1f),
            (this.size.height - inset * 2f).coerceAtLeast(1f),
        )
        drawArc(
            color = colors.surfaceSunken,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = strokeWidth.toPx()),
        )
        val determinate = progress
        if (determinate != null) {
            val sweep = 360f * determinate.coerceIn(0f, 1f)
            if (sweep > 0f) {
                drawArc(
                    brush = accentBrush,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(
                        width = strokeWidth.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    ),
                )
            }
        } else {
            drawArc(
                brush = accentBrush,
                startAngle = angle.value,
                sweepAngle = 92f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(
                    width = strokeWidth.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                ),
            )
        }
    }
}

/** A labelled determinate progress row. */
@Composable
fun GlassProgressRow(
    label: String,
    progress: Float,
    modifier: Modifier = Modifier,
    valueText: String? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = label,
                style = type.label,
                color = colors.ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText ?: "${(progress.coerceIn(0f, 1f) * 100).toInt()}%",
                style = type.mono,
                color = colors.inkSecondary,
                modifier = Modifier.padding(start = spacing.sm),
            )
        }
        Box(modifier = Modifier.padding(top = spacing.xs)) {
            GlassLinearProgress(progress = progress, contentDescription = label)
        }
    }
}
