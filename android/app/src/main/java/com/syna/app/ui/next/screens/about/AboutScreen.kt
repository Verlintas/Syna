package com.syna.app.ui.next.screens.about

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassListHeader
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.SynaPanel
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.layout.synaTopBarSurface
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.chat.AboutActions
import com.syna.app.ui.next.state.chat.AboutLibraryUi
import com.syna.app.ui.next.state.chat.AboutLinkUi
import com.syna.app.ui.next.state.chat.AboutUiState
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaLogoMark
import com.syna.app.ui.next.theme.SynaMotion

/**
 * About is a privacy and build-integrity page, not a marketing page. It states
 * what the protocol does, what the server can see, which build is installed and
 * which third-party code is inside it.
 *
 * Every card is the same [SynaPanel] and every informational row is the same
 * [GlassListRow]; the hero is the only content-shaped block. Badge rows use
 * FlowRow so a 320dp/200% viewport wraps instead of clipping.
 */
@Composable
fun AboutScreen(
    state: AboutUiState,
    actions: AboutActions = AboutActions(),
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    SynaWithViewport(modifier = modifier) { viewport ->
        val gutter = viewport.gutter
        val listState = rememberLazyListState()
        val scrolled by remember {
            derivedStateOf {
                listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0
            }
        }
        SynaScaffold(
            header = {
                AboutTopBar(
                    gutter = gutter,
                    showDivider = scrolled,
                    onBack = actions.onBack,
                    onCopyVersion = actions.onCopyVersion,
                )
            },
        ) { contentModifier ->
            Box(
                modifier = contentModifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .widthIn(max = viewport.contentMaxWidth)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = spacing.xxxl),
                ) {
                    item(key = "hero") {
                        AboutHero(state = state, gutter = gutter)
                    }
                    item(key = "security-header") {
                        AboutSectionLabel(label = "Security", gutter = gutter)
                    }
                    item(key = "security") {
                        SecurityCard(
                            state = state,
                            modifier = Modifier.padding(horizontal = gutter),
                        )
                    }
                    item(key = "build-header") {
                        AboutSectionLabel(label = "Build", gutter = gutter)
                    }
                    item(key = "build") {
                        BuildCard(
                            state = state,
                            onCopy = actions.onCopyDiagnostics,
                            modifier = Modifier.padding(horizontal = gutter),
                        )
                    }
                    if (state.links.isNotEmpty()) {
                        item(key = "links-header") {
                            AboutSectionLabel(label = "Privacy and source", gutter = gutter)
                        }
                        item(key = "links") {
                            AboutLinks(
                                links = state.links,
                                onOpen = actions.onOpenLink,
                                modifier = Modifier.padding(horizontal = gutter),
                            )
                        }
                    }
                    item(key = "libraries-header") {
                        AboutSectionLabel(label = "Software and licenses", gutter = gutter)
                    }
                    item(key = "libraries") {
                        LibrariesCard(
                            libraries = state.libraries,
                            modifier = Modifier.padding(horizontal = gutter),
                        )
                    }
                    item(key = "footer") {
                        Text(
                            text = "Syna keeps the keys on the edges. This server sees " +
                                "ciphertext, routing metadata and the minimum needed to deliver " +
                                "a message.",
                            style = type.caption,
                            color = colors.inkTertiary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = gutter + spacing.lg, vertical = spacing.xxl),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutTopBar(
    gutter: Dp,
    showDivider: Boolean,
    onBack: () -> Unit,
    onCopyVersion: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val dividerAlpha by animateFloatAsState(
        targetValue = if (showDivider) 1f else 0f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "about-topbar-divider",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .synaTopBarSurface(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = gutter, vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                onClick = onBack,
                size = sizes.touchTarget,
                iconSize = sizes.iconLg,
                tone = SynaIconTone.GLASS,
            )
            Text(
                text = "About Syna",
                style = type.screenTitle,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = spacing.xs)
                    .semantics { heading() },
            )
            GlassIconButton(
                icon = Icons.Rounded.ContentCopy,
                contentDescription = "Copy version information",
                onClick = onCopyVersion,
                size = sizes.touchTarget,
                iconSize = sizes.iconMd,
                tone = SynaIconTone.GLASS,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(sizes.strokeHairline)
                .background(colors.hairline.copy(alpha = dividerAlpha)),
        )
    }
}

@Composable
private fun AboutSectionLabel(
    label: String,
    gutter: Dp,
) {
    // GlassListHeader adds spacing.lg of its own; cards are inset by the gutter,
    // so this lands the label on the row title inside the card.
    GlassListHeader(
        label = label,
        modifier = Modifier
            .padding(horizontal = gutter)
            .semantics { heading() },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutHero(
    state: AboutUiState,
    gutter: Dp,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = gutter, vertical = spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SynaLogoMark(
            modifier = Modifier.size(92.dp),
            rainbow = true,
        )
        Text(
            text = state.appName,
            style = type.display,
            color = colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(top = spacing.md)
                .semantics { heading() },
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            GlassBadge(
                text = "Version ${state.versionName}",
                tone = GlassBadgeTone.NEUTRAL,
            )
            GlassBadge(
                text = state.buildType,
                tone = GlassBadgeTone.ACCENT,
            )
        }
        Text(
            text = state.channel,
            style = type.caption,
            color = colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacing.xs),
        )
        Text(
            text = "A private, end-to-end encrypted messenger built around a signed " +
                "group protocol.",
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .widthIn(max = 380.dp)
                .padding(top = spacing.md),
        )
        Text(
            text = "Syna ID · ${state.synaId}",
            style = type.mono,
            color = colors.inkTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacing.xs),
        )
        if (state.serverName.isNotBlank()) {
            FlowRow(
                modifier = Modifier.padding(top = spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(spacing.xs, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                ServerGlyph(
                    name = state.serverName,
                    size = 20.dp,
                    avatarPath = state.avatarPath,
                )
                Text(
                    text = state.serverName,
                    style = type.caption,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            GlassBadge(
                text = "End-to-end",
                tone = GlassBadgeTone.SUCCESS,
                icon = Icons.Rounded.Lock,
            )
            GlassBadge(
                text = "Open protocol",
                tone = GlassBadgeTone.NEUTRAL,
                icon = Icons.Rounded.Language,
            )
        }
    }
}

@Composable
private fun SecurityCard(
    state: AboutUiState,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSynaSpacing.current
    val security = state.security
    SynaPanel(modifier = modifier) {
        SecurityRow(
            icon = Icons.Rounded.Lock,
            title = "End-to-end encryption",
            body = "Messages are sealed on this device. The relay forwards ciphertext.",
            active = security.endToEndEncryption,
            showDivider = true,
        )
        SecurityRow(
            icon = Icons.Rounded.Key,
            title = "Forward secrecy",
            body = "Session keys rotate; a compromised long-term key cannot decrypt old messages.",
            active = security.forwardSecrecy,
            showDivider = true,
        )
        SecurityRow(
            icon = Icons.Rounded.Fingerprint,
            title = "Metadata minimised",
            body = "No phone number, contact upload or address book sync is required.",
            active = security.metadataMinimised,
            showDivider = security.totalDevices > 0,
        )
        if (security.totalDevices > 0) {
            SecurityRow(
                icon = Icons.Rounded.Shield,
                title = "Verified devices",
                body = "${security.verifiedDevices} of " +
                    "${pluralize(security.totalDevices, "linked device")} verified.",
                active = security.verifiedDevices >= security.totalDevices,
                showDivider = security.totalDevices > 0,
            )
        }
        GlassListRow(
            title = "Safety number",
            subtitle = security.safetyNumber.ifBlank {
                "Compared per contact in a contact profile."
            },
            leading = {
                Box(
                    modifier = Modifier
                        .size(LocalSynaSizes.current.listIconDisc)
                        .clip(CircleShape)
                        .background(LocalSynaColors.current.surfaceRaised),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = LocalSynaColors.current.inkTertiary,
                        modifier = Modifier.size(LocalSynaSizes.current.listIcon),
                    )
                }
            },
            showDivider = false,
        )
        FlowRow(
            modifier = Modifier.padding(
                start = spacing.lg,
                end = spacing.lg,
                bottom = spacing.md,
            ),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            GlassBadge(
                text = security.protocolVersion,
                tone = GlassBadgeTone.NEUTRAL,
            )
        }
    }
}

@Composable
private fun SecurityRow(
    icon: ImageVector,
    title: String,
    body: String,
    active: Boolean,
    showDivider: Boolean,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    GlassListRow(
        title = title,
        subtitle = body,
        leading = {
            Box(
                modifier = Modifier
                    .size(sizes.listIconDisc)
                    .clip(CircleShape)
                    .background(
                        if (active) colors.success.copy(alpha = 0.13f) else colors.surfaceRaised,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (active) colors.success else colors.inkTertiary,
                    modifier = Modifier.size(sizes.listIcon),
                )
            }
        },
        trailing = {
            GlassBadge(
                text = if (active) "On" else "Off",
                tone = if (active) GlassBadgeTone.SUCCESS else GlassBadgeTone.NEUTRAL,
            )
        },
        showDivider = showDivider,
    )
}

@Composable
private fun BuildCard(
    state: AboutUiState,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSynaSpacing.current
    val rows = buildList {
        add("Version" to "${state.versionName} (${state.versionCode})")
        add("Build type" to state.buildType)
        if (state.buildTimestamp.isNotBlank()) add("Build time" to state.buildTimestamp)
        add("Channel" to state.channel)
        add("Server" to state.serverName)
        add("Diagnostic ID" to state.diagnosticId.ifBlank { "Not available" })
    }
    SynaPanel(modifier = modifier) {
        rows.forEachIndexed { index, (label, value) ->
            GlassListRow(
                title = label,
                subtitle = value,
                leading = if (label == "Server") {
                    {
                        ServerGlyph(
                            name = state.serverName,
                            size = 18.dp,
                            avatarPath = state.avatarPath,
                        )
                    }
                } else {
                    null
                },
                showDivider = index != rows.lastIndex,
            )
        }
        Box(modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.sm)) {
            GlassButton(
                text = "Copy diagnostic info",
                onClick = onCopy,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.ContentCopy,
            )
        }
    }
}

@Composable
private fun AboutLinks(
    links: List<AboutLinkUi>,
    onOpen: (AboutLinkUi) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    SynaPanel(modifier = modifier) {
        links.forEachIndexed { index, link ->
            GlassListRow(
                title = link.label,
                subtitle = link.detail,
                onClick = { onOpen(link) },
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.Language,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(sizes.listIcon),
                    )
                },
                showDivider = index != links.lastIndex,
            )
        }
    }
}

@Composable
private fun LibrariesCard(
    libraries: List<AboutLibraryUi>,
    modifier: Modifier = Modifier,
) {
    SynaPanel(modifier = modifier) {
        libraries.forEachIndexed { index, library ->
            GlassListRow(
                title = library.name,
                subtitle = library.purpose,
                trailing = {
                    GlassBadge(
                        text = library.license,
                        tone = GlassBadgeTone.NEUTRAL,
                    )
                },
                showDivider = index != libraries.lastIndex,
            )
        }
    }
}
