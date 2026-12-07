package com.syna.app.ui.next.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

enum class GlassBadgeTone {
    NEUTRAL,
    ACCENT,
    DANGER,
    SUCCESS,
    WARNING,
}

/**
 * A small, non-interactive status badge. The accent tone is a static closed
 * gradient; badges do not carry their own animation.
 */
@Composable
fun GlassBadge(
    text: String,
    modifier: Modifier = Modifier,
    tone: GlassBadgeTone = GlassBadgeTone.NEUTRAL,
    icon: ImageVector? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val accentBrush = LocalSynaAccentBrush.current
    val shape = RoundedCornerShape(radii.pill)
    val background: Brush? = if (tone == GlassBadgeTone.ACCENT) accentBrush else null
    val fill = when (tone) {
        GlassBadgeTone.NEUTRAL -> colors.surfaceRaised
        GlassBadgeTone.DANGER -> colors.danger.copy(alpha = 0.14f)
        GlassBadgeTone.SUCCESS -> colors.success.copy(alpha = 0.14f)
        GlassBadgeTone.WARNING -> colors.warning.copy(alpha = 0.16f)
        GlassBadgeTone.ACCENT -> colors.transparent
    }
    val foreground = when (tone) {
        GlassBadgeTone.ACCENT -> colors.onAccent
        GlassBadgeTone.DANGER -> colors.danger
        GlassBadgeTone.SUCCESS -> colors.success
        GlassBadgeTone.WARNING -> colors.warning
        GlassBadgeTone.NEUTRAL -> colors.inkSecondary
    }
    Row(
        modifier = modifier
            .then(
                if (background != null) {
                    Modifier.background(brush = background, shape = shape)
                } else {
                    Modifier
                        .background(fill, shape)
                        .border(0.6.dp, colors.hairline, shape)
                },
            )
            .defaultMinSize(minHeight = sizes.badgeMinHeight)
            .padding(horizontal = spacing.sm, vertical = sizes.badgeVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(sizes.badgeIcon),
            )
        }
        Text(
            text = text,
            style = type.caption,
            color = foreground,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Unread count pill. Rainbow uses the dedicated pastel token list; the other
 * accents close their own palette. Zero is not drawn at all.
 */
@Composable
fun GlassUnreadCount(
    count: Int,
    modifier: Modifier = Modifier,
    max: Int = 99,
) {
    if (count <= 0) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val label = if (count > max) "$max+" else count.toString()
    val brush = remember(colors.unreadStops) {
        Brush.horizontalGradient(colors.unreadStops)
    }
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = sizes.unreadMinWidth, minHeight = sizes.unreadMinHeight)
            .background(brush = brush, shape = RoundedCornerShape(radii.pill))
            .border(
                0.5.dp,
                colors.onAccent.copy(alpha = 0.12f),
                RoundedCornerShape(radii.pill),
            )
            .padding(horizontal = sizes.unreadHorizontalPadding, vertical = sizes.unreadVerticalPadding)
            .semantics { contentDescription = "$count unread" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = type.micro,
            color = colors.unreadInk,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

/** A neutral count capsule for tabs and section headers. */
@Composable
fun GlassCount(
    count: Int,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = sizes.unreadMinWidth, minHeight = sizes.unreadMinHeight)
            .background(
                if (emphasized) colors.accentSoft else colors.surfaceRaised,
                RoundedCornerShape(radii.pill),
            )
            .padding(horizontal = sizes.unreadHorizontalPadding, vertical = sizes.unreadVerticalPadding / 2f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (count > 99) "99+" else count.toString(),
            style = type.micro,
            color = if (emphasized) colors.accent else colors.inkTertiary,
            maxLines = 1,
        )
    }
}
