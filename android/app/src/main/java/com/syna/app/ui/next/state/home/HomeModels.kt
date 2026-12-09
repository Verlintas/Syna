package com.syna.app.ui.next.state.home

import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance

/**
 * The three destinations of the milestone-2 home shell.
 *
 * The shell owns only navigation. Each destination receives its own immutable
 * state object and callback bundle, so milestone 4 can map repository snapshots
 * onto the screens without the screens knowing about the repository.
 */
enum class HomeDestination(val id: String, val label: String) {
    CHATS("chats", "Chats"),
    CONTACTS("contacts", "Contacts"),
    YOU("you", "You"),
}

/** Chats filter. "Archived" is a section rather than a filter. */
enum class ChatFilter(val label: String) {
    ALL("All"),
    UNREAD("Unread"),
    GROUPS("Groups"),
}

enum class ChatKind {
    DIRECT,
    GROUP,
}

/** Presence is a display fact, never an inference made by the UI. */
enum class Presence(val label: String, val isOnline: Boolean) {
    ONLINE("Online", true),
    AWAY("Away", false),
    OFFLINE("Offline", false),
    UNKNOWN("", false),
}

enum class ServerHealth(val label: String) {
    HEALTHY("Connected"),
    SYNCING("Syncing"),
    OFFLINE("Offline"),
    UNKNOWN("Not checked"),
}

/** Actions offered by the long-press sheet on a conversation row. */
enum class ChatRowAction {
    PIN,
    UNPIN,
    MUTE,
    UNMUTE,
    MARK_READ,
    ARCHIVE,
    UNARCHIVE,
    DELETE,
}

/**
 * One entry in the compact server switcher.
 *
 * [unread] is the total for that server, so switching away does not hide work.
 */
data class ServerUi(
    val id: String,
    val name: String,
    val url: String,
    val roleLabel: String,
    val unread: Int = 0,
    val active: Boolean = false,
    val health: ServerHealth = ServerHealth.HEALTHY,
    val fingerprintShort: String = "",
    /** Absolute path to the locally cached server photo, or blank when none. */
    val avatarPath: String = "",
) {
    val monogram: String
        get() = name.trim().take(1).uppercase().ifBlank { "S" }

    val compactUrl: String
        get() = url
            .removePrefix("https://")
            .removePrefix("http://")
            .trimEnd('/')
            .ifBlank { url }

    val isReachable: Boolean
        get() = health == ServerHealth.HEALTHY || health == ServerHealth.SYNCING
}

/**
 * A conversation summary ready for display.
 *
 * Times are pre-formatted strings because the data layer owns locale and time
 * formatting; the screen must not reimplement calendar rules per platform. The
 * remaining fields are plain display facts so a future mapper can fill them
 * from the repository snapshot.
 */
data class ChatSummary(
    val id: String,
    val serverId: String,
    val title: String,
    val initials: String,
    val preview: String,
    val timeLabel: String,
    val kind: ChatKind = ChatKind.DIRECT,
    val presence: Presence = Presence.UNKNOWN,
    val unreadCount: Int = 0,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val archived: Boolean = false,
    val verified: Boolean = false,
    val draft: Boolean = false,
    val memberCount: Int = 0,
    val lastSenderName: String? = null,
    val typing: Boolean = false,
    val sentBySelf: Boolean = false,
    val hasAttachment: Boolean = false,
    val avatarPath: String? = null,
) {
    val isGroup: Boolean get() = kind == ChatKind.GROUP
    val hasUnread: Boolean get() = unreadCount > 0
    val presenceLabel: String
        get() = when {
            typing -> "typing…"
            kind == ChatKind.GROUP -> pluralize(memberCount, "member")
            presence == Presence.ONLINE -> "Online"
            presence == Presence.AWAY -> "Away"
            presence == Presence.OFFLINE -> "Offline"
            else -> ""
        }

    /** Full spoken description; visual rows stay compact. */
    val accessibilityLabel: String
        get() = buildString {
            append(title)
            if (kind == ChatKind.GROUP) {
                append(", group, ")
                append(pluralize(memberCount, "member"))
            }
            if (pinned) append(", pinned")
            if (muted) append(", muted")
            if (hasUnread) append(", $unreadCount unread")
            if (archived) append(", archived")
            append(". Last message ")
            if (lastSenderName != null && kind == ChatKind.GROUP) {
                append("from $lastSenderName: ")
            }
            append(preview)
            append(". $timeLabel")
        }
}

/**
 * Everything the Chats screen needs. The state is intentionally flat: a later
 * mapping layer can rebuild it from one snapshot without nested state holders.
 */
data class ChatsScreenState(
    val server: ServerUi,
    val servers: List<ServerUi> = emptyList(),
    val chats: List<ChatSummary> = emptyList(),
    val filter: ChatFilter = ChatFilter.ALL,
    val query: String = "",
    val showArchived: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val selectedChatId: String? = null,
) {
    val allServers: List<ServerUi>
        get() = if (servers.isEmpty()) listOf(server) else servers

    val activeChats: List<ChatSummary>
        get() = chats.filterNot { it.archived }

    val archivedChats: List<ChatSummary>
        get() = chats.filter { it.archived }

    val unreadTotal: Int
        get() = chats.sumOf { it.unreadCount }

    val hasAnyChats: Boolean
        get() = chats.isNotEmpty()

    val isQueryActive: Boolean
        get() = query.isNotBlank()

    val filteredEmpty: Boolean
        get() = hasAnyChats && visibleChats().isEmpty()

    fun visibleChats(): List<ChatSummary> = activeChats
        .asSequence()
        .filter { chat ->
            when (filter) {
                ChatFilter.ALL -> true
                ChatFilter.UNREAD -> chat.hasUnread
                ChatFilter.GROUPS -> chat.isGroup
            }
        }
        .filter { chat -> query.isBlank() || chat.matches(query) }
        .sortedWith(compareByDescending<ChatSummary> { it.pinned })
        .toList()

    fun filterCount(target: ChatFilter): Int = when (target) {
        ChatFilter.ALL -> activeChats.count { query.isBlank() || it.matches(query) }
        ChatFilter.UNREAD -> activeChats.count { it.hasUnread && (query.isBlank() || it.matches(query)) }
        ChatFilter.GROUPS -> activeChats.count { it.isGroup && (query.isBlank() || it.matches(query)) }
    }

    fun visibleArchived(): List<ChatSummary> = archivedChats
        .filter { query.isBlank() || it.matches(query) }

    val pinnedChats: List<ChatSummary>
        get() = visibleChats().filter { it.pinned }

    val unpinnedChats: List<ChatSummary>
        get() = visibleChats().filterNot { it.pinned }

    val selectedChat: ChatSummary?
        get() = selectedChatId?.let { id -> chats.firstOrNull { it.id == id } }

    val emptyReason: ChatsEmptyReason
        get() = when {
            error != null -> ChatsEmptyReason.ERROR
            hasAnyChats.not() -> ChatsEmptyReason.NO_CONVERSATIONS
            isQueryActive -> ChatsEmptyReason.NO_SEARCH_MATCHES
            filter == ChatFilter.UNREAD -> ChatsEmptyReason.NO_UNREAD
            filter == ChatFilter.GROUPS -> ChatsEmptyReason.NO_GROUPS
            else -> ChatsEmptyReason.NO_CONVERSATIONS
        }
}

enum class ChatsEmptyReason {
    NO_CONVERSATIONS,
    NO_SEARCH_MATCHES,
    NO_UNREAD,
    NO_GROUPS,
    ERROR,
}

private fun ChatSummary.matches(query: String): Boolean {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return true
    return title.contains(trimmed, ignoreCase = true) ||
        preview.contains(trimmed, ignoreCase = true) ||
        lastSenderName?.contains(trimmed, ignoreCase = true) == true
}

/**
 * The complete callback surface of Chats. Every action is explicit so the
 * milestone-4 factory can pass repository operations directly and the preview
 * hosts can simulate the same operations without touching the screens.
 */
data class ChatsCallbacks(
    val onQueryChange: (String) -> Unit = {},
    val onFilterChange: (ChatFilter) -> Unit = {},
    val onServerSelect: (String) -> Unit = {},
    val onOpenChat: (String) -> Unit = {},
    val onOpenArchived: (String) -> Unit = {},
    val onOpenSearch: () -> Unit = {},
    val onCompose: () -> Unit = {},
    val onNewChat: () -> Unit = {},
    val onNewGroup: () -> Unit = {},
    val onAddContact: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onMarkAllRead: () -> Unit = {},
    val onToggleArchived: () -> Unit = {},
    val onChatAction: (String, ChatRowAction) -> Unit = { _, _ -> },
    val onOpenSettings: () -> Unit = {},
    val onOpenServerSettings: () -> Unit = {},
)

/** One contact row. Nicknames are local labels; the Syna ID remains visible. */
data class ContactUi(
    val id: String,
    val displayName: String,
    val initials: String,
    val synaId: String,
    val presence: Presence = Presence.UNKNOWN,
    val verified: Boolean = false,
    val nickname: String? = null,
    val sharedServerLabel: String = "",
    val lastSeenLabel: String = "",
    val avatarPath: String? = null,
) {
    val hasNickname: Boolean get() = !nickname.isNullOrBlank()

    val handle: String
        get() = synaId.substringAfter(':', synaId).let { id ->
            if (id.length <= 14) "syna:$id" else "syna:${id.take(6)}…${id.takeLast(4)}"
        }

    val accessibilityLabel: String
        get() = buildString {
            append(displayName)
            if (hasNickname) append(", nickname $nickname")
            if (verified) append(", verified")
            when (presence) {
                Presence.ONLINE -> append(", online")
                Presence.AWAY -> append(", away")
                Presence.OFFLINE -> append(", offline")
                Presence.UNKNOWN -> Unit
            }
        }
}

data class ContactRequestUi(
    val id: String,
    val displayName: String,
    val initials: String,
    val note: String,
    val receivedLabel: String,
    val verified: Boolean = false,
)

data class ContactSectionUi(
    val letter: String,
    val contacts: List<ContactUi>,
)

data class ContactsScreenState(
    val serverName: String,
    val contacts: List<ContactUi> = emptyList(),
    val requests: List<ContactRequestUi> = emptyList(),
    val query: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val selectedContactId: String? = null,
    /** Active server's cached photo, or blank when none. */
    val avatarPath: String = "",
) {
    val pendingCount: Int get() = requests.size
    val isQueryActive: Boolean get() = query.isNotBlank()

    fun visibleContacts(): List<ContactUi> = contacts
        .filter { contact ->
            query.isBlank() ||
                contact.displayName.contains(query.trim(), ignoreCase = true) ||
                contact.synaId.contains(query.trim(), ignoreCase = true) ||
                contact.nickname?.contains(query.trim(), ignoreCase = true) == true
        }
        .sortedBy { it.displayName.lowercase() }

    fun sections(): List<ContactSectionUi> = visibleContacts()
        .groupBy { contact ->
            contact.displayName.trim().firstOrNull()?.uppercaseChar()
                ?.takeIf { it.isLetter() }
                ?.toString()
                ?: "#"
        }
        .toSortedMap()
        .map { (letter, list) -> ContactSectionUi(letter, list) }

    val emptyReason: ContactsEmptyReason
        get() = when {
            error != null -> ContactsEmptyReason.ERROR
            contacts.isEmpty() -> ContactsEmptyReason.NO_CONTACTS
            isQueryActive && visibleContacts().isEmpty() -> ContactsEmptyReason.NO_SEARCH_MATCHES
            else -> ContactsEmptyReason.NONE
        }
}

enum class ContactsEmptyReason {
    NONE,
    NO_CONTACTS,
    NO_SEARCH_MATCHES,
    ERROR,
}

data class ContactsCallbacks(
    val onQueryChange: (String) -> Unit = {},
    val onAddContact: (String) -> Unit = {},
    val onScanAddContact: () -> Unit = {},
    val onOpenContact: (String) -> Unit = {},
    val onMessageContact: (String) -> Unit = {},
    val onAcceptRequest: (String) -> Unit = {},
    val onDeclineRequest: (String) -> Unit = {},
    val onCopyId: (String) -> Unit = {},
    val onShareInvite: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpenServer: () -> Unit = {},
)

/** Settings entries in the You tab, ordered by the state object. */
enum class ProfileSetting {
    APPEARANCE,
    NOTIFICATIONS,
    PRIVACY,
    APP_LOCK,
    DEVICES,
    STORAGE,
    SERVER,
    ABOUT,
}

data class ProfileIdentityUi(
    val displayName: String,
    val initials: String,
    val synaIdHuman: String,
    val bio: String,
    val verified: Boolean = false,
    val joinedLabel: String = "",
    val photoAvailable: Boolean = false,
    val securityLabel: String = "",
    val avatarPath: String? = null,
) {
    val shortId: String
        get() = if (synaIdHuman.length <= 22) {
            synaIdHuman
        } else {
            "${synaIdHuman.take(10)}…${synaIdHuman.takeLast(6)}"
        }

    val monogram: String
        get() = initials.take(2).uppercase().ifBlank { "S" }
}

data class ProfileServerUi(
    val id: String,
    val name: String,
    val url: String,
    val roleLabel: String,
    val memberCount: Int,
    val health: ServerHealth = ServerHealth.HEALTHY,
    val fingerprintShort: String = "",
    val active: Boolean = false,
    /** Absolute path to the locally cached server photo, or blank when none. */
    val avatarPath: String = "",
) {
    val monogram: String
        get() = name.trim().take(1).uppercase().ifBlank { "S" }

    val memberLabel: String
        get() = when {
            memberCount <= 0 -> "Server"
            else -> pluralize(memberCount, "member")
        }
}

data class ProfileSettingRowUi(
    val setting: ProfileSetting,
    val label: String,
    val supporting: String,
    val valueLabel: String? = null,
    val badge: String? = null,
    val accentLeading: Boolean = false,
    val enabled: Boolean = true,
)

data class ProfileSettingGroupUi(
    val title: String,
    val rows: List<ProfileSettingRowUi>,
)

data class ProfileScreenState(
    val identity: ProfileIdentityUi,
    val servers: List<ProfileServerUi> = emptyList(),
    val activeServerId: String = "",
    val settingGroups: List<ProfileSettingGroupUi> = emptyList(),
    val appVersion: String = "",
    val loading: Boolean = false,
    val error: String? = null,
) {
    val activeServer: ProfileServerUi?
        get() = servers.firstOrNull { it.id == activeServerId } ?: servers.firstOrNull()

    val hasMultipleServers: Boolean get() = servers.size > 1
}

enum class ProfilePhotoAction {
    CHOOSE_FROM_LIBRARY,
    TAKE_PHOTO,
    REMOVE_PHOTO,
}

data class ProfileCallbacks(
    val onCopyId: () -> Unit = {},
    val onShareQr: () -> Unit = {},
    val onEditName: (String) -> Unit = {},
    val onEditPhoto: (ProfilePhotoAction) -> Unit = {},
    val onOpenServer: (String) -> Unit = {},
    val onOpenSetting: (ProfileSetting) -> Unit = {},
    val onOpenAppearance: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onSignOut: () -> Unit = {},
)

/** Search is a first-class screen in milestone 2, not a chat-local filter. */
enum class SearchScope(val label: String) {
    ALL("All"),
    PEOPLE("People"),
    MESSAGES("Messages"),
    FILES("Files"),
}

enum class SearchStatus {
    IDLE,
    LOADING,
    RESULTS,
    EMPTY,
    ERROR,
}

enum class SearchFileKind {
    IMAGE,
    DOCUMENT,
    AUDIO,
    VIDEO,
    ARCHIVE,
    OTHER,
}

data class SearchPersonUi(
    val id: String,
    val displayName: String,
    val initials: String,
    val synaId: String,
    val presence: Presence = Presence.UNKNOWN,
    val sharedServerLabel: String = "",
    val verified: Boolean = false,
    val avatarPath: String? = null,
) {
    val handle: String
        get() {
            val bare = synaId.removePrefix("syna:")
            return if (bare.length <= 16) "syna:$bare" else "syna:${bare.take(6)}…${bare.takeLast(4)}"
        }
}

data class SearchMessageUi(
    val id: String,
    val chatId: String,
    val chatTitle: String,
    val initials: String,
    val snippet: String,
    val timeLabel: String,
    val outgoing: Boolean = false,
    val group: Boolean = false,
    val senderName: String? = null,
)

data class SearchFileUi(
    val id: String,
    val chatId: String,
    val name: String,
    val chatTitle: String,
    val meta: String,
    val timeLabel: String,
    val kind: SearchFileKind = SearchFileKind.DOCUMENT,
)

data class SearchSectionUi(
    val scope: SearchScope,
    val title: String,
    val count: Int,
)

data class SearchScreenState(
    val serverName: String,
    val query: String = "",
    val scope: SearchScope = SearchScope.ALL,
    val status: SearchStatus = SearchStatus.IDLE,
    val people: List<SearchPersonUi> = emptyList(),
    val messages: List<SearchMessageUi> = emptyList(),
    val files: List<SearchFileUi> = emptyList(),
    val recentQueries: List<String> = emptyList(),
    val error: String? = null,
    /** Active server's cached photo, or blank when none. */
    val avatarPath: String = "",
) {
    val resultCount: Int
        get() = people.size + messages.size + files.size

    val isQueryActive: Boolean get() = query.isNotBlank()

    fun sections(): List<SearchSectionUi> = buildList {
        if (scope == SearchScope.ALL || scope == SearchScope.PEOPLE) {
            if (people.isNotEmpty()) add(SearchSectionUi(SearchScope.PEOPLE, "People", people.size))
        }
        if (scope == SearchScope.ALL || scope == SearchScope.MESSAGES) {
            if (messages.isNotEmpty()) add(SearchSectionUi(SearchScope.MESSAGES, "Messages", messages.size))
        }
        if (scope == SearchScope.ALL || scope == SearchScope.FILES) {
            if (files.isNotEmpty()) add(SearchSectionUi(SearchScope.FILES, "Files", files.size))
        }
    }

    fun selectedSectionEmpty(): Boolean = when (scope) {
        SearchScope.ALL -> resultCount == 0
        SearchScope.PEOPLE -> people.isEmpty()
        SearchScope.MESSAGES -> messages.isEmpty()
        SearchScope.FILES -> files.isEmpty()
    }

    fun visibleCount(): Int = when (scope) {
        SearchScope.ALL -> resultCount
        SearchScope.PEOPLE -> people.size
        SearchScope.MESSAGES -> messages.size
        SearchScope.FILES -> files.size
    }

    val emptyMessage: String
        get() = when (scope) {
            SearchScope.PEOPLE -> "No people match “$query” on this server."
            SearchScope.MESSAGES -> "No messages contain “$query”."
            SearchScope.FILES -> "No files match “$query”."
            SearchScope.ALL -> "Nothing on this server matches “$query”."
        }
}

data class SearchCallbacks(
    val onQueryChange: (String) -> Unit = {},
    val onScopeChange: (SearchScope) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpenPerson: (String) -> Unit = {},
    val onOpenMessage: (String) -> Unit = {},
    val onOpenFile: (String) -> Unit = {},
    val onRecentClick: (String) -> Unit = {},
    val onClearRecent: () -> Unit = {},
    val onClose: () -> Unit = {},
)

/**
 * Appearance is a state object even while the theme itself lives above the
 * screen. That keeps the picker previewable and lets milestone 4 persist every
 * change through one callback instead of screen-local switches.
 */
data class AppearanceScreenState(
    val appearance: SynaAppearance = SynaAppearance.default,
    val accent: SynaAccent = SynaAccent.default,
    val interfaceScale: Float = 0.9f,
    val reducedMotion: Boolean = false,
    val systemReducedMotion: Boolean = false,
    val appliedNotice: String? = null,
) {
    val motionFrozen: Boolean get() = reducedMotion || systemReducedMotion
    val accentFlows: Boolean get() = accent.flows && !motionFrozen
}

data class AppearanceCallbacks(
    val onAppearanceChange: (SynaAppearance) -> Unit = {},
    val onAccentChange: (SynaAccent) -> Unit = {},
    val onInterfaceScaleChange: (Float) -> Unit = {},
    val onReducedMotionChange: (Boolean) -> Unit = {},
    val onReset: () -> Unit = {},
    val onDone: () -> Unit = {},
)

/**
 * Navigation and child callbacks for the home shell. The child state objects
 * stay separate so the shell does not become a god state.
 */
data class HomeShellCallbacks(
    val onDestinationChange: (HomeDestination) -> Unit = {},
    val onOpenSearch: () -> Unit = {},
    val onCloseSearch: () -> Unit = {},
    val onOpenAppearance: () -> Unit = {},
    val onCloseAppearance: () -> Unit = {},
    val chats: ChatsCallbacks = ChatsCallbacks(),
    val contacts: ContactsCallbacks = ContactsCallbacks(),
    val profile: ProfileCallbacks = ProfileCallbacks(),
    val search: SearchCallbacks = SearchCallbacks(),
    val appearance: AppearanceCallbacks = AppearanceCallbacks(),
)
