package com.syna.app.ui.next.controls

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.SynaOverlayStyle
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * A tooltip anchored to a glass info button. It is a custom popover, not a
 * Material TooltipBox, and the bubble uses the same glass rim as the rest of
 * the kit. The anchor is always a 48dp target.
 */
@Composable
fun GlassTooltip(
    text: String,
    modifier: Modifier = Modifier,
    contentDescription: String = "More information",
    icon: ImageVector = Icons.Rounded.Info,
) {
    var expanded by remember { mutableStateOf(false) }
    GlassPopover(
        expanded = expanded,
        onDismissRequest = { expanded = false },
        modifier = modifier,
        anchor = {
            GlassIconButton(
                icon = icon,
                contentDescription = contentDescription,
                onClick = { expanded = !expanded },
                size = 44.dp,
                iconSize = 17.dp,
                tone = SynaIconTone.GLASS,
            )
        },
    ) {
        GlassTooltipBubble(text = text)
    }
}

/** The bubble alone, for tooltips triggered by long-press or hover. */
@Composable
fun GlassTooltipBubble(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val shape = RoundedCornerShape(radii.md)
    Box(
        modifier = modifier
            .widthIn(max = 280.dp)
            .synaGlass(
                shape = shape,
                tint = colors.sheet.copy(alpha = SynaOverlayStyle.SurfaceAlpha),
                emphasized = true,
                elevation = 12.dp,
            )
            .synaRim(shape = shape, intensity = SynaOverlayStyle.RimIntensity)
            .padding(horizontal = spacing.md, vertical = spacing.sm),
    ) {
        Text(
            text = text,
            style = type.caption,
            color = colors.ink,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
