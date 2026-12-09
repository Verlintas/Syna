package com.syna.app.ui.next.screens.contacts

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.media.rememberAvatarImage
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDivider
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.screens.home.InlineNotice
import com.syna.app.ui.next.screens.home.InlineNoticeTone
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.screens.home.TokenOrnament
import com.syna.app.ui.next.state.home.ContactRequestUi
import com.syna.app.ui.next.state.home.ContactUi
import com.syna.app.ui.next.state.home.ContactsEmptyReason
import com.syna.app.ui.next.state.home.ContactsScreenState
import com.syna.app.ui.next.state.home.Presence
import com.syna.app.ui.next.state.home.initialsFor
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaDimens
import com.syna.app.ui.next.theme.SynaMotion
import kotlinx.coroutines.delay

@Composable
fun ContactsHeader(
    state: ContactsScreenState,
    onAddContact: () -> Unit,
    modifier: Modifier = Modifier,
    gutter: Dp = SynaDimens.spacing.xl,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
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
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "Contacts",
                        style = type.heading,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (state.contacts.isNotEmpty()) {
                        GlassBadge(
                            text = state.contacts.size.toString(),
                            tone = GlassBadgeTone.NEUTRAL,
                            modifier = Modifier
                                .padding(start = spacing.sm, bottom = 3.dp)
                                .semantics {
                                    contentDescription = pluralize(
                                        state.contacts.size,
                                        "contact",
                                    )
                                },
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    if (state.serverName.isNotBlank()) {
                        ServerGlyph(
                            name = state.serverName,
                            size = sizes.iconSm,
                            avatarPath = state.avatarPath,
                        )
                    } else {
                        TokenOrnament(modifier = Modifier.size(sizes.iconSm), compact = true)
                    }
                    Text(
                        text = buildString {
                            append(state.serverName)
                            if (state.pendingCount > 0) {
                                append(" · ")
                                append(pluralize(state.pendingCount, "request"))
                            }
                        },
                        style = type.caption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            GlassIconButton(
                icon = Icons.Rounded.PersonAdd,
                contentDescription = "Add contact",
                onClick = onAddContact,
                tone = SynaIconTone.ACCENT,
                iconSize = sizes.iconMd,
            )
        }
    }
}

/**
 * One contact row. The row itself opens the profile; the trailing glass icon
 * starts a conversation. Both are independent 48dp targets, not one fake
 * compound button.
 */
@Composable
fun ContactRow(
    contact: ContactUi,
    onClick: () -> Unit,
    onMessage: () -> Unit,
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
        label = "contact-row-press",
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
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
                .semantics { contentDescription = contact.accessibilityLabel }
                .defaultMinSize(minHeight = sizes.listRowMinHeight)
                .padding(vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            GlassAvatar(
                initials = contact.initials.ifBlank { initialsFor(contact.displayName) },
                size = sizes.avatarMd,
                online = contact.presence == Presence.ONLINE,
                image = rememberAvatarImage(contact.avatarPath),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = spacing.sm),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    Text(
                        text = contact.displayName,
                        style = type.label,
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (contact.verified) {
                        Icon(
                            imageVector = Icons.Rounded.Verified,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = contact.handle,
                    style = type.bodySmall,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    val statusLabel = when {
                        contact.nickname.isNullOrBlank().not() -> "Saved as ${contact.nickname}"
                        contact.presence != Presence.UNKNOWN -> contact.presence.label
                        contact.sharedServerLabel.isNotBlank() -> contact.sharedServerLabel
                        else -> contact.lastSeenLabel
                    }
                    if (contact.presence != Presence.UNKNOWN) {
                        Box(
                            modifier = Modifier
                                .size(sizes.badgeDot)
                                .clip(CircleShape)
                                .background(
                                    if (contact.presence == Presence.ONLINE) {
                                        colors.onlineStart
                                    } else {
                                        colors.inkTertiary
                                    },
                                ),
                        )
                    }
                    Text(
                        text = statusLabel,
                        style = type.caption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            GlassIconButton(
                icon = Icons.Rounded.ChatBubbleOutline,
                contentDescription = "Message ${contact.displayName}",
                onClick = onMessage,
                size = sizes.controlSmall,
                iconSize = sizes.iconSm,
                tone = SynaIconTone.GLASS,
            )
        }
        if (showDivider) {
            GlassDivider(
                insetStart = sizes.avatarMd + sizes.avatarRingGap * 2f + spacing.md,
            )
        }
    }
}

/**
 * A pending request. Actions are their own row, so a 200% note cannot push the
 * accept button outside the screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactRequestRow(
    request: ContactRequestUi,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = spacing.md),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            GlassAvatar(
                initials = request.initials.ifBlank { initialsFor(request.displayName) },
                size = sizes.avatarMd,
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    Text(
                        text = request.displayName,
                        style = type.label,
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (request.verified) {
                        Icon(
                            imageVector = Icons.Rounded.Verified,
                            contentDescription = "Verified identity",
                            tint = colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = request.note,
                    style = type.bodySmall,
                    color = colors.inkSecondary,
                    maxLines = 3,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Text(
                    text = request.receivedLabel,
                    style = type.caption,
                    color = colors.inkTertiary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            GlassButton(
                text = "Decline",
                onClick = onDecline,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Close,
            )
            GlassButton(
                text = "Accept",
                onClick = onAccept,
                variant = SynaButtonVariant.PRIMARY,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Check,
            )
        }
    }
    GlassDivider()
}

/**
 * Contacts empty/error panel. Same ornament language as Chats, with actions
 * that differ by reason.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactsEmptyPanel(
    reason: ContactsEmptyReason,
    query: String,
    onAddContact: () -> Unit,
    onShareInvite: () -> Unit,
    onClearSearch: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    serverName: String = "",
    avatarPath: String = "",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val largeText = LocalDensity.current.fontScale >= 1.45f
    val title = when (reason) {
        ContactsEmptyReason.NO_CONTACTS -> "No contacts yet"
        ContactsEmptyReason.NO_SEARCH_MATCHES -> "Nobody here matches"
        ContactsEmptyReason.ERROR -> "Contacts could not load"
        ContactsEmptyReason.NONE -> "No contacts"
    }
    val body = when (reason) {
        ContactsEmptyReason.NO_CONTACTS ->
            "Contacts are per server. Add someone with their Syna ID, or share your own invite."
        ContactsEmptyReason.NO_SEARCH_MATCHES ->
            "No contact on this server matches “${query.trim()}”. Try a shorter name or a Syna ID."
        ContactsEmptyReason.ERROR ->
            "The local identity is locked, so the contact list could not be decrypted. Unlock and try again."
        ContactsEmptyReason.NONE -> "Add someone to start a conversation."
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // At 320dp/200% the ornamental mark would push the recovery action
        // below the fold, so only the copy is drawn. Otherwise it is capped at
        // a size that still leaves room for the actions.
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
            when (reason) {
                ContactsEmptyReason.ERROR -> {
                    GlassButton(
                        text = "Try again",
                        onClick = onRetry,
                        leadingIcon = Icons.Rounded.Refresh,
                        size = SynaButtonSize.SMALL,
                    )
                }

                ContactsEmptyReason.NO_SEARCH_MATCHES -> {
                    GlassButton(
                        text = "Clear search",
                        onClick = onClearSearch,
                        leadingIcon = Icons.Rounded.Close,
                        variant = SynaButtonVariant.SECONDARY,
                        size = SynaButtonSize.SMALL,
                    )
                    GlassButton(
                        text = "Add by Syna ID",
                        onClick = onAddContact,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.SMALL,
                    )
                }

                ContactsEmptyReason.NO_CONTACTS, ContactsEmptyReason.NONE -> {
                    GlassButton(
                        text = "Add by Syna ID",
                        onClick = onAddContact,
                        leadingIcon = Icons.Rounded.PersonAdd,
                        size = SynaButtonSize.SMALL,
                    )
                    GlassButton(
                        text = "Share invite",
                        onClick = onShareInvite,
                        leadingIcon = Icons.Rounded.Share,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.SMALL,
                    )
                }
            }
        }
    }
}

/**
 * Add-contact sheet. It owns only the unsaved input; the callback receives the
 * trimmed Syna ID or invite link.
 */
@Composable
fun AddContactSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    onAddContact: (String) -> Unit,
    onScanQr: () -> Unit,
    onShareInvite: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val reduced = LocalSynaReducedMotion.current
    var query by rememberSaveable { mutableStateOf("") }
    var showError by remember { mutableStateOf(false) }
    // QR scanning and sharing launch another activity. The sheet must finish
    // its exit before that happens so no dialog stays composed under the
    // external surface. The action is held until the retained exit is done.
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    LaunchedEffect(visible) {
        if (!visible) {
            query = ""
            showError = false
        }
    }
    LaunchedEffect(visible, pendingAction, reduced) {
        if (!visible) {
            val action = pendingAction ?: return@LaunchedEffect
            if (!reduced) delay(SynaMotion.SheetMs.toLong())
            pendingAction = null
            action()
        }
    }
    GlassSheet(
        visible = visible,
        onDismissRequest = {
            pendingAction = null
            onDismiss()
        },
        title = "Add a contact",
        description = "Paste a Syna ID or an invite link from this server.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = {
                    pendingAction = null
                    onDismiss()
                },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
            )
            GlassButton(
                text = "Scan QR",
                onClick = {
                    pendingAction = onScanQr
                    onDismiss()
                },
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.QrCode2,
            )
            GlassButton(
                text = "Share my invite",
                onClick = {
                    pendingAction = onShareInvite
                    onDismiss()
                },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Share,
            )
        },
    ) {
        GlassTextField(
            value = query,
            onValueChange = {
                query = it
                showError = false
            },
            label = "Syna ID or invite link",
            placeholder = "syna:7f3a… or https://relay…/invite/…",
            leadingIcon = Icons.Rounded.PersonSearch,
            supporting = "You will see their signed profile before the contact is saved.",
            error = showError,
            maxLength = 256,
        )
        InlineNotice(
            text = "A Syna ID is a public key, not a phone number. It is safe to share, " +
                "but only add people you can recognise by their signature or a trusted introduction.",
            tone = InlineNoticeTone.INFO,
            modifier = Modifier.padding(top = spacing.md),
        )
        GlassButton(
            text = "Look up contact",
            onClick = {
                val value = query.trim()
                if (value.isEmpty()) {
                    showError = true
                } else {
                    onAddContact(value)
                    onDismiss()
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            fullWidth = true,
            leadingIcon = Icons.Rounded.PersonSearch,
        )
        Text(
            text = "Adding a contact does not share your phone number, email or contact list.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}
