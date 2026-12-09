package com.syna.app.ui.next.controls

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaAccentGlow
import com.syna.app.ui.next.glass.synaCompactWidth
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
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

enum class SynaButtonVariant(val label: String) {
    PRIMARY("Primary"),
    SECONDARY("Secondary"),
    TONAL("Tonal"),
    GHOST("Ghost"),
    DANGER("Danger"),
}

enum class SynaButtonSize(
    val label: String,
    val minHeight: Dp,
    val horizontalPadding: Dp,
    val verticalPadding: Dp,
    val iconSize: Dp,
    val iconGap: Dp,
) {
    SMALL("Small", 48.dp, 16.dp, 8.dp, 17.dp, 7.dp),
    MEDIUM("Medium", 52.dp, 20.dp, 11.dp, 19.dp, 8.dp),
    LARGE("Large", 58.dp, 24.dp, 14.dp, 20.dp, 9.dp),
}

/**
 * The primary button of the new kit.
 *
 * It supports every state the gallery can show: variant, size, leading and
 * trailing icons, selected, focused, pressed, disabled and loading. The glass
 * is the same material as every other control; the accent is painted by the
 * shared draw-only fill on primary and tonal variants.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: SynaButtonVariant = SynaButtonVariant.PRIMARY,
    size: SynaButtonSize = SynaButtonSize.MEDIUM,
    enabled: Boolean = true,
    loading: Boolean = false,
    selected: Boolean = false,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    fullWidth: Boolean = false,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    releaseHaptic: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val elevationTokens = LocalSynaElevation.current
    val accentBrush = LocalSynaAccentBrush.current
    val accentFill = LocalSynaAccentFill.current
    val reduced = LocalSynaReducedMotion.current
    val compact = synaCompactWidth()
    val shape = RoundedCornerShape(radii.pill)
    val interactive = enabled && !loading
    val press = rememberSynaPressState(
        enabled = interactive,
        pressHaptic = true,
        releaseHaptic = releaseHaptic,
    )
    var focused by remember { mutableStateOf(false) }
    val enabledAlpha = synaEnabledAlpha(enabled)
    val textStyle = if (size == SynaButtonSize.LARGE) type.buttonLarge else type.button
    val accentTextStyle = remember(textStyle, accentBrush) {
        textStyle.copy(brush = accentBrush)
    }
    val foreground = when {
        variant == SynaButtonVariant.PRIMARY -> colors.onAccent
        variant == SynaButtonVariant.DANGER -> colors.onDanger
        variant == SynaButtonVariant.GHOST -> colors.inkSecondary
        else -> colors.ink
    }
    val iconTint = when {
        variant == SynaButtonVariant.PRIMARY -> colors.onAccent
        variant == SynaButtonVariant.DANGER -> colors.onDanger
        variant == SynaButtonVariant.TONAL -> colors.accent
        else -> colors.inkSecondary
    }
    val tint = when {
        variant == SynaButtonVariant.PRIMARY -> colors.transparent
        variant == SynaButtonVariant.DANGER -> colors.danger.copy(alpha = 0.92f)
        variant == SynaButtonVariant.TONAL -> colors.accentSoft
        variant == SynaButtonVariant.GHOST -> colors.glassFill.copy(alpha = 0.30f)
        selected -> colors.accentSoft
        else -> colors.glassFillStrong
    }
    val contentPadding = PaddingValues(
        horizontal = size.horizontalPadding,
        vertical = size.verticalPadding,
    )

    Box(
        modifier = modifier
            .then(if (fullWidth) Modifier.fillMaxWidth() else Modifier)
            .defaultMinSize(minWidth = sizes.touchTarget, minHeight = size.minHeight)
            .alpha(enabledAlpha)
            .synaPress(press)
            .then(
                // The accent halo is off while disabled or loading and its
                // elevation is trimmed on 320dp so it cannot clip or overlap.
                if (variant == SynaButtonVariant.PRIMARY && enabled && !loading) {
                    Modifier.synaAccentGlow(
                        shape = shape,
                        elevation = synaGlowElevation(14.dp),
                        alpha = synaGlowAlpha(0.24f),
                        progress = { press.glow.value },
                    )
                } else {
                    Modifier
                },
            )
            .synaGlass(
                shape = shape,
                tint = tint,
                accentFill = if (variant == SynaButtonVariant.PRIMARY) accentFill else null,
                fillBrush = if (variant == SynaButtonVariant.PRIMARY && accentFill == null) {
                    accentBrush
                } else {
                    null
                },
                emphasized = variant == SynaButtonVariant.PRIMARY || selected,
                elevation = if (compact) elevationTokens.small else elevationTokens.medium,
            )
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(
                interactionSource = press.interactionSource,
                indication = null,
                enabled = interactive,
                role = Role.Button,
                onClickLabel = onClickLabel,
                onLongClickLabel = onLongClickLabel,
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .synaFocusRing(visible = focused, shape = shape)
            .semantics {
                if (loading) stateDescription = "Loading"
                if (selected) this.selected = true
                if (!enabled || loading) disabled()
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = size.minHeight)
                .padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (loading || leadingIcon != null) {
                Box(
                    modifier = Modifier.size(size.iconSize),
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
                                            initialScale = 0.86f,
                                            animationSpec = tween(SynaMotion.StateMs),
                                        )
                                    ) togetherWith (
                                    fadeOut(tween(SynaMotion.StateMs)) +
                                        scaleOut(
                                            targetScale = 0.86f,
                                            animationSpec = tween(SynaMotion.StateMs),
                                        )
                                    )
                            }
                            // Never inherit the default spring size transform;
                            // reduced motion snaps it with the crossfade.
                            content.using(
                                SizeTransform(
                                    clip = false,
                                    sizeAnimationSpec = { _, _ ->
                                        if (reduced) tween(1) else tween(SynaMotion.StateMs)
                                    },
                                ),
                            )
                        },
                        label = "syna-button-leading",
                    ) { isLoading ->
                        if (isLoading) {
                            ButtonSpinner(
                                color = if (variant == SynaButtonVariant.PRIMARY) {
                                    colors.onAccent
                                } else {
                                    colors.accent
                                },
                                size = size.iconSize,
                            )
                        } else if (leadingIcon != null) {
                            Icon(
                                imageVector = leadingIcon,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(size.iconSize),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(size.iconGap))
            }
            Text(
                text = text,
                style = if (variant == SynaButtonVariant.TONAL) accentTextStyle else textStyle,
                color = if (variant == SynaButtonVariant.TONAL) Color.Unspecified else foreground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingIcon != null) {
                Spacer(Modifier.width(size.iconGap))
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(size.iconSize),
                )
            }
        }

        Box(
            modifier = Modifier
                .matchParentSize()
                .synaRim(
                    shape = shape,
                    glow = { press.glow.value },
                    intensity = if (selected) 1.25f else 1f,
                ),
        )
    }
}

/**
 * A compact spinner used inside button and action labels. The angle state is
 * read in the draw lambda, so loading does not recompose the button each frame.
 * Reduced motion freezes to a readable static arc.
 */
@Composable
fun ButtonSpinner(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    strokeWidth: Dp = 1.7.dp,
) {
    val reduced = LocalSynaReducedMotion.current
    val angle: State<Float> = if (reduced) {
        remember { mutableFloatStateOf(110f) }
    } else {
        val transition = rememberInfiniteTransition(label = "syna-button-spinner")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(SynaMotion.LoadingMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "syna-button-spinner-angle",
        )
    }
    androidx.compose.foundation.Canvas(modifier = modifier.size(size)) {
        val inset = strokeWidth.toPx() / 2f
        drawArc(
            color = color.copy(alpha = 0.22f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(
                (this.size.width - inset * 2f).coerceAtLeast(1f),
                (this.size.height - inset * 2f).coerceAtLeast(1f),
            ),
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = strokeWidth.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            ),
        )
        drawArc(
            color = color,
            startAngle = angle.value,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(
                (this.size.width - inset * 2f).coerceAtLeast(1f),
                (this.size.height - inset * 2f).coerceAtLeast(1f),
            ),
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = strokeWidth.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            ),
        )
    }
}

private fun mutableFloatStateOfCompat(value: Float): androidx.compose.runtime.MutableFloatState =
    androidx.compose.runtime.mutableFloatStateOf(value)

/** A pill of text that uses the accent gradient without a filled control. */
@Composable
fun GlassAccentText(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
) {
    val type = LocalSynaTypography.current
    val brush = LocalSynaAccentBrush.current
    Text(
        text = text,
        modifier = modifier,
        style = remember(type.label, brush, selected) {
            type.label.copy(brush = brush)
        },
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
