package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A plain content row. It is not glass: rows, cards and list bodies stay
 * neutral. Press feedback is a quiet tint, not a travelling highlight.
 *
 * One anatomy for every caller: a fixed `SynaSizes.listLeadingSlot` leading
 * slot, a `type.body` title, a `type.bodySmall` subtitle and one trailing
 * alignment line. The divider starts where the title starts and is skipped on
 * the last row (`isLast`), so a list never ends with a stray hairline.
 */
@Composable
fun GlassListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    showDivider: Boolean = true,
    dividerInset: Dp? = null,
    isLast: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.45f
    val shape = RoundedCornerShape(radii.md)
    val interactive = enabled && onClick != null
    val press = rememberSynaPressState(
        enabled = interactive,
        pressHaptic = true,
        releaseHaptic = false,
    )
    var focused by remember { mutableStateOf(false) }
    val dimAlpha = synaEnabledAlpha(enabled)
    val reduced = LocalSynaReducedMotion.current
    val pressTint by animateColorAsState(
        targetValue = when {
            press.pressed && enabled -> colors.ink.copy(alpha = 0.035f)
            selected -> colors.accentSoft
            else -> colors.transparent
        },
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-row-press",
    )
    // The title starts after the leading slot and its gap; the divider shares
    // that line so mixed icon/avatar lists do not look ragged.
    val autoDividerInset = if (leading != null) {
        spacing.lg + sizes.listLeadingSlot + spacing.md
    } else {
        spacing.lg
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(dimAlpha)
                .clip(shape)
                .background(pressTint)
                .onFocusChanged { focused = it.isFocused }
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = press.interactionSource,
                            indication = null,
                            enabled = enabled,
                            role = Role.Button,
                            onClick = onClick,
                        )
                    } else {
                        Modifier
                    },
                )
                .synaFocusRing(
                    visible = focused && interactive,
                    shape = shape,
                )
                .semantics {
                    // Only a row that can be chosen reports a selected state.
                    if (onClick != null) this.selected = selected
                    if (!enabled) disabled()
                }
                .defaultMinSize(minHeight = sizes.listRowMinHeight)
                .padding(horizontal = spacing.lg, vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            if (leading != null) {
                Box(
                    modifier = Modifier.widthIn(min = sizes.listLeadingSlot),
                    contentAlignment = Alignment.Center,
                ) {
                    leading()
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = type.body,
                    color = colors.ink,
                    // Rows grow with the font instead of clipping words. At
                    // 320dp/200% a short subtitle needs four to six lines.
                    maxLines = if (largeText) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                        maxLines = if (largeText) 6 else 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            if (trailing != null) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = sizes.listTrailingSlot)
                        .padding(start = spacing.sm),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    trailing()
                }
            }
        }
        if (showDivider && !isLast) {
            GlassDivider(insetStart = dividerInset ?: autoDividerInset)
        }
    }
}

/**
 * A settings row with a neutral icon disc and an optional trailing control.
 * The caller supplies a switch, chevron, value or nothing.
 */
@Composable
fun GlassSettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    GlassListRow(
        title = title,
        subtitle = subtitle,
        modifier = modifier,
        leading = {
            Box(
                modifier = Modifier
                    .size(sizes.listIconDisc)
                    .clip(CircleShape)
                    .background(colors.surfaceRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(sizes.listIcon),
                )
            }
        },
        trailing = trailing,
        onClick = onClick,
    )
}

/** A section label for a list. No card wrapper, no icon tile. */
@Composable
fun GlassListHeader(
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Text(
        text = label,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg, vertical = spacing.sm),
        style = type.caption,
        color = colors.inkTertiary,
        maxLines = 1,
    )
}

/** A one-pixel hairline with a token inset. */
@Composable
fun GlassDivider(
    modifier: Modifier = Modifier,
    insetStart: androidx.compose.ui.unit.Dp = 0.dp,
    insetEnd: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val colors = LocalSynaColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = insetStart, end = insetEnd)
            .height(LocalSynaSizes.current.strokeHairline)
            .background(colors.hairline),
    )
}
