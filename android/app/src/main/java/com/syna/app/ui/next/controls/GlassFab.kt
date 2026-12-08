package com.syna.app.ui.next.controls

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaElevation
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A floating action control. The compact form is a 56dp glass disc; the
 * extended form is a pill whose label can wrap at 200% font.
 */
@Composable
fun GlassFab(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    releaseHaptic: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val elevation = LocalSynaElevation.current
    val accentFill = LocalSynaAccentFill.current
    val accentBrush = LocalSynaAccentBrush.current
    val reduced = LocalSynaReducedMotion.current
    val interactive = enabled && !loading
    val press = rememberSynaPressState(
        enabled = interactive,
        releaseHaptic = releaseHaptic,
    )
    var focused by remember { mutableStateOf(false) }
    val enabledAlpha = synaEnabledAlpha(enabled)
    val shape = RoundedCornerShape(radii.pill)
    val minSize: Dp = com.syna.app.ui.next.theme.SynaDimens.sizes.fab

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = minSize, minHeight = minSize)
            .alpha(enabledAlpha)
            .synaPress(press)
            .synaAccentGlow(
                shape = shape,
                elevation = 18.dp,
                alpha = 0.28f,
                progress = { press.glow.value },
            )
            .synaGlass(
                shape = shape,
                tint = colors.transparent,
                accentFill = accentFill,
                fillBrush = if (accentFill == null) accentBrush else null,
                emphasized = true,
                elevation = elevation.floating,
            )
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                enabled = interactive,
                role = Role.Button,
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
        Row(
            modifier = Modifier.padding(
                horizontal = if (label == null) spacing.lg else spacing.xl,
                vertical = spacing.md,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier.size(22.dp),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = loading,
                    transitionSpec = {
                        if (reduced) {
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
                    },
                    label = "syna-fab-content",
                ) { isLoading ->
                    if (isLoading) {
                        ButtonSpinner(
                            color = colors.onAccent,
                            size = 21.dp,
                            strokeWidth = 1.8.dp,
                        )
                    } else {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = colors.onAccent,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            if (label != null) {
                Text(
                    text = label,
                    style = type.button,
                    color = colors.onAccent,
                    modifier = Modifier.padding(start = spacing.sm),
                    maxLines = 2,
                )
            }
        }

        Box(
            modifier = Modifier
                .matchParentSize()
                .synaRim(
                    shape = shape,
                    glow = { press.glow.value },
                    intensity = 1.18f,
                ),
        )
    }
}

/**
 * The action button used at the bottom of sheets and dialogs. It is a thin
 * wrapper over GlassButton so its states cannot drift from the main kit.
 */
@Composable
fun GlassActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    pending: Boolean = false,
    destructive: Boolean = false,
    fillWidth: Boolean = false,
) {
    GlassButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        variant = if (destructive) SynaButtonVariant.DANGER else SynaButtonVariant.PRIMARY,
        size = SynaButtonSize.MEDIUM,
        enabled = enabled,
        loading = pending,
        leadingIcon = icon,
        fullWidth = fillWidth,
        releaseHaptic = false,
    )
}

/** A forward/back action with the accent chevron treatment. */
@Composable
fun GlassNavigationAction(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconAtEnd: Boolean = false,
) {
    GlassButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        variant = SynaButtonVariant.GHOST,
        size = SynaButtonSize.MEDIUM,
        enabled = enabled,
        leadingIcon = if (!iconAtEnd) icon else null,
        trailingIcon = if (iconAtEnd) icon else null,
        releaseHaptic = false,
    )
}

/** A tiny accent dot used by FAB-adjacent status marks. */
@Composable
fun GlassStatusDot(
    modifier: Modifier = Modifier,
    color: Color = LocalSynaColors.current.success,
    size: Dp = 7.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(color),
    )
}

/** A compact label for an asynchronous promise, used by demo screens. */
@Composable
fun GlassPromiseLabel(
    pending: Boolean,
    text: String,
    modifier: Modifier = Modifier,
) {
    val type = LocalSynaTypography.current
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    Text(
        text = text,
        modifier = modifier.padding(start = spacing.xs),
        style = type.caption,
        color = if (pending) colors.accent else colors.inkSecondary,
        maxLines = 2,
    )
}
