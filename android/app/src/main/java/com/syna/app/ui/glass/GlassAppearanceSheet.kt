package com.syna.app.ui.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Appearance sheet. Backgrounds are small preview cards; theme colours are
 * the only place a row of accent fills appears. Nothing here is glass except
 * the Done action.
 */
@Composable
fun AppearanceSheetContent(
    appearance: GlassAppearance,
    accent: GlassAccent,
    onAppearance: (GlassAppearance) -> Unit,
    onAccent: (GlassAccent) -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Appearance",
                style = type.heading,
                color = colors.ink,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            GlassActionButton(
                text = "Done",
                onClick = onClose,
            )
        }

        SectionLabel("Background")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassAppearance.pureOptions.forEach { option ->
                BackgroundSwatch(
                    option = option,
                    selected = option == appearance,
                    onClick = { onAppearance(option) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        SectionLabel("Custom")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassAppearance.customOptions.forEach { option ->
                NebulaSwatch(
                    option = option,
                    selected = option == appearance,
                    onClick = { onAppearance(option) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        SectionLabel("Theme color")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            GlassAccent.options.forEach { option ->
                AccentChip(
                    option = option,
                    selected = option == accent,
                    onClick = { onAccent(option) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun SectionLabel(text: String) {
    val colors = LocalGlassColors.current
    Text(
        text = text,
        style = LocalGlassType.current.caption.copy(fontSize = 12.sp),
        color = colors.inkTertiary,
        modifier = Modifier.padding(top = 22.dp, bottom = 10.dp),
    )
}

@Composable
private fun BackgroundSwatch(
    option: GlassAppearance,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val haptic = rememberGlassHaptic()
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .border(
                width = if (selected) 1.2.dp else 0.6.dp,
                color = if (selected) colors.ink else colors.hairline,
                shape = shape,
            )
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = {
                    haptic.tap()
                    onClick()
                },
            )
            .padding(6.dp),
    ) {
        PurePreview(
            option = option,
            modifier = Modifier
                .fillMaxWidth()
                .height(82.dp)
                .clip(RoundedCornerShape(12.dp)),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, end = 2.dp, top = 7.dp, bottom = 3.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = option.label,
                style = type.caption.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
                color = colors.inkSecondary,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = colors.ink,
                    modifier = Modifier
                        .padding(start = 3.dp)
                        .size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun PurePreview(
    option: GlassAppearance,
    modifier: Modifier = Modifier,
) {
    val paper = option == GlassAppearance.PURE_PAPER
    val background = when (option) {
        GlassAppearance.PURE_BLACK -> Color(0xFF050506)
        GlassAppearance.PURE_PAPER -> Color(0xFFF4F4F5)
        else -> Color(0xFF151518)
    }
    val previewInk = if (paper) Color(0xB30B0B0C) else Color(0xCCF5F5F7)
    val pill = if (paper) Color(0xFF111214) else Color(0xFFF1EDE4)
    Box(modifier = modifier.background(background)) {
        Text(
            text = "Aa",
            style = LocalGlassType.current.title.copy(
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = previewInk,
            modifier = Modifier.padding(9.dp),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(9.dp)
                .width(48.dp)
                .height(20.dp)
                .clip(CircleShape)
                .background(pill),
        )
    }
}

@Composable
private fun NebulaSwatch(
    option: GlassAppearance,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val haptic = rememberGlassHaptic()
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(18.dp)
    val warm = option == GlassAppearance.NEBULA_EMBER
    Column(
        modifier = modifier
            .clip(shape)
            .border(
                width = if (selected) 1.2.dp else 0.6.dp,
                color = if (selected) colors.ink else colors.hairline,
                shape = shape,
            )
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = {
                    haptic.tap()
                    onClick()
                },
            )
            .padding(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(if (warm) Color(0xFF060505) else Color(0xFF050506)),
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val palette = if (warm) {
                    listOf(
                        Color(0xFFFF6B5F),
                        Color(0xFFFF9D4D),
                        Color(0xFFFF4F9A),
                        Color(0xFFC44BFF),
                        Color(0xFFFFD08A),
                    )
                } else {
                    listOf(
                        Color(0xFF4DE1FF),
                        Color(0xFF7C5CFF),
                        Color(0xFFC44BFF),
                        Color(0xFFFF4F9A),
                        Color(0xFF5EF2C4),
                    )
                }
                palette.forEachIndexed { index, color ->
                    val cx = size.width * (0.16f + 0.68f * ((index * 0.37f + 0.12f) % 1f))
                    val cy = size.height * (0.28f + 0.66f * ((index * 0.53f + 0.21f) % 1f))
                    val radius = size.minDimension * (0.50f - index * 0.045f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                color.copy(alpha = 0.55f),
                                color.copy(alpha = 0.14f),
                                Color.Transparent,
                            ),
                            center = Offset(cx, cy),
                            radius = radius,
                        ),
                        radius = radius,
                        center = Offset(cx, cy),
                    )
                }
            }
            Text(
                text = "Aa",
                style = type.title.copy(
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Color.White.copy(alpha = 0.82f),
                modifier = Modifier.padding(9.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, end = 2.dp, top = 7.dp, bottom = 3.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = option.label,
                style = type.caption.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
                color = colors.inkSecondary,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = colors.ink,
                    modifier = Modifier
                        .padding(start = 3.dp)
                        .size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun AccentChip(
    option: GlassAccent,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val haptic = rememberGlassHaptic()
    val interaction = remember { MutableInteractionSource() }
    val brush = rememberGlassAccentChipBrush(option, colors.isDark)
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = {
                    haptic.tap()
                    onClick()
                },
            )
            .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(46.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .border(1.5.dp, colors.ink, CircleShape),
                )
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(brush)
                    .border(0.5.dp, colors.hairline, CircleShape),
            )
        }
        Text(
            text = option.label,
            style = type.caption.copy(fontSize = 10.sp),
            color = if (selected) colors.ink else colors.inkTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}
