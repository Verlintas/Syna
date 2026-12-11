package com.syna.app.ui.next.app

import android.os.Build
import com.syna.app.BuildConfig
import com.syna.app.data.AccentTheme
import com.syna.app.data.Appearance
import com.syna.app.data.ChatMessage
import com.syna.app.data.ChatWallpaper
import com.syna.app.data.Contact
import com.syna.app.data.GroupConsistency
import com.syna.app.data.GroupEventAction
import com.syna.app.data.GroupInviteSummary
import com.syna.app.data.GroupPermissions
import com.syna.app.data.GroupSystemEvent
import com.syna.app.data.GLOBAL_SEARCH_WINDOW_MS
import com.syna.app.data.MUTE_UNTIL_ALWAYS
import com.syna.app.data.MessageSearchHit
import com.syna.app.data.MessageStatus
import com.syna.app.data.PersistedState
import com.syna.app.data.Settings
import com.syna.app.data.StoredGroup
import com.syna.app.data.UiSnapshot
import com.syna.app.data.contactFor
import com.syna.app.data.displayNameFor
import com.syna.app.data.draftPreviewFor
import com.syna.app.data.groupEventsFor
import com.syna.app.data.groupFor
import com.syna.app.data.isConversationPinned
import com.syna.app.data.isExpired
import com.syna.app.data.isMutedNow
import com.syna.app.data.nicknameFor
import com.syna.app.data.pinnedMessageIdsFor
import com.syna.app.data.reactionChipsFor
import com.syna.app.data.replyPreviewFor
import com.syna.app.data.replySenderNameFor
import com.syna.app.data.resolvePinnedMessages
import com.syna.app.data.serverSummaries
import com.syna.app.data.shortSynaId
import com.syna.app.data.unreadCount
import com.syna.app.data.visibleContacts
import com.syna.app.ui.next.state.chat.AboutLibraryUi
import com.syna.app.ui.next.state.chat.AboutLinkUi
import com.syna.app.ui.next.state.chat.AboutUiState
import com.syna.app.ui.next.state.chat.AttachmentTransfer
import com.syna.app.ui.next.state.chat.BurnUi
import com.syna.app.ui.next.state.chat.ChatCapabilities
import com.syna.app.ui.next.state.chat.ChatHeaderUi
import com.syna.app.ui.next.state.chat.ChatKind
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.ChatPresence
import com.syna.app.ui.next.state.chat.ChatSearchUiState
import com.syna.app.ui.next.state.chat.ChatSystemEventUi
import com.syna.app.ui.next.state.chat.ChatUiState
import com.syna.app.ui.next.state.chat.ComposerUiState
import com.syna.app.ui.next.state.chat.DeliveryState
import com.syna.app.ui.next.state.chat.GroupInviteUi
import com.syna.app.ui.next.state.chat.GroupMemberUi
import com.syna.app.ui.next.state.chat.GroupPermissionsUi
import com.syna.app.ui.next.state.chat.GroupRole
import com.syna.app.ui.next.state.chat.GroupUiState
import com.syna.app.ui.next.state.chat.LinkedDeviceUi
import com.syna.app.ui.next.state.chat.MediaItemKind
import com.syna.app.ui.next.state.chat.MediaItemUi
import com.syna.app.ui.next.state.chat.MessageContent
import com.syna.app.ui.next.state.chat.NotificationLevel
import com.syna.app.ui.next.state.chat.NotificationSettingsUi
import com.syna.app.ui.next.state.chat.PinnedBannerUi
import com.syna.app.ui.next.state.chat.PrivacySettingsUi
import com.syna.app.ui.next.state.chat.QrViewerKind
import com.syna.app.ui.next.state.chat.QrViewerUiState
import com.syna.app.ui.next.state.chat.ReactionUi
import com.syna.app.ui.next.state.chat.ReplyTargetUi
import com.syna.app.ui.next.state.chat.EditTargetUi as ChatEditTargetUi
import com.syna.app.ui.next.state.chat.ReplySnippet
import com.syna.app.ui.next.state.chat.SecuritySummaryUi
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.state.chat.StorageActionUi
import com.syna.app.ui.next.state.chat.StorageUsageUi
import com.syna.app.ui.next.state.chat.TypingUi
import com.syna.app.ui.next.state.chat.WallpaperStyle
import com.syna.app.ui.next.state.chat.WallpaperUi
import com.syna.app.ui.next.state.home.AppearanceScreenState
import com.syna.app.ui.next.state.home.ChatFilter
import com.syna.app.ui.next.state.home.ChatKind as HomeChatKind
import com.syna.app.ui.next.state.home.ChatSummary
import com.syna.app.ui.next.state.home.ChatsScreenState
import com.syna.app.ui.next.state.home.ContactUi
import com.syna.app.ui.next.state.home.ContactsScreenState
import com.syna.app.ui.next.state.home.Presence
import com.syna.app.ui.next.state.home.ProfileIdentityUi
import com.syna.app.ui.next.state.home.ProfileServerUi
import com.syna.app.ui.next.state.home.ProfileSetting
import com.syna.app.ui.next.state.home.ProfileSettingGroupUi
import com.syna.app.ui.next.state.home.ProfileSettingRowUi
import com.syna.app.ui.next.state.home.ProfileScreenState
import com.syna.app.ui.next.state.home.SearchFileKind
import com.syna.app.ui.next.state.home.SearchFileUi
import com.syna.app.ui.next.state.home.SearchMessageUi
import com.syna.app.ui.next.state.home.SearchPersonUi
import com.syna.app.ui.next.state.home.SearchScope
import com.syna.app.ui.next.state.home.SearchScreenState
import com.syna.app.ui.next.state.home.SearchStatus
import com.syna.app.ui.next.state.home.ServerHealth
import com.syna.app.ui.next.state.home.ServerUi
import com.syna.app.ui.next.state.home.initialsFor
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/* ------------------------------------------------------------------------- */
/* Theme and appearance                                                       */
/* ------------------------------------------------------------------------- */

fun Appearance.toSynaAppearance(systemDark: Boolean): SynaAppearance = when (this) {
    Appearance.SYSTEM -> if (systemDark) SynaAppearance.DEEP_GREY else SynaAppearance.PURE_PAPER
    Appearance.GRAPHITE -> SynaAppearance.DEEP_GREY
    Appearance.PURE_BLACK -> SynaAppearance.PURE_BLACK
    Appearance.PAPER_WHITE -> SynaAppearance.PURE_PAPER
    Appearance.NEBULA_ION -> SynaAppearance.NEBULA_ION
    Appearance.NEBULA_EMBER -> SynaAppearance.NEBULA_EMBER
}

fun SynaAppearance.toDataAppearance(): Appearance = when (this) {
    SynaAppearance.PURE_BLACK -> Appearance.PURE_BLACK
    SynaAppearance.DEEP_GREY -> Appearance.GRAPHITE
    SynaAppearance.PURE_PAPER -> Appearance.PAPER_WHITE
    SynaAppearance.NEBULA_ION -> Appearance.NEBULA_ION
    SynaAppearance.NEBULA_EMBER -> Appearance.NEBULA_EMBER
}

fun AccentTheme.toSynaAccent(): SynaAccent = when (this) {
    AccentTheme.RAINBOW -> SynaAccent.RAINBOW
    AccentTheme.MONO -> SynaAccent.MONO
    AccentTheme.TEAL, AccentTheme.INDIGO -> SynaAccent.AURORA
    AccentTheme.CORAL, AccentTheme.AMBER -> SynaAccent.EMBER
}

fun SynaAccent.toDataAccent(): AccentTheme = when (this) {
    SynaAccent.RAINBOW -> AccentTheme.RAINBOW
    SynaAccent.EMBER -> AccentTheme.CORAL
    SynaAccent.AURORA -> AccentTheme.INDIGO
    SynaAccent.MONO -> AccentTheme.MONO
}

fun Settings.toWallpaperUi(): WallpaperUi {
    if (wallpaperPath.isNotBlank()) {
        return WallpaperUi(
            style = WallpaperStyle.CUSTOM,
            intensity = 0.7f,
            customName = File(wallpaperPath).name,
            path = wallpaperPath,
        )
    }
    val style = when (wallpaper) {
        ChatWallpaper.NONE -> WallpaperStyle.NONE
        ChatWallpaper.WARM -> WallpaperStyle.WARM
        ChatWallpaper.COOL -> WallpaperStyle.COOL
        ChatWallpaper.SAGE -> WallpaperStyle.SAGE
        ChatWallpaper.MIDNIGHT -> WallpaperStyle.MIDNIGHT
    }
    return WallpaperUi(style = style, intensity = 0.6f, seed = wallpaper.ordinal)
}

fun WallpaperUi.toChatWallpaper(): ChatWallpaper = when (style) {
    WallpaperStyle.NONE -> ChatWallpaper.NONE
    WallpaperStyle.WARM -> ChatWallpaper.WARM
    WallpaperStyle.COOL -> ChatWallpaper.COOL
    WallpaperStyle.SAGE -> ChatWallpaper.SAGE
    WallpaperStyle.MIDNIGHT -> ChatWallpaper.MIDNIGHT
    WallpaperStyle.CUSTOM -> ChatWallpaper.WARM
}

fun appearanceScreenState(
    settings: Settings,
    reducedMotion: Boolean,
    systemReducedMotion: Boolean,
): AppearanceScreenState = AppearanceScreenState(
    appearance = settings.appearance.toSynaAppearance(systemDark = false),
    accent = settings.accent.toSynaAccent(),
    interfaceScale = settings.uiScale.coerceIn(0.8f, 1.3f),
    reducedMotion = reducedMotion,
    systemReducedMotion = systemReducedMotion,
)

/* ------------------------------------------------------------------------- */
/* Conversations                                                              */
/* ------------------------------------------------------------------------- */

fun UiSnapshot.chatsScreenState(
    filter: ChatFilter,
    query: String,
    showArchived: Boolean,
    selectedChatId: String?,
): ChatsScreenState {
    val state = state
    val servers = serverUiList()
    val active = servers.firstOrNull { it.active } ?: servers.first()
    return ChatsScreenState(
        server = active,
        servers = servers,
        chats = conversationSummaries(),
        filter = filter,
        query = query,
        showArchived = showArchived,
        loading = phase == com.syna.app.data.Phase.LOADING,
        error = null,
        selectedChatId = selectedChatId,
    )
}

fun UiSnapshot.serverUiList(): List<ServerUi> {
    val summaries = state.serverSummaries()
    val activeId = state.serverIdHex.ifBlank { state.activeServerId }
    return summaries.map { summary ->
        val saved = state.serverStates.entries
            .firstOrNull { it.key.equals(summary.id, ignoreCase = true) }
            ?.value
        ServerUi(
            id = summary.id,
            name = summary.name.ifBlank { summary.url },
            url = summary.url,
            roleLabel = serverRoleLabel(summary.role),
            unread = summary.unread,
            active = summary.id.equals(activeId, ignoreCase = true),
            health = when {
                summary.id.equals(activeId, ignoreCase = true) && connected -> ServerHealth.HEALTHY
                summary.id.equals(activeId, ignoreCase = true) -> ServerHealth.OFFLINE
                else -> ServerHealth.UNKNOWN
            },
            fingerprintShort = (
                if (summary.id.equals(activeId, ignoreCase = true)) {
                    state.tlsFingerprintHex
                } else {
                    saved?.tlsFingerprintHex.orEmpty()
                }
                ).take(8).uppercase(Locale.ROOT),
            avatarPath = if (summary.id.equals(activeId, ignoreCase = true)) {
                state.serverAvatarPath
            } else {
                saved?.serverAvatarPath.orEmpty()
            },
        )
    }.ifEmpty {
        listOf(
            ServerUi(
                id = "",
                name = "No server",
                url = "",
                roleLabel = "Offline",
                active = true,
                health = ServerHealth.OFFLINE,
            ),
        )
    }
}

/* ------------------------------------------------------------------------- */
/* Shared labels                                                              */
/* ------------------------------------------------------------------------- */

/**
 * One vocabulary for a server role. The relay reports `owner`/`admin`/`member`
 * in lowercase; a raw lowercase badge reads like a debug value, so every surface
 * maps through this helper instead.
 */
fun serverRoleLabel(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
    "owner" -> "Owner"
    "admin", "administrator" -> "Admin"
    "member" -> "Member"
    "" -> "Member"
    else -> raw.trim().replaceFirstChar { it.uppercase() }
}

/** A human status for a server invite summary. */
fun inviteStatusLabel(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
    "active", "valid" -> "Active"
    "revoked" -> "Revoked"
    "expired", "exhausted" -> "Expired"
    "pending" -> "Pending"
    else -> raw.trim().replaceFirstChar { it.uppercase() }.ifBlank { "Unknown" }
}

fun UiSnapshot.conversationSummaries(): List<ChatSummary> {
    val state = state
    val serverId = state.serverIdHex
    val previews = conversationPreviews
    val ids = LinkedHashSet<String>()
    state.visibleContacts().forEach { ids += it.synaIdHex }
    state.groups.filterNot { it.left }.forEach { ids += it.groupIdHex }
    state.messages.map { it.peerIdHex }.forEach { id ->
        if (id.isNotBlank()) ids += id
    }
    // Preview order comes from the blind index: newest six-hour bucket first,
    // message id as a tie-breaker inside the bucket, then display name. Rows
    // without a message fall to the end. Pinned conversations stay first.
    val sortedIds = ids.sortedWith(
        compareByDescending<String> { state.settings.isConversationPinned(serverId, it) }
            .thenByDescending { previews[it]?.latestTimeBucket ?: Long.MIN_VALUE }
            .thenByDescending { previews[it]?.latestMessage?.id.orEmpty() }
            .thenBy { state.displayNameFor(it).lowercase(Locale.ROOT) },
    )
    return sortedIds.mapNotNull { id ->
        val group = state.groupFor(id)
        val contact = state.contactFor(id)
        if (group?.left == true) return@mapNotNull null
        if (group == null && contact?.hidden == true && state.messages.none { it.peerIdHex == id }) {
            return@mapNotNull null
        }
        // The newest message is the one row the index query decrypted; the
        // unread count still comes from sealed state because direction and
        // read state are not indexed.
        val last = previews[id]?.latestMessage
        val draft = state.draftsByPeer[id].orEmpty()
        val draftPreview = draftPreviewFor(draft)
        val name = state.displayNameFor(id)
        val unread = state.unreadCount(id)
        val muted = state.isMutedNow(id)
        val pinned = state.settings.isConversationPinned(serverId, id)
        val archived = id in state.archivedPeerIds
        val preview = when {
            draftPreview != null -> "Draft: $draftPreview"
            last == null -> "No messages yet"
            last.outgoing -> "You: ${messagePreview(last)}"
            last.kind == "text" && last.text.isNotBlank() -> last.text.replace('\n', ' ')
            last.kind == "voice" -> "Voice message"
            last.kind == "image" -> last.attachment?.fileName?.takeIf { it.isNotBlank() } ?: "Photo"
            else -> last.attachment?.fileName?.takeIf { it.isNotBlank() }
                ?: replyPreviewFor(last)
        }
        val senderName = if (group != null && last != null && !last.outgoing) {
            state.replySenderNameFor(
                last.senderIdHex ?: id,
                identityHex,
                identityName,
            )
        } else {
            null
        }
        ChatSummary(
            id = id,
            serverId = serverId,
            title = name,
            initials = initialsFor(name),
            preview = preview.take(160),
            timeLabel = last?.let { messageTimeLabel(it.timestamp) }.orEmpty(),
            kind = if (group != null) HomeChatKind.GROUP else HomeChatKind.DIRECT,
            presence = Presence.UNKNOWN,
            unreadCount = unread,
            pinned = pinned,
            muted = muted,
            archived = archived,
            verified = contact?.verified == true,
            draft = draftPreview != null,
            memberCount = group?.members?.size ?: 0,
            lastSenderName = senderName,
            typing = id in typingPeers,
            sentBySelf = last?.outgoing == true,
            hasAttachment = last != null && last.kind != "text",
            avatarPath = group?.avatarPath ?: contact?.avatarPath,
        )
    }
}

private fun messagePreview(message: ChatMessage): String =
    message.text.replace('\n', ' ').takeIf { it.isNotBlank() }
        ?: when (message.kind) {
            "voice" -> "Voice message"
            "image" -> message.attachment?.fileName ?: "Photo"
            else -> message.attachment?.fileName ?: "Attachment"
        }

fun messageTimeLabel(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    val now = System.currentTimeMillis()
    val sameDay = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
        .format(Date(timestamp)) == SimpleDateFormat("yyyyMMdd", Locale.getDefault())
        .format(Date(now))
    return SimpleDateFormat(if (sameDay) "HH:mm" else "MMM d", Locale.getDefault())
        .format(Date(timestamp))
}

/* ------------------------------------------------------------------------- */
/* Contacts                                                                   */
/* ------------------------------------------------------------------------- */

fun UiSnapshot.contactsScreenState(query: String): ContactsScreenState = ContactsScreenState(
    serverName = state.serverName.ifBlank { "Your server" },
    contacts = state.visibleContacts().map { it.toContactUi(state) },
    requests = emptyList(),
    query = query,
    loading = false,
    error = null,
    avatarPath = state.serverAvatarPath,
)

fun Contact.toContactUi(state: PersistedState): ContactUi {
    val nickname = state.settings.nicknameFor(state.serverIdHex, synaIdHex)
    return ContactUi(
        id = synaIdHex,
        displayName = nickname ?: displayName,
        initials = initialsFor(displayName),
        synaId = synaIdHuman,
        presence = Presence.UNKNOWN,
        verified = verified,
        nickname = nickname,
        sharedServerLabel = state.serverName.ifBlank { "This server" },
        lastSeenLabel = "",
        avatarPath = avatarPath,
    )
}

/* ------------------------------------------------------------------------- */
/* Profile                                                                    */
/* ------------------------------------------------------------------------- */

fun UiSnapshot.profileScreenState(
    storage: StorageUsageUi,
    reducedMotion: Boolean,
): ProfileScreenState {
    val servers = serverUiList().map { server ->
        val summary = state.serverSummaries().firstOrNull { it.id == server.id }
        ProfileServerUi(
            id = server.id,
            name = server.name,
            url = server.url,
            roleLabel = server.roleLabel,
            memberCount = 0,
            health = server.health,
            fingerprintShort = server.fingerprintShort,
            active = server.active,
            avatarPath = server.avatarPath,
        )
    }
    val identity = ProfileIdentityUi(
        displayName = identityName.ifBlank { "You" },
        initials = initialsFor(identityName.ifBlank { "You" }),
        synaIdHuman = identityHuman.removePrefix("syna:"),
        bio = "",
        verified = false,
        joinedLabel = "",
        photoAvailable = identityAvatarPath.isNotBlank(),
        securityLabel = "Identity keys stay on this device",
        avatarPath = identityAvatarPath,
    )
    val privacy = state.settings
    val activeServer = servers.firstOrNull { it.active }
    return ProfileScreenState(
        identity = identity,
        servers = servers,
        activeServerId = activeServer?.id.orEmpty(),
        settingGroups = listOf(
            ProfileSettingGroupUi(
                title = "App",
                rows = listOf(
                    settingRow(
                        ProfileSetting.APPEARANCE,
                        "Appearance",
                        "${state.settings.appearance.toSynaAppearance(false).label} · " +
                            state.settings.accent.toSynaAccent().label,
                    ),
                    settingRow(
                        ProfileSetting.NOTIFICATIONS,
                        "Notifications",
                        "Previews and Android notification settings",
                    ),
                    settingRow(
                        ProfileSetting.PRIVACY,
                        "Privacy and security",
                        if (privacy.appLockEnabled) "App lock on" else "App lock off",
                    ),
                    settingRow(
                        ProfileSetting.APP_LOCK,
                        "App lock",
                        if (privacy.appLockEnabled) "On · ${timeoutLabel(privacy.appLockTimeoutMs)}"
                        else "Off",
                    ),
                ),
            ),
            ProfileSettingGroupUi(
                title = "Data",
                rows = listOf(
                    settingRow(
                        ProfileSetting.DEVICES,
                        "This device",
                        "One active device · ${Build.MODEL}",
                    ),
                    settingRow(
                        ProfileSetting.STORAGE,
                        "Storage",
                        "${com.syna.app.ui.StorageUsage.format(storage.totalBytes)} used",
                    ),
                    settingRow(
                        ProfileSetting.SERVER,
                        "Server",
                        activeServer?.name ?: "No server paired",
                    ),
                    settingRow(
                        ProfileSetting.ABOUT,
                        "About Syna",
                        "Version ${BuildConfig.VERSION_NAME}",
                    ),
                ),
            ),
        ),
        appVersion = "Syna ${BuildConfig.VERSION_NAME} · ${BuildConfig.BUILD_TYPE}",
        loading = false,
        error = null,
    )
}

private fun settingRow(
    setting: ProfileSetting,
    label: String,
    supporting: String,
): ProfileSettingRowUi = ProfileSettingRowUi(
    setting = setting,
    label = label,
    supporting = supporting,
    enabled = true,
)

fun timeoutLabel(ms: Long): String = when (ms) {
    0L -> "immediately"
    30_000L -> "after 30 seconds"
    60_000L -> "after 1 minute"
    300_000L -> "after 5 minutes"
    else -> "after ${pluralize((ms / 60_000L).toInt(), "minute")}"
}

/* ------------------------------------------------------------------------- */
/* Search                                                                     */
/* ------------------------------------------------------------------------- */

fun UiSnapshot.searchScreenState(
    query: String,
    scope: SearchScope,
    recentQueries: List<String>,
    status: SearchStatus,
    /**
     * Hits from [SynaRepository.searchRecent] over the bounded 30-day window.
     * Null keeps the in-memory scan for previews and tests.
     */
    recentMessageHits: List<MessageSearchHit>? = null,
    nowMs: Long = System.currentTimeMillis(),
): SearchScreenState {
    val state = state
    val needle = query.trim()
    val serverName = state.serverName.ifBlank { "this server" }
    if (needle.isEmpty()) {
        return SearchScreenState(
            serverName = serverName,
            query = query,
            scope = scope,
            status = SearchStatus.IDLE,
            recentQueries = recentQueries,
            avatarPath = state.serverAvatarPath,
        )
    }
    val people = state.visibleContacts()
        .filter {
            it.displayName.contains(needle, ignoreCase = true) ||
                it.synaIdHuman.contains(needle, ignoreCase = true) ||
                state.settings.nicknameFor(state.serverIdHex, it.synaIdHex)
                    ?.contains(needle, ignoreCase = true) == true
        }
        .map { contact ->
            SearchPersonUi(
                id = contact.synaIdHex,
                displayName = state.settings.nicknameFor(state.serverIdHex, contact.synaIdHex)
                    ?: contact.displayName,
                initials = initialsFor(contact.displayName),
                synaId = contact.synaIdHuman,
                presence = Presence.UNKNOWN,
                sharedServerLabel = state.serverName.ifBlank { "This server" },
                verified = contact.verified,
                avatarPath = contact.avatarPath,
            )
        }
    val windowStart = nowMs - GLOBAL_SEARCH_WINDOW_MS
    val messages = if (recentMessageHits != null) {
        recentMessageHits.mapNotNull { hit ->
            val message = state.messages.firstOrNull { it.id == hit.messageId }
            SearchMessageUi(
                id = hit.messageId,
                chatId = hit.peerIdHex,
                chatTitle = state.displayNameFor(hit.peerIdHex),
                initials = initialsFor(state.displayNameFor(hit.peerIdHex)),
                snippet = hit.snippet,
                timeLabel = messageTimeLabel(hit.timestamp),
                outgoing = hit.outgoing,
                group = state.groupFor(hit.peerIdHex) != null,
                senderName = if (hit.outgoing) {
                    identityName
                } else {
                    state.replySenderNameFor(
                        message?.senderIdHex ?: hit.peerIdHex,
                        identityHex,
                        identityName,
                    )
                },
            )
        }
    } else {
        state.messages
            .asSequence()
            .filterNot { it.isExpired() }
            .filter { it.timestamp >= windowStart }
            .mapNotNull { message ->
                val haystack = buildString {
                    append(message.text)
                    message.attachment?.fileName?.let { append(' ').append(it) }
                }
                if (!haystack.contains(needle, ignoreCase = true)) return@mapNotNull null
                SearchMessageUi(
                    id = message.id,
                    chatId = message.peerIdHex,
                    chatTitle = state.displayNameFor(message.peerIdHex),
                    initials = initialsFor(state.displayNameFor(message.peerIdHex)),
                    snippet = snippet(message.text.ifBlank {
                        message.attachment?.fileName.orEmpty()
                    }, needle),
                    timeLabel = messageTimeLabel(message.timestamp),
                    outgoing = message.outgoing,
                    group = state.groupFor(message.peerIdHex) != null,
                    senderName = if (message.outgoing) {
                        identityName
                    } else {
                        state.replySenderNameFor(
                            message.senderIdHex ?: message.peerIdHex,
                            identityHex,
                            identityName,
                        )
                    },
                )
            }
            .sortedByDescending { messageTimestamp(state, it.id) }
            .take(60)
            .toList()
    }
    val files = state.messages
        .asSequence()
        .filter { it.timestamp >= windowStart }
        .mapNotNull { message ->
            val attachment = message.attachment ?: return@mapNotNull null
            val name = attachment.fileName ?: when (message.kind) {
                "image" -> "Photo"
                "voice" -> "Voice message"
                else -> "File"
            }
            if (!name.contains(needle, ignoreCase = true) &&
                !attachment.mime.contains(needle, ignoreCase = true)
            ) {
                return@mapNotNull null
            }
            SearchFileUi(
                id = message.id,
                chatId = message.peerIdHex,
                name = name,
                chatTitle = state.displayNameFor(message.peerIdHex),
                meta = attachment.mime,
                timeLabel = messageTimeLabel(message.timestamp),
                kind = when {
                    attachment.mime.startsWith("image/") -> SearchFileKind.IMAGE
                    attachment.mime.startsWith("video/") -> SearchFileKind.VIDEO
                    attachment.mime.startsWith("audio/") -> SearchFileKind.AUDIO
                    attachment.mime.contains("zip") || attachment.mime.contains("tar") ->
                        SearchFileKind.ARCHIVE
                    attachment.mime.startsWith("text/") ||
                        attachment.mime.contains("pdf") ||
                        attachment.mime.contains("document") -> SearchFileKind.DOCUMENT
                    else -> SearchFileKind.OTHER
                },
            )
        }
        .take(60)
        .toList()
    return SearchScreenState(
        serverName = serverName,
        query = query,
        scope = scope,
        status = if (people.isEmpty() && messages.isEmpty() && files.isEmpty()) {
            SearchStatus.EMPTY
        } else {
            SearchStatus.RESULTS
        },
        people = people,
        messages = messages,
        files = files,
        recentQueries = recentQueries,
        avatarPath = state.serverAvatarPath,
    )
}

private fun messageTimestamp(state: PersistedState, id: String): Long =
    state.messages.firstOrNull { it.id == id }?.timestamp ?: 0L

private fun snippet(text: String, needle: String, radius: Int = 36): String {
    val compact = text.replace('\n', ' ').trim()
    if (compact.isEmpty()) return ""
    val index = compact.indexOf(needle, ignoreCase = true)
    if (index < 0) return compact.take(radius * 2)
    val start = (index - radius).coerceAtLeast(0)
    val end = (index + needle.length + radius).coerceAtMost(compact.length)
    return buildString {
        if (start > 0) append('…')
        append(compact.substring(start, end).trim())
        if (end < compact.length) append('…')
    }
}

/* ------------------------------------------------------------------------- */
/* Chat                                                                       */
/* ------------------------------------------------------------------------- */

fun UiSnapshot.chatUiState(
    peerIdHex: String,
    draft: String,
    reply: ReplySnippetTarget?,
    edit: EditTarget?,
    recording: com.syna.app.ui.next.state.chat.VoiceRecordingUi?,
    searchOpen: Boolean,
    searchQuery: String,
    /**
     * The rows already loaded through
     * [SynaRepository.conversationWindow], newest page plus any older pages.
     * Null keeps the in-memory list for previews and tests; the app always
     * passes a window so the screen renders only decrypted pages.
     */
    windowMessages: List<ChatMessage>? = null,
    hasMoreOlder: Boolean = false,
): ChatUiState {
    val state = state
    val isGroup = state.groupFor(peerIdHex) != null
    val name = state.displayNameFor(peerIdHex)
    val contact = state.contactFor(peerIdHex)
    val group = state.groupFor(peerIdHex)
    val messages = (windowMessages ?: state.messages.filter { it.peerIdHex == peerIdHex })
        .filterNot { it.isExpired() }
        .sortedBy { it.timestamp }
        .map { it.toChatMessageUi(state, identityHex, identityName, peerIdHex, isGroup) }
    val pinnedMessages = state.resolvePinnedMessages(peerIdHex)
    val pinned = pinnedMessages.firstOrNull()?.let { message ->
        PinnedBannerUi(
            messageId = message.id,
            senderName = if (message.outgoing) identityName else {
                state.replySenderNameFor(
                    message.senderIdHex ?: peerIdHex,
                    identityHex,
                    identityName,
                )
            },
            preview = replyPreviewFor(message),
            pinnedCount = pinnedMessages.size,
        )
    }
    val typingNames = if (!isGroup && peerIdHex in typingPeers) listOf(name) else emptyList()
    val burnMs = state.burnAfterReadByPeer[peerIdHex] ?: 0L
    val mutedUntil = state.mutedUntilByPeer[peerIdHex]
        ?: if (peerIdHex in state.mutedPeerIds) MUTE_UNTIL_ALWAYS else 0L
    val muted = state.isMutedNow(peerIdHex)
    val blocked = peerIdHex in state.blockedPeerIds
    val archived = peerIdHex in state.archivedPeerIds
    val title = group?.name ?: name
    val canSend = group?.let { !it.isReadOnly } ?: !blocked
    val memberCount = group?.members?.size ?: 0
    return ChatUiState(
        conversationId = peerIdHex,
        kind = if (isGroup) ChatKind.GROUP else ChatKind.DIRECT,
        header = ChatHeaderUi(
            title = title,
            initials = initialsFor(title),
            subtitle = if (isGroup) {
                pluralize(memberCount, "member")
            } else {
                "${state.serverName.ifBlank { "Syna" }} · " +
                    if (connected) "Connected" else "Offline"
            },
            presence = ChatPresence.OFFLINE,
            isGroup = isGroup,
            memberCount = memberCount,
            verified = contact?.verified == true,
            encrypted = true,
            muted = muted,
            blocked = blocked,
            avatarSeed = title.hashCode(),
            avatarPath = group?.avatarPath ?: contact?.avatarPath,
            canCall = false,
            canVideo = false,
        ),
        messages = messages,
        systemEvents = if (isGroup) groupEventsUi(state, peerIdHex, identityHex, identityName) else emptyList(),
        pinned = pinned,
        typing = TypingUi(typingNames),
        composer = ComposerUiState(
            draft = draft.take(4_000),
            reply = reply?.toUi(),
            edit = edit?.toUi(),
            recording = recording,
            burnAfterReadMs = burnMs,
            disabledReason = when {
                blocked -> "You blocked this contact. Unblock them to send messages."
                group?.consistencyDiverged == true ->
                    GroupConsistency.warning(group.consistencyPeerIdHex)
                group?.isReadOnly == true -> "This group is read-only for you."
                else -> null
            },
        ),
        search = ChatSearchUiState(open = searchOpen, query = searchQuery),
        burnAfterReadMs = burnMs,
        unreadAfterMessageId = null,
        capabilities = ChatCapabilities(
            canSend = canSend,
            canAttach = canSend,
            canRecordVoice = canSend,
            canReact = true,
            canEdit = true,
            canDelete = true,
            canPin = true,
            canSearch = true,
            canCall = false,
            canVideo = false,
            canMute = true,
            canArchive = true,
            canBlock = !isGroup,
            canClear = true,
            canExport = false,
            canSetBurn = true,
            isReadOnly = group?.isReadOnly == true,
            isArchived = archived,
        ),
        empty = null,
        hasMoreOlder = hasMoreOlder,
    )
}

data class ReplySnippetTarget(
    val messageId: String,
    val senderId: String,
    val senderName: String,
    val preview: String,
    val outgoing: Boolean,
)

fun ReplySnippetTarget.toUi(): ReplyTargetUi = ReplyTargetUi(
    messageId = messageId,
    senderName = senderName,
    preview = preview,
    outgoing = outgoing,
)

data class EditTarget(val messageId: String, val originalText: String)

fun EditTarget.toUi(): ChatEditTargetUi = ChatEditTargetUi(messageId, originalText)

fun ChatMessage.toChatMessageUi(
    state: PersistedState,
    selfIdHex: String,
    selfName: String,
    conversationId: String,
    isGroup: Boolean,
): ChatMessageUi {
    val senderId = senderIdHex?.takeIf { it.isNotBlank() }
        ?: if (outgoing) selfIdHex else conversationId
    val senderName = if (outgoing) {
        selfName.ifBlank { "You" }
    } else {
        state.replySenderNameFor(senderId, selfIdHex, selfName)
    }
    val attachment = attachment
    val content: MessageContent = when (kind) {
        "image" -> MessageContent.Image(
            caption = text.takeIf { it.isNotBlank() },
            // No intrinsic dimensions are stored with the attachment. A square
            // placeholder is neutral; a fixed 4:3 frame claimed a size we do not
            // know.
            aspectRatio = 1f,
            seed = id.hashCode(),
            blobId = attachment?.blobId,
            serverId = state.serverIdHex,
        )
        "voice" -> MessageContent.Voice(
            durationMs = attachment?.durationMs ?: 0L,
            // Amplitude samples are not part of the attachment metadata. The
            // renderer draws its neutral placeholder instead of a hash wave.
            waveform = emptyList(),
            blobId = attachment?.blobId,
            serverId = state.serverIdHex,
        )
        "file" -> MessageContent.File(
            fileName = attachment?.fileName ?: "File",
            mime = attachment?.mime.orEmpty(),
            bytes = attachment?.plaintextSize ?: 0L,
            caption = text.takeIf { it.isNotBlank() },
            blobId = attachment?.blobId,
            serverId = state.serverIdHex,
        )
        else -> MessageContent.Text(text)
    }
    val delivery = if (!outgoing) {
        DeliveryState.READ
    } else {
        when (status) {
            MessageStatus.QUEUED -> DeliveryState.QUEUED
            MessageStatus.SENDING -> DeliveryState.SENDING
            MessageStatus.FAILED -> DeliveryState.FAILED
            MessageStatus.CANCELLED -> DeliveryState.FAILED
            MessageStatus.SEEN -> DeliveryState.READ
            MessageStatus.RECEIVED -> DeliveryState.DELIVERED
            MessageStatus.SENT -> DeliveryState.SENT
        }
    }
    val transfer = when (attachment?.downloadState) {
        "downloading" -> AttachmentTransfer.DOWNLOADING
        "ready" -> AttachmentTransfer.READY
        "failed" -> AttachmentTransfer.FAILED
        else -> AttachmentTransfer.NONE
    }
    val replySender = replyToSenderIdHex?.let {
        state.replySenderNameFor(it, selfIdHex, selfName)
    } ?: if (replyToPreview != null) conversationId else null
    val burnRevealed = !(
        !outgoing &&
            burnAfterReadMs > 0L &&
            expiresAt == 0L
        )
    return ChatMessageUi(
        id = id,
        senderId = senderId,
        senderName = senderName,
        senderInitials = initialsFor(senderName),
        outgoing = outgoing,
        timestampMs = timestamp,
        content = content,
        delivery = delivery,
        editedAtMs = editedAt?.takeIf { it > 0L },
        reply = replyToPreview?.let {
            ReplySnippet(
                messageId = "",
                senderName = replySender ?: "Message",
                preview = it,
                outgoing = replyToSenderIdHex?.equals(selfIdHex, ignoreCase = true) == true,
            )
        },
        reactions = state.reactionChipsFor(this, selfIdHex).map {
            ReactionUi(it.emoji, it.count, it.selfReacted)
        },
        burn = burnAfterReadMs.takeIf { it > 0L }?.let {
            BurnUi(
                afterReadMs = it,
                revealed = burnRevealed,
                expiresAtMs = expiresAt.takeIf { value -> value > 0L },
            )
        },
        pinned = id in state.pinnedMessageIdsFor(conversationId),
        transfer = transfer,
        failedReason = if (status == MessageStatus.CANCELLED) "Cancelled" else null,
    )
}

fun groupEventsUi(
    state: PersistedState,
    groupIdHex: String,
    selfIdHex: String,
    selfName: String,
): List<ChatSystemEventUi> =
    state.groupEventsFor(groupIdHex).map { event ->
        event.toUi(state, selfIdHex, selfName)
    }

private fun GroupSystemEvent.toUi(
    state: PersistedState,
    selfIdHex: String,
    selfName: String,
): ChatSystemEventUi {
    val actor = state.replySenderNameFor(actorIdHex, selfIdHex, selfName)
    val target = targetIdHex?.takeIf { it.isNotBlank() }?.let {
        state.replySenderNameFor(it, selfIdHex, selfName)
    }
    return ChatSystemEventUi(
        id = "event-$eventSeq",
        timestampMs = timelineTimestamp,
        kind = when (action) {
            GroupEventAction.CREATE -> com.syna.app.ui.next.state.chat.SystemEventKind.CREATED
            GroupEventAction.ADD -> com.syna.app.ui.next.state.chat.SystemEventKind.ADDED
            GroupEventAction.REMOVE -> com.syna.app.ui.next.state.chat.SystemEventKind.REMOVED
            GroupEventAction.LEAVE -> com.syna.app.ui.next.state.chat.SystemEventKind.LEFT
            GroupEventAction.UPDATE_NAME -> com.syna.app.ui.next.state.chat.SystemEventKind.NAME_CHANGED
            GroupEventAction.UPDATE_AVATAR -> com.syna.app.ui.next.state.chat.SystemEventKind.SECURITY
            GroupEventAction.TRANSFER_OWNER -> com.syna.app.ui.next.state.chat.SystemEventKind.OWNER_CHANGED
            GroupEventAction.ROLE_CHANGE -> com.syna.app.ui.next.state.chat.SystemEventKind.ROLE_CHANGED
            else -> com.syna.app.ui.next.state.chat.SystemEventKind.SECURITY
        },
        actorName = actor,
        targetName = target,
        detail = name?.takeIf { it.isNotBlank() },
    )
}

fun UiSnapshot.groupUiState(
    groupIdHex: String,
    draft: String,
    reply: ReplySnippetTarget?,
    edit: EditTarget?,
    recording: com.syna.app.ui.next.state.chat.VoiceRecordingUi?,
    searchOpen: Boolean,
    searchQuery: String,
    invites: List<GroupInviteUi>,
    windowMessages: List<ChatMessage>? = null,
    hasMoreOlder: Boolean = false,
): GroupUiState? {
    val group = state.groupFor(groupIdHex) ?: return null
    val chat = chatUiState(
        peerIdHex = groupIdHex,
        draft = draft,
        reply = reply,
        edit = edit,
        recording = recording,
        searchOpen = searchOpen,
        searchQuery = searchQuery,
        windowMessages = windowMessages,
        hasMoreOlder = hasMoreOlder,
    )
    val selfId = state.identity?.let { identityHex }
        ?: identityHex
    val role = GroupPermissions.roleOf(group.members, selfId)
    val canManage = GroupPermissions.canManage(role)
    val members = group.members.map { member ->
        val contact = state.contactFor(member.synaIdHex)
        val isSelf = member.synaIdHex.equals(selfId, ignoreCase = true)
        val name = if (isSelf) {
            identityName.ifBlank { "You" }
        } else {
            state.replySenderNameFor(member.synaIdHex, selfId, identityName)
        }
        GroupMemberUi(
            id = member.synaIdHex,
            name = name,
            initials = initialsFor(name),
            role = when (GroupPermissions.normalizeRole(member.role)) {
                GroupPermissions.OWNER -> GroupRole.OWNER
                GroupPermissions.ADMIN -> GroupRole.ADMIN
                else -> GroupRole.MEMBER
            },
            online = false,
            verified = contact?.verified == true,
            isSelf = isSelf,
            joinedAtMs = member.joinedAt,
        )
    }
    return GroupUiState(
        groupId = groupIdHex,
        name = group.name,
        initials = initialsFor(group.name),
        description = "",
        members = members,
        invites = invites,
        events = groupEventsUi(state, groupIdHex, identityHex, identityName),
        chat = chat.copy(kind = ChatKind.GROUP),
        permissions = GroupPermissionsUi(
            canSend = !group.isReadOnly,
            canInvite = GroupPermissions.canAddMember(role),
            canCreateInvite = canManage,
            canEditInfo = GroupPermissions.canRename(role),
            canRemoveMembers = canManage,
            canPromoteMembers = GroupPermissions.canChangeRoles(role),
            canTransferOwnership = GroupPermissions.canTransferOwnership(role),
            canLeave = true,
            canManageInvites = canManage,
            isReadOnly = group.isReadOnly,
            isEnded = group.isEnded,
        ),
        ownerId = group.ownerIdHex,
        selfId = selfId,
        createdAtMs = group.updatedAt,
        muted = state.isMutedNow(groupIdHex),
        avatarSeed = group.name.hashCode(),
    )
}

fun GroupInviteSummary.toGroupInviteUi(groupId: String, groupName: String): GroupInviteUi =
    GroupInviteUi(
        id = inviteId,
        // The summary endpoint returns neither the human code nor the shareable
        // link. Emit blank strings so every surface hides the code/link rows
        // instead of showing a fabricated value.
        code = "",
        link = "",
        createdAtMs = createdAt,
        expiresAtMs = expiresAt.takeIf { it > 0L },
        usesLeft = (maxUses - uses).coerceAtLeast(0),
        revoked = status.equals("revoked", ignoreCase = true) ||
            status.equals("expired", ignoreCase = true),
    )

/* ------------------------------------------------------------------------- */
/* Settings, about, QR and media                                              */
/* ------------------------------------------------------------------------- */

fun UiSnapshot.settingsUiState(
    storage: StorageUsageUi,
    reducedMotion: Boolean,
    notificationsEnabled: Boolean,
    deviceSecure: Boolean,
    storageAction: StorageActionUi = StorageActionUi(),
    security: com.syna.app.security.SecurityDiagnosticsUi =
        com.syna.app.security.SecurityDiagnosticsUi(),
): SettingsUiState {
    val settings = state.settings
    val device = LinkedDeviceUi(
        id = "this-device",
        name = Build.MODEL.ifBlank { "Android device" },
        platform = "Android ${Build.VERSION.RELEASE}",
        lastActiveMs = System.currentTimeMillis(),
        location = "This device",
        current = true,
        verified = true,
    )
    return SettingsUiState(
        displayName = identityName.ifBlank { "You" },
        initials = initialsFor(identityName.ifBlank { "You" }),
        synaId = identityHuman,
        serverName = state.serverName.ifBlank { "No server" },
        appearance = settings.appearance.toSynaAppearance(systemDark = false),
        accent = settings.accent.toSynaAccent(),
        interfaceScale = settings.uiScale.coerceIn(0.8f, 1.3f),
        messageScale = 1f,
        reducedMotion = reducedMotion,
        wallpaper = settings.toWallpaperUi(),
        privacy = PrivacySettingsUi(
            readReceipts = settings.readReceipts,
            typingIndicators = settings.typingIndicators,
            shareLastSeen = false,
            screenshotProtection = true,
            appLockEnabled = settings.appLockEnabled,
            appLockTimeoutMs = settings.appLockTimeoutMs,
            blockUnknown = false,
            linkPreviews = false,
            disappearingDefaultMs = 0L,
            blockedCount = state.blockedPeerIds.size,
            deviceSecure = deviceSecure,
        ),
        security = security,
        notifications = NotificationSettingsUi(
            enabled = notificationsEnabled,
            messageLevel = NotificationLevel.ALL,
            groupLevel = NotificationLevel.ALL,
            previews = !settings.hideNotificationDetails,
            sound = true,
            vibration = true,
            quietHoursEnabled = false,
            pushHealthy = connected,
            pushStatus = if (connected) "UnifiedPush connected" else "Offline",
        ),
        devices = listOf(device),
        storage = storage,
        storageAction = storageAction,
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE.toLong(),
        buildType = BuildConfig.BUILD_TYPE,
        avatarSeed = identityName.hashCode(),
        avatarPath = state.serverAvatarPath,
    )
}

fun UiSnapshot.aboutUiState(): AboutUiState = AboutUiState(
    appName = "Syna",
    versionName = BuildConfig.VERSION_NAME,
    versionCode = BuildConfig.VERSION_CODE.toLong(),
    buildType = BuildConfig.BUILD_TYPE,
    channel = if (BuildConfig.DEBUG) "Debug" else "Release",
    synaId = identityHuman,
    serverName = state.serverName.ifBlank { "No server" },
    security = SecuritySummaryUi(
        serverOperator = state.serverName.ifBlank { "This server" },
        protocolVersion = "Syna MLS · v1",
        safetyNumber = "",
        // No verified-device source is mapped into About yet. Zero means the
        // screen hides the row instead of claiming "1 of 1".
        verifiedDevices = 0,
        totalDevices = 0,
    ),
    libraries = listOf(
        AboutLibraryUi("Syna core", "Rust protocol, MLS and cryptography", "Source-available"),
        AboutLibraryUi("Jetpack Compose", "Android user interface", "Apache-2.0"),
        AboutLibraryUi("Backdrop", "Glass material shader", "Apache-2.0"),
        AboutLibraryUi("ZXing", "QR encoding and scanning", "Apache-2.0"),
        AboutLibraryUi("UnifiedPush", "Background push delivery", "Apache-2.0"),
    ),
    links = listOf(
        AboutLinkUi(
            "Source code",
            "github.com/Verlintas/Syna",
            "https://github.com/Verlintas/Syna",
        ),
        AboutLinkUi(
            "License",
            "Source-available terms",
            "https://github.com/Verlintas/Syna/blob/main/LICENSE.md",
        ),
        AboutLinkUi(
            "Security",
            "Security policy and disclosure",
            "https://github.com/Verlintas/Syna/blob/main/SECURITY.md",
        ),
    ),
    diagnosticId = state.serverIdHex.ifBlank { identityHex }.take(16),
    buildTimestamp = "",
    avatarPath = state.serverAvatarPath,
)

fun UiSnapshot.identityQrViewer(): QrViewerUiState = QrViewerUiState(
    kind = QrViewerKind.IDENTITY,
    title = "Your Syna ID",
    subtitle = state.serverName.ifBlank { "This identity" },
    payload = identityHuman,
    displayName = identityName.ifBlank { "You" },
    initials = initialsFor(identityName.ifBlank { "You" }),
    synaId = identityHuman,
    verified = false,
    avatarSeed = identityName.hashCode(),
)

fun groupInviteQrViewer(
    link: String,
    groupName: String,
    initials: String,
    expiresAtMs: Long?,
): QrViewerUiState = QrViewerUiState(
    kind = QrViewerKind.GROUP_INVITE,
    title = "Invite to $groupName",
    subtitle = "Scan or share this group invite",
    payload = link,
    displayName = groupName,
    initials = initials,
    synaId = "",
    expiresAtMs = expiresAtMs,
)

fun UiSnapshot.mediaItemsFor(conversationId: String): List<MediaItemUi> {
    val state = state
    return state.messages
        .filter { it.peerIdHex == conversationId && it.attachment != null && !it.isExpired() }
        .mapNotNull { message ->
            val attachment = message.attachment ?: return@mapNotNull null
            val kind = when {
                message.kind == "image" -> MediaItemKind.PHOTO
                attachment.mime.startsWith("video/") -> MediaItemKind.VIDEO
                else -> MediaItemKind.FILE
            }
            val title = attachment.fileName ?: when (message.kind) {
                "image" -> "Photo"
                "voice" -> "Voice message"
                else -> "File"
            }
            MediaItemUi(
                id = message.id,
                kind = kind,
                title = title,
                subtitle = attachment.mime,
                senderName = if (message.outgoing) {
                    identityName.ifBlank { "You" }
                } else {
                    state.replySenderNameFor(
                        message.senderIdHex ?: conversationId,
                        identityHex,
                        identityName,
                    )
                },
                timestampMs = message.timestamp,
                bytes = attachment.plaintextSize,
                mime = attachment.mime,
                durationMs = attachment.durationMs,
                seed = message.id.hashCode(),
                availableLocally = attachment.downloadState == "ready",
                blobId = attachment.blobId,
                serverId = state.serverIdHex,
            )
        }
        .sortedByDescending { it.timestampMs }
}
