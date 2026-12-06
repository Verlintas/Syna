package com.syna.app.ui.glass

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.isReducedMotion
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun GlassEyebrow(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = LocalGlassType.current.overline,
        color = LocalGlassColors.current.inkTertiary,
        modifier = modifier,
    )
}

@Composable
fun GlassSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text.uppercase(),
        style = LocalGlassType.current.overline,
        color = LocalGlassColors.current.inkTertiary,
        modifier = modifier.padding(start = 4.dp, top = 10.dp, bottom = 5.dp),
    )
}

@Composable
fun GlassUnreadBadge(
    count: Int,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
            .clip(CircleShape)
            .background(colors.accent)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (count > 9) "9+" else count.toString(),
            style = LocalGlassType.current.bubbleMeta,
            color = colors.onAccent,
        )
    }
}

@Composable
fun GlassPresenceDot(
    modifier: Modifier = Modifier,
    color: Color = LocalGlassColors.current.accent,
) {
    Canvas(modifier = modifier.size(6.dp)) {
        drawCircle(color = color.copy(alpha = 0.18f), radius = size.minDimension * 0.95f)
        drawCircle(color = color, radius = size.minDimension * 0.40f)
    }
}

@Composable
fun GlassSettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showChevron: Boolean = true,
) {
    val colors = LocalGlassColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = rememberGlassHaptic()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glassPress(interaction, pressedScale = 0.990f)
            .clip(RoundedCornerShape(16.dp))
            .background(if (pressed) colors.ink.copy(alpha = 0.045f) else Color.Transparent)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptic.tap()
                    onClick()
                },
            )
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(colors.surfaceRaised)
                .border(1.dp, colors.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = LocalGlassType.current.title,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = LocalGlassType.current.callout,
                color = colors.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (showChevron) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
fun GlassTypingDots(
    modifier: Modifier = Modifier,
    tint: Color = LocalGlassColors.current.inkSecondary,
) {
    val reducedMotion = isReducedMotion()
    if (reducedMotion) {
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
            color = tint.copy(alpha = 0.280f + wave * 0.62f),
            radius = radius + wave * 0.4.dp.toPx(),
            center = Offset(gap * (index + 1), size.height * 0.5f),
        )
    }
}

@Composable
fun GlassTypingRow(
    label: String,
    modifier: Modifier = Modifier,
    initials: String = "",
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
        if (initials.isNotBlank()) {
            GlassAvatar(
                initials = initials,
                size = 26.dp,
            )
        }
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(colors.bubbleIncoming)
                .border(1.dp, colors.hairline, RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassTypingDots(tint = colors.inkSecondary)
            Text(
                text = label,
                style = LocalGlassType.current.caption,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SecurityCaption(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = colors.inkTertiary,
            modifier = Modifier.size(11.dp),
        )
        Text(
            text = text,
            style = LocalGlassType.current.caption,
            color = colors.inkSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
