package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A select field with a custom popup. The trigger uses the same glass material
 * as the text fields; the menu uses GlassMenuPanel. No Material exposed
 * dropdown participates.
 */
@Composable
fun <T> GlassDropdown(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    fieldLabel: String? = null,
    placeholder: String = "Select",
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    var expanded by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(radii.md)
    val press = rememberSynaPressState(
        enabled = enabled,
        pressHaptic = true,
        releaseHaptic = false,
    )
    val hasSelection = options.contains(selected)
    val dimAlpha = synaEnabledAlpha(enabled)
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs, easing = SynaMotion.Standard),
        label = "syna-dropdown-chevron",
    )
    val leadingTint by animateColorAsState(
        targetValue = if (expanded || focused) colors.accent else colors.inkTertiary,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-dropdown-leading",
    )

    androidx.compose.foundation.layout.Column(modifier = modifier.fillMaxWidth()) {
        if (fieldLabel != null) {
            Text(
                text = fieldLabel,
                style = type.caption,
                color = if (enabled) colors.inkSecondary else colors.inkTertiary,
                modifier = Modifier.padding(start = spacing.xs, bottom = spacing.xs),
            )
        }
        GlassPopover(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            anchor = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = sizes.fieldMinHeight)
                        .alpha(dimAlpha)
                        .synaPress(press)
                        .synaGlass(
                            shape = shape,
                            tint = colors.fieldFill,
                            emphasized = expanded,
                            elevation = 4.dp,
                        )
                        .synaRim(
                            shape = shape,
                            glow = { press.glow.value },
                            intensity = if (expanded) 1.15f else 1f,
                        )
                        .onFocusChanged { focused = it.isFocused }
                        .clickable(
                            interactionSource = press.interactionSource,
                            indication = null,
                            enabled = enabled,
                            role = Role.DropdownList,
                            onClickLabel = fieldLabel ?: placeholder,
                            onClick = { expanded = !expanded },
                        )
                        .synaFocusRing(visible = focused && enabled, shape = shape)
                        .semantics {
                            stateDescription = when {
                                !enabled -> "Disabled"
                                expanded -> "Expanded"
                                else -> "Collapsed"
                            }
                        }
                        .padding(horizontal = spacing.md, vertical = spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (leadingIcon != null) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = leadingTint,
                            modifier = Modifier
                                .padding(end = spacing.sm)
                                .size(sizes.iconSm),
                        )
                    }
                    Text(
                        text = if (hasSelection) label(selected) else placeholder,
                        style = type.body,
                        color = if (enabled && hasSelection) colors.ink else colors.inkTertiary,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = if (enabled) colors.accent else colors.inkTertiary,
                        modifier = Modifier
                            .padding(start = spacing.sm)
                            .size(sizes.iconMd)
                            .graphicsLayer { rotationZ = chevronRotation },
                    )
                }
            },
        ) {
            GlassMenuPanel(
                items = options.map { option ->
                    GlassMenuItem(
                        label = label(option),
                        onClick = {
                            onSelect(option)
                            expanded = false
                        },
                        selected = option == selected,
                    )
                },
                onDismissRequest = { expanded = false },
            )
        }
    }
}

/** A string dropdown convenience for the gallery and simple settings. */
@Composable
fun GlassDropdownStrings(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    fieldLabel: String? = null,
    leadingIcon: ImageVector? = null,
) {
    GlassDropdown(
        options = options,
        selected = selected,
        onSelect = onSelect,
        label = { it },
        modifier = modifier,
        fieldLabel = fieldLabel,
        leadingIcon = leadingIcon,
    )
}

/** An unselected dropdown is a useful empty state, not a separate control. */
@Composable
fun GlassDropdownEmpty(
    modifier: Modifier = Modifier,
    label: String = "No options",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.fieldFill.copy(alpha = 0.4f))
            .padding(spacing.md),
    ) {
        Text(
            text = label,
            style = type.bodySmall,
            color = colors.inkTertiary,
        )
    }
}
