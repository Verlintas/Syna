package com.syna.app.ui.next.screens.chats

import androidx.compose.foundation.clickable
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassCount
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassSettingsRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassMenu
import com.syna.app.ui.next.controls.GlassMenuItem
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.home.ChatsCallbacks
import com.syna.app.ui.next.state.home.ChatsScreenState
import com.syna.app.ui.next.state.home.conversationCountLabel
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.state.home.serverRoleDescription
import com.syna.app.ui.next.state.home.unreadTotalLabel
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaElevation
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaDimens
import com.syna.app.ui.next.theme.SynaMotion

/**
 * Chats header.
 *
 * It is deliberately smaller than the old production header: one utility row
 * with the compact server switcher and the overflow, then the title with its
 * live count. Search and compose live directly under the title, inside the
 * scrolling content, so the header never grows into the list at 200% font.
 */
@Composable
fun ChatsHeader(
    state: ChatsScreenState,
    callbacks: ChatsCallbacks,
    onNewConversation: () -> Unit,
    modifier: Modifier = Modifier,
    gutter: Dp = SynaDimens.spacing.xl,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = gutter)
            .padding(vertical = spacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ServerSwitcherDropdown(
                state = state,
                callbacks = callbacks,
                modifier = Modifier.weight(1f),
            )
            ChatsOverflowMenu(
                state = state,
                callbacks = callbacks,
                onNewConversation = onNewConversation,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = "Chats",
                style = type.heading,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (state.activeChats.isNotEmpty()) {
                GlassCount(
                    count = state.activeChats.size,
                    emphasized = state.unreadTotal > 0,
                    modifier = Modifier.padding(start = spacing.sm, bottom = 3.dp),
                )
            }
        }
    }
}

/**
 * The compact pill and its anchored menu. The monogram and health dot come
 * from the same server object as the menu, so no second source of truth exists
 * for the active one.
 */
@Composable
private fun ServerSwitcherDropdown(
    state: ChatsScreenState,
    callbacks: ChatsCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val elevation = LocalSynaElevation.current
    val reduced = LocalSynaReducedMotion.current
    val press = rememberSynaPressState(enabled = true, releaseHaptic = false)
    val shape = RoundedCornerShape(radii.pill)
    var focused by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    GlassMenu(
        expanded = expanded,
        onDismissRequest = { expanded = false },
        modifier = modifier,
        items = state.allServers.map { server ->
            GlassMenuItem(
                label = server.name,
                supporting = buildString {
                    append(server.compactUrl)
                    append(" · ")
                    append(serverRoleDescription(server.roleLabel))
                },
                trailing = if (server.unread > 0) server.unread.toString() else null,
                selected = server.id == state.server.id,
                leading = {
                    ServerGlyph(
                        name = server.name,
                        size = 24.dp,
                        health = server.health,
                        avatarPath = server.avatarPath,
                    )
                },
                onClick = {
                    expanded = false
                    callbacks.onServerSelect(server.id)
                },
            )
        } + GlassMenuItem(
            label = "Manage servers",
            icon = Icons.Rounded.Settings,
            onClick = {
                expanded = false
                callbacks.onOpenServerSettings()
            },
        ),
        anchor = {
            Row(
                modifier = Modifier
                    .widthIn(max = 236.dp)
                    .defaultMinSize(minHeight = sizes.touchTarget)
                    .synaPress(press)
                    .synaGlass(
                        shape = shape,
                        tint = colors.glassFill,
                        elevation = elevation.small,
                    )
                    .synaRim(shape = shape)
                    .clip(shape)
                    .onFocusChanged { focused = it.isFocused }
                    .clickable(
                        interactionSource = press.interactionSource,
                        indication = null,
                        role = Role.DropdownList,
                        onClickLabel = "Switch server, currently ${state.server.name}",
                        onClick = { expanded = !expanded },
                    )
                    .synaFocusRing(visible = focused, shape = shape)
                    .padding(horizontal = spacing.sm, vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Crossfade(
                    targetState = state.server.copy(unread = 0),
                    modifier = Modifier.weight(1f, fill = false),
                    animationSpec = if (reduced) snap() else tween(SynaMotion.StateSlowMs),
                    label = "syna-server-chip",
                ) { server ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    ) {
                        ServerGlyph(
                            name = server.name,
                            size = 28.dp,
                            health = server.health,
                            avatarPath = server.avatarPath,
                        )
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = server.name,
                                style = type.label,
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = server.roleLabel.ifBlank { "Member" },
                                style = type.micro,
                                color = colors.inkTertiary,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (state.allServers.size > 1) {
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = colors.inkTertiary,
                        modifier = Modifier.size(sizes.iconXs),
                    )
                }
            }
        },
    )
}

@Composable
private fun ChatsOverflowMenu(
    state: ChatsScreenState,
    callbacks: ChatsCallbacks,
    onNewConversation: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    GlassIconButton(
        icon = Icons.Rounded.MoreVert,
        contentDescription = "Chats menu",
        onClick = { expanded = true },
        iconSize = LocalSynaSizes.current.iconLg,
    )
    GlassSheet(
        visible = expanded,
        onDismissRequest = { expanded = false },
        title = "Chats menu",
        description = state.server.name,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { expanded = false },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
            )
        },
    ) {
        GlassSettingsRow(
            icon = Icons.Rounded.Search,
            title = "Search everywhere",
            subtitle = "People, messages and files on this server.",
            onClick = {
                expanded = false
                callbacks.onOpenSearch()
            },
        )
        GlassSettingsRow(
            icon = Icons.Rounded.AddComment,
            title = "New conversation",
            subtitle = "Message someone directly.",
            onClick = {
                expanded = false
                onNewConversation()
            },
        )
        GlassSettingsRow(
            icon = Icons.Rounded.GroupAdd,
            title = "New group",
            subtitle = "Bring several people into one encrypted conversation.",
            onClick = {
                expanded = false
                callbacks.onNewGroup()
            },
        )
        GlassSettingsRow(
            icon = Icons.Rounded.PersonAdd,
            title = "Add a contact",
            subtitle = "Search by Syna ID or an invite link.",
            onClick = {
                expanded = false
                callbacks.onAddContact()
            },
        )
        GlassSettingsRow(
            icon = Icons.Rounded.DoneAll,
            title = "Mark all as read",
            subtitle = if (state.unreadTotal > 0) {
                "Clear ${pluralize(state.unreadTotal, "unread message")}."
            } else {
                "Every conversation is already read."
            },
            onClick = {
                expanded = false
                callbacks.onMarkAllRead()
            },
        )
        GlassSettingsRow(
            icon = Icons.Rounded.Archive,
            title = if (state.showArchived) "Hide archived" else "Show archived",
            subtitle = if (state.archivedChats.isEmpty()) {
                "Nothing archived on this server."
            } else {
                "${pluralize(state.archivedChats.size, "saved conversation")}."
            },
            onClick = {
                expanded = false
                callbacks.onToggleArchived()
            },
        )
        GlassSettingsRow(
            icon = Icons.Rounded.Settings,
            title = "Server settings",
            subtitle = state.server.compactUrl,
            onClick = {
                expanded = false
                callbacks.onOpenServerSettings()
            },
        )
    }
}
