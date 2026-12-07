package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MotionPhotosOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.accentSwatchBrush
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassRadioIndicator
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSliderRow
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance

/**
 * Appearance is a live sheet: changing the canvas, accent or type scale calls
 * the integration callback immediately, and the sample above the options is
 * painted with the same tokens as the screens behind it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceSettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = true,
        onDismissRequest = onDismiss,
        title = "Appearance",
        description = "Canvas, accent and type. Every themed element follows these tokens.",
    ) {
        AppearanceSample(state = state)
        Spacer(Modifier.height(spacing.lg))
        Text(
            text = "Canvas",
            style = type.label,
            color = colors.ink,
        )
        Text(
            text = "Pure canvases stay flat. Nebulas are the only appearances allowed " +
                "to paint a field, and that field never moves.",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = 2.dp),
        )
        Column(modifier = Modifier.padding(top = spacing.xs)) {
            SynaAppearance.options.forEach { option ->
                AppearanceChoice(
                    appearance = option,
                    selected = state.appearance == option,
                    onClick = { actions.onAppearanceChange(option) },
                )
            }
        }
        Spacer(Modifier.height(spacing.md))
        Text(
            text = "Accent",
            style = type.label,
            color = colors.ink,
        )
        Text(
            text = "The accent paints every selected state, icon, badge and illustration. " +
                "Rainbow is the only palette that flows; the others stay still.",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = 2.dp),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            SynaAccent.options.forEach { accent ->
                AccentChoice(
                    accent = accent,
                    selected = state.accent == accent,
                    onClick = { actions.onAccentChange(accent) },
                )
            }
        }
        Spacer(Modifier.height(spacing.md))
        Text(
            text = "Type",
            style = type.label,
            color = colors.ink,
        )
        GlassSliderRow(
            label = "Interface size",
            value = state.interfaceScale,
            onValueChange = actions.onInterfaceScaleChange,
            valueText = "${(state.interfaceScale * 100).toInt()}%",
            valueRange = 1f..2f,
            steps = 9,
        )
        GlassSliderRow(
            label = "Message text size",
            value = state.messageScale,
            onValueChange = actions.onMessageScaleChange,
            valueText = "${(state.messageScale * 100).toInt()}%",
            valueRange = 1f..2f,
            steps = 9,
        )
        GlassSwitchRow(
            label = "Reduce motion",
            checked = state.reducedMotion,
            onCheckedChange = actions.onReducedMotionChange,
            supporting = "Freezes the accent flow and removes nonessential transitions.",
            leadingIcon = Icons.Rounded.MotionPhotosOff,
        )
        Spacer(Modifier.height(spacing.md))
        Text(
            text = "A 200% setting is a supported layout, not an accessibility afterthought. " +
                "Buttons wrap and scroll rather than clip.",
            style = type.caption,
            color = colors.inkTertiary,
        )
    }
}

@Composable
private fun AppearanceSample(state: SettingsUiState) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.lg))
            .background(colors.surface)
            .padding(spacing.md),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Live preview",
                style = type.caption,
                color = colors.inkTertiary,
            )
            Text(
                text = "${state.appearance.label} · ${state.accent.label}",
                style = type.caption,
                color = colors.inkSecondary,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(
                        RoundedCornerShape(
                            topStart = radii.bubble,
                            topEnd = radii.bubble,
                            bottomStart = radii.bubbleTail,
                            bottomEnd = radii.bubble,
                        ),
                    )
                    .background(colors.bubbleIncoming)
                    .padding(spacing.sm),
            ) {
                Text(
                    text = "Every themed element follows the accent.",
                    style = type.bodySmall,
                    color = colors.bubbleIncomingInk,
                )
            }
            GlassButton(
                text = "Accent",
                onClick = {},
                variant = SynaButtonVariant.PRIMARY,
                size = SynaButtonSize.SMALL,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
            horizontalArrangement = Arrangement.End,
        ) {
            Box(
                modifier = Modifier
                    .clip(
                        RoundedCornerShape(
                            topStart = radii.bubble,
                            topEnd = radii.bubble,
                            bottomStart = radii.bubble,
                            bottomEnd = radii.bubbleTail,
                        ),
                    )
                    .background(colors.bubbleOutgoing)
                    .padding(spacing.sm),
            ) {
                Text(
                    text = "Read receipt and selected state included.",
                    style = type.bodySmall,
                    color = colors.bubbleOutgoingInk,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(sizes.badgeDot)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
            Text(
                text = "Accent mark",
                style = type.micro,
                color = colors.inkSecondary,
                modifier = Modifier.padding(start = spacing.xs),
            )
            Text(
                text = "Nickname",
                style = type.mono,
                color = colors.inkTertiary,
                modifier = Modifier.padding(start = spacing.md),
            )
        }
    }
}

@Composable
private fun AppearanceChoice(
    appearance: SynaAppearance,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clip(RoundedCornerShape(LocalSynaRadii.current.sm))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = spacing.xs, vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(sizes.listIconDisc)
                .clip(CircleShape)
                .background(
                    if (appearance.isDark) colors.surfaceSunken else colors.surfaceRaised,
                )
                .border(0.6.dp, colors.hairlineStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (appearance.isDark) {
                    Icons.Rounded.DarkMode
                } else {
                    Icons.Rounded.LightMode
                },
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(sizes.listIcon),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = spacing.sm),
        ) {
            Text(
                text = appearance.label,
                style = type.label,
                color = colors.ink,
            )
            Text(
                text = appearance.description,
                style = type.caption,
                color = colors.inkSecondary,
            )
        }
        GlassRadioIndicator(selected = selected)
    }
}

@Composable
private fun AccentChoice(
    accent: SynaAccent,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val brush = accentSwatchBrush(accent, colors.isDark)
    Column(
        modifier = Modifier
            .defaultMinSize(minWidth = 64.dp, minHeight = 64.dp)
            .clip(RoundedCornerShape(radii.sm))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = spacing.xxs, vertical = spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(brush)
                .border(
                    width = if (selected) 2.dp else 0.8.dp,
                    color = if (selected) colors.ink else colors.hairlineStrong,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = colors.onAccent,
                    modifier = Modifier.size(LocalSynaSizes.current.iconSm),
                )
            }
        }
        Text(
            text = accent.label,
            style = type.micro,
            color = if (selected) colors.ink else colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
