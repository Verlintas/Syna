package com.syna.app.ui.next.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MotionPhotosOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.accentSwatchBrush
import com.syna.app.ui.next.controls.GlassChip
import com.syna.app.ui.next.controls.GlassChipVariant
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSliderRow
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaColorTokens
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A compact appearance sheet: canvas swatches, accent chips, interface scale,
 * and reduced motion.
 * The copy stays out of the way; live changes and selected states are visible
 * in the swatches themselves.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceSettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val largeText = LocalDensity.current.fontScale >= 1.45f
    var scaleDraft by remember(state.interfaceScale) {
        mutableFloatStateOf(state.interfaceScale)
    }
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Appearance",
    ) {
        Text("Canvas", style = type.label, color = colors.ink)
        // The number of columns and the tile width are derived from the real
        // sheet width. Three fixed 104dp swatches overflowed a 320dp sheet and
        // let the selected border/check touch the clip edge.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
        ) {
            val columns = if (largeText || maxWidth < 300.dp) 2 else 3
            val gap = spacing.xs
            val itemWidth = ((maxWidth - gap * (columns - 1)) / columns)
                .coerceAtLeast(LocalSynaSizes.current.touchTarget * 1.5f)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
                maxItemsInEachRow = columns,
            ) {
                SynaAppearance.options.forEach { option ->
                    CanvasSwatch(
                        appearance = option,
                        accent = state.accent,
                        selected = state.appearance == option,
                        width = itemWidth,
                        onClick = { actions.onAppearanceChange(option) },
                    )
                }
            }
        }
        Text(
            text = "Accent",
            style = type.label,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.lg),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            SynaAccent.options.forEach { accent ->
                GlassChip(
                    label = accent.label,
                    onClick = { actions.onAccentChange(accent) },
                    selected = state.accent == accent,
                    variant = GlassChipVariant.FILTER,
                    leading = {
                        Box(
                            modifier = Modifier
                                .size(13.dp)
                                .clip(CircleShape)
                                .background(accentSwatchBrush(accent, colors.isDark))
                                .border(0.7.dp, colors.hairlineStrong, CircleShape),
                        )
                    },
                )
            }
        }
        GlassSliderRow(
            label = "Interface scale",
            value = scaleDraft,
            onValueChange = { scaleDraft = it },
            onValueChangeFinished = { actions.onInterfaceScaleChange(scaleDraft) },
            valueText = "${(scaleDraft * 100).toInt()}%",
            valueRange = 0.80f..1.30f,
            steps = 9,
            modifier = Modifier.padding(top = spacing.lg),
        )
        Text(
            text = "Scales controls, spacing, and text together.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.xs),
        )
        GlassSwitchRow(
            label = "Reduce motion",
            checked = state.reducedMotion,
            onCheckedChange = actions.onReducedMotionChange,
            leadingIcon = Icons.Rounded.MotionPhotosOff,
        )
    }
}

@Composable
private fun CanvasSwatch(
    appearance: SynaAppearance,
    accent: SynaAccent,
    selected: Boolean,
    width: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val tokens = SynaColorTokens.forAppearance(appearance)
    val shape = RoundedCornerShape(radii.sm)
    val haptics = rememberSynaHaptics()
    val press = rememberSynaPressState(
        enabled = true,
        pressHaptic = false,
        releaseHaptic = false,
    )
    var focused by remember { mutableStateOf(false) }
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 2.dp else 0.7.dp,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "appearance-swatch-border-width",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) colors.accent else colors.hairlineStrong,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "appearance-swatch-border-color",
    )
    Column(
        modifier = Modifier
            .width(width)
            .clip(shape)
            .synaPress(press)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClickLabel = "Use ${appearance.label} canvas",
                onClick = {
                    if (!selected) haptics.toggle(true)
                    onClick()
                },
            )
            .synaFocusRing(visible = focused, shape = shape)
            .semantics { this.selected = selected }
            .padding(spacing.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .clip(RoundedCornerShape(radii.sm))
                .background(tokens.canvas)
                .border(
                    width = borderWidth,
                    color = borderColor,
                    shape = RoundedCornerShape(radii.sm),
                )
                .padding(spacing.xs),
            contentAlignment = Alignment.BottomStart,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 44.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(accentSwatchBrush(accent, tokens.isDark)),
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = selected,
                enter = fadeIn(tween(if (reduced) 1 else SynaMotion.StateMs)) +
                    scaleIn(
                        initialScale = 0.8f,
                        animationSpec = tween(if (reduced) 1 else SynaMotion.StateMs),
                    ),
                exit = fadeOut(tween(if (reduced) 1 else SynaMotion.StateMs)) +
                    scaleOut(
                        targetScale = 0.8f,
                        animationSpec = tween(if (reduced) 1 else SynaMotion.StateMs),
                    ),
                modifier = Modifier.align(Alignment.TopEnd),
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(colors.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = colors.onAccent,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Text(
            text = appearance.label,
            style = type.caption,
            color = if (selected) colors.ink else colors.inkSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacing.xxs),
        )
    }
}
