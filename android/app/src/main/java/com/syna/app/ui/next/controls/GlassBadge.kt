package com.syna.app.ui.next.controls

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.SynaOverlayStyle
import com.syna.app.ui.next.glass.synaReveal
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

enum class GlassBadgeTone {
    NEUTRAL,
    ACCENT,
    DANGER,
    SUCCESS,
    WARNING,
}

/**
 * A small, non-interactive status badge. The accent tone is a closed gradient.
 * Gold/blue identity badges may carry the one permitted ambient effect: a very
 * slow, low-contrast sheen. It is a surface highlight, never a pulse, and it is
 * disabled under reduced motion.
 */
@Composable
fun GlassBadge(
    text: String,
    modifier: Modifier = Modifier,
    tone: GlassBadgeTone = GlassBadgeTone.NEUTRAL,
    icon: ImageVector? = null,
    ambientSheen: Boolean = false,
    reveal: Boolean = false,
    revealDelayMs: Int = 0,
    leading: (@Composable () -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val accentBrush = LocalSynaAccentBrush.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.pill)
    val background: Brush? = if (tone == GlassBadgeTone.ACCENT) accentBrush else null
    val fill = when (tone) {
        GlassBadgeTone.NEUTRAL -> colors.surfaceRaised
        GlassBadgeTone.DANGER -> colors.danger.copy(alpha = 0.14f)
        GlassBadgeTone.SUCCESS -> colors.success.copy(alpha = 0.14f)
        GlassBadgeTone.WARNING -> colors.warning.copy(alpha = 0.16f)
        GlassBadgeTone.ACCENT -> colors.transparent
    }
    val foreground = when (tone) {
        GlassBadgeTone.ACCENT -> colors.onAccent
        GlassBadgeTone.DANGER -> colors.danger
        GlassBadgeTone.SUCCESS -> colors.success
        GlassBadgeTone.WARNING -> colors.warning
        GlassBadgeTone.NEUTRAL -> colors.inkSecondary
    }
    val sheen: () -> Float = if (ambientSheen && !reduced) {
        val transition = rememberInfiniteTransition(label = "syna-badge-sheen")
        val phase by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(7_200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "syna-badge-sheen-phase",
        )
        ({ phase })
    } else {
        ({ 0f })
    }
    Row(
        modifier = modifier
            .synaReveal(enabled = reveal, delayMs = revealDelayMs)
            .then(
                if (background != null) {
                    Modifier.background(brush = background, shape = shape)
                } else {
                    Modifier
                        .background(fill, shape)
                        .border(0.6.dp, colors.hairline.copy(alpha = SynaOverlayStyle.HairlineAlpha), shape)
                },
            )
            .clip(shape)
            .drawWithContent {
                drawContent()
                val phase = sheen()
                if (phase > 0f && phase < 1f) {
                    val x = size.width * (phase * 1.8f - 0.4f)
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                colors.transparent,
                                colors.specular.copy(alpha = 0.10f),
                                colors.transparent,
                            ),
                            start = Offset(x - size.width * 0.18f, 0f),
                            end = Offset(x + size.width * 0.18f, size.height),
                        ),
                    )
                }
            }
            .defaultMinSize(minHeight = sizes.badgeMinHeight)
            .padding(horizontal = spacing.sm, vertical = sizes.badgeVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Box(modifier = Modifier.padding(end = 4.dp)) {
                leading()
            }
        }
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(sizes.badgeIcon),
            )
        }
        Text(
            text = text,
            style = type.caption,
            color = foreground,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Unread count pill. Rainbow uses the dedicated pastel token list; the other
 * accents close their own palette. Zero is not drawn at all.
 */
@Composable
fun GlassUnreadCount(
    count: Int,
    modifier: Modifier = Modifier,
    max: Int = 99,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    var lastCount by remember { mutableIntStateOf(count.coerceAtLeast(0)) }
    LaunchedEffect(count) {
        if (count > 0) lastCount = count
    }
    val label = if (lastCount > max) "$max+" else lastCount.toString()
    val brush = remember(colors.unreadStops) {
        Brush.horizontalGradient(colors.unreadStops)
    }
    val pop = remember { Animatable(1f) }
    LaunchedEffect(count) {
        if (reduced || count <= 0) {
            pop.snapTo(1f)
        } else {
            // One 260ms pop. The old two 130ms halves were below the visible
            // animation floor; the settle is now a single perceived motion.
            pop.snapTo(0.86f)
            pop.animateTo(1f, tween(SynaMotion.StateMs, easing = SynaMotion.Decelerate))
        }
    }
    val visibilitySpec = if (reduced) tween<Float>(1) else tween(SynaMotion.StateMs)
    AnimatedVisibility(
        visible = count > 0,
        modifier = modifier,
        enter = fadeIn(visibilitySpec),
        exit = fadeOut(visibilitySpec) +
            scaleOut(targetScale = 0.8f, animationSpec = visibilitySpec),
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                }
                .defaultMinSize(minWidth = sizes.unreadMinWidth, minHeight = sizes.unreadMinHeight)
                .background(brush = brush, shape = RoundedCornerShape(radii.pill))
                .border(
                    0.5.dp,
                    colors.onAccent.copy(alpha = 0.12f),
                    RoundedCornerShape(radii.pill),
                )
                .padding(horizontal = sizes.unreadHorizontalPadding, vertical = sizes.unreadVerticalPadding)
                .semantics { contentDescription = "$lastCount unread" },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = type.micro,
                color = colors.unreadInk,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** A neutral count capsule for tabs and section headers. */
@Composable
fun GlassCount(
    count: Int,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = sizes.unreadMinWidth, minHeight = sizes.unreadMinHeight)
            .background(
                if (emphasized) colors.accentSoft else colors.surfaceRaised,
                RoundedCornerShape(radii.pill),
            )
            .padding(horizontal = sizes.unreadHorizontalPadding, vertical = sizes.unreadVerticalPadding / 2f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (count > 99) "99+" else count.toString(),
            style = type.micro,
            color = if (emphasized) colors.accent else colors.inkTertiary,
            maxLines = 1,
        )
    }
}
