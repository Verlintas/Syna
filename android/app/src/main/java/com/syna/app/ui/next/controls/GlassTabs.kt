package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * Scrollable text tabs. The selected tab carries an accent underline rather
 * than a Material TabRow indicator, and the row scrolls horizontally instead
 * of compressing labels at 320dp/200%.
 */
@Composable
fun GlassTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (tabs.isEmpty()) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val radii = LocalSynaRadii.current
    val accentBrush = LocalSynaAccentBrush.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val dimAlpha = synaEnabledAlpha(enabled)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(dimAlpha)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = spacing.xs)
            .semantics { collectionInfo = CollectionInfo(rowCount = 1, columnCount = tabs.size) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEachIndexed { index, title ->
            val isSelected = index == selectedIndex
            val press = rememberSynaPressState(
                enabled = enabled,
                pressHaptic = false,
                releaseHaptic = false,
            )
            var focused by remember { mutableStateOf(false) }
            val tabShape = RoundedCornerShape(radii.xs)
            val pressTint by animateColorAsState(
                targetValue = if (press.pressed && enabled) {
                    colors.ink.copy(alpha = 0.04f)
                } else {
                    colors.transparent
                },
                animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
                label = "syna-tab-press-$index",
            )
            val underlineAlpha by animateFloatAsState(
                targetValue = if (isSelected) 1f else 0f,
                animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
                label = "syna-tab-underline-$index",
            )
            Column(
                modifier = Modifier
                    .width(IntrinsicSize.Max)
                    .clip(tabShape)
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
                                onSelect(index)
                            } else {
                                haptics.tap()
                            }
                        },
                    )
                    .synaFocusRing(visible = focused && enabled, shape = tabShape)
                    .semantics {
                        this.selected = isSelected
                        collectionItemInfo = CollectionItemInfo(
                            rowIndex = 0,
                            rowSpan = 1,
                            columnIndex = index,
                            columnSpan = 1,
                        )
                    }
                    .padding(horizontal = spacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .padding(top = spacing.md, bottom = spacing.xs),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = title,
                        style = type.label,
                        color = if (isSelected) colors.ink else colors.inkSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
                Box(
                    modifier = Modifier
                        .height(sizes.tabUnderline)
                        .fillMaxWidth()
                        .graphicsLayer { alpha = underlineAlpha }
                        .clip(RoundedCornerShape(1.dp))
                        .background(accentBrush),
                )
            }
        }
    }
}

/**
 * A tab row with a quiet count beside each label. Counts follow the accent
 * token only while selected; otherwise they stay neutral.
 */
@Composable
fun GlassTabsWithCounts(
    tabs: List<Pair<String, Int>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (tabs.isEmpty()) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val radii = LocalSynaRadii.current
    val accentBrush = LocalSynaAccentBrush.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val dimAlpha = synaEnabledAlpha(enabled)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(dimAlpha)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = spacing.xs)
            .semantics { collectionInfo = CollectionInfo(rowCount = 1, columnCount = tabs.size) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEachIndexed { index, (title, count) ->
            val isSelected = index == selectedIndex
            val press = rememberSynaPressState(
                enabled = enabled,
                pressHaptic = false,
                releaseHaptic = false,
            )
            var focused by remember { mutableStateOf(false) }
            val tabShape = RoundedCornerShape(radii.xs)
            val pressTint by animateColorAsState(
                targetValue = if (press.pressed && enabled) {
                    colors.ink.copy(alpha = 0.04f)
                } else {
                    colors.transparent
                },
                animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
                label = "syna-tab-count-press-$index",
            )
            val underlineAlpha by animateFloatAsState(
                targetValue = if (isSelected) 1f else 0f,
                animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
                label = "syna-tab-count-underline-$index",
            )
            Column(
                modifier = Modifier
                    .width(IntrinsicSize.Max)
                    .clip(tabShape)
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
                                onSelect(index)
                            } else {
                                haptics.tap()
                            }
                        },
                    )
                    .synaFocusRing(visible = focused && enabled, shape = tabShape)
                    .semantics {
                        this.selected = isSelected
                        collectionItemInfo = CollectionItemInfo(
                            rowIndex = 0,
                            rowSpan = 1,
                            columnIndex = index,
                            columnSpan = 1,
                        )
                    }
                    .padding(horizontal = spacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .padding(top = spacing.md, bottom = spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = type.label,
                        color = if (isSelected) colors.ink else colors.inkSecondary,
                        maxLines = 2,
                    )
                    Text(
                        text = count.toString(),
                        style = type.mono,
                        color = if (isSelected) colors.accent else colors.inkTertiary,
                        modifier = Modifier.padding(start = spacing.xs),
                    )
                }
                Box(
                    modifier = Modifier
                        .height(sizes.tabUnderline)
                        .fillMaxWidth()
                        .graphicsLayer { alpha = underlineAlpha }
                        .clip(RoundedCornerShape(1.dp))
                        .background(accentBrush),
                )
            }
        }
    }
}
