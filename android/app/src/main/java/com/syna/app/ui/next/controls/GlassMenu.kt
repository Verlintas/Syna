package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.SynaOverlayStyle
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaElevation
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/** One row in a glass menu. */
data class GlassMenuItem(
    val label: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val supporting: String? = null,
    val trailing: String? = null,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val selected: Boolean = false,
    val leading: (@Composable () -> Unit)? = null,
)

/**
 * A glass menu anchored to its trigger. It is a popup, not a Material
 * DropdownMenu, and every row is a 48dp target with a hairline separator.
 */
@Composable
fun GlassMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    items: List<GlassMenuItem>,
    modifier: Modifier = Modifier,
    anchor: @Composable () -> Unit,
) {
    GlassPopover(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        anchor = anchor,
    ) {
        GlassMenuPanel(items = items, onDismissRequest = onDismissRequest)
    }
}

/** The panel by itself, for a menu rendered inside a sheet or custom popup. */
@Composable
fun GlassMenuPanel(
    items: List<GlassMenuItem>,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val elevation = LocalSynaElevation.current
    val type = LocalSynaTypography.current
    val haptics = rememberSynaHaptics()
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.lg)
    val hasIconColumn = items.any { it.icon != null || it.leading != null }
    Column(
        modifier = modifier
            .widthIn(min = sizes.menuMinWidth, max = sizes.menuMaxWidth)
            .synaGlass(
                shape = shape,
                tint = colors.sheet.copy(alpha = SynaOverlayStyle.SurfaceAlpha),
                emphasized = true,
                elevation = elevation.toast,
            )
            .synaRim(shape = shape, intensity = SynaOverlayStyle.RimIntensity)
            .padding(vertical = spacing.xs),
    ) {
        items.forEachIndexed { index, item ->
            val press = rememberSynaPressState(
                enabled = item.enabled,
                pressHaptic = false,
                releaseHaptic = false,
            )
            var focused by remember(item.label) { mutableStateOf(false) }
            val rowShape = RoundedCornerShape(radii.sm)
            val dimAlpha = synaEnabledAlpha(item.enabled)
            val pressTint by animateColorAsState(
                targetValue = if (press.pressed && item.enabled) {
                    colors.ink.copy(alpha = 0.05f)
                } else {
                    colors.transparent
                },
                animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
                label = "syna-menu-press-$index",
            )
            val foreground = when {
                !item.enabled -> colors.inkTertiary
                item.destructive -> colors.danger
                else -> colors.ink
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(dimAlpha)
                    .clip(rowShape)
                    .background(pressTint)
                    .synaPress(press)
                    .onFocusChanged { focused = it.isFocused }
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(
                        interactionSource = press.interactionSource,
                        indication = null,
                        enabled = item.enabled,
                        role = Role.Button,
                        onClick = {
                            if (item.destructive) haptics.warn() else haptics.confirm()
                            onDismissRequest()
                            item.onClick()
                        },
                    )
                    .synaFocusRing(visible = focused && item.enabled, shape = rowShape)
                    .semantics(mergeDescendants = true) {
                        if (item.selected) this.selected = true
                        // Destructive rows announce their tone instead of
                        // repeating the label as an onClick label.
                        if (item.destructive) stateDescription = "Destructive action"
                        if (!item.enabled) disabled()
                    }
                    .padding(horizontal = spacing.lg, vertical = spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasIconColumn) {
                    Box(
                        modifier = Modifier.size(sizes.iconMd),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (item.leading != null) {
                            item.leading()
                        } else if (item.icon != null) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = when {
                                    !item.enabled -> colors.inkTertiary
                                    item.destructive -> colors.danger
                                    else -> colors.accent
                                },
                                modifier = Modifier.size(sizes.iconSm),
                            )
                        }
                    }
                    Spacer(Modifier.size(spacing.md))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.label,
                        style = type.label,
                        color = foreground,
                        maxLines = 2,
                    )
                    if (item.supporting != null) {
                        Text(
                            text = item.supporting,
                            style = type.caption,
                            color = colors.inkTertiary,
                            maxLines = 2,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                }
                if (item.trailing != null) {
                    Text(
                        text = item.trailing,
                        style = type.mono,
                        color = colors.inkTertiary,
                        modifier = Modifier.padding(start = spacing.sm),
                    )
                }
                if (item.selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = if (item.enabled) colors.accent else colors.inkTertiary,
                        modifier = Modifier
                            .padding(start = spacing.sm)
                            .size(sizes.iconSm),
                    )
                }
            }
            if (index != items.lastIndex) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.lg)
                        .height(sizes.strokeHairline)
                        .background(colors.hairline.copy(alpha = SynaOverlayStyle.HairlineAlpha)),
                )
            }
        }
    }
}
