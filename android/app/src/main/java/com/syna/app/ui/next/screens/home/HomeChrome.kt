package com.syna.app.ui.next.screens.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.state.home.ServerHealth
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme

/**
 * Preview-only frame. Production hosts supply SynaTheme above the screen; the
 * review hosts use this so a preview can force an appearance, accent or font
 * scale without an activity.
 */
@Composable
fun PreviewThemeFrame(
    appearance: SynaAppearance = SynaAppearance.default,
    accent: SynaAccent = SynaAccent.default,
    reducedMotion: Boolean = false,
    fontScale: Float? = null,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val themed: @Composable () -> Unit = {
        SynaTheme(
            appearance = appearance,
            accent = accent,
            reducedMotion = reducedMotion,
            content = content,
        )
    }
    if (fontScale == null) {
        themed()
    } else {
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, fontScale = fontScale),
            content = themed,
        )
    }
}

enum class InlineNoticeTone {
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
}

/**
 * A plain inline notice. It is not a nested card: it has no surface fill and no
 * shadow, only an accent-toned glyph and readable copy. Used for pairing trust
 * warnings, search failures and lock-screen errors.
 */
@Composable
fun InlineNotice(
    text: String,
    modifier: Modifier = Modifier,
    tone: InlineNoticeTone = InlineNoticeTone.INFO,
    title: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val accentBrush = LocalSynaAccentBrush.current
    val tint = when (tone) {
        InlineNoticeTone.INFO -> colors.accent
        InlineNoticeTone.SUCCESS -> colors.success
        InlineNoticeTone.WARNING -> colors.warning
        InlineNoticeTone.ERROR -> colors.danger
    }
    val icon = when (tone) {
        InlineNoticeTone.INFO -> Icons.Rounded.Info
        InlineNoticeTone.SUCCESS -> Icons.Rounded.CheckCircle
        InlineNoticeTone.WARNING -> Icons.Rounded.WarningAmber
        InlineNoticeTone.ERROR -> Icons.Rounded.ErrorOutline
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            if (tone == InlineNoticeTone.INFO) {
                AccentNoticeGlyph()
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(sizes.iconSm),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                if (title != null) {
                    Text(
                        text = title,
                        style = type.label,
                        color = colors.ink,
                    )
                    Text(
                        text = text,
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                } else {
                    Text(
                        text = text,
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
        if (action != null) {
            FlowRow(
                modifier = Modifier.padding(top = spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                Spacer(Modifier.size(0.dp))
                action()
            }
        }
    }
    if (tone == InlineNoticeTone.INFO) {
        Spacer(Modifier.height(0.dp))
        AccentNoticeUnderline(brush = accentBrush)
    }
}

@Composable
private fun AccentNoticeGlyph() {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    Box(
        modifier = Modifier
            .padding(top = 1.dp)
            .size(sizes.iconSm)
            .clip(CircleShape)
            .background(colors.accentSoft),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(sizes.badgeDot)
                .clip(CircleShape)
                .background(colors.accent),
        )
    }
}

@Composable
private fun AccentNoticeUnderline(brush: androidx.compose.ui.graphics.Brush) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = LocalSynaSpacing.current.xs)
            .height(1.dp)
            .background(brush),
    )
}

/**
 * A server mark for the switcher, profile card and review step. It uses the
 * active accent for the monogram; no screen supplies a literal tint.
 */
@Composable
fun ServerGlyph(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    health: ServerHealth = ServerHealth.HEALTHY,
    selected: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val sizes = LocalSynaSizes.current
    val status = when (health) {
        ServerHealth.HEALTHY -> colors.onlineStart
        ServerHealth.SYNCING -> colors.warning
        ServerHealth.OFFLINE -> colors.inkTertiary
        ServerHealth.UNKNOWN -> colors.inkTertiary
    }
    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(size)
                .clip(CircleShape)
                .background(if (selected) colors.accentSoft else colors.surfaceRaised)
                .border(
                    width = if (selected) sizes.strokeFocus else sizes.strokeHairline,
                    color = if (selected) colors.accent else colors.hairline,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.trim().take(1).uppercase().ifBlank { "S" },
                style = type.title,
                color = if (selected) colors.accent else colors.inkSecondary,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(sizes.badgeDot)
                .clip(CircleShape)
                .background(status)
                .border(1.5.dp, colors.canvas, CircleShape),
        )
    }
}

/**
 * A still token illustration used by empty states and onboarding. The arcs use
 * the live accent brush; the ring uses the online token. Nothing moves.
 */
@Composable
fun TokenOrnament(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val accentBrush = LocalSynaAccentBrush.current
    val sizes = LocalSynaSizes.current
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val maxRadius = size.minDimension / 2f
        val outer = maxRadius * 0.92f
        val middle = maxRadius * 0.64f
        val inner = maxRadius * 0.36f
        drawCircle(
            color = colors.hairline,
            radius = outer,
            center = center,
            style = Stroke(width = sizes.strokeHairline.toPx()),
        )
        drawArc(
            brush = accentBrush,
            startAngle = 205f,
            sweepAngle = 96f,
            useCenter = false,
            topLeft = Offset(center.x - middle, center.y - middle),
            size = Size(middle * 2f, middle * 2f),
            style = Stroke(width = sizes.strokeStrong.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
        drawArc(
            color = colors.onlineEnd.copy(alpha = 0.42f),
            startAngle = 20f,
            sweepAngle = 62f,
            useCenter = false,
            topLeft = Offset(center.x - inner, center.y - inner),
            size = Size(inner * 2f, inner * 2f),
            style = Stroke(width = sizes.strokeHairline.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
        if (!compact) {
            drawCircle(
                color = colors.accent,
                radius = (sizes.badgeDot.toPx()) * 0.7f,
                center = Offset(center.x + middle * 0.78f, center.y - middle * 0.62f),
            )
            drawCircle(
                color = colors.onlineStart.copy(alpha = 0.7f),
                radius = (sizes.badgeDot.toPx()) * 0.45f,
                center = Offset(center.x - middle * 0.8f, center.y + middle * 0.42f),
            )
        }
    }
}

/**
 * A framed preview used by the review hosts. It is a solid neutral panel, not
 * glass, because it is content rather than a control.
 */
@Composable
fun ReviewPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.lg))
            .background(colors.surface)
            .border(0.6.dp, colors.hairline, RoundedCornerShape(radii.lg))
            .padding(spacing.lg),
        content = content,
    )
}

/** A section label with an optional trailing count, no card wrapper. */
@Composable
fun HomeSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg, vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        Text(
            text = text,
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        if (count != null && count > 0) {
            GlassBadge(text = count.toString(), tone = GlassBadgeTone.NEUTRAL)
        }
        if (trailing != null) trailing()
    }
}

/** A tiny live token chip used by the appearance preview. */
@Composable
fun TokenLiveBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    GlassBadge(
        text = text,
        modifier = modifier,
        tone = GlassBadgeTone.NEUTRAL,
    )
}

/** A full-width hairline with no implicit inset. */
@Composable
fun HomeHairline(modifier: Modifier = Modifier) {
    val colors = LocalSynaColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(colors.hairline),
    )
}

/** Supporting copy for a screen's end, instead of a dead bottom. */
@Composable
fun ScreenFootnote(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Text(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg, vertical = spacing.md),
        style = type.caption,
        color = colors.inkTertiary,
    )
}
