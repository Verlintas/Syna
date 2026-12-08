package com.syna.app.ui.next.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.data.BannedUser
import com.syna.app.data.CreatedInvite
import com.syna.app.data.InviteSummary
import com.syna.app.data.ServerAddressPreview
import com.syna.app.data.ServerJoinPreview
import com.syna.app.data.ServerMemberSummary
import com.syna.app.data.ServerSummary
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassCircularProgress
import com.syna.app.ui.next.controls.GlassCheckboxRow
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassListHeader
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassSegmentedControl
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.synaReveal
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.screens.home.InlineNotice
import com.syna.app.ui.next.screens.home.InlineNoticeTone
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.home.PairingMode
import com.syna.app.ui.next.state.home.ServerHealth
import com.syna.app.ui.next.state.home.initialsFor
import com.syna.app.ui.next.state.home.validateFingerprint
import com.syna.app.ui.next.state.home.validateServerUrl
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import kotlinx.coroutines.launch

/**
 * Server management for the integrated app.
 *
 * Switching, adding, renaming, invites, background sync, leaving and local
 * removal all call repository operations owned by the host. The screen never
 * fabricates server state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NextServerScreen(
    servers: List<ServerSummary>,
    activeServerId: String,
    activeName: String,
    activeUrl: String,
    activeRole: String,
    tlsFingerprint: String,
    members: List<ServerMemberSummary>,
    activeIdentityId: String,
    serverAvatarPath: String,
    invites: List<InviteSummary>,
    createdInvite: CreatedInvite?,
    onDismissCreatedInvite: () -> Unit,
    busy: Boolean,
    error: String?,
    backgroundSync: Boolean,
    onBack: () -> Unit,
    onSwitchServer: (String) -> Unit,
    onRemoveServer: (String) -> Unit,
    onRenameServer: (String) -> Unit,
    onCreateInvite: () -> Unit,
    onCopyInvite: (CreatedInvite) -> Unit,
    onShareInvite: (CreatedInvite) -> Unit,
    onRevokeInvite: (InviteSummary) -> Unit,
    onRefresh: () -> Unit,
    onSetBackgroundSync: (Boolean) -> Unit,
    onLeaveServer: () -> Unit,
    onRemoveActiveServer: () -> Unit,
    onPreviewServer: suspend (String, String?, Boolean) -> ServerJoinPreview,
    onAddServer: (url: String, code: String, setupMode: Boolean, fingerprint: String?, inviteId: String?, acceptUnknownTls: Boolean, expectedServerId: String?) -> Unit,
    onPreviewAddress: suspend (String) -> ServerAddressPreview,
    onApplyAddress: suspend (ServerAddressPreview, Boolean) -> Unit,
    onLoadBans: suspend () -> List<BannedUser>,
    onCreateBan: suspend (String, String?) -> Unit,
    onUnban: suspend (String) -> Unit,
    onTransferOwnership: suspend (String) -> Unit,
    onUpdateServerAvatar: suspend (Uri) -> Unit,
    onClearServerAvatar: suspend () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    var addOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameDraft by remember(activeName) { mutableStateOf(activeName) }
    var leaveOpen by remember { mutableStateOf(false) }
    var removeOpen by remember { mutableStateOf(false) }
    var addressOpen by remember { mutableStateOf(false) }
    var bansOpen by remember { mutableStateOf(false) }
    var transferOpen by remember { mutableStateOf(false) }
    var avatarBusy by remember { mutableStateOf(false) }
    var avatarError by remember { mutableStateOf<String?>(null) }
    var lastCreatedInvite by remember { mutableStateOf<CreatedInvite?>(null) }
    SideEffect { if (createdInvite != null) lastCreatedInvite = createdInvite }
    val shownInvite = createdInvite ?: lastCreatedInvite
    val isOwner = activeRole.equals("owner", ignoreCase = true)
    val scope = rememberCoroutineScope()
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                avatarBusy = true
                avatarError = null
                avatarError = runCatching { onUpdateServerAvatar(uri) }
                    .exceptionOrNull()
                    ?.message
                avatarBusy = false
            }
        }
    }

    SynaScaffold(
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
                        onClick = onBack,
                        size = LocalSynaSizes.current.touchTarget,
                        tone = SynaIconTone.GLASS,
                    )
                    Column(modifier = Modifier.weight(1f).padding(horizontal = spacing.xs)) {
                        Text("Servers", style = type.screenTitle, color = colors.ink)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        ) {
                            if (activeName.isNotBlank()) {
                                ServerGlyph(
                                    name = activeName,
                                    size = 24.dp,
                                    avatarPath = serverAvatarPath,
                                )
                            }
                            Text(
                                text = activeName.ifBlank { "No active server" },
                                style = type.caption,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                    GlassIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Refresh server data",
                        onClick = onRefresh,
                        tone = SynaIconTone.GLASS,
                    )
                }
            }
        },
    ) { modifier ->
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = spacing.giant),
        ) {
            if (error != null) {
                item(key = "error") {
                    InlineNotice(
                        title = "Server action failed",
                        text = error,
                        tone = InlineNoticeTone.ERROR,
                        modifier = Modifier.padding(horizontal = spacing.xl, vertical = spacing.sm),
                    )
                }
            }
            item(key = "servers-header") {
                GlassListHeader(label = "Paired servers")
            }
            items(servers.size, key = { "server-${servers[it].id}" }) { index ->
                val server = servers[index]
                val isActive = server.id.equals(activeServerId, ignoreCase = true)
                GlassListRow(
                    title = server.name.ifBlank { server.url },
                    modifier = Modifier.synaReveal(
                        delayMs = index * com.syna.app.ui.next.theme.SynaMotion.StaggerMs,
                    ),
                    subtitle = buildString {
                        append(server.url)
                        if (server.role.isNotBlank()) append(" · ").append(server.role)
                    },
                    selected = isActive,
                    leading = {
                        ServerGlyph(
                            name = server.name,
                            size = 34.dp,
                            selected = isActive,
                            health = if (isActive) ServerHealth.HEALTHY else ServerHealth.UNKNOWN,
                            avatarPath = server.avatarPath,
                        )
                    },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isActive) {
                                GlassBadge(text = "Active", tone = GlassBadgeTone.ACCENT, ambientSheen = true, reveal = true)
                            } else {
                                // The whole row switches servers. A second
                                // text action here collided with the remove
                                // control at 320dp.
                                GlassIconButton(
                                    icon = Icons.Rounded.Delete,
                                    contentDescription = "Remove ${server.name}",
                                    onClick = { onRemoveServer(server.id) },
                                    iconSize = LocalSynaSizes.current.iconSm,
                                    tone = SynaIconTone.DANGER,
                                )
                            }
                        }
                    },
                    onClick = {
                        if (!server.id.equals(activeServerId, ignoreCase = true)) {
                            onSwitchServer(server.id)
                        }
                    },
                )
            }
            item(key = "add-server") {
                GlassButton(
                    text = "Add another server",
                    onClick = { addOpen = true },
                    variant = SynaButtonVariant.SECONDARY,
                    size = SynaButtonSize.MEDIUM,
                    leadingIcon = Icons.Rounded.Add,
                    modifier = Modifier.padding(horizontal = spacing.xl, vertical = spacing.sm),
                )
            }
            item(key = "active-header") {
                GlassListHeader(label = "This server")
            }
            item(key = "active-card") {
                Column(
                    modifier = Modifier.padding(horizontal = spacing.xl),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            ServerGlyph(
                                name = activeName,
                                size = LocalSynaSizes.current.avatarLg,
                                selected = true,
                                avatarPath = serverAvatarPath,
                            )
                            if (avatarBusy) {
                                GlassCircularProgress(
                                    progress = null,
                                    size = LocalSynaSizes.current.avatarLg + 12.dp,
                                    strokeWidth = 2.dp,
                                    contentDescription = "Updating server photo",
                                )
                            }
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = spacing.md),
                        ) {
                            Text(
                                text = activeName.ifBlank { activeUrl },
                                style = type.title,
                                color = colors.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = activeUrl,
                                style = type.mono,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            FlowRow(
                                modifier = Modifier.padding(top = spacing.xs),
                                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                                verticalArrangement = Arrangement.spacedBy(spacing.xs),
                            ) {
                                GlassBadge(
                                    text = activeRole.ifBlank { "Member" },
                                    tone = GlassBadgeTone.NEUTRAL,
                                    icon = Icons.Rounded.VerifiedUser,
                                )
                                if (tlsFingerprint.isNotBlank()) {
                                    GlassBadge(
                                        text = "TLS ${tlsFingerprint.take(12).uppercase()}",
                                        tone = GlassBadgeTone.SUCCESS,
                                        icon = Icons.Rounded.Key,
                                    )
                                }
                            }
                        }
                    }
                    if (isOwner) {
                        FlowRow(
                            modifier = Modifier.padding(top = spacing.sm),
                            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                            verticalArrangement = Arrangement.spacedBy(spacing.xs),
                        ) {
                            GlassButton(
                                text = if (avatarBusy) "Working…" else "Change photo",
                                onClick = {
                                    avatarPicker.launch(
                                        PickVisualMediaRequest(
                                            ActivityResultContracts.PickVisualMedia.ImageOnly,
                                        ),
                                    )
                                },
                                enabled = !avatarBusy,
                                variant = SynaButtonVariant.SECONDARY,
                                size = SynaButtonSize.SMALL,
                            )
                            if (serverAvatarPath.isNotBlank()) {
                                GlassButton(
                                    text = "Remove photo",
                                    onClick = {
                                        scope.launch {
                                            avatarBusy = true
                                            avatarError = runCatching { onClearServerAvatar() }
                                                .exceptionOrNull()
                                                ?.message
                                            avatarBusy = false
                                        }
                                    },
                                    enabled = !avatarBusy,
                                    variant = SynaButtonVariant.GHOST,
                                    size = SynaButtonSize.SMALL,
                                )
                            }
                        }
                        avatarError?.let {
                            Text(
                                text = it,
                                style = type.bodySmall,
                                color = colors.danger,
                                modifier = Modifier.padding(top = spacing.xs),
                            )
                        }
                    }
                }
            }
            item(key = "rename") {
                GlassButton(
                    text = "Rename server",
                    onClick = {
                        renameDraft = activeName
                        renameOpen = true
                    },
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                    modifier = Modifier.padding(start = spacing.xl, end = spacing.xl, top = spacing.sm),
                )
            }
            item(key = "sync") {
                GlassSwitchRow(
                    label = "Background sync",
                    checked = backgroundSync,
                    onCheckedChange = onSetBackgroundSync,
                    supporting = "Keep this server's queue moving while the app is in the background.",
                )
            }
            item(key = "invites-header") {
                GlassListHeader(label = "Server invites")
            }
            item(key = "invite-actions") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.xl, vertical = spacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    GlassButton(
                        text = when {
                            activeRole.equals("owner", ignoreCase = true).not() -> "Owner only"
                            busy -> "Working…"
                            else -> "Create invite"
                        },
                        onClick = onCreateInvite,
                        enabled = !busy && activeRole.equals("owner", ignoreCase = true),
                        variant = SynaButtonVariant.SECONDARY,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.PersonAdd,
                        modifier = Modifier.weight(1f),
                    )
                    GlassButton(
                        text = "Refresh",
                        onClick = onRefresh,
                        enabled = !busy,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.Refresh,
                    )
                }
            }
            if (invites.isEmpty()) {
                item(key = "no-invites") {
                    Text(
                        text = if (activeRole.equals("owner", ignoreCase = true)) {
                            "No server invites. Create one when someone needs to join this relay."
                        } else {
                            "Only the server owner can create or list server invites."
                        },
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(horizontal = spacing.xl, vertical = spacing.xs),
                    )
                }
            } else {
                items(invites.size, key = { "invite-${invites[it].inviteId}" }) { index ->
                    val invite = invites[index]
                    GlassListRow(
                        title = "Invite ${invite.inviteId.take(8)}",
                        subtitle = buildString {
                            append("${invite.uses}/${invite.maxUses} uses")
                            append(" · ").append(invite.status)
                        },
                        trailing = {
                            if (!invite.status.equals("revoked", ignoreCase = true)) {
                                GlassIconButton(
                                    icon = Icons.Rounded.Delete,
                                    contentDescription = "Revoke invite",
                                    onClick = { onRevokeInvite(invite) },
                                    iconSize = LocalSynaSizes.current.iconSm,
                                    tone = SynaIconTone.DANGER,
                                )
                            }
                        },
                    )
                }
            }
            item(key = "members-header") {
                GlassListHeader(label = "Members")
            }
            if (members.isEmpty()) {
                item(key = "no-members") {
                    Text(
                        text = if (activeRole.equals("owner", ignoreCase = true)) {
                            "No members were returned by this server."
                        } else {
                            "Only the server owner can view the member directory."
                        },
                        style = type.bodySmall,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(horizontal = spacing.xl, vertical = spacing.xs),
                    )
                }
            } else {
                items(members.size, key = { "member-${members[it].synaIdHex}" }) { index ->
                    val member = members[index]
                    GlassListRow(
                        title = member.displayName.ifBlank { member.synaIdHex },
                        subtitle = "${member.role} · ${member.synaIdHex.take(12)}…",
                        leading = {
                            GlassAvatar(
                                initials = initialsFor(
                                    member.displayName.ifBlank { member.synaIdHex },
                                ),
                                size = LocalSynaSizes.current.listIconDisc,
                            )
                        },
                    )
                }
            }
            item(key = "administration-header") {
                GlassListHeader(label = "Server administration")
            }
            item(key = "change-address") {
                GlassListRow(
                    title = "Change relay address",
                    subtitle = "Move this saved server to a new HTTPS address without losing history.",
                    leading = { ServerActionIcon(Icons.Rounded.Link) },
                    onClick = { addressOpen = true },
                )
            }
            if (isOwner) {
                item(key = "bans") {
                    GlassListRow(
                        title = "Banned identities",
                        subtitle = "Review and remove owner-managed admissions.",
                        leading = { ServerActionIcon(Icons.Rounded.Block) },
                        onClick = { bansOpen = true },
                    )
                }
                item(key = "transfer-owner") {
                    GlassListRow(
                        title = "Transfer ownership",
                        subtitle = "Make another member the only owner of this relay.",
                        leading = { ServerActionIcon(Icons.Rounded.Shield) },
                        onClick = { transferOpen = true },
                    )
                }
            }
            item(key = "danger-header") {
                GlassListHeader(label = "Danger zone")
            }
            item(key = "danger") {
                Column(modifier = Modifier.padding(horizontal = spacing.xl)) {
                    GlassButton(
                        text = "Leave this server",
                        onClick = { leaveOpen = true },
                        variant = SynaButtonVariant.DANGER,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.AutoMirrored.Rounded.Logout,
                        fullWidth = true,
                    )
                    GlassButton(
                        text = "Remove this server from the device",
                        onClick = { removeOpen = true },
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.Delete,
                        fullWidth = true,
                        modifier = Modifier.padding(top = spacing.xs),
                    )
                }
            }
        }
    }

    AddServerSheet(
        visible = addOpen,
        onDismiss = { addOpen = false },
        onPreview = onPreviewServer,
        onConnect = { url, code, setupMode, fingerprint, inviteId, accept, expected ->
            onAddServer(url, code, setupMode, fingerprint, inviteId, accept, expected)
            addOpen = false
        },
    )

    GlassDialog(
        visible = renameOpen,
        onDismissRequest = { renameOpen = false },
        title = "Rename server",
        body = "Only this device's label changes. The signed server name is not rewritten.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { renameOpen = false },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Save",
                onClick = {
                    onRenameServer(renameDraft.trim())
                    renameOpen = false
                },
                enabled = renameDraft.trim().isNotBlank(),
                size = SynaButtonSize.MEDIUM,
            )
        },
    ) {
        GlassTextField(
            value = renameDraft,
            onValueChange = { renameDraft = it.take(64) },
            label = "Server label",
            maxLength = 64,
            showCounter = true,
        )
    }

    GlassDialog(
        visible = leaveOpen,
        onDismissRequest = { leaveOpen = false },
        title = "Leave this server?",
        body = "Your identity is deleted on the relay and this server is unlinked. Local " +
            "history for this server is removed. Other servers stay.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { leaveOpen = false },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Leave server",
                onClick = {
                    leaveOpen = false
                    onLeaveServer()
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
    GlassDialog(
        visible = removeOpen,
        onDismissRequest = { removeOpen = false },
        title = "Remove server from this device?",
        body = "This unlinks the relay and deletes its local state on this device. The " +
            "server itself keeps running for everyone else.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { removeOpen = false },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Remove",
                onClick = {
                    removeOpen = false
                    onRemoveActiveServer()
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )

    if (shownInvite != null) {
        GlassSheet(
            visible = createdInvite != null,
            onDismissRequest = onDismissCreatedInvite,
            title = "Server invite",
            description = "The invite is shown once. Copy or share it now.",
            actions = {
                GlassButton(
                    text = "Copy",
                    onClick = { onCopyInvite(shownInvite) },
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.ContentCopy,
                )
                GlassButton(
                    text = "Share",
                    onClick = { onShareInvite(shownInvite) },
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.Share,
                )
            },
        ) {
            Text(shownInvite.link, style = type.mono, color = colors.inkSecondary)
            Text(
                text = "Code ${shownInvite.code} · ${shownInvite.maxUses} uses",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
    }

    ServerAddressChangeSheet(
        visible = addressOpen,
        currentUrl = activeUrl,
        onPreview = onPreviewAddress,
        onApply = onApplyAddress,
        onDismiss = { addressOpen = false },
        serverName = activeName,
        serverAvatarPath = serverAvatarPath,
    )
    if (isOwner) {
        ServerBansSheet(
            visible = bansOpen,
            onLoad = onLoadBans,
            onCreate = onCreateBan,
            onUnban = onUnban,
            onDismiss = { bansOpen = false },
            serverName = activeName,
            serverAvatarPath = serverAvatarPath,
        )
        ServerOwnershipTransferSheet(
            visible = transferOpen,
            members = members,
            selfIdHex = activeIdentityId,
            onTransfer = onTransferOwnership,
            onDismiss = { transferOpen = false },
            serverName = activeName,
            serverAvatarPath = serverAvatarPath,
        )
    }
}

@Composable
private fun ServerActionIcon(icon: ImageVector) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    Box(
        modifier = Modifier
            .size(sizes.listIconDisc)
            .clip(CircleShape)
            .background(colors.accentSoft),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(sizes.iconSm),
        )
    }
}

/**
 * Add-server form using the same verified preview sequence as onboarding. The
 * relay is checked, the signed identity is shown, and only then does connect run.
 */
@Composable
private fun AddServerSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    onPreview: suspend (String, String?, Boolean) -> ServerJoinPreview,
    onConnect: (String, String, Boolean, String?, String?, Boolean, String?) -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(PairingMode.OWNER_SETUP) }
    var url by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var acceptUnknown by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ServerJoinPreview?>(null) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(visible) {
        if (visible) {
            mode = PairingMode.OWNER_SETUP
            url = ""
            code = ""
            fingerprint = ""
            acceptUnknown = false
            preview = null
            working = false
            error = null
        }
    }
    val canPreview = validateServerUrl(url) == null &&
        validateFingerprint(fingerprint) == null &&
        (mode == PairingMode.OWNER_SETUP || code.trim().length >= 6)
    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!working) onDismiss() },
        title = "Add a server",
        description = "The relay's signed identity and TLS pin are checked before connecting.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                enabled = !working,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
        },
    ) {
        GlassSegmentedControl(
            options = PairingMode.entries,
            selected = mode,
            onSelect = {
                mode = it
                preview = null
                error = null
            },
            label = { it.label },
        )
        GlassTextField(
            value = url,
            onValueChange = {
                url = it
                preview = null
                error = null
            },
            label = "Server address",
            placeholder = "https://relay.example.com",
            modifier = Modifier.padding(top = spacing.md),
        )
        GlassTextField(
            value = code,
            onValueChange = {
                code = it.take(128)
                preview = null
                error = null
            },
            label = if (mode == PairingMode.OWNER_SETUP) "Setup code" else "Invite code",
            modifier = Modifier.padding(top = spacing.sm),
        )
        GlassTextField(
            value = fingerprint,
            onValueChange = { fingerprint = it.take(128) },
            label = "TLS fingerprint (optional)",
            modifier = Modifier.padding(top = spacing.sm),
        )
        if (fingerprint.isBlank()) {
            GlassCheckboxRow(
                label = "Trust this server on first use",
                checked = acceptUnknown,
                onCheckedChange = { acceptUnknown = it },
                supporting = "Pin the certificate from an out-of-band scan whenever possible.",
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
        if (error != null) {
            InlineNotice(
                text = error.orEmpty(),
                tone = InlineNoticeTone.ERROR,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        val verified = preview
        if (verified != null) {
            InlineNotice(
                title = verified.name.ifBlank { "Server checked" },
                text = "Server ID ${verified.serverIdHex.take(16)}… · TLS " +
                    verified.tlsFingerprintHex.take(16).uppercase() +
                    if (verified.setupRequired) " · setup required" else " · ready",
                tone = InlineNoticeTone.INFO,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            if (preview == null) {
                GlassButton(
                    text = "Check server",
                    onClick = {
                        if (!canPreview) {
                            error = "Enter a valid server address and code."
                            return@GlassButton
                        }
                        working = true
                        error = null
                        scope.launch {
                            runCatching {
                                onPreview(url, fingerprint.takeIf { it.isNotBlank() }, acceptUnknown)
                            }.onSuccess { preview = it }
                                .onFailure {
                                    error = it.message?.takeIf(String::isNotBlank)
                                        ?: "The server could not be verified."
                                }
                            working = false
                        }
                    },
                    loading = working,
                    enabled = !working,
                    size = SynaButtonSize.LARGE,
                    modifier = Modifier.weight(1f),
                )
            } else {
                GlassButton(
                    text = "Connect",
                    onClick = {
                        val checked = preview ?: return@GlassButton
                        working = true
                        onConnect(
                            checked.serverUrl,
                            code,
                            mode == PairingMode.OWNER_SETUP,
                            checked.tlsFingerprintHex.takeIf { it.isNotBlank() },
                            null,
                            acceptUnknown,
                            checked.serverIdHex,
                        )
                    },
                    loading = working,
                    enabled = !working,
                    size = SynaButtonSize.LARGE,
                    modifier = Modifier.weight(1f),
                )
                GlassButton(
                    text = "Recheck",
                    onClick = {
                        preview = null
                        error = null
                    },
                    enabled = !working,
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.LARGE,
                )
            }
        }
        Text(
            text = "A setup code is printed by a new relay. An invite code comes from the server owner.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}
