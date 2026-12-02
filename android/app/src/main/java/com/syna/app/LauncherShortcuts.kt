package com.syna.app

import com.syna.app.data.UiSnapshot
import com.syna.app.data.displayNameFor
import com.syna.app.data.groupFor
import com.syna.app.data.isHex32
import com.syna.app.data.lastMessageFor
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Intent contract shared by the launcher shortcuts and [MainActivity].
 *
 * The chat action is only accepted together with two 32-hex ids. Static
 * fallback shortcuts use the tab action, which cannot open a conversation.
 */
object ShortcutContract {
    const val ACTION_OPEN_CHAT = "com.syna.app.OPEN_CHAT"
    const val ACTION_OPEN_TAB = "com.syna.app.OPEN_TAB"

    const val EXTRA_SERVER_ID = "serverIdHex"
    const val EXTRA_PEER_ID = "peerIdHex"
    const val EXTRA_TAB = "tab"

    const val TAB_CHATS = "chats"
    const val TAB_CONTACTS = "contacts"
}

/** The launcher shows at most four recent conversations. */
const val MAX_DYNAMIC_SHORTCUTS = 4

/** Upper bound for one launcher label, in Unicode scalar values. */
const val MAX_SHORTCUT_LABEL_SCALARS = 40

/** Shown when a conversation has no usable display name. */
const val DEFAULT_SHORTCUT_LABEL = "Syna chat"

/** One recent conversation offered as a dynamic launcher shortcut. */
data class ShortcutConversation(
    val serverIdHex: String,
    val peerIdHex: String,
    val label: String,
    val isGroup: Boolean,
    val lastMessageAt: Long,
) {
    /** Stable across app restarts; derived from the server and peer ids. */
    val shortcutId: String get() = shortcutIdFor(serverIdHex, peerIdHex)
}

/** Static fallback shortcuts and the home tab each one opens. */
enum class ShortcutTab(val tabIndex: Int, val extraValue: String) {
    CHATS(0, ShortcutContract.TAB_CHATS),
    CONTACTS(1, ShortcutContract.TAB_CONTACTS),
    ;

    companion object {
        fun fromExtra(value: String?): ShortcutTab? {
            val normalized = value?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.extraValue == normalized }
        }
    }
}

/**
 * Process-local bridge for the static tab shortcuts. Chat shortcuts use
 * [SynaNavigation] so notification deep links and launcher shortcuts share the
 * same server-switch path.
 */
object LauncherShortcutNavigation {
    val openTab = MutableStateFlow<ShortcutTab?>(null)

    fun request(tab: ShortcutTab) {
        openTab.value = tab
    }

    fun consume(): ShortcutTab? {
        val value = openTab.value
        openTab.value = null
        return value
    }
}

/**
 * Selects up to [limit] recent conversations for the active server.
 *
 * Only visible contacts and joined groups with an unexpired message qualify.
 * Hidden contacts, left groups, archived conversations, and ids that are not
 * 32-hex are skipped so a shortcut cannot reveal a conversation the Chats list
 * does not show. Results are newest-message first.
 */
fun recentShortcutConversations(
    snapshot: UiSnapshot,
    now: Long = System.currentTimeMillis(),
    limit: Int = MAX_DYNAMIC_SHORTCUTS,
): List<ShortcutConversation> {
    if (limit <= 0) return emptyList()
    val state = snapshot.state
    val serverId = normalizeShortcutId(state.serverIdHex) ?: return emptyList()
    val archived = state.archivedPeerIds.mapNotNull(::normalizeShortcutId).toSet()

    val groupIds = LinkedHashSet<String>()
    for (group in state.groups) {
        val groupId = normalizeShortcutId(group.groupIdHex) ?: continue
        if (group.left || groupId in archived) continue
        groupIds += groupId
    }
    val contactIds = LinkedHashSet<String>()
    for (contact in state.contacts) {
        val contactId = normalizeShortcutId(contact.synaIdHex) ?: continue
        if (contact.hidden || contactId in archived) continue
        contactIds += contactId
    }

    return (contactIds + groupIds)
        .asSequence()
        .distinct()
        .mapNotNull { peerId ->
            val lastMessage = state.lastMessageFor(peerId, now) ?: return@mapNotNull null
            val group = state.groupFor(peerId)
            val rawLabel = if (group != null) {
                group.name
            } else {
                state.displayNameFor(peerId)
            }
            ShortcutConversation(
                serverIdHex = serverId,
                peerIdHex = peerId,
                label = sanitizeShortcutLabel(rawLabel),
                isGroup = group != null,
                lastMessageAt = lastMessage.timestamp,
            )
        }
        .sortedWith(
            compareByDescending<ShortcutConversation> { it.lastMessageAt }
                .thenBy { it.label.lowercase() }
                .thenBy { it.peerIdHex },
        )
        .take(limit)
        .toList()
}

/**
 * Builds a stable 32-hex shortcut id from the server and conversation ids.
 * SHA-256 keeps the id fixed even when a label, avatar, or message changes.
 */
fun shortcutIdFor(serverIdHex: String, peerIdHex: String): String {
    val material = serverIdHex.trim().lowercase() + "\u0000" + peerIdHex.trim().lowercase()
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(material.toByteArray(Charsets.UTF_8))
    val output = StringBuilder(32)
    for (index in 0 until 16) {
        val byte = digest[index].toInt() and 0xff
        output.append(HEX_DIGITS[byte ushr 4])
        output.append(HEX_DIGITS[byte and 0x0f])
    }
    return output.toString()
}

/**
 * Normalizes one untrusted id extra. Only a 32-character hex id is accepted;
 * everything else is dropped before it can reach the repository.
 */
fun normalizeShortcutId(value: String?): String? {
    val trimmed = value?.trim().orEmpty()
    return trimmed.takeIf(::isHex32)?.lowercase()
}

/** Result of a validated chat-shortcut intent. */
data class ShortcutOpenTarget(
    val serverIdHex: String,
    val peerIdHex: String,
)

/**
 * Parses a launcher chat intent. The action must be exactly
 * [ShortcutContract.ACTION_OPEN_CHAT]; both ids must be valid 32-hex values.
 */
fun parseShortcutOpenIntent(
    action: String?,
    serverIdHex: String?,
    peerIdHex: String?,
): ShortcutOpenTarget? {
    if (action != ShortcutContract.ACTION_OPEN_CHAT) return null
    val server = normalizeShortcutId(serverIdHex) ?: return null
    val peer = normalizeShortcutId(peerIdHex) ?: return null
    return ShortcutOpenTarget(serverIdHex = server, peerIdHex = peer)
}

/** Parses a static tab shortcut; other actions and unknown tabs are ignored. */
fun parseShortcutTabIntent(action: String?, tabExtra: String?): ShortcutTab? {
    if (action != ShortcutContract.ACTION_OPEN_TAB) return null
    return ShortcutTab.fromExtra(tabExtra)
}

/**
 * Makes one display name safe for a launcher label: controls, bidi overrides,
 * zero-width formatting, and unpaired surrogates become spaces, whitespace is
 * collapsed, and the result is bounded to [maxScalars] code points.
 */
fun sanitizeShortcutLabel(
    raw: String,
    maxScalars: Int = MAX_SHORTCUT_LABEL_SCALARS,
): String {
    val limit = maxScalars.coerceAtLeast(1)
    val cleaned = buildString(raw.length) {
        val points = raw.codePoints().iterator()
        while (points.hasNext()) {
            val point = points.next()
            if (isUnsafeShortcutCodePoint(point)) {
                append(' ')
            } else {
                appendCodePoint(point)
            }
        }
    }.replace(WHITESPACE, " ").trim()

    if (cleaned.isEmpty()) return DEFAULT_SHORTCUT_LABEL.takeCodePoints(limit)

    val total = cleaned.codePointCount(0, cleaned.length)
    if (total <= limit) return cleaned

    val output = StringBuilder(limit)
    val bodyLimit = (limit - 1).coerceAtLeast(0)
    var scalars = 0
    var index = 0
    while (index < cleaned.length && scalars < bodyLimit) {
        val point = cleaned.codePointAt(index)
        output.appendCodePoint(point)
        scalars += 1
        index += Character.charCount(point)
    }
    return output.toString().trimEnd() + "…"
}

private fun String.takeCodePoints(limit: Int): String {
    if (codePointCount(0, length) <= limit) return this
    val output = StringBuilder(limit)
    var scalars = 0
    var index = 0
    while (index < length && scalars < limit) {
        val point = codePointAt(index)
        output.appendCodePoint(point)
        scalars += 1
        index += Character.charCount(point)
    }
    return output.toString()
}

private fun isUnsafeShortcutCodePoint(point: Int): Boolean =
    Character.isISOControl(point) ||
        point in 0xD800..0xDFFF ||
        point == 0x061C ||
        point in 0x200B..0x200F ||
        point in 0x202A..0x202E ||
        point in 0x2060..0x2069 ||
        point == 0xFEFF

private val WHITESPACE = Regex("\\s+")
private const val HEX_DIGITS = "0123456789abcdef"
