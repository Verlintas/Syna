package com.syna.app.ui.next.controls

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaAccentGlow
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaGlowAlpha
import com.syna.app.ui.next.glass.synaGlowElevation
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaElevation
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.SynaMotion

enum class SynaIconTone {
    GLASS,
    ACCENT,
    DANGER,
}

/**
 * A square/circular icon control with the same press physics as GlassButton.
 * The touch target never drops below 48dp, regardless of the icon size.
 */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = com.syna.app.ui.next.theme.SynaDimens.sizes.touchTarget,
    iconSize: Dp = com.syna.app.ui.next.theme.SynaDimens.sizes.iconMd,
    tone: SynaIconTone = SynaIconTone.GLASS,
    selected: Boolean = false,
    enabled: Boolean = true,
    loading: Boolean = false,
    showDot: Boolean = false,
    onClickLabel: String? = null,
    releaseHaptic: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val elevation = LocalSynaElevation.current
    val accentFill = LocalSynaAccentFill.current
    val accentBrush = LocalSynaAccentBrush.current
    val reduced = LocalSynaReducedMotion.current
    val target = maxOf(size, sizes.touchTarget)
    val shape = CircleShape
    val interactive = enabled && !loading
    val press = rememberSynaPressState(
        enabled = interactive,
        releaseHaptic = releaseHaptic,
    )
    var focused by remember { mutableStateOf(false) }
    val enabledAlpha = synaEnabledAlpha(enabled)
    val accentTone = tone == SynaIconTone.ACCENT
    val dangerTone = tone == SynaIconTone.DANGER
    val foreground = when {
        accentTone -> colors.onAccent
        dangerTone -> colors.onDanger
        selected -> colors.accent
        else -> colors.ink
    }
    val tint = when {
        accentTone -> colors.transparent
        dangerTone -> colors.danger.copy(alpha = 0.92f)
        selected -> colors.accentSoft
        else -> colors.glassFillStrong
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = target, minHeight = target)
            .alpha(enabledAlpha),
        contentAlignment = Alignment.Center,
    ) {
        // The visual button is an inner layer so the status dot can be drawn
        // as a sibling: inside the old clip(CircleShape) chain the dot was cut.
        Box(
            modifier = Modifier
                .matchParentSize()
                .synaPress(press)
                .then(
                    if (accentTone && enabled && !loading) {
                        Modifier.synaAccentGlow(
                            shape = shape,
                            elevation = synaGlowElevation(12.dp),
                            alpha = synaGlowAlpha(0.30f),
                            progress = { press.glow.value },
                        )
                    } else {
                        Modifier
                    },
                )
                .synaGlass(
                    shape = shape,
                    tint = tint,
                    accentFill = if (accentTone) accentFill else null,
                    fillBrush = if (accentTone && accentFill == null) accentBrush else null,
                    emphasized = accentTone || selected,
                    elevation = elevation.small,
                )
                .clip(shape)
                .onFocusChanged { focused = it.isFocused }
                .clickable(
                    interactionSource = press.interactionSource,
                    indication = null,
                    enabled = interactive,
                    role = Role.Button,
                    onClickLabel = onClickLabel,
                    onClick = onClick,
                )
                .synaFocusRing(visible = focused, shape = shape)
                .semantics {
                    this.contentDescription = contentDescription
                    if (loading) stateDescription = "Loading"
                    if (!enabled || loading) disabled()
                },
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = loading,
                transitionSpec = {
                    val content = if (reduced) {
                        fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                    } else {
                        (
                            fadeIn(tween(SynaMotion.StateMs)) +
                                scaleIn(
                                    initialScale = 0.84f,
                                    animationSpec = tween(SynaMotion.StateMs),
                                )
                            ) togetherWith (
                            fadeOut(tween(SynaMotion.StateMs)) +
                                scaleOut(
                                    targetScale = 0.84f,
                                    animationSpec = tween(SynaMotion.StateMs),
                                )
                            )
                    }
                    // The loading crossfade keeps its reserved icon slot; the
                    // size transform snaps under reduced motion.
                    content.using(
                        SizeTransform(
                            clip = false,
                            sizeAnimationSpec = { _, _ ->
                                if (reduced) tween(1) else tween(SynaMotion.StateMs)
                            },
                        ),
                    )
                },
                label = "syna-icon-content",
            ) { isLoading ->
                if (isLoading) {
                    ButtonSpinner(
                        color = if (accentTone) colors.onAccent else colors.accent,
                        size = iconSize,
                        strokeWidth = 1.6.dp,
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = foreground,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .matchParentSize()
                    .synaRim(
                        shape = shape,
                        glow = { press.glow.value },
                        intensity = if (selected || accentTone) 1.2f else 1f,
                    ),
            )
        }

        if (showDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-2).dp, y = 2.dp)
                    .size(sizes.badgeDot)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
        }
    }
}

/** A neutral icon button used in list rows and headers. It keeps a 48dp target
 * while showing a smaller icon. */
@Composable
fun GlassToolbarIcon(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    GlassIconButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier,
        size = 48.dp,
        iconSize = 20.dp,
        enabled = enabled,
    )
}
