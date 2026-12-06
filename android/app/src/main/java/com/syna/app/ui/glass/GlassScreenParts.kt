package com.syna.app.ui.glass

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.isReducedMotion
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun GlassTypingDots(
    modifier: Modifier = Modifier,
    tint: Color = LocalGlassColors.current.inkSecondary,
) {
    if (isReducedMotion()) {
        Canvas(modifier = modifier.size(width = 26.dp, height = 14.dp)) {
            drawTypingDots(0.55f, tint)
        }
    } else {
        val transition = rememberInfiniteTransition(label = "typing")
        val phase by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1_350, easing = LinearEasing),
            ),
            label = "typing-phase",
        )
        Canvas(modifier = modifier.size(width = 26.dp, height = 14.dp)) {
            drawTypingDots(phase, tint)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTypingDots(
    phase: Float,
    tint: Color,
) {
    val radius = 2.3.dp.toPx()
    val gap = size.width / 4f
    repeat(3) { index ->
        val wave = ((sin(phase * 2.0 * PI - index * 0.9) + 1.0) / 2.0).toFloat()
        drawCircle(
            color = tint.copy(alpha = 0.240f + wave * 0.68f),
            radius = radius + wave * 0.45.dp.toPx(),
            center = Offset(
                gap * (index + 1),
                size.height * 0.5f + sin(phase * 2.0 * PI - index * 0.9).toFloat() * 1.1.dp.toPx(),
            ),
        )
    }
}

/**
 * A typing hint that stays content, not chrome: a solid incoming-colour bubble
 * with the sender's name. No glass and no extra avatar dot.
 */
@Composable
fun GlassTypingRow(
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .background(colors.bubbleIncoming, RoundedCornerShape(16.dp))
                .border(0.5.dp, colors.bubbleIncomingEdge, RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassTypingDots(tint = colors.bubbleIncomingInk.copy(alpha = 0.62f))
            Text(
                text = label,
                style = LocalGlassType.current.caption,
                color = colors.bubbleIncomingMeta,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
