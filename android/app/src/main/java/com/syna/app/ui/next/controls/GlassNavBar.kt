package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaAccentLens
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/** One destination in the three-item navigation bar. */
data class SynaNavItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
)

/**
 * A three-destination glass navigation bar with a moving accent lens.
 *
 * The lens width is a third of the measured rail. The rail height is measured
 * from the actual icon+label content, so a 200% font setting grows the bar and
 * the lens together. Labels wrap to two lines if they must.
 */
@Composable
fun GlassNavBar(
    items: List<SynaNavItem>,
    selectedId: String,
    onSelect: (SynaNavItem) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onReSelect: ((SynaNavItem) -> Unit)? = null,
) {
    if (items.isEmpty()) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val accentFill = LocalSynaAccentFill.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val shape = RoundedCornerShape(radii.pill)
    val foundIndex = items.indexOfFirst { it.id == selectedId }
    val selectedIndex = foundIndex.coerceAtLeast(0)
    val effectiveSelectedId = items.getOrNull(selectedIndex)?.id ?: selectedId
    var railHeightPx by remember { mutableIntStateOf(0) }
    val pad = 5.dp
    val dimAlpha = synaEnabledAlpha(enabled)
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .alpha(dimAlpha)
            .defaultMinSize(minHeight = sizes.navHeight)
            .synaGlass(
                shape = shape,
                tint = colors.glassFillStrong,
                emphasized = true,
                elevation = 16.dp,
            ),
    ) {
        val iconOnly = maxWidth < sizes.stackBreakpoint && fontScale >= 1.45f
        val itemWidth = ((maxWidth - pad * 2) / items.size).coerceAtLeast(1.dp)
        val targetOffset = pad + itemWidth * selectedIndex
        val lensOffset = animateDpAsState(
            targetValue = targetOffset,
            animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateSlowMs, easing = SynaMotion.Standard),
            label = "syna-nav-lens",
        )
        val lensScale = remember { Animatable(1f) }
        LaunchedEffect(selectedIndex) {
            if (reduced) {
                lensScale.snapTo(1f)
            } else {
                lensScale.snapTo(0.94f)
                lensScale.animateTo(1f, spring(dampingRatio = 0.74f, stiffness = 520f))
            }
        }
        val lensHeight = if (railHeightPx > 0) {
            with(androidx.compose.ui.platform.LocalDensity.current) {
                railHeightPx.toDp().coerceAtLeast(sizes.navLensMinHeight)
            }
        } else {
            sizes.controlLarge
        }
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(lensOffset.value.roundToPx(), pad.roundToPx())
                }
                .width(itemWidth)
                .height(lensHeight)
                .graphicsLayer {
                    scaleX = lensScale.value
                    scaleY = lensScale.value
                }
                .synaAccentLens(
                    shape = RoundedCornerShape(radii.pill),
                    accentFill = accentFill,
                    tint = colors.accent,
                ),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(pad)
                .onSizeChanged { railHeightPx = it.height },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                val isSelected = item.id == effectiveSelectedId
                val press = rememberSynaPressState(
                    enabled = enabled,
                    pressHaptic = false,
                    releaseHaptic = false,
                )
                var focused by remember(item.id) { mutableStateOf(false) }
                val pressTint by animateColorAsState(
                    targetValue = if (press.pressed && enabled) {
                        colors.ink.copy(alpha = 0.045f)
                    } else {
                        colors.transparent
                    },
                    animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
                    label = "syna-nav-press-${item.id}",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = sizes.navItemMinHeight)
                        .clip(RoundedCornerShape(radii.pill))
                        .background(pressTint)
                        .synaPress(press)
                        .onFocusChanged { focused = it.isFocused }
                        .clickable(
                            interactionSource = press.interactionSource,
                            enabled = enabled,
                            role = Role.Tab,
                            indication = null,
                            onClick = {
                                if (!isSelected) {
                                    haptics.selectionTick()
                                    onSelect(item)
                                } else {
                                    // Re-tapping the current destination is an
                                    // acknowledgement; screens may scroll to top.
                                    haptics.tap()
                                    onReSelect?.invoke(item)
                                }
                            },
                        )
                        .synaFocusRing(
                            visible = focused && enabled,
                            shape = RoundedCornerShape(radii.pill),
                        )
                        .semantics {
                            if (iconOnly) contentDescription = item.label
                            this.selected = isSelected
                        }
                        .padding(horizontal = if (iconOnly) spacing.xs else spacing.xxs, vertical = spacing.sm),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val iconLift by animateDpAsState(
                        targetValue = if (isSelected && !reduced) 1.5.dp else 0.dp,
                        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
                        label = "nav-icon-lift",
                    )
                    val iconScale by animateFloatAsState(
                        targetValue = if (isSelected) 1.06f else 1f,
                        // Reduced motion snaps the scale; the icon lift above
                        // is already gated, so nothing springs or travels.
                        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
                        label = "nav-icon-scale",
                    )
                    Icon(
                        imageVector = item.icon,
                        contentDescription = null,
                        tint = if (isSelected) colors.onAccent else colors.inkSecondary,
                        modifier = Modifier
                            .offset(y = -iconLift)
                            .graphicsLayer {
                                scaleX = iconScale
                                scaleY = iconScale
                            }
                            .size(if (iconOnly) sizes.navIconOnly else sizes.navIcon),
                    )
                    if (!iconOnly) {
                        Text(
                            text = item.label,
                            style = type.navLabel,
                            color = if (isSelected) colors.onAccent else colors.inkSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/** A minimal two-item navigation rail for demos and compact surfaces. */
@Composable
fun GlassNavBarCompact(
    items: List<SynaNavItem>,
    selectedId: String,
    onSelect: (SynaNavItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.size < 2) {
        GlassNavBar(items, selectedId, onSelect, modifier)
        return
    }
    GlassNavBar(items.take(3), selectedId, onSelect, modifier)
}

/** A tiny status line for the nav bar's selected destination. */
@Composable
fun GlassNavCaption(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    Text(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = LocalSynaSpacing.current.lg, vertical = LocalSynaSpacing.current.xs),
        style = type.caption,
        color = colors.inkTertiary,
        textAlign = TextAlign.Center,
        maxLines = 2,
    )
}
