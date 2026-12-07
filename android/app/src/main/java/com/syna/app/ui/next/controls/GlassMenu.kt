package com.syna.app.ui.next.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaElevation
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/** One row in a glass menu. */
data class GlassMenuItem(
    val label: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val supporting: String? = null,
    val trailing: String? = null,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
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
    val shape = RoundedCornerShape(radii.lg)
    Column(
        modifier = modifier
            .widthIn(min = sizes.menuMinWidth, max = sizes.menuMaxWidth)
            .synaGlass(
                shape = shape,
                tint = colors.sheet.copy(alpha = 0.94f),
                emphasized = true,
                elevation = elevation.toast,
            )
            .synaRim(shape = shape, intensity = 1.05f)
            .padding(vertical = spacing.xs),
    ) {
        items.forEachIndexed { index, item ->
            val interaction = remember(item.label) { MutableInteractionSource() }
            val foreground = when {
                !item.enabled -> colors.inkTertiary
                item.destructive -> colors.danger
                else -> colors.ink
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = item.enabled,
                        role = Role.Button,
                        onClickLabel = item.label,
                        onClick = {
                            haptics.tap()
                            onDismissRequest()
                            item.onClick()
                        },
                    )
                    .padding(horizontal = spacing.lg, vertical = spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.icon != null) {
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
                    androidx.compose.foundation.layout.Spacer(Modifier.size(spacing.md))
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
            }
            if (index != items.lastIndex) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.lg)
                        .height(sizes.strokeHairline)
                        .background(colors.hairline),
                )
            }
        }
    }
}
