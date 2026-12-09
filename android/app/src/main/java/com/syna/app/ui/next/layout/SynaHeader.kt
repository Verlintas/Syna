package com.syna.app.ui.next.layout

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * A screen header that grows instead of overlapping.
 *
 * On a phone the title gets the whole width and actions wrap on their own row.
 * On a tablet the actions move to the right, but they still use a FlowRow so a
 * 200% font setting cannot push them off-screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SynaHeader(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: (@Composable FlowRowScope.() -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.xl, vertical = spacing.md),
    ) {
        val wide = maxWidth >= com.syna.app.ui.next.theme.SynaDimens.breakpoints.mediumWidth
        val actionWidth = maxWidth * 0.52f
        val titleBlock: @Composable () -> Unit = {
            Column {
                if (eyebrow != null) {
                    Text(
                        text = eyebrow,
                        style = type.caption,
                        color = colors.inkTertiary,
                        modifier = Modifier.padding(bottom = spacing.xs),
                    )
                }
                Text(
                    text = title,
                    style = type.screenTitle,
                    color = colors.ink,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(top = spacing.xs),
                    )
                }
            }
        }

        if (wide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                if (leading != null) {
                    leading()
                    Spacer(Modifier.width(spacing.md))
                }
                Box(modifier = Modifier.weight(1f)) {
                    titleBlock()
                }
                if (actions != null) {
                    Spacer(Modifier.width(spacing.lg))
                    FlowRow(
                        modifier = Modifier.widthIn(max = actionWidth),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        content = actions,
                    )
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (leading != null) {
                    leading()
                    Spacer(Modifier.height(spacing.sm))
                }
                titleBlock()
                if (actions != null) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = spacing.md),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        content = actions,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SynaSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable FlowRowScope.() -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val wide = maxWidth >= com.syna.app.ui.next.theme.SynaDimens.sizes.sectionInlineWidth
        val titleBlock: @Composable () -> Unit = {
            Column {
                Text(text = title, style = type.heading, color = colors.ink)
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        if (wide) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { titleBlock() }
                if (trailing != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(spacing.xs),
                        content = trailing,
                    )
                }
            }
        } else {
            Column {
                titleBlock()
                if (trailing != null) {
                    FlowRow(
                        modifier = Modifier.padding(top = spacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(spacing.xs),
                        content = trailing,
                    )
                }
            }
        }
    }
}

/**
 * The one top-bar treatment shared by Chat, Settings, About, QR, Media,
 * Servers and Profile: no opaque band over the field. The scaffold already
 * paints the canvas or the chat wallpaper behind the header, so the bar stays
 * transparent and a single hairline marks the boundary.
 *
 * Headers are siblings of the scrolling content in [SynaScaffold], never an
 * overlay, so transparency cannot let content slide under a title.
 */
@Composable
fun Modifier.synaTopBarSurface(): Modifier {
    val colors = LocalSynaColors.current
    val hair = LocalSynaSpacing.current.hair
    return drawBehind {
        val stroke = hair.toPx()
        val y = size.height - stroke / 2f
        drawLine(
            color = colors.hairline,
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = stroke,
        )
    }
}

/** A full-bleed hairline under a header, with a token gap before it. */
@Composable
fun SynaHeaderRule(modifier: Modifier = Modifier) {
    val colors = LocalSynaColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(LocalSynaSpacing.current.hair)
            .background(colors.hairline),
    )
}

/** A section wrapper with a consistent gallery/settings rhythm. */
@Composable
fun SynaSection(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    trailing: (@Composable FlowRowScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val spacing = LocalSynaSpacing.current
    Column(modifier = modifier.fillMaxWidth()) {
        if (title != null) {
            SynaSectionHeader(title = title, subtitle = subtitle, trailing = trailing)
            Spacer(Modifier.height(spacing.md))
        }
        content()
    }
}

/** Screen-level title + description used by empty states and onboarding. */
@Composable
fun SynaPageIntro(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(modifier = modifier) {
        Text(text = title, style = type.display, color = colors.ink)
        Text(
            text = body,
            style = type.body,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}
