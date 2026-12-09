package com.syna.app.ui.next.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Verified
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.data.ForwardTarget
import com.syna.app.data.PinRotationRequest
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassCheckboxRow
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.media.rememberAvatarImage
import com.syna.app.ui.next.screens.home.InlineNotice
import com.syna.app.ui.next.screens.home.InlineNoticeTone
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.chat.GroupMemberUi
import com.syna.app.ui.next.state.chat.GroupRole
import com.syna.app.ui.next.state.home.ContactUi
import com.syna.app.ui.next.state.home.initialsFor
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.SharedPayload
import kotlinx.coroutines.launch

@Composable
fun NextCreateGroupSheet(
    visible: Boolean,
    contacts: List<ContactUi>,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onCreate: (String, List<String>) -> Unit,
    serverName: String = "",
    serverAvatarPath: String = "",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    var name by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(visible) {
        if (visible) {
            name = ""
            selected = emptySet()
        }
    }
    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "New group",
        description = "Choose people from this server. The group is end-to-end encrypted.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                enabled = !busy,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = if (busy) "Creating…" else "Create group",
                onClick = { onCreate(name.trim(), selected.toList()) },
                enabled = !busy && name.trim().isNotEmpty() && selected.isNotEmpty(),
                loading = busy,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.Rounded.GroupAdd,
            )
        },
    ) {
        ServerIdentityHeader(
            serverName = serverName,
            serverAvatarPath = serverAvatarPath,
        )
        GlassTextField(
            value = name,
            onValueChange = { name = it.take(64) },
            label = "Group name",
            maxLength = 64,
            showCounter = true,
        )
        if (error != null) {
            InlineNotice(
                text = error,
                tone = InlineNoticeTone.ERROR,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        Text(
            text = "Members",
            style = type.label,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.md, bottom = spacing.xs),
        )
        Column {
            contacts.forEach { contact ->
                GlassCheckboxRow(
                    label = contact.displayName,
                    supporting = contact.handle,
                    checked = contact.id in selected,
                    onCheckedChange = { checked ->
                        selected = if (checked) selected + contact.id else selected - contact.id
                    },
                )
            }
            if (contacts.isEmpty()) {
                Text(
                    text = "Add a contact first, then create a group with them.",
                    style = type.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(vertical = spacing.md),
                )
            }
        }
    }
}

@Composable
fun NextJoinGroupSheet(
    visible: Boolean,
    busy: Boolean,
    error: String?,
    result: String?,
    onDismiss: () -> Unit,
    onJoin: (String) -> Unit,
    onScan: () -> Unit,
    serverName: String = "",
    serverAvatarPath: String = "",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    var input by remember { mutableStateOf("") }
    LaunchedEffect(visible) {
        if (visible) input = ""
    }
    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "Join a group",
        description = "Paste the invite link or enter the 10-character code.",
        actions = {
            GlassButton(
                text = "Close",
                onClick = onDismiss,
                enabled = !busy,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
        },
    ) {
        ServerIdentityHeader(
            serverName = serverName,
            serverAvatarPath = serverAvatarPath,
        )
        GlassTextField(
            value = input,
            onValueChange = { input = it.take(2048) },
            label = "Invite link or code",
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            GlassButton(
                text = if (busy) "Sending request…" else "Request to join",
                onClick = { onJoin(input.trim()) },
                enabled = !busy && input.trim().isNotEmpty(),
                loading = busy,
                size = SynaButtonSize.MEDIUM,
                modifier = Modifier.weight(1f),
            )
            GlassButton(
                text = "Scan QR",
                onClick = onScan,
                enabled = !busy,
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.Rounded.QrCode2,
            )
        }
        if (error != null) {
            InlineNotice(
                text = error,
                tone = InlineNoticeTone.ERROR,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        if (result != null) {
            InlineNotice(
                title = "Request sent",
                text = result,
                tone = InlineNoticeTone.INFO,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        Text(
            text = "Owners and admins approve join requests. You join after the request is approved.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@Composable
fun NextForwardSheet(
    visible: Boolean,
    targets: List<ForwardTarget>,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSelect: (ForwardTarget) -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "Forward message",
        description = "Choose one conversation on this server.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                enabled = !busy,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
        },
    ) {
        if (error != null) {
            InlineNotice(
                text = error,
                tone = InlineNoticeTone.ERROR,
                modifier = Modifier.padding(bottom = spacing.sm),
            )
        }
        Column {
            targets.forEach { target ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TargetAvatar(target)
                    Column(modifier = Modifier.weight(1f).padding(start = spacing.sm)) {
                        Text(
                            text = target.name,
                            style = type.label,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (target.isGroup) "Group" else "Direct conversation",
                            style = type.caption,
                            color = colors.inkTertiary,
                        )
                    }
                    GlassButton(
                        text = "Send",
                        onClick = { onSelect(target) },
                        enabled = !busy,
                        size = SynaButtonSize.SMALL,
                    )
                }
            }
            if (targets.isEmpty()) {
                Text(
                    text = "No other conversation is available on this server.",
                    style = type.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(vertical = spacing.md),
                )
            }
        }
    }
}

@Composable
fun NextAddMemberSheet(
    visible: Boolean,
    contacts: List<ContactUi>,
    existingIds: Set<String>,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "Add a member",
        description = "People already in the group are hidden.",
        actions = {
            GlassButton(
                text = "Close",
                onClick = onDismiss,
                enabled = !busy,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
        },
    ) {
        if (error != null) {
            InlineNotice(text = error, tone = InlineNoticeTone.ERROR)
        }
        val available = contacts.filterNot { it.id in existingIds }
        Column {
            available.forEach { contact ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassAvatar(
                        initials = contact.initials,
                        size = LocalSynaSizes.current.avatarMd,
                        image = rememberAvatarImage(contact.avatarPath),
                        contentDescription = contact.displayName,
                    )
                    Column(modifier = Modifier.weight(1f).padding(start = spacing.sm)) {
                        Text(
                            text = contact.displayName,
                            style = type.label,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = contact.handle,
                            style = type.caption,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassButton(
                        text = "Add",
                        onClick = { onAdd(contact.id) },
                        enabled = !busy,
                        size = SynaButtonSize.SMALL,
                        leadingIcon = Icons.Rounded.PersonAdd,
                    )
                }
            }
            if (available.isEmpty()) {
                Text(
                    text = "Every visible contact is already in this group.",
                    style = type.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(vertical = spacing.md),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NextContactSheet(
    visible: Boolean,
    contact: ContactUi?,
    verified: Boolean,
    nickname: String,
    blocked: Boolean,
    safetyNumber: String?,
    onDismiss: () -> Unit,
    onMessage: () -> Unit,
    onCopyId: () -> Unit,
    onToggleVerified: (Boolean) -> Unit,
    onSaveNickname: (String) -> Unit,
    onDelete: () -> Unit,
    onShowQr: () -> Unit,
) {
    var lastContact by remember { mutableStateOf<ContactUi?>(null) }
    SideEffect { if (contact != null) lastContact = contact }
    val shownContact = contact ?: lastContact ?: return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    var nicknameDraft by remember(shownContact.id, nickname) { mutableStateOf(nickname) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) confirmDelete = false
    }
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = shownContact.displayName,
        description = shownContact.synaId,
        actions = {
            GlassButton(
                text = "Close",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassAvatarInitial(shownContact)
            Column(modifier = Modifier.weight(1f).padding(start = spacing.md)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(shownContact.displayName, style = type.title, color = colors.ink)
                    if (verified) {
                        Icon(
                            imageVector = Icons.Rounded.Verified,
                            contentDescription = "Verified identity",
                            tint = colors.accent,
                            modifier = Modifier.padding(start = spacing.xs).size(sizes.iconSm),
                        )
                    }
                }
                Text(
                    text = shownContact.synaId,
                    style = type.mono,
                    color = colors.inkSecondary,
                )
            }
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            GlassButton(
                text = "Message",
                onClick = onMessage,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "QR",
                onClick = onShowQr,
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.Rounded.QrCode2,
            )
            GlassButton(
                text = "Copy ID",
                onClick = onCopyId,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.Rounded.ContentCopy,
            )
        }
        GlassTextField(
            value = nicknameDraft,
            onValueChange = { nicknameDraft = it.take(60) },
            label = "Local nickname",
            supporting = "Stored on this device only. It never changes the signed name.",
            modifier = Modifier.padding(top = spacing.md),
        )
        GlassButton(
            text = "Save nickname",
            onClick = { onSaveNickname(nicknameDraft.trim()) },
            enabled = nicknameDraft.trim() != nickname,
            variant = SynaButtonVariant.SECONDARY,
            size = SynaButtonSize.SMALL,
            modifier = Modifier.padding(top = spacing.xs),
        )
        GlassSwitchLikeRow(
            label = "Verified contact",
            checked = verified,
            onCheckedChange = onToggleVerified,
            modifier = Modifier.padding(top = spacing.sm),
        )
        Text(
            text = "Safety number",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
        Text(
            text = safetyNumber?.chunked(4)?.joinToString(" ") ?: "Not available on this device",
            style = type.mono,
            color = colors.inkSecondary,
        )
        Text(
            text = "Compare this number with ${shownContact.displayName} in person or over another " +
                "trusted channel before marking the contact verified.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (blocked) {
            Text(
                text = "This contact is blocked. Unblock them in the conversation details before messaging.",
                style = type.caption,
                color = colors.warning,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        GlassButton(
            text = if (confirmDelete) "Tap again to remove contact" else "Remove contact",
            onClick = {
                if (confirmDelete) {
                    onDelete()
                } else {
                    confirmDelete = true
                }
            },
            variant = SynaButtonVariant.DANGER,
            size = SynaButtonSize.SMALL,
            leadingIcon = Icons.Rounded.Delete,
            modifier = Modifier.padding(top = spacing.md),
        )
    }
}

@Composable
fun NextBlockedContactsSheet(
    visible: Boolean,
    contacts: List<ContactUi>,
    onDismiss: () -> Unit,
    onUnblock: (ContactUi) -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Blocked contacts",
        description = "${pluralize(contacts.size, "contact")} blocked on this device",
        actions = {
            GlassButton(
                text = "Close",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
        },
    ) {
        contacts.forEach { contact ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = contact.displayName,
                        style = type.label,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = contact.synaId,
                        style = type.caption,
                        color = colors.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                GlassButton(
                    text = "Unblock",
                    onClick = { onUnblock(contact) },
                    variant = SynaButtonVariant.SECONDARY,
                    size = SynaButtonSize.SMALL,
                )
            }
        }
        if (contacts.isEmpty()) {
            Text(
                text = "No blocked contacts.",
                style = type.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        }
    }
}

@Composable
fun NextShareTargetSheet(
    shared: SharedPayload?,
    targets: List<ForwardTarget>,
    busy: Boolean,
    status: String?,
    error: String?,
    onDismiss: () -> Unit,
    onSelect: (ForwardTarget) -> Unit,
    serverName: String = "",
    serverAvatarPath: String = "",
) {
    var lastShared by remember { mutableStateOf<SharedPayload?>(null) }
    SideEffect { if (shared != null) lastShared = shared }
    val shownShared = shared ?: lastShared ?: return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = shared != null,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "Share to Syna",
        description = when {
            busy -> "Sending…"
            serverName.isNotBlank() -> "Choose one conversation on this server."
            else -> "Choose one conversation."
        },
        actions = {
            GlassButton(
                text = if (busy) "Sending…" else "Discard",
                onClick = onDismiss,
                enabled = !busy,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
        },
    ) {
        ServerIdentityHeader(
            serverName = serverName,
            serverAvatarPath = serverAvatarPath,
        )
        when (shownShared) {
            is SharedPayload.Text -> Text(
                text = shownShared.text.text,
                style = type.bodySmall,
                color = colors.inkSecondary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    .background(colors.surfaceRaised)
                    .padding(spacing.sm),
            )
            is SharedPayload.Attachment -> Text(
                text = shownShared.attachment.displayName ?: "Shared file",
                style = type.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    .background(colors.surfaceRaised)
                    .padding(spacing.sm),
            )
        }
        val unavailable = (shownShared as? SharedPayload.Attachment)?.attachment?.unavailableReason
        if (unavailable != null) {
            InlineNotice(
                text = unavailable,
                tone = InlineNoticeTone.ERROR,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        if (error != null) {
            InlineNotice(
                text = error,
                tone = InlineNoticeTone.ERROR,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        if (status != null) {
            InlineNotice(
                text = status,
                tone = InlineNoticeTone.INFO,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        Spacer(Modifier.height(spacing.sm))
        Column {
            targets.forEach { target ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TargetAvatar(target)
                    Column(modifier = Modifier.weight(1f).padding(start = spacing.sm)) {
                        Text(
                            text = target.name,
                            style = type.label,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (target.isGroup) "Group" else "Direct conversation",
                            style = type.caption,
                            color = colors.inkTertiary,
                        )
                    }
                    GlassButton(
                        text = "Send",
                        onClick = { onSelect(target) },
                        enabled = !busy && unavailable == null,
                        size = SynaButtonSize.SMALL,
                    )
                }
            }
        }
    }
}

@Composable
fun NextTlsPinRotationDialog(
    request: PinRotationRequest,
    onCancel: suspend () -> Unit,
    onConfirm: suspend (Boolean) -> Unit,
    onRemoveServer: suspend () -> Unit,
    visible: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val scope = rememberCoroutineScope()
    var typed by remember(request.newTlsFingerprint) { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val canTrust = request.canTrust && typed.trim().equals("TRUST", ignoreCase = true)
    GlassDialog(
        visible = visible,
        onDismissRequest = {},
        title = "Server certificate changed",
        body = "Syna does not update a TLS pin automatically. Verify the new fingerprint " +
            "with the server operator through another channel.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = {
                    if (!working) {
                        working = true
                        scope.launch {
                            runCatching { onCancel() }
                            working = false
                        }
                    }
                },
                enabled = !working,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            if (request.canTrust) {
                GlassButton(
                    text = "Trust new certificate",
                    onClick = {
                        if (!canTrust || working) return@GlassButton
                        working = true
                        error = null
                        scope.launch {
                            runCatching { onConfirm(true) }
                                .onFailure {
                                    error = it.message?.takeIf(String::isNotBlank)
                                        ?: "The certificate was not accepted."
                                }
                            working = false
                        }
                    },
                    enabled = canTrust && !working,
                    loading = working,
                    variant = SynaButtonVariant.DANGER,
                    size = SynaButtonSize.MEDIUM,
                )
            } else {
                GlassButton(
                    text = "Remove server",
                    onClick = {
                        working = true
                        scope.launch {
                            runCatching { onRemoveServer() }
                            working = false
                        }
                    },
                    enabled = !working,
                    variant = SynaButtonVariant.DANGER,
                    size = SynaButtonSize.MEDIUM,
                )
            }
        },
    ) {
        Column {
            Text(request.serverName.ifBlank { request.host }, style = type.title, color = colors.ink)
            Text(
                text = "Server ID ${request.serverId}",
                style = type.mono,
                color = colors.inkSecondary,
            )
            PinLine("Current pin", request.oldTlsFingerprint)
            PinLine("New certificate", request.newTlsFingerprint)
            if (request.canTrust) {
                GlassTextField(
                    value = typed,
                    onValueChange = { typed = it.take(16) },
                    label = "Type TRUST to confirm",
                    modifier = Modifier.padding(top = spacing.sm),
                )
            } else {
                InlineNotice(
                    text = "The signed server identity does not match the saved server. " +
                        "Remove it and add the server again with a scanned fingerprint.",
                    tone = InlineNoticeTone.ERROR,
                    modifier = Modifier.padding(top = spacing.sm),
                )
            }
            if (error != null) {
                InlineNotice(
                    text = error.orEmpty(),
                    tone = InlineNoticeTone.ERROR,
                    modifier = Modifier.padding(top = spacing.sm),
                )
            }
        }
    }
}

@Composable
private fun PinLine(label: String, fingerprint: String) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    Text(
        text = label,
        style = type.caption,
        color = colors.inkTertiary,
        modifier = Modifier.padding(top = 8.dp),
    )
    Text(
        text = fingerprint.chunked(16).joinToString("\n"),
        style = type.mono,
        color = colors.inkSecondary,
    )
}

/**
 * A compact "which server am I acting on" row shared by the sheet headers.
 * The glyph carries the real server photo when one exists; the name is never
 * fabricated when the active server has no identity yet.
 */
@Composable
internal fun ServerIdentityHeader(
    serverName: String,
    serverAvatarPath: String,
    modifier: Modifier = Modifier,
) {
    if (serverName.isBlank() && serverAvatarPath.isBlank()) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ServerGlyph(
            name = serverName,
            size = sizes.iconLg,
            avatarPath = serverAvatarPath,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.sm),
        ) {
            Text(
                text = serverName.ifBlank { "This server" },
                style = type.label,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Active server",
                style = type.caption,
                color = colors.inkTertiary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TargetAvatar(target: ForwardTarget) {
    GlassAvatar(
        initials = initialsFor(target.name),
        size = LocalSynaSizes.current.avatarMd,
        image = rememberAvatarImage(target.avatarPath),
    )
}

@Composable
private fun GlassAvatarInitial(contact: ContactUi) {
    com.syna.app.ui.next.controls.GlassAvatar(
        initials = contact.initials,
        size = LocalSynaSizes.current.avatarLg,
        selected = contact.verified,
        image = com.syna.app.ui.next.media.rememberAvatarImage(contact.avatarPath),
    )
}

@Composable
private fun GlassSwitchLikeRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    com.syna.app.ui.next.controls.GlassSwitchRow(
        label = label,
        checked = checked,
        onCheckedChange = onCheckedChange,
        supporting = "Marks this contact's identity as verified on this device.",
        modifier = modifier,
    )
}

/**
 * A group member's identity card for members who are not a local contact. The
 * old fallback silently copied the Syna ID; showing the identity first keeps the
 * copy and message actions explicit.
 */
@Composable
fun NextMemberProfileSheet(
    member: GroupMemberUi?,
    onDismiss: () -> Unit,
    onCopyId: () -> Unit,
    onMessage: () -> Unit,
) {
    var lastMember by remember { mutableStateOf<GroupMemberUi?>(null) }
    SideEffect { if (member != null) lastMember = member }
    val shown = member ?: lastMember ?: return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    GlassSheet(
        visible = member != null,
        onDismissRequest = onDismiss,
        title = shown.name,
        description = when (shown.role) {
            GroupRole.OWNER -> "Owner"
            GroupRole.ADMIN -> "Admin"
            GroupRole.MEMBER -> "Member"
        },
        actions = {
            GlassButton(
                text = "Copy Syna ID",
                onClick = onCopyId,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.ContentCopy,
            )
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassAvatar(
                initials = shown.initials,
                size = sizes.avatarLg,
                selected = shown.verified,
                contentDescription = shown.name,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = spacing.md),
            ) {
                Text(
                    text = shown.name,
                    style = type.title,
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = shown.id,
                    style = type.mono,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!shown.isSelf) {
            GlassButton(
                text = "Message",
                onClick = onMessage,
                size = SynaButtonSize.MEDIUM,
                modifier = Modifier.padding(top = spacing.md),
            )
        }
    }
}
