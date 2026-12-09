package com.syna.app.ui.next.controls

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.syna.app.ui.next.theme.GeistFamily
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A neutral avatar with a static presence ring. The ring is painted from the
 * active accent (or the online token for presence) and does not pulse: a
 * contact list full of breathing halos is exactly the decorative motion the
 * brief rejects. Photos, when supplied, are the only colour outside the theme.
 */
@Composable
fun GlassAvatar(
    initials: String,
    modifier: Modifier = Modifier,
    size: Dp = LocalSynaSizes.current.avatarMd,
    online: Boolean = false,
    selected: Boolean = false,
    image: ImageBitmap? = null,
    contentDescription: String? = null,
) {
    val colors = LocalSynaColors.current
    val accentBrush = LocalSynaAccentBrush.current
    val density = LocalDensity.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val ringSize = size + sizes.avatarRingGap * 2f
    val ringPresence by animateFloatAsState(
        targetValue = if (online || selected) 1f else 0f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-avatar-ring",
    )

    Box(
        modifier = modifier
            .size(ringSize)
            .semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                    // Presence is a state, not part of the name, so TalkBack
                    // reads "Ada, online" instead of "Ada Online".
                    when {
                        online -> stateDescription = "Online"
                        selected -> stateDescription = "Selected"
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (ringPresence > 0.01f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val alpha = ringPresence.coerceIn(0f, 1f)
                val radius = size.toPx() / 2f + sizes.avatarRingStroke.toPx() * 0.66f
                val brush = if (selected) {
                    accentBrush
                } else {
                    Brush.sweepGradient(
                        listOf(colors.onlineStart, colors.onlineEnd, colors.onlineStart),
                    )
                }
                drawCircle(
                    brush = brush,
                    radius = radius,
                    alpha = alpha,
                    style = Stroke(
                        width = (sizes.avatarRingStroke.toPx() * alpha).coerceAtLeast(0.5f),
                    ),
                )
            }
        }
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(colors.avatarFill)
                .border(0.6.dp, colors.avatarEdge, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 1f),
            ) {
                Text(
                    text = initials.take(2).uppercase(),
                    color = colors.ink,
                    fontFamily = GeistFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = (size.value * 0.31f).sp,
                    letterSpacing = 0.2.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
            AnimatedContent(
                targetState = image,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    val fadeScale = if (reduced) {
                        fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                    } else {
                        (
                            fadeIn(tween(SynaMotion.StateMs)) +
                                scaleIn(
                                    initialScale = 0.98f,
                                    animationSpec = tween(SynaMotion.StateMs),
                                )
                            ) togetherWith (
                            fadeOut(tween(SynaMotion.StateMs)) +
                                scaleOut(
                                    targetScale = 0.98f,
                                    animationSpec = tween(SynaMotion.StateMs),
                                )
                            )
                    }
                    // A reduced-motion crossfade must not inherit the default
                    // spring size transform.
                    fadeScale.using(
                        SizeTransform(
                            clip = false,
                            sizeAnimationSpec = { _, _ ->
                                if (reduced) tween(1) else tween(SynaMotion.StateMs)
                            },
                        ),
                    )
                },
                contentAlignment = Alignment.Center,
                label = "avatar-image",
            ) { current ->
                if (current != null) {
                    Image(
                        bitmap = current,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                    )
                }
            }
        }
    }
}

/** A row of overlapping avatars for group chats and participant lists. */
@Composable
fun GlassAvatarStack(
    initials: List<String>,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    max: Int = 3,
) {
    val visible = initials.take(max)
    val overlap = LocalSynaSizes.current.avatarRingGap * 4f
    val spacing = LocalSynaSizes.current
    val total = if (visible.isEmpty()) 0.dp else size + spacing.avatarRingGap * 2f + (size - overlap) * (visible.size - 1)
    Box(
        modifier = modifier.size(width = total.coerceAtLeast(spacing.avatarSm), height = size + spacing.avatarRingGap * 2f),
    ) {
        visible.forEachIndexed { index, text ->
            GlassAvatar(
                initials = text,
                size = size,
                modifier = Modifier.padding(start = (size - overlap) * index),
            )
        }
    }
}
