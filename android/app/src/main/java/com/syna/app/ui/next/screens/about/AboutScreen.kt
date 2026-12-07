package com.syna.app.ui.next.screens.about

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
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
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.state.chat.AboutActions
import com.syna.app.ui.next.state.chat.AboutLibraryUi
import com.syna.app.ui.next.state.chat.AboutLinkUi
import com.syna.app.ui.next.state.chat.AboutUiState
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * About is a privacy and build-integrity page, not a marketing page. It states
 * what the protocol does, what the server can see, which build is installed and
 * which third-party code is inside it.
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
    SynaScaffold(
        modifier = modifier,
        header = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.canvas.copy(alpha = 0.94f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.sm, vertical = spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        onClick = actions.onBack,
                        size = LocalSynaSizes.current.touchTarget,
                        iconSize = LocalSynaSizes.current.iconLg,
                        tone = SynaIconTone.GLASS,
                    )
                    Text(
                        text = "About Syna",
                        style = type.heading,
                        color = colors.ink,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = spacing.xs),
                    )
                    GlassIconButton(
                        icon = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy version information",
                        onClick = actions.onCopyVersion,
                        size = LocalSynaSizes.current.controlSmall,
                        iconSize = LocalSynaSizes.current.iconSm,
                        tone = SynaIconTone.GLASS,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(LocalSynaSizes.current.strokeHairline)
                        .background(colors.hairline),
                )
            }
        },
    ) { contentModifier ->
        Box(
            modifier = contentModifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = LocalSynaSizes.current.contentMaxWidth)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = spacing.xxxl),
            ) {
                item(key = "hero") {
                    AboutHero(state = state)
                }
                item(key = "security-header") {
                    GlassListHeader(label = "Security")
                }
                item(key = "security") {
                    SecurityCard(state = state)
                }
                item(key = "build-header") {
                    GlassListHeader(label = "Build")
                }
                item(key = "build") {
                    BuildCard(state = state, onCopy = actions.onCopyDiagnostics)
                }
                item(key = "links-header") {
                    GlassListHeader(label = "Privacy and source")
                }
                item(key = "links") {
                    AboutLinks(links = state.links, onOpen = actions.onOpenLink)
                }
                item(key = "libraries-header") {
                    GlassListHeader(label = "Open-source libraries")
                }
                item(key = "libraries") {
                    LibrariesCard(
                        libraries = state.libraries,
                        onOpenLicenses = actions.onOpenLicenses,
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
                            .padding(horizontal = spacing.xxxl, vertical = spacing.xxl),
                    )
                }
            }
        }
    }
}

@Composable
private fun AboutHero(state: AboutUiState) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.xl, vertical = spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SynaMark(size = 92.dp)
        Text(
            text = state.appName,
            style = type.display,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.md),
        )
        Row(
            modifier = Modifier.padding(top = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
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
        Text(
            text = state.serverName,
            style = type.caption,
            color = colors.inkTertiary,
        )
        Row(
            modifier = Modifier.padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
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

/**
 * The app mark is painted from the active accent, so the about page follows an
 * accent change instead of shipping a fixed-colour logo.
 */
@Composable
private fun SynaMark(size: Dp, modifier: Modifier = Modifier) {
    val colors = LocalSynaColors.current
    val brush = LocalSynaAccentBrush.current
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                color = colors.surfaceRaised,
            )
            drawCircle(
                brush = Brush.sweepGradient(
                    colors.accentStops.ifEmpty { listOf(colors.accent, colors.accent) },
                ),
                radius = this.size.minDimension * 0.42f,
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = this.size.minDimension * 0.055f,
                ),
            )
            drawArc(
                color = colors.surfaceRaised,
                startAngle = 200f,
                sweepAngle = 150f,
                useCenter = false,
                topLeft = Offset(this.size.width * 0.18f, this.size.height * 0.18f),
                size = Size(this.size.width * 0.64f, this.size.height * 0.64f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = this.size.minDimension * 0.12f,
                ),
            )
        }
        Text(
            text = "S",
            style = LocalSynaTypography.current.display.copy(
                brush = brush,
            ),
        )
    }
}

@Composable
private fun SecurityCard(state: AboutUiState) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val security = state.security
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md)
            .clip(RoundedCornerShape(radii.lg))
            .background(colors.surface)
            .padding(spacing.md),
    ) {
        SecurityRow(
            icon = Icons.Rounded.Lock,
            title = "End-to-end encryption",
            body = "Messages are sealed on this device. The relay forwards ciphertext.",
            active = security.endToEndEncryption,
        )
        SecurityRow(
            icon = Icons.Rounded.Key,
            title = "Forward secrecy",
            body = "Session keys rotate; a compromised long-term key cannot decrypt old messages.",
            active = security.forwardSecrecy,
        )
        SecurityRow(
            icon = Icons.Rounded.Fingerprint,
            title = "Metadata minimised",
            body = "No phone number, contact upload or address book sync is required.",
            active = security.metadataMinimised,
        )
        SecurityRow(
            icon = Icons.Rounded.Shield,
            title = "Verified devices",
            body = "${security.verifiedDevices} of ${security.totalDevices} linked devices verified.",
            active = security.verifiedDevices >= security.totalDevices,
        )
        Spacer(Modifier.height(spacing.xs))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(radii.sm))
                .background(colors.surfaceSunken)
                .padding(spacing.sm),
        ) {
            Text(
                text = "Safety number",
                style = type.caption,
                color = colors.inkSecondary,
            )
            Text(
                text = security.safetyNumber.ifBlank {
                    "Per-contact; open a contact profile to compare"
                },
                style = type.mono,
                color = colors.ink,
            )
            GlassBadge(
                text = security.protocolVersion,
                tone = GlassBadgeTone.NEUTRAL,
                modifier = Modifier.padding(top = spacing.xs),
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
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = spacing.xs),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(sizes.listIconDisc)
                .clip(CircleShape)
                .background(if (active) colors.success.copy(alpha = 0.13f) else colors.surfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) colors.success else colors.inkTertiary,
                modifier = Modifier.size(sizes.listIcon),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.sm),
        ) {
            Text(
                text = title,
                style = type.label,
                color = colors.ink,
            )
            Text(
                text = body,
                style = type.bodySmall,
                color = colors.inkSecondary,
            )
        }
    }
}

@Composable
private fun BuildCard(
    state: AboutUiState,
    onCopy: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md)
            .clip(RoundedCornerShape(radii.lg))
            .background(colors.surface)
            .padding(spacing.md),
    ) {
        BuildRow("Version", "${state.versionName} (${state.versionCode})")
        BuildRow("Build type", state.buildType)
        BuildRow("Build time", state.buildTimestamp.ifBlank { "Unknown" })
        BuildRow("Channel", state.channel)
        BuildRow("Server", state.serverName)
        BuildRow("Diagnostic ID", state.diagnosticId.ifBlank { "Not available" }, mono = true)
        GlassButton(
            text = "Copy diagnostic info",
            onClick = onCopy,
            variant = SynaButtonVariant.GHOST,
            size = SynaButtonSize.SMALL,
            leadingIcon = Icons.Rounded.ContentCopy,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@Composable
private fun BuildRow(label: String, value: String, mono: Boolean = false) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = if (mono) type.mono else type.bodySmall,
            color = colors.ink,
            modifier = Modifier
                .weight(1.4f)
                .padding(start = spacing.sm),
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun AboutLinks(
    links: List<AboutLinkUi>,
    onOpen: (AboutLinkUi) -> Unit,
) {
    val colors = LocalSynaColors.current
    val radii = LocalSynaRadii.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md)
            .clip(RoundedCornerShape(radii.lg))
            .background(colors.surface),
    ) {
        links.forEach { link ->
            GlassListRow(
                title = link.label,
                subtitle = link.detail,
                onClick = { onOpen(link) },
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.Language,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(LocalSynaSizes.current.listIcon),
                    )
                },
            )
        }
    }
}

@Composable
private fun LibrariesCard(
    libraries: List<AboutLibraryUi>,
    onOpenLicenses: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md)
            .clip(RoundedCornerShape(radii.lg))
            .background(colors.surface)
            .padding(spacing.md),
    ) {
        libraries.forEach { library ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = library.name,
                        style = type.label,
                        color = colors.ink,
                    )
                    Text(
                        text = library.purpose,
                        style = type.caption,
                        color = colors.inkSecondary,
                    )
                }
                GlassBadge(
                    text = library.license,
                    tone = GlassBadgeTone.NEUTRAL,
                )
            }
        }
        GlassButton(
            text = "Open-source licenses",
            onClick = onOpenLicenses,
            variant = SynaButtonVariant.GHOST,
            size = SynaButtonSize.SMALL,
            modifier = Modifier.padding(top = spacing.xs),
        )
    }
}
