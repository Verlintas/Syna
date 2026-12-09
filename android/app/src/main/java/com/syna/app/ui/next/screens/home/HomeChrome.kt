package com.syna.app.ui.next.screens.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.media.rememberAvatarImage
import com.syna.app.ui.next.state.home.ServerHealth
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.glass.synaAccentGlow
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.SynaMotion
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
 * active accent for the monogram, or the server's cached photo when one exists;
 * no screen supplies a literal tint.
 */
@Composable
fun ServerGlyph(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    health: ServerHealth = ServerHealth.HEALTHY,
    selected: Boolean = false,
    avatarPath: String? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val sizes = LocalSynaSizes.current
    val density = LocalDensity.current
    val reducedMotion = LocalSynaReducedMotion.current
    val avatar = rememberAvatarImage(avatarPath)
    val status by animateColorAsState(
        targetValue = when (health) {
            ServerHealth.HEALTHY -> colors.onlineStart
            ServerHealth.SYNCING -> colors.warning
            ServerHealth.OFFLINE -> colors.inkTertiary
            ServerHealth.UNKNOWN -> colors.inkTertiary
        },
        animationSpec = tween(SynaMotion.StateMs),
        label = "server-health",
    )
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
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 1f),
            ) {
                Text(
                    text = name.trim().take(1).uppercase().ifBlank { "S" },
                    style = type.title,
                    fontSize = (size.value * 0.4f).sp,
                    color = if (selected) colors.accent else colors.inkSecondary,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                )
            }
            Crossfade(
                targetState = avatar,
                modifier = Modifier.fillMaxSize(),
                animationSpec = if (reducedMotion) {
                    snap<Float>()
                } else {
                    tween(SynaMotion.StateMs)
                },
                label = "server-avatar",
            ) { image ->
                if (image != null) {
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(sizes.badgeDot)
                .then(
                    if (health == ServerHealth.SYNCING) {
                        // Glow uses the shared accent-glow default alpha; no
                        // screen-local opacity override.
                        Modifier.synaAccentGlow(
                            shape = CircleShape,
                            color = status,
                            elevation = 8.dp,
                        )
                    } else {
                        Modifier
                    },
                )
                .clip(CircleShape)
                .background(status)
                .border(1.5.dp, colors.canvas, CircleShape),
        )
    }
}

/**
 * The secondary brand mark used by empty states, app lock and loading chrome.
 * The onboarding hero uses the rainbow mask; secondary surfaces use the same
 * ring mark in quiet ink so the brand is present without competing with content.
 */
@Composable
fun TokenOrnament(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colors = LocalSynaColors.current
    com.syna.app.ui.next.theme.SynaLogoMark(
        modifier = modifier,
        rainbow = false,
        tint = if (compact) colors.inkTertiary else colors.inkSecondary,
    )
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
