package com.syna.app.ui.next.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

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
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(radii.md)
    val press = rememberSynaPressState(enabled = enabled, releaseHaptic = false)
    val hasSelection = options.contains(selected)

    androidx.compose.foundation.layout.Column(modifier = modifier.fillMaxWidth()) {
        if (fieldLabel != null) {
            Text(
                text = fieldLabel,
                style = type.caption,
                color = colors.inkSecondary,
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
                        .synaPress(press)
                        .synaGlass(
                            shape = shape,
                            tint = colors.fieldFill,
                            emphasized = expanded,
                            elevation = 4.dp,
                        )
                        .synaRim(shape = shape)
                        .clickable(
                            interactionSource = press.interactionSource,
                            indication = null,
                            enabled = enabled,
                            role = Role.DropdownList,
                            onClickLabel = fieldLabel ?: placeholder,
                            onClick = { expanded = !expanded },
                        )
                        .padding(horizontal = spacing.md, vertical = spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (leadingIcon != null) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = colors.inkTertiary,
                            modifier = Modifier
                                .padding(end = spacing.sm)
                                .size(sizes.iconSm),
                        )
                    }
                    Text(
                        text = if (hasSelection) label(selected) else placeholder,
                        style = type.body,
                        color = if (hasSelection) colors.ink else colors.inkTertiary,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier
                            .padding(start = spacing.sm)
                            .size(sizes.iconMd),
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
                        trailing = if (option == selected) "Selected" else null,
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
