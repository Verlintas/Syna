package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MotionPhotosOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.accentSwatchBrush
import com.syna.app.ui.next.controls.GlassChip
import com.syna.app.ui.next.controls.GlassChipVariant
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSliderRow
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaColorTokens

/**
 * A compact appearance sheet: canvas swatches, accent chips, interface scale,
 * and reduced motion.
 * The copy stays out of the way; live changes and selected states are visible
 * in the swatches themselves.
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
    val largeText = LocalDensity.current.fontScale >= 1.45f
    var scaleDraft by remember(state.interfaceScale) {
        mutableFloatStateOf(state.interfaceScale)
    }
    GlassSheet(
        visible = true,
        onDismissRequest = onDismiss,
        title = "Appearance",
    ) {
        Text("Canvas", style = type.label, color = colors.ink)
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
            maxItemsInEachRow = if (largeText) 2 else 3,
        ) {
            SynaAppearance.options.forEach { option ->
                CanvasSwatch(
                    appearance = option,
                    accent = state.accent,
                    selected = state.appearance == option,
                    onClick = { actions.onAppearanceChange(option) },
                )
            }
        }
        Text(
            text = "Accent",
            style = type.label,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.lg),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            SynaAccent.options.forEach { accent ->
                GlassChip(
                    label = accent.label,
                    onClick = { actions.onAccentChange(accent) },
                    selected = state.accent == accent,
                    variant = GlassChipVariant.FILTER,
                    leading = {
                        Box(
                            modifier = Modifier
                                .size(13.dp)
                                .clip(CircleShape)
                                .background(accentSwatchBrush(accent, colors.isDark))
                                .border(0.7.dp, colors.hairlineStrong, CircleShape),
                        )
                    },
                )
            }
        }
        GlassSliderRow(
            label = "Interface scale",
            value = scaleDraft,
            onValueChange = { scaleDraft = it },
            onValueChangeFinished = { actions.onInterfaceScaleChange(scaleDraft) },
            valueText = "${(scaleDraft * 100).toInt()}%",
            valueRange = 0.80f..1.30f,
            steps = 9,
            modifier = Modifier.padding(top = spacing.lg),
        )
        Text(
            text = "Scales controls, spacing, and text together.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.xs),
        )
        GlassSwitchRow(
            label = "Reduce motion",
            checked = state.reducedMotion,
            onCheckedChange = actions.onReducedMotionChange,
            leadingIcon = Icons.Rounded.MotionPhotosOff,
        )
    }
}

@Composable
private fun CanvasSwatch(
    appearance: SynaAppearance,
    accent: SynaAccent,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val tokens = SynaColorTokens.forAppearance(appearance)
    Column(
        modifier = Modifier
            .width(if (LocalDensity.current.fontScale >= 1.45f) 132.dp else 104.dp)
            .clip(RoundedCornerShape(radii.sm))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(spacing.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .clip(RoundedCornerShape(radii.sm))
                .background(tokens.canvas)
                .border(
                    width = if (selected) 2.dp else 0.7.dp,
                    color = if (selected) colors.accent else colors.hairlineStrong,
                    shape = RoundedCornerShape(radii.sm),
                )
                .padding(spacing.xs),
            contentAlignment = Alignment.BottomStart,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 44.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(accentSwatchBrush(accent, tokens.isDark)),
            )
        }
        Text(
            text = appearance.label,
            style = type.caption,
            color = if (selected) colors.ink else colors.inkSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacing.xxs),
        )
    }
}
