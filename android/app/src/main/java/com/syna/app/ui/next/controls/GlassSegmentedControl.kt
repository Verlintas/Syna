package com.syna.app.ui.next.controls

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion
import kotlin.math.roundToInt

/**
 * A segmented control with a moving glass lens.
 *
 * The lens is measured from the actual row height, so a 200% label that wraps
 * to two lines still gets a lens that covers it. The rail can grow vertically;
 * it never clips a selected label.
 */
@Composable
fun <T> GlassSegmentedControl(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val accentFill = LocalSynaAccentFill.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val shape = RoundedCornerShape(radii.pill)
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    var rowHeightPx by remember { mutableIntStateOf(0) }
    val pad = sizes.segmentedPad
    val fontScale = LocalDensity.current.fontScale

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = sizes.fieldMinHeight)
            .synaGlass(
                shape = shape,
                tint = colors.glassFill,
                emphasized = true,
                elevation = 8.dp,
            ),
    ) {
        val stacked = maxWidth < sizes.stackBreakpoint && fontScale >= 1.45f
        if (stacked) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(pad),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(pad),
            ) {
                options.forEachIndexed { index, option ->
                    val isSelected = option == selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = sizes.touchTarget)
                            .clip(RoundedCornerShape(radii.pill))
                            .background(
                                if (isSelected) colors.accentSoft else colors.transparent,
                                RoundedCornerShape(radii.pill),
                            )
                            .clickable(
                                enabled = enabled,
                                role = Role.Tab,
                                indication = null,
                                interactionSource = null,
                                onClickLabel = label(option),
                                onClick = {
                                    if (!isSelected) {
                                        haptics.tap()
                                        onSelect(option)
                                    }
                                },
                            )
                            .semantics { this.selected = isSelected }
                            .padding(horizontal = spacing.md, vertical = spacing.sm),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label(option),
                            style = type.label,
                            color = if (isSelected) colors.accent else colors.inkSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                    }
                }
            }
        } else {
            val segmentWidth = ((maxWidth - pad * 2) / options.size).coerceAtLeast(1.dp)
            val targetOffset = pad + segmentWidth * selectedIndex
            val lensOffset = animateDpAsState(
                targetValue = targetOffset,
                animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateSlowMs, easing = SynaMotion.Standard),
                label = "syna-segment-lens",
            )
            val lensHeight = if (rowHeightPx > 0) {
                with(LocalDensity.current) {
                    rowHeightPx.toDp().coerceAtLeast(sizes.controlSmall)
                }
            } else {
                sizes.touchTarget
            }

            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(lensOffset.value.roundToPx(), pad.roundToPx())
                    }
                    .width(segmentWidth)
                    .height(lensHeight)
                    .synaGlass(
                        shape = RoundedCornerShape(radii.pill),
                        tint = colors.transparent,
                        accentFill = accentFill,
                        emphasized = true,
                        elevation = 5.dp,
                    )
                    .synaRim(
                        shape = RoundedCornerShape(radii.pill),
                        intensity = 1.15f,
                    ),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(pad)
                    .onSizeChanged { rowHeightPx = it.height },
            ) {
                options.forEachIndexed { index, option ->
                    val isSelected = option == selected
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = sizes.touchTarget)
                            .clickable(
                                enabled = enabled,
                                role = Role.Tab,
                                indication = null,
                                interactionSource = null,
                                onClickLabel = label(option),
                                onClick = {
                                    if (!isSelected) {
                                        haptics.tap()
                                        onSelect(option)
                                    }
                                },
                            )
                            .semantics { this.selected = isSelected }
                            .padding(horizontal = spacing.xs, vertical = spacing.xs),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label(option),
                            style = type.label,
                            color = if (isSelected) colors.onAccent else colors.inkSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                    }
                }
            }
        }
    }
}

/** A compact two-state segmented switch, useful for filters and gallery modes. */
@Composable
fun GlassBinarySegmented(
    left: String,
    right: String,
    rightSelected: Boolean,
    onSelect: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSegmentedControl(
        options = listOf(false, true),
        selected = rightSelected,
        onSelect = onSelect,
        label = { if (it) right else left },
        modifier = modifier,
    )
}

/** Integer helper so callers do not allocate a list of strings for counts. */
@Composable
fun GlassSegmentedIndex(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSegmentedControl(
        options = labels.indices.toList(),
        selected = selectedIndex.coerceIn(labels.indices),
        onSelect = onSelect,
        label = { labels[it] },
        modifier = modifier,
    )
}

/** Optional helper for an inset lens; exported for geometry tests. */
fun segmentedLensOffset(
    widthPx: Float,
    itemCount: Int,
    index: Int,
    padPx: Float,
): Float {
    if (itemCount <= 0) return padPx
    val item = (widthPx - padPx * 2f) / itemCount
    return padPx + item * index.coerceIn(0, itemCount - 1)
}

/** Rounds a lens offset to a whole pixel for crisp hairlines. */
fun roundedOffset(offset: Float): Int = offset.roundToInt()
