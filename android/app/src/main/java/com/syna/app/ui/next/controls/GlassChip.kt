package com.syna.app.ui.next.controls

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaCompactWidth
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
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

enum class GlassChipVariant {
    FILTER,
    ASSIST,
    SUGGESTION,
}

/**
 * A selectable glass chip. Selected chips use the live accent fill; unselected
 * chips are neutral glass. The target is 48dp, so chips remain usable at 200%
 * font even though their visual capsule is compact.
 */
@Composable
fun GlassChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    variant: GlassChipVariant = GlassChipVariant.FILTER,
    leadingIcon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    trailingText: String? = null,
    role: Role = if (variant == GlassChipVariant.FILTER) Role.Checkbox else Role.Button,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val elevation = LocalSynaElevation.current
    val accentFill = LocalSynaAccentFill.current
    val accentBrush = LocalSynaAccentBrush.current
    val haptics = rememberSynaHaptics()
    val shape = RoundedCornerShape(radii.pill)
    val press = rememberSynaPressState(
        enabled = enabled,
        pressHaptic = false,
        releaseHaptic = false,
    )
    var focused by remember { mutableStateOf(false) }
    val dimAlpha = synaEnabledAlpha(enabled)
    val selectedFill = variant == GlassChipVariant.FILTER && selected
    val foreground = if (selectedFill) colors.onAccent else colors.ink
    val leadingTint = if (selectedFill) colors.onAccent else colors.accent
    val toggleableRole = role == Role.Checkbox || role == Role.RadioButton || role == Role.Switch
    val compact = synaCompactWidth()
    // Filter chips toggle; assist/suggestion chips are plain actions. The
    // haptic vocabulary follows that difference.
    val activate: () -> Unit = {
        if (variant == GlassChipVariant.FILTER) {
            haptics.toggle(!selected)
        } else {
            haptics.tap()
        }
        onClick()
    }

    Box(
        modifier = modifier
            .alpha(dimAlpha)
            .defaultMinSize(minHeight = sizes.chipMinHeight)
            .synaPress(press)
            .synaGlass(
                shape = shape,
                tint = if (selectedFill) colors.transparent else colors.glassFill,
                accentFill = if (selectedFill) accentFill else null,
                fillBrush = if (selectedFill && accentFill == null) accentBrush else null,
                emphasized = selectedFill,
                elevation = when {
                    selectedFill && compact -> elevation.small
                    selectedFill -> elevation.medium
                    else -> elevation.small
                },
            )
            .synaRim(shape = shape, glow = { press.glow.value })
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (toggleableRole) {
                    // Checkbox/radio chips expose a real toggle state, not a
                    // bare "selected" flag, and merge their label into one node.
                    Modifier.toggleable(
                        value = selected,
                        interactionSource = press.interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = role,
                        onValueChange = { activate() },
                    )
                } else {
                    Modifier.clickable(
                        interactionSource = press.interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = role,
                        onClick = activate,
                    )
                },
            )
            .synaFocusRing(visible = focused && enabled, shape = shape)
            .semantics(mergeDescendants = true) {
                if (!toggleableRole && selected) this.selected = true
                if (!enabled) disabled()
            }
            .padding(horizontal = spacing.md, vertical = spacing.xs),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (leading != null) {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier.padding(end = spacing.xs),
                ) {
                    leading()
                }
            }
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = leadingTint,
                    modifier = Modifier
                        .padding(end = spacing.xs)
                        .size(sizes.iconXs),
                )
            }
            Text(
                text = label,
                style = type.label,
                color = foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingText != null) {
                Text(
                    text = trailingText,
                    style = type.mono,
                    color = if (selectedFill) colors.onAccent.copy(alpha = 0.72f) else colors.inkTertiary,
                    modifier = Modifier.padding(start = spacing.xs),
                    maxLines = 1,
                )
            }
        }
    }
}

/** A wrapping chip group; never clips a chip at 320dp. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassChipGroup(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(LocalSynaSpacing.current.sm),
        verticalArrangement = Arrangement.spacedBy(LocalSynaSpacing.current.sm),
    ) {
        content()
    }
}

/**
 * A selected filter row that scrolls horizontally. The row is taller than its
 * chips so the 48dp targets are not clipped by the scroll viewport.
 */
@Composable
fun GlassFilterRow(
    labels: List<String>,
    selected: Set<Int>,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
    counts: List<Int>? = null,
    leadingIcon: ImageVector? = null,
) {
    val spacing = LocalSynaSpacing.current
    val scrollState = androidx.compose.foundation.rememberScrollState()
    Row(
        modifier = modifier
            .androidxHorizontalScroll(scrollState)
            .padding(horizontal = spacing.md, vertical = spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, label ->
            GlassChip(
                label = label,
                onClick = { onToggle(index) },
                selected = index in selected,
                leadingIcon = if (index == 0) leadingIcon else null,
                trailingText = counts?.getOrNull(index)?.toString(),
            )
        }
    }
}

private fun Modifier.androidxHorizontalScroll(
    scrollState: androidx.compose.foundation.ScrollState,
): Modifier = this.horizontalScroll(scrollState)
