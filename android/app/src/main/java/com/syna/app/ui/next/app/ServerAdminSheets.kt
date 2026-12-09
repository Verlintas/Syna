package com.syna.app.ui.next.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.syna.app.data.BannedUser
import com.syna.app.data.ServerAddressPreview
import com.syna.app.data.ServerMemberSummary
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import kotlinx.coroutines.launch

/**
 * Transport-address change for the active relay. It re-checks the new address
 * through the repository before allowing a save, so a typed URL never bypasses
 * the server identity/TLS review.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServerAddressChangeSheet(
    visible: Boolean,
    currentUrl: String,
    onPreview: suspend (String) -> ServerAddressPreview,
    onApply: suspend (ServerAddressPreview, Boolean) -> Unit,
    onDismiss: () -> Unit,
    serverName: String = "",
    serverAvatarPath: String = "",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val scope = rememberCoroutineScope()
    var value by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<ServerAddressPreview?>(null) }
    var acceptTlsChange by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(visible) {
        if (visible) {
            value = ""
            preview = null
            acceptTlsChange = false
            error = null
        }
    }

    fun check() {
        val url = value.trim()
        if (url.isBlank()) {
            error = "Enter the new server address."
            return
        }
        if (url.startsWith("http://", ignoreCase = true)) {
            error = "Use an HTTPS address. Plain HTTP address changes are refused."
            return
        }
        scope.launch {
            busy = true
            error = null
            preview = null
            acceptTlsChange = false
            val result = runCatching { onPreview(url) }
            preview = result.getOrNull()
            error = result.exceptionOrNull()?.message
            busy = false
        }
    }

    fun apply() {
        val reviewed = preview ?: return
        if (reviewed.plainHttp) {
            error = "Use an HTTPS address. Plain HTTP address changes are refused."
            return
        }
        scope.launch {
            busy = true
            error = null
            val result = runCatching { onApply(reviewed, acceptTlsChange) }
            busy = false
            if (result.isSuccess) {
                onDismiss()
            } else {
                error = result.exceptionOrNull()?.message ?: "Could not change the address."
            }
        }
    }

    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "Change server address",
        description = currentUrl,
    ) {
        ServerIdentityHeader(
            serverName = serverName,
            serverAvatarPath = serverAvatarPath,
        )
        Text(
            text = "Use this when the same relay moved to a new HTTPS address. Identity, " +
                "contacts, groups and local history stay on this device.",
            style = type.bodySmall,
            color = colors.inkSecondary,
        )
        GlassTextField(
            value = value,
            onValueChange = { value = it },
            label = "New relay address",
            placeholder = "https://relay.example.com",
            leadingIcon = Icons.Rounded.Link,
            enabled = !busy,
            singleLine = true,
            modifier = Modifier.padding(top = spacing.md),
        )
        GlassButton(
            text = if (busy) "Checking…" else "Check address",
            onClick = ::check,
            enabled = !busy,
            variant = SynaButtonVariant.SECONDARY,
            size = SynaButtonSize.MEDIUM,
            modifier = Modifier.padding(top = spacing.sm),
        )
        val reviewed = preview
        if (reviewed != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.md),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    GlassBadge(
                        text = if (reviewed.identityMatches) "Same server identity" else "Identity mismatch",
                        tone = if (reviewed.identityMatches) GlassBadgeTone.SUCCESS else GlassBadgeTone.DANGER,
                        icon = Icons.Rounded.Shield,
                    )
                    if (reviewed.tlsChanged) {
                        GlassBadge(
                            text = "TLS changed",
                            tone = GlassBadgeTone.WARNING,
                            icon = Icons.Rounded.Key,
                        )
                    }
                }
                Text(
                    text = reviewed.serverUrl,
                    style = type.mono,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = spacing.xs),
                )
                if (!reviewed.identityMatches) {
                    Text(
                        text = "This address answers with a different server identity. It cannot " +
                            "replace the saved server.",
                        style = type.bodySmall,
                        color = colors.danger,
                        modifier = Modifier.padding(top = spacing.xs),
                    )
                }
                if (reviewed.tlsChanged) {
                    GlassSwitchRow(
                        label = "Accept the new TLS certificate",
                        checked = acceptTlsChange,
                        onCheckedChange = { acceptTlsChange = it },
                        supporting = "Only accept this after you verified the certificate out of band.",
                        leadingIcon = Icons.Rounded.Key,
                        modifier = Modifier.padding(top = spacing.sm),
                    )
                }
                GlassButton(
                    text = if (busy) "Saving…" else "Save address",
                    onClick = ::apply,
                    enabled = !busy && reviewed.identityMatches &&
                        (!reviewed.tlsChanged || acceptTlsChange),
                    size = SynaButtonSize.MEDIUM,
                    leadingIcon = Icons.Rounded.Key,
                    modifier = Modifier.padding(top = spacing.sm),
                )
            }
        }
        error?.let {
            Text(
                text = it,
                style = type.bodySmall,
                color = colors.danger,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
    }
}

/** Owner-only ban list with a small add form. */
@Composable
fun ServerBansSheet(
    visible: Boolean,
    onLoad: suspend () -> List<BannedUser>,
    onCreate: suspend (String, String?) -> Unit,
    onUnban: suspend (String) -> Unit,
    onDismiss: () -> Unit,
    serverName: String = "",
    serverAvatarPath: String = "",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val scope = rememberCoroutineScope()
    var bans by remember { mutableStateOf<List<BannedUser>>(emptyList()) }
    var synaId by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun load() {
        scope.launch {
            busy = true
            val result = runCatching { onLoad() }
            bans = result.getOrDefault(emptyList())
            error = result.exceptionOrNull()?.message
            busy = false
        }
    }

    LaunchedEffect(visible) { if (visible) load() }

    fun add() {
        val target = synaId.trim()
        if (target.isBlank()) {
            error = "Enter a Syna ID."
            return
        }
        scope.launch {
            busy = true
            error = null
            val result = runCatching { onCreate(target, reason.trim().ifBlank { null }) }
            busy = false
            if (result.isSuccess) {
                synaId = ""
                reason = ""
                load()
            } else {
                error = result.exceptionOrNull()?.message ?: "Could not ban that identity."
            }
        }
    }

    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "Banned identities",
        description = "Owner-only admission control for this relay.",
    ) {
        ServerIdentityHeader(
            serverName = serverName,
            serverAvatarPath = serverAvatarPath,
        )
        Column(modifier = Modifier.fillMaxWidth()) {
            bans.forEach { ban ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SemanticIconDisc(Icons.Rounded.Block)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = spacing.sm),
                    ) {
                        Text(
                            text = ban.synaIdHex.take(28) + if (ban.synaIdHex.length > 28) "…" else "",
                            style = type.label,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = ban.reason?.takeIf { it.isNotBlank() } ?: "No reason recorded",
                            style = type.bodySmall,
                            color = colors.inkSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassIconButton(
                        icon = Icons.Rounded.Delete,
                        contentDescription = "Remove ban",
                        onClick = {
                            scope.launch {
                                busy = true
                                error = runCatching { onUnban(ban.synaIdHex) }
                                    .exceptionOrNull()?.message
                                busy = false
                                load()
                            }
                        },
                        iconSize = LocalSynaSizes.current.iconSm,
                        tone = SynaIconTone.DANGER,
                    )
                }
            }
            if (bans.isEmpty() && !busy) {
                Text(
                    text = "No banned identities on this server.",
                    style = type.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(vertical = spacing.sm),
                )
            }
            Spacer(Modifier.height(spacing.sm))
            GlassTextField(
                value = synaId,
                onValueChange = { synaId = it },
                label = "Syna ID to ban",
                placeholder = "syna:…",
                leadingIcon = Icons.Rounded.Person,
                enabled = !busy,
                singleLine = true,
            )
            GlassTextField(
                value = reason,
                onValueChange = { reason = it.take(200) },
                label = "Reason (optional)",
                enabled = !busy,
                maxLength = 200,
                modifier = Modifier.padding(top = spacing.xs),
            )
            GlassButton(
                text = if (busy) "Working…" else "Ban identity",
                onClick = ::add,
                enabled = !busy && synaId.isNotBlank(),
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Block,
                modifier = Modifier.padding(top = spacing.xs),
            )
            error?.let {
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

/** Owner-only transfer of the relay owner role to an existing member. */
@Composable
fun ServerOwnershipTransferSheet(
    visible: Boolean,
    members: List<ServerMemberSummary>,
    selfIdHex: String,
    onTransfer: suspend (String) -> Unit,
    onDismiss: () -> Unit,
    serverName: String = "",
    serverAvatarPath: String = "",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<ServerMemberSummary?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val candidates = members.filterNot { it.synaIdHex.equals(selfIdHex, ignoreCase = true) }
    LaunchedEffect(visible) {
        if (visible) {
            selected = null
            busy = false
            error = null
        }
    }

    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "Transfer ownership",
        description = "The selected member becomes the only relay owner.",
    ) {
        ServerIdentityHeader(
            serverName = serverName,
            serverAvatarPath = serverAvatarPath,
        )
        Text(
            text = "Ownership transfer is immediate. You become a member and cannot transfer " +
                "the relay back unless the new owner does it.",
            style = type.bodySmall,
            color = colors.danger,
        )
        candidates.forEach { member ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SemanticIconDisc(Icons.Rounded.Person)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = spacing.sm),
                ) {
                    Text(
                        text = member.displayName.ifBlank { member.synaIdHex.take(20) },
                        style = type.label,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${serverRoleLabel(member.role)} · ${member.synaIdHex.take(20)}…",
                        style = type.mono,
                        color = colors.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                GlassButton(
                    text = if (selected?.synaIdHex == member.synaIdHex) "Selected" else "Choose",
                    onClick = { selected = member },
                    variant = if (selected?.synaIdHex == member.synaIdHex) {
                        SynaButtonVariant.PRIMARY
                    } else {
                        SynaButtonVariant.GHOST
                    },
                    size = SynaButtonSize.SMALL,
                )
            }
        }
        if (candidates.isEmpty()) {
            Text(
                text = "No other members are available to own this server.",
                style = type.bodySmall,
                color = colors.inkSecondary,
            )
        }
        GlassButton(
            text = if (busy) "Transferring…" else "Transfer ownership",
            onClick = {
                val target = selected
                if (target != null) {
                    scope.launch {
                        busy = true
                        error = null
                        val result = runCatching { onTransfer(target.synaIdHex) }
                        busy = false
                        if (result.isSuccess) onDismiss() else {
                            error = result.exceptionOrNull()?.message ?: "Ownership transfer failed."
                        }
                    }
                }
            },
            enabled = !busy && selected != null,
            variant = SynaButtonVariant.DANGER,
            size = SynaButtonSize.MEDIUM,
            modifier = Modifier.padding(top = spacing.sm),
        )
        error?.let {
            Text(
                text = it,
                style = type.bodySmall,
                color = colors.danger,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
    }
}

@Composable
private fun SemanticIconDisc(icon: ImageVector) {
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
