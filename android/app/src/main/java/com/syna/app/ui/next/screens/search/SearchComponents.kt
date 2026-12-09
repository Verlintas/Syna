package com.syna.app.ui.next.screens.search

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.media.rememberAvatarImage
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassChip
import com.syna.app.ui.next.controls.GlassChipGroup
import com.syna.app.ui.next.controls.GlassDivider
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.screens.home.HomeSectionLabel
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.screens.home.TokenOrnament
import com.syna.app.ui.next.state.home.Presence
import com.syna.app.ui.next.state.home.SearchFileKind
import com.syna.app.ui.next.state.home.SearchFileUi
import com.syna.app.ui.next.state.home.SearchMessageUi
import com.syna.app.ui.next.state.home.SearchPersonUi
import com.syna.app.ui.next.state.home.SearchScreenState
import com.syna.app.ui.next.state.home.SearchScope
import com.syna.app.ui.next.state.home.fileKindLabel
import com.syna.app.ui.next.state.home.splitSearchMatch
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaDimens
import com.syna.app.ui.next.theme.SynaMotion

@Composable
fun SearchHeader(
    serverName: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    avatarPath: String = "",
    gutter: Dp = SynaDimens.spacing.xl,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = gutter)
            .padding(vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        GlassIconButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Close search",
            onClick = onClose,
            size = sizes.touchTarget,
            iconSize = sizes.iconLg,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Search",
                style = type.heading,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                if (serverName.isNotBlank()) {
                    ServerGlyph(
                        name = serverName,
                        size = sizes.iconSm,
                        avatarPath = avatarPath,
                    )
                } else {
                    TokenOrnament(modifier = Modifier.size(sizes.iconSm), compact = true)
                }
                Text(
                    text = serverName,
                    style = type.caption,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    }
}

/**
 * A person hit.
 */
@Composable
fun PersonResultRow(
    person: SearchPersonUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.md)
    val press = rememberSynaPressState(enabled = true)
    var focused by remember { mutableStateOf(false) }
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) colors.ink.copy(alpha = 0.035f) else colors.transparent,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "search-person-press",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .synaPress(press)
            .clip(shape)
            .background(pressTint)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = "Open contact",
                onClick = onClick,
            )
            .synaFocusRing(visible = focused, shape = shape)
            .defaultMinSize(minHeight = sizes.listRowMinHeight)
            .semantics {
                contentDescription = buildString {
                    append(person.displayName)
                    if (person.verified) append(", verified")
                    when (person.presence) {
                        Presence.ONLINE -> append(", online")
                        Presence.AWAY -> append(", away")
                        Presence.OFFLINE -> append(", offline")
                        Presence.UNKNOWN -> Unit
                    }
                    if (person.sharedServerLabel.isNotBlank()) {
                        append(", ").append(person.sharedServerLabel)
                    }
                }
            }
            .padding(vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        GlassAvatar(
            initials = person.initials,
            size = sizes.avatarMd,
            online = person.presence == Presence.ONLINE,
            image = rememberAvatarImage(person.avatarPath),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                Text(
                    text = person.displayName,
                    style = type.label,
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (person.verified) {
                    Icon(
                        imageVector = Icons.Rounded.Verified,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Text(
                text = buildString {
                    append(person.handle)
                    if (person.sharedServerLabel.isNotBlank()) {
                        append(" · ")
                        append(person.sharedServerLabel)
                    }
                },
                style = type.bodySmall,
                color = colors.inkTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        Icon(
            imageVector = Icons.Rounded.ArrowForward,
            contentDescription = null,
            tint = colors.inkTertiary,
            modifier = Modifier.size(sizes.iconSm),
        )
    }
    if (showDivider) {
        GlassDivider(insetStart = sizes.avatarMd + sizes.avatarRingGap * 2f + spacing.md)
    }
}

/**
 * A message hit with the matched range painted by the accent token.
 */
@Composable
fun MessageResultRow(
    message: SearchMessageUi,
    query: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    avatarPath: String? = null,
    showDivider: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.md)
    val press = rememberSynaPressState(enabled = true)
    var focused by remember { mutableStateOf(false) }
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) colors.ink.copy(alpha = 0.035f) else colors.transparent,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "search-message-press",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .synaPress(press)
            .clip(shape)
            .background(pressTint)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = "Open message",
                onClick = onClick,
            )
            .synaFocusRing(visible = focused, shape = shape)
            .defaultMinSize(minHeight = sizes.listRowMinHeight)
            .padding(vertical = spacing.sm),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        GlassAvatar(
            initials = message.initials,
            size = sizes.avatarMd,
            image = rememberAvatarImage(avatarPath),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                Text(
                    text = message.chatTitle,
                    style = type.label,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (message.group) {
                    GlassBadge(text = "Group", tone = GlassBadgeTone.NEUTRAL)
                }
                Text(
                    text = message.timeLabel,
                    style = type.caption,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (message.senderName != null) {
                Text(
                    text = message.senderName,
                    style = type.caption,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            HighlightedSnippet(
                text = message.snippet,
                query = query,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
    if (showDivider) {
        GlassDivider(insetStart = sizes.avatarMd + sizes.avatarRingGap * 2f + spacing.md)
    }
}

@Composable
fun HighlightedSnippet(
    text: String,
    query: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val highlighted = remember(text, query, colors.accent) {
        buildAnnotatedString {
            splitSearchMatch(text, query).forEach { part ->
                if (part.matched) {
                    withStyle(
                        SpanStyle(
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    ) {
                        append(part.text)
                    }
                } else {
                    append(part.text)
                }
            }
        }
    }
    Text(
        text = highlighted,
        style = type.bodySmall,
        color = colors.inkSecondary,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
fun FileResultRow(
    file: SearchFileUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.md)
    val press = rememberSynaPressState(enabled = true)
    var focused by remember { mutableStateOf(false) }
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) colors.ink.copy(alpha = 0.035f) else colors.transparent,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "search-file-press",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .synaPress(press)
            .clip(shape)
            .background(pressTint)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = "Open attachment",
                onClick = onClick,
            )
            .synaFocusRing(visible = focused, shape = shape)
            .defaultMinSize(minHeight = sizes.listRowMinHeight)
            .padding(vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        Box(
            modifier = Modifier.size(sizes.avatarMd + sizes.avatarRingGap * 2f),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(sizes.avatarMd)
                    .clip(CircleShape)
                    .background(colors.surfaceRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = fileIcon(file.kind),
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(sizes.listIcon),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.name,
                style = type.label,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(file.chatTitle)
                    append(" · ")
                    append(file.meta)
                    append(" · ")
                    append(file.timeLabel)
                },
                style = type.bodySmall,
                color = colors.inkTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
    if (showDivider) {
        GlassDivider(insetStart = sizes.avatarMd + sizes.avatarRingGap * 2f + spacing.md)
    }
}

private fun fileIcon(kind: SearchFileKind): ImageVector = when (kind) {
    SearchFileKind.IMAGE -> Icons.Rounded.Image
    SearchFileKind.DOCUMENT -> Icons.Rounded.Description
    SearchFileKind.AUDIO -> Icons.Rounded.Audiotrack
    SearchFileKind.VIDEO -> Icons.Rounded.Movie
    SearchFileKind.ARCHIVE -> Icons.Rounded.FolderZip
    SearchFileKind.OTHER -> Icons.Rounded.InsertDriveFile
}

/**
 * Recent searches and suggested people. This is the ready state, not an empty
 * state: a search screen that opens blank should still give the user a place to
 * start.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchReadyContent(
    state: SearchScreenState,
    onRecentClick: (String) -> Unit,
    onClearRecent: () -> Unit,
    onOpenPerson: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(modifier = modifier.fillMaxWidth()) {
        if (state.recentQueries.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HomeSectionLabel(
                    text = "Recent searches",
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                GlassIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Clear recent searches",
                    onClick = onClearRecent,
                    size = 40.dp,
                    iconSize = 15.dp,
                    modifier = Modifier.padding(end = spacing.sm),
                )
            }
            GlassChipGroup(modifier = Modifier.padding(horizontal = spacing.lg)) {
                state.recentQueries.forEach { query ->
                    GlassChip(
                        label = query,
                        selected = false,
                        onClick = { onRecentClick(query) },
                        leadingIcon = Icons.Rounded.History,
                    )
                }
            }
        }

        if (state.people.isNotEmpty()) {
            HomeSectionLabel(
                text = "People on ${state.serverName}",
                count = state.people.size,
                modifier = Modifier
                    .padding(top = spacing.xl)
                    .semantics { heading() },
            )
            state.people.forEachIndexed { index, person ->
                PersonResultRow(
                    person = person,
                    onClick = { onOpenPerson(person.id) },
                    showDivider = index != state.people.lastIndex,
                    modifier = if (index == state.people.lastIndex) {
                        Modifier.padding(bottom = spacing.xs)
                    } else {
                        Modifier
                    },
                )
            }
        }

        Text(
            text = "Search covers people, message text and file names on this server. " +
                "Results never leave the device unencrypted.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.lg),
        )
    }
}

/**
 * Empty and error share one structure, with actions that match the failure.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchMessagePanel(
    title: String,
    body: String,
    error: Boolean,
    onRetry: () -> Unit,
    onClearQuery: () -> Unit,
    modifier: Modifier = Modifier,
    serverName: String = "",
    avatarPath: String = "",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.45f
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The ornament never takes the space the recovery actions need at
        // 320dp/200%; the copy alone carries the state there.
        if (!largeText) {
            if (serverName.isNotBlank()) {
                ServerGlyph(
                    name = serverName,
                    size = 96.dp,
                    selected = true,
                    avatarPath = avatarPath,
                )
            } else {
                TokenOrnament(modifier = Modifier.size(96.dp), compact = true)
            }
        }
        Text(
            text = title,
            style = if (largeText) type.title else type.heading,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = if (largeText) spacing.sm else spacing.lg)
                .semantics { heading() },
        )
        Text(
            text = body,
            style = if (largeText) type.bodySmall else type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = spacing.sm)
                .widthIn(max = 360.dp),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            if (error) {
                GlassButton(
                    text = "Try again",
                    onClick = onRetry,
                    leadingIcon = Icons.Rounded.Refresh,
                    size = SynaButtonSize.SMALL,
                )
                GlassButton(
                    text = "Clear search",
                    onClick = onClearQuery,
                    variant = SynaButtonVariant.GHOST,
                    leadingIcon = Icons.Rounded.Close,
                    size = SynaButtonSize.SMALL,
                )
            } else {
                GlassButton(
                    text = "Clear search",
                    onClick = onClearQuery,
                    leadingIcon = Icons.Rounded.SearchOff,
                    size = SynaButtonSize.SMALL,
                )
            }
        }
    }
}
