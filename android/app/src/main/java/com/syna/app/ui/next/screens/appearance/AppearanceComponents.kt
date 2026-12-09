package com.syna.app.ui.next.screens.appearance

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.accentSwatchBrush
import com.syna.app.ui.next.controls.GlassAccentText
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassUnreadCount
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.glass.SynaPanel
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.screens.home.TokenOrnament
import com.syna.app.ui.next.state.home.AppearanceScreenState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAccentTokens
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaColorTokens
import com.syna.app.ui.next.theme.SynaColors
import com.syna.app.ui.next.theme.drawSynaCanvas
import com.syna.app.ui.next.theme.withAccent

/**
 * Resolve one appearance+accent pair for a miniature. This is the same token
 * source the root theme uses; the screen never declares a preview colour.
 */
@Composable
internal fun appearancePreviewColors(
    appearance: SynaAppearance,
    accent: SynaAccent,
): SynaColors = remember(appearance, accent) {
    SynaColorTokens.forAppearance(appearance).withAccent(
        SynaAccentTokens.scheme(accent, appearance.isDark),
    )
}

/**
 * A selectable canvas tile.
 *
 * The miniature is painted by `drawSynaCanvas`, so pure and nebula options look
 * exactly like the real background. Selection state is expressed with the
 * active accent rim, not a literal colour.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceOptionTile(
    option: SynaAppearance,
    selected: Boolean,
    accent: SynaAccent,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val press = rememberSynaPressState(enabled = true, releaseHaptic = false)
    val shape = RoundedCornerShape(radii.lg)
    val previewColors = appearancePreviewColors(option, accent)

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = sizes.touchTarget)
            .synaPress(press)
            .synaGlass(
                shape = shape,
                tint = colors.glassFill,
                emphasized = selected,
                elevation = 6.dp,
            )
            .synaRim(shape = shape, intensity = if (selected) 1.2f else 1f)
            .clip(shape)
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClickLabel = "${option.label} appearance",
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .padding(spacing.sm),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp)
                    .clip(RoundedCornerShape(radii.md))
                    .border(0.6.dp, colors.hairline, RoundedCornerShape(radii.md)),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawSynaCanvas(colors = previewColors, appearance = option)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(spacing.sm)
                        .width(46.dp)
                        .height(5.dp)
                        .clip(RoundedCornerShape(radii.pill))
                        .background(
                            Brush.horizontalGradient(
                                previewColors.accentStops.ifEmpty {
                                    listOf(previewColors.accent, previewColors.accent)
                                },
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(spacing.sm)
                        .size(sizes.badgeDot)
                        .clip(CircleShape)
                        .background(previewColors.ink.copy(alpha = 0.6f)),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                Text(
                    text = option.label,
                    style = type.label,
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(sizes.iconXs),
                    )
                }
            }
        }
    }
}

/**
 * A selectable accent tile. The swatch is the palette itself (closed, so it
 * cannot show a seam) and the label remains neutral.
 */
@Composable
fun AccentOptionTile(
    option: SynaAccent,
    selected: Boolean,
    dark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val press = rememberSynaPressState(enabled = true, releaseHaptic = false)
    val shape = RoundedCornerShape(radii.md)
    val swatch = remember(option, dark) { accentSwatchBrush(option, dark) }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = sizes.touchTarget)
            .synaPress(press)
            .synaGlass(
                shape = shape,
                tint = colors.glassFill,
                emphasized = selected,
                elevation = 4.dp,
            )
            .synaRim(shape = shape, intensity = if (selected) 1.16f else 1f)
            .clip(shape)
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClickLabel = "${option.label} accent",
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .padding(spacing.md),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(26.dp)
                        .clip(RoundedCornerShape(radii.pill))
                        .background(swatch)
                        .border(0.6.dp, colors.hairline, RoundedCornerShape(radii.pill)),
                )
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(sizes.iconSm),
                    )
                }
            }
            Text(
                text = option.label,
                style = type.label,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
    }
}

/**
 * Live token proof. Everything below reads the currently applied theme:
 * heading ink, accent text, icon tint, unread pastel, presence ring, button
 * fill, badge and illustration. When the picker changes, this panel repaints
 * with no screen-local colour.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemeTokenProof(
    state: AppearanceScreenState,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    SynaPanel(modifier = modifier) {
        Column(modifier = Modifier.padding(spacing.lg)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Text(
                    text = "Live token proof",
                    style = type.title,
                    color = colors.ink,
                    modifier = Modifier.weight(1f),
                )
                GlassBadge(text = "Live", tone = GlassBadgeTone.ACCENT)
            }
            Text(
                text = "Text, glyphs, badges, presence and the illustration below all resolve from " +
                    "the active appearance and accent.",
                style = type.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.padding(top = spacing.xs),
            )

            FlowRow(
                modifier = Modifier.padding(top = spacing.md),
                horizontalArrangement = Arrangement.spacedBy(spacing.md),
                verticalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                GlassAvatar(
                    initials = "AM",
                    online = true,
                    selected = true,
                    size = sizes.avatarLg,
                )
                // Neutral sample mark: this is not a real server from the
                // account, so it must not borrow the active server's name or
                // health. The caption names it as a sample.
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ServerGlyph(
                        name = "Sample server",
                        size = 44.dp,
                        health = com.syna.app.ui.next.state.home.ServerHealth.UNKNOWN,
                        selected = false,
                    )
                    Text(
                        text = "Sample server",
                        style = type.micro,
                        color = colors.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = spacing.xxs),
                    )
                }
                GlassUnreadCount(count = 128)
                GlassBadge(
                    text = "ACCENT BADGE",
                    tone = GlassBadgeTone.ACCENT,
                )
                GlassBadge(
                    text = "ONLINE",
                    tone = GlassBadgeTone.SUCCESS,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.lg),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(LocalSynaRadii.current.md))
                        .background(colors.surfaceRaised)
                        .padding(spacing.md),
                ) {
                    Column {
                        GlassAccentText(text = "The accent is live", selected = true)
                        Text(
                            text = "Selected · ${state.appearance.label} · ${state.accent.label}",
                            style = type.mono,
                            color = colors.inkSecondary,
                            modifier = Modifier.padding(top = spacing.xs),
                        )
                    }
                }
                TokenOrnament(modifier = Modifier.size(82.dp))
            }

            FlowRow(
                modifier = Modifier.padding(top = spacing.md),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                GlassButton(
                    text = "Primary action",
                    onClick = {},
                    size = SynaButtonSize.SMALL,
                )
                GlassButton(
                    text = "Tonal",
                    onClick = {},
                    variant = SynaButtonVariant.TONAL,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.Palette,
                )
                GlassButton(
                    text = "Ghost",
                    onClick = {},
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                )
            }
        }
    }
}
