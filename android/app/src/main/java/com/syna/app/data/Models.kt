package com.syna.app.data

import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable
enum class AccentTheme {
    /** Legacy stored value; displayed as the v6 Ember theme colour. */
    CORAL,
    /** Legacy stored value; displayed as the v6 Aurora theme colour. */
    TEAL,
    /** Legacy stored value; displayed as the v6 Aurora theme colour. */
    INDIGO,
    /** Legacy stored value; displayed as the v6 Ember theme colour. */
    AMBER,

    /** v6 default: full-spectrum flowing theme colour. */
    RAINBOW,

    /** v6 neutral light/dark theme colour. */
    MONO,
}

@Serializable
enum class Appearance {
    /** Legacy setting: follows the system's light/dark preference. */
    SYSTEM,

    /** v6 Deep Grey. */
    GRAPHITE,

    /** v6 Pure Black. */
    PURE_BLACK,

    /** v6 Pure Paper. */
    PAPER_WHITE,

    /** v6 custom nebula appearance. */
    NEBULA_ION,

    /** v6 custom warm nebula appearance. */
    NEBULA_EMBER,
}

@Serializable
enum class PatternStyle { NONE, DOTS, GRID, CONTOUR }

@Serializable
enum class ChatWallpaper { NONE, WARM, COOL, SAGE, MIDNIGHT }

@Serializable
enum class MessageStatus {
    /** The current network send is in flight. */
    SENDING,

    /**
     * The message is durably in the outbox after a retryable transport or
     * relay-availability failure. It will send when the connection returns.
     */
    QUEUED,

    SENT,
    FAILED,
    RECEIVED,
    SEEN,

    /**
     * An outgoing message that was removed from the durable outbox before it
     * reached the relay. The local bubble and any attachment stay as history,
     * but the message will never be sent. Encryptor/session state is kept
     * because rolling a ratchet back would reuse chain steps and nonces.
     */
    CANCELLED,
}

@Serializable
data class Settings(
    val accent: AccentTheme = AccentTheme.RAINBOW,
    val appearance: Appearance = Appearance.GRAPHITE,
    val uiScale: Float = 0.90f,
    /**
     * Set once the operator moves the interface-scale control. Old saves that
     * never had the flag and still carry the old 1.0 default are migrated once.
     */
    val uiScaleConfigured: Boolean = false,
    val pattern: PatternStyle = PatternStyle.DOTS,
    val wallpaper: ChatWallpaper = ChatWallpaper.NONE,
    val wallpaperPath: String = "",
    val readReceipts: Boolean = true,
    val typingIndicators: Boolean = true,
    val hideNotificationDetails: Boolean = false,
    /**
     * Whether the relay may keep a UnifiedPush wake endpoint for this identity.
     *
     * Off means the app removes the endpoint from the relay and relies on the
     * foreground connection only; the distributor then sees nothing. Default
     * on, and old saves without this field decode to `true`.
     */
    val pushNotificationsEnabled: Boolean = true,
    /** Require the device screen lock before showing app content again. */
    val appLockEnabled: Boolean = false,
    /** Grace period after leaving the app before it locks; 0 means immediately. */
    val appLockTimeoutMs: Long = 60_000,
    /**
     * Conversations pinned in the Chats list, qualified by server as
     * `"<serverIdHex>:<peerIdHex>"`. The list is global because settings are
     * shared by every server, while the key keeps each server's pins separate.
     */
    val pinnedConversationKeys: List<String> = emptyList(),
    /**
     * Device-only nicknames for 1:1 contacts, qualified by server as
     * `"<serverIdHex>:<peerIdHex>"`. Nicknames are local labels: they are
     * never sent to the relay and never feed into safety numbers.
     */
    val contactNicknames: Map<String, String> = emptyMap(),
)

/** Maximum number of conversations kept in [Settings.pinnedConversationKeys]. */
const val MAX_PINNED_CONVERSATIONS = 100

/** Maximum number of locally pinned messages kept per conversation. */
const val MAX_PINNED_MESSAGES_PER_CONVERSATION = 20

/** Sentinel in `mutedUntilByPeer` for a mute that lasts until the user turns it off. */
const val MUTE_UNTIL_ALWAYS: Long = Long.MAX_VALUE

/** One hour in milliseconds; the unit used by timed notification mutes. */
const val MUTE_HOUR_MS: Long = 60L * 60L * 1_000L

/** One week in milliseconds. */
const val MUTE_WEEK_MS: Long = 7L * 24L * MUTE_HOUR_MS

/** Duration choices accepted by the mute UI and repository, expressed in hours. */
const val MUTE_DURATION_ONE_HOUR: Int = 1
const val MUTE_DURATION_EIGHT_HOURS: Int = 8
const val MUTE_DURATION_ONE_WEEK: Int = 168
const val MUTE_DURATION_ALWAYS: Int = -1

/** Maximum contact-nickname length in Unicode scalar values. */
const val MAX_CONTACT_NICKNAME_SCALARS = 60

/** Maximum contact-nickname length in UTF-8 bytes. */
const val MAX_CONTACT_NICKNAME_BYTES = 160

/**
 * Builds the settings key for one pinned conversation. Pins are qualified by
 * the server so switching servers only shows that server's pinned chats.
 */
fun pinnedConversationKey(serverIdHex: String, peerIdHex: String): String =
    "$serverIdHex:$peerIdHex"

/** True when this settings object pins the conversation on the given server. */
fun Settings.isConversationPinned(serverIdHex: String, peerIdHex: String): Boolean =
    pinnedConversationKey(serverIdHex, peerIdHex) in pinnedConversationKeys

/**
 * Pins or unpins one conversation. Pinning appends the key, drops duplicates,
 * and keeps only the newest [MAX_PINNED_CONVERSATIONS] entries; unpinning
 * removes every copy of the key.
 */
fun Settings.togglePinnedConversation(serverIdHex: String, peerIdHex: String): Settings {
    val key = pinnedConversationKey(serverIdHex, peerIdHex)
    if (key in pinnedConversationKeys) {
        return copy(pinnedConversationKeys = pinnedConversationKeys.filterNot { it == key })
    }
    return copy(
        pinnedConversationKeys = (pinnedConversationKeys + key)
            .distinct()
            .takeLast(MAX_PINNED_CONVERSATIONS),
    )
}

/**
 * Builds the settings key for one local contact nickname. The server id keeps
 * the same peer id on different servers from sharing a nickname.
 */
fun contactNicknameKey(serverIdHex: String, peerIdHex: String): String =
    "$serverIdHex:$peerIdHex"

/** Returns the local nickname for a 1:1 contact on [serverIdHex], if any. */
fun Settings.nicknameFor(serverIdHex: String, peerIdHex: String): String? =
    contactNicknames[contactNicknameKey(serverIdHex, peerIdHex)]
        ?.takeIf { it.isNotBlank() }

/**
 * Sets or clears a local contact nickname.
 *
 * Surrounding whitespace is trimmed. A blank nickname clears the entry.
 * Otherwise the value must contain at most [MAX_CONTACT_NICKNAME_SCALARS]
 * Unicode scalars and [MAX_CONTACT_NICKNAME_BYTES] UTF-8 bytes, with no control
 * characters or bidi overrides. Invalid input returns a failure with a clear
 * message and leaves the settings untouched, so a partial value is never
 * persisted.
 */
fun Settings.withContactNickname(
    serverIdHex: String,
    peerIdHex: String,
    nickname: String,
): Result<Settings> {
    val key = contactNicknameKey(serverIdHex, peerIdHex)
    val trimmed = nickname.trim()
    if (trimmed.isEmpty()) {
        return Result.success(
            if (key in contactNicknames) {
                copy(contactNicknames = contactNicknames - key)
            } else {
                this
            },
        )
    }
    contactNicknameError(trimmed)?.let { message ->
        return Result.failure(IllegalArgumentException(message))
    }
    if (contactNicknames[key] == trimmed) return Result.success(this)
    return Result.success(
        copy(contactNicknames = contactNicknames + (key to trimmed)),
    )
}

/** Returns a user-facing validation error, or null for a usable nickname. */
private fun contactNicknameError(nickname: String): String? {
    var scalars = 0
    var bytes = 0
    var index = 0
    while (index < nickname.length) {
        val point = nickname.codePointAt(index)
        if (point in 0xD800..0xDFFF) return "Nickname contains invalid Unicode."
        if (Character.isISOControl(point)) {
            return "Nickname can't include control characters."
        }
        if (isBidiFormatting(point)) {
            return "Nickname can't include direction formatting characters."
        }
        scalars += 1
        bytes += utf8Length(point)
        if (scalars > MAX_CONTACT_NICKNAME_SCALARS) {
            return "Nickname must be $MAX_CONTACT_NICKNAME_SCALARS characters or fewer."
        }
        if (bytes > MAX_CONTACT_NICKNAME_BYTES) {
            return "Nickname must be $MAX_CONTACT_NICKNAME_BYTES bytes or fewer."
        }
        index += Character.charCount(point)
    }
    return null
}

@Serializable
data class StoredIdentity(
    val signingSeed: String,
    val dhSecret: String,
    val identityDoc: String,
    /**
     * Composite v2 identity document stored alongside [identityDoc].
     *
     * Empty for stores written before PQ-04 and for a client that never
     * negotiated the capability. It is never published on the v1 wire path.
     */
    val identityDocV2: String = "",
    val displayName: String = "",
    val avatarId: String = "",
    val avatarHash: String = "",
    val avatarPath: String = "",
    val profileVersion: Long = 0,
    val hidden: Boolean = false,
)

@Serializable
data class StoredPqOneTimePrekey(
    /** `PQ_ONE_TIME_PREKEY_ID_FLAG | counter`. */
    val id: Long,
    /** 64-byte ML-KEM-768 decapsulation seed, base64url. */
    val secret: String,
    /** Canonical public record for the additive upload batch, base64url. */
    val public: String = "",
)

@Serializable
data class StoredPrekeys(
    val bundle: String,
    val signedPrekeyId: Long,
    val signedPrekeySecret: String,
    val oneTimePrekeyId: Long? = null,
    val oneTimePrekeySecret: String? = null,
    /**
     * Canonical public `OneTimePreKey` CBOR for [oneTimePrekeyId], base64url.
     *
     * The relay pools one-time prekeys; a later bundle can name a key this
     * device uploaded earlier, so the exact public record is kept with the
     * secret and handed to the accept path instead of re-fetching.
     */
    val oneTimePrekeyPublic: String = "",
    val createdAt: Long = 0,
    val expiresAt: Long = 0,
    /**
     * Canonical v2 (PQXDH) bundle for upload. Empty until the relay
     * advertises `pqxdh`; a relay that never does keeps the v1 path.
     */
    val bundleV2: String = "",
    /** Signed ML-KEM-768 prekey id (bit 31 clear). */
    val pqSignedPrekeyId: Long = 0,
    /** 64-byte ML-KEM-768 seed for [pqSignedPrekeyId], base64url. */
    val pqSignedPrekeySecret: String = "",
    /**
     * True after the full [pqOneTimePrekeys] batch was uploaded with this
     * bundle. Admission carries only the inline PQ-OPK, so the batch is sent
     * by a follow-up prekey update; an interrupted upload stays false and is
     * retried with the same ids.
     */
    val pqBatchUploaded: Boolean = false,
    /**
     * Unused PQ one-time prekey seeds still available to accept an initiation.
     *
     * The relay pools PQ-OPKs and serves at most one per fetched bundle, so the
     * id must be looked up here before an init can be accepted. The list is
     * pruned as initiations consume keys and refilled below the relay's
     * replenishment threshold.
     */
    val pqOneTimePrekeys: List<StoredPqOneTimePrekey> = emptyList(),
)

@Serializable
data class Contact(
    val synaIdHex: String,
    val synaIdHuman: String,
    val displayName: String,
    val addedAt: Long = 0,
    val signingPublic: String = "",
    val verified: Boolean = false,
    val avatarId: String = "",
    val avatarHash: String = "",
    val avatarPath: String = "",
    val profileVersion: Long = 0,
    val hidden: Boolean = false,
    /**
     * Sticky PQ-04 upgrade marker: true after this peer showed a composite v2
     * document or prekey bundle. A later v1 artifact is then a downgrade.
     */
    val pqSignatures: Boolean = false,
    val keyChangedAt: Long = 0,
    /**
     * Exact identity document bytes last accepted for this contact, base64url.
     * The per-contact pin (PRO-06) advances only through a legitimate profile
     * or PQ upgrade; an attack leaves this unchanged and sets [pinWarning].
     */
    val pinnedIdentityDocument: String = "",
    /** A fetched document that failed the pin check and awaits user review. */
    val pinPendingDocument: String = "",
    /** Pin outcome (`identity_changed`, `rollback`, ...) when send is blocked. */
    val pinWarning: String = "",
)

@Serializable
data class GroupMemberRecord(
    val synaIdHex: String,
    val role: String,
    val joinedAt: Long = 0,
)

@Serializable
data class StoredGroup(
    val groupIdHex: String,
    val name: String,
    val epoch: Long,
    val revision: Long,
    val membershipHashHex: String,
    val ownerIdHex: String,
    val members: List<GroupMemberRecord>,
    val state: String,
    val updatedAt: Long = 0,
    val avatarId: String = "",
    val avatarHash: String = "",
    val avatarPath: String = "",
    val left: Boolean = false,
    val mlsEnabled: Boolean = false,
    val mlsEpoch: Long = 0,
    val mlsLastSeq: Long = 0,
    val mlsChecked: Boolean = false,
    /**
     * The relay advertised a `latest_event_hash` that does not match the event
     * it served (MET-01). Treat the group as forked: sending is paused and
     * history is preserved until the operator resolves it. Cleared only by a
     * later sync that agrees.
     */
    val consistencyDiverged: Boolean = false,
    /**
     * Peer that reported the current fork with a verified signed checkpoint,
     * or blank when only the relay's own advertised hash mismatched. Surfaced
     * in the warning so the user knows which safety number to compare.
     */
    val consistencyPeerIdHex: String = "",
    /**
     * Hash of the latest signed membership event this client verified for the
     * group. It is the local half of the MET-01 checkpoint exchanged with
     * peers; blank until the first verified group state sync.
     */
    val latestEventHashHex: String = "",
    /** Event hash of the last peer checkpoint this client sent. */
    val lastPeerCheckpointSentHashHex: String = "",
    /** Wall-clock time of the last peer checkpoint attempt, for rate limiting. */
    val lastPeerCheckpointSentAt: Long = 0,
) {
    /** True when [synaIdHex] is in the current signed member list. */
    fun hasMember(synaIdHex: String): Boolean =
        members.any { it.synaIdHex.equals(synaIdHex, ignoreCase = true) }

    /**
     * True for the terminal zero-member state produced when a sole owner
     * leaves. There is no owner and no member left, so the conversation is
     * read-only history and can never receive or send another message.
     *
     * A group where this identity was removed by someone else also has no
     * local members but still names the remote owner; [isEnded] stays false
     * there so the UI does not claim the group itself ended.
     */
    val isEnded: Boolean get() = members.isEmpty() && ownerIdHex.isBlank()

    /** True when no new message or membership change may be sent. */
    val isReadOnly: Boolean get() = left || isEnded || consistencyDiverged
}

/**
 * Pure policy helpers for transferring ownership of a signed 1:1/MLS group.
 *
 * This is separate from [OwnerTransferPolicy], which governs the relay/server
 * owner role. Group ownership changes the signed membership mirror only; it
 * does not change the MLS epoch, group keys, or the server owner.
 */
object GroupOwnerTransferPolicy {
    /** Typed confirmation required before an irreversible group transfer. */
    const val CONFIRMATION = "TRANSFER"

    /** Role of the outgoing owner in the successor membership state. */
    const val ROLE_AFTER_TRANSFER = "admin"

    /**
     * Members that may receive ownership: everyone except the local identity,
     * sorted by Syna ID and de-duplicated defensively against old state.
     */
    fun eligibleMembers(
        members: List<GroupMemberRecord>,
        selfIdHex: String,
    ): List<GroupMemberRecord> =
        members
            .asSequence()
            .filter { !it.synaIdHex.equals(selfIdHex, ignoreCase = true) }
            .distinctBy { it.synaIdHex.lowercase() }
            .sortedBy { it.synaIdHex.lowercase() }
            .toList()

    /** Returns a user-facing error for [target], or null when it may receive ownership. */
    fun validateTarget(
        target: String,
        selfIdHex: String,
        memberIds: Set<String>,
    ): String? {
        val normalized = target.trim().lowercase()
        if (normalized.length != 32 || normalized.any { it !in "0123456789abcdef" }) {
            return "Enter a valid Syna ID."
        }
        if (normalized == selfIdHex.trim().lowercase()) {
            return "You cannot transfer ownership to yourself."
        }
        if (memberIds.none { it.equals(normalized, ignoreCase = true) }) {
            return "Choose a current group member."
        }
        return null
    }

    /** True only for the exact typed confirmation word. */
    fun isConfirmed(input: String): Boolean = input.trim() == CONFIRMATION
}

/**
 * Pure delegation policy for a signed group membership.
 *
 * Mirrors the Rust rules: the owner may manage everything; an admin may add
 * and remove ordinary members, rename the group, and change its photo, but
 * cannot touch admins or the owner, change roles, or transfer ownership.
 * Ordinary members can only manage themselves by leaving.
 */
object GroupPermissions {
    const val OWNER = "owner"
    const val ADMIN = "admin"
    const val MEMBER = "member"

    /** Normalizes a signed role string to one of the three policy values. */
    fun normalizeRole(role: String): String = when (role.trim().lowercase()) {
        OWNER -> OWNER
        ADMIN -> ADMIN
        else -> MEMBER
    }

    /** Returns the local identity's role in [members], or null when absent. */
    fun roleOf(members: List<GroupMemberRecord>, selfIdHex: String): String? =
        members.firstOrNull { it.synaIdHex.equals(selfIdHex.trim(), ignoreCase = true) }
            ?.role
            ?.let(::normalizeRole)

    /** True for owner or admin. */
    fun canManage(role: String?): Boolean =
        role?.let(::normalizeRole) == OWNER || role?.let(::normalizeRole) == ADMIN

    /** Owner or admin may add an ordinary member. */
    fun canAddMember(role: String?): Boolean = canManage(role)

    /** Owner may remove admins and members; an admin only ordinary members. */
    fun canRemoveMember(actorRole: String?, targetRole: String?): Boolean =
        when (normalizeRole(actorRole.orEmpty())) {
            OWNER -> normalizeRole(targetRole.orEmpty()) != OWNER
            ADMIN -> normalizeRole(targetRole.orEmpty()) == MEMBER
            else -> false
        }

    /** Rename policy: owner or admin. */
    fun canRename(role: String?): Boolean = canManage(role)

    /** Group-photo policy: owner or admin. */
    fun canChangeAvatar(role: String?): Boolean = canManage(role)

    /** Role changes (promote/demote) are owner-only. */
    fun canChangeRoles(role: String?): Boolean = normalizeRole(role.orEmpty()) == OWNER

    /** Ownership transfer is owner-only. */
    fun canTransferOwnership(role: String?): Boolean = normalizeRole(role.orEmpty()) == OWNER

    /** Owner or admin may manage invite links and join requests. */
    fun canManageInvites(role: String?): Boolean = canManage(role)

    /** MLS commit/welcome policy: owner or admin. */
    fun canCommit(role: String?): Boolean = canManage(role)

    /** True when an owner may promote this target (current ordinary member). */
    fun canPromote(actorRole: String?, targetRole: String?): Boolean =
        normalizeRole(actorRole.orEmpty()) == OWNER &&
            normalizeRole(targetRole.orEmpty()) == MEMBER

    /** True when an owner may demote this target (current admin). */
    fun canDemote(actorRole: String?, targetRole: String?): Boolean =
        normalizeRole(actorRole.orEmpty()) == OWNER &&
            normalizeRole(targetRole.orEmpty()) == ADMIN

    /** Members an owner may promote, excluding self and the owner. */
    fun promotableMembers(
        members: List<GroupMemberRecord>,
        selfIdHex: String,
    ): List<GroupMemberRecord> = roleTargets(members, selfIdHex) {
        canPromote(OWNER, it.role)
    }

    /** Members an owner may demote, excluding self and the owner. */
    fun demotableMembers(
        members: List<GroupMemberRecord>,
        selfIdHex: String,
    ): List<GroupMemberRecord> = roleTargets(members, selfIdHex) {
        canDemote(OWNER, it.role)
    }

    /**
     * Members whose removal is allowed for [actorRole], excluding the owner,
     * the local identity, duplicated ids, and unknown roles.
     */
    fun removableMembers(
        members: List<GroupMemberRecord>,
        selfIdHex: String,
        actorRole: String?,
    ): List<GroupMemberRecord> = roleTargets(members, selfIdHex) {
        canRemoveMember(actorRole, it.role)
    }

    /** Human label for a membership role. */
    fun roleLabel(role: String?): String = when (normalizeRole(role.orEmpty())) {
        OWNER -> "Owner"
        ADMIN -> "Admin"
        else -> "Member"
    }

    private fun roleTargets(
        members: List<GroupMemberRecord>,
        selfIdHex: String,
        predicate: (GroupMemberRecord) -> Boolean,
    ): List<GroupMemberRecord> =
        members
            .asSequence()
            .filter { !it.synaIdHex.equals(selfIdHex.trim(), ignoreCase = true) }
            .filter { normalizeRole(it.role) != OWNER }
            .distinctBy { it.synaIdHex.lowercase() }
            .filter(predicate)
            .sortedBy { it.synaIdHex.lowercase() }
            .toList()
}

@Serializable
data class MessageAttachment(
    val blobId: String,
    val key: String,
    val noncePrefix: String,
    val plaintextSize: Long,
    val ciphertextSize: Long,
    val sha256: String,
    val mime: String,
    val fileName: String? = null,
    val durationMs: Long? = null,
    /** Absolute path to the encrypted local copy. UI resolves plaintext by [blobId]. */
    val localPath: String? = null,
    val downloadState: String = "pending",
    /**
     * Transfer completion percentage (0..100) for an in-flight download, or -1
     * when no transfer is running. Never advanced without real bytes moving.
     */
    val progress: Int = -1,
)

@Serializable
data class ChatMessage(
    val id: String,
    val peerIdHex: String,
    val outgoing: Boolean,
    val text: String,
    val timestamp: Long,
    val status: MessageStatus,
    val read: Boolean = false,
    val protocolId: String? = null,
    val receiptSent: Boolean = false,
    val kind: String = "text",
    val attachment: MessageAttachment? = null,
    val groupIdHex: String? = null,
    val senderIdHex: String? = null,
    val expiresAt: Long = 0,
    val burnAfterReadMs: Long = 0,
    val replyToSenderIdHex: String? = null,
    val replyToPreview: String? = null,
    /** Server sequence for an MLS group message, once known. */
    val serverSeq: Long? = null,
    /** Local time this message's text was last edited, or null if never edited. */
    val editedAt: Long? = null,
)

/** One sender's reaction to one message. */
@Serializable
data class MessageReaction(
    val senderIdHex: String,
    val emoji: String,
)

/** Aggregated reaction chip shown under a message bubble. */
data class ReactionChip(
    val emoji: String,
    val count: Int,
    val selfReacted: Boolean,
)

/** Maximum reaction target-reference length in UTF-8 bytes. */
const val MAX_REACTION_TARGET_BYTES = 96

/** Maximum reaction emoji length in UTF-8 bytes. */
const val MAX_REACTION_EMOJI_BYTES = 16

/** Maximum number of queued reaction control messages per server. */
const val MAX_PENDING_REACTIONS = 100

/** Maximum replacement-text length in Unicode scalar values; matches messages. */
const val MAX_EDIT_TEXT_SCALARS = 8_000

/** Maximum replacement-text length in UTF-8 bytes; matches messages. */
const val MAX_EDIT_TEXT_BYTES = 16_000

/** Maximum number of queued edit control messages per server. */
const val MAX_PENDING_EDITS = 100

/** Marker shown next to a message whose text was edited. */
const val EDITED_MARKER = "edited"

/** Allow-listed reaction emoji, in display order. */
val REACTION_EMOJIS: List<String> = listOf("❤️", "👍", "😂", "😮", "😢", "🎉")

/**
 * Stable message reference used as a reaction target.
 *
 * 1:1 messages use the shared 32-hex `protocolId`. MLS group messages use
 * `mls:<groupIdHex>:<seq>`, taken from the server sequence once the send result
 * is known. Group messages that have not been sent yet have no stable reference
 * and therefore cannot be reacted to.
 */
fun ChatMessage.reactionTargetRef(): String? {
    val group = groupIdHex
    if (group != null) {
        val normalizedGroup = group.lowercase()
        val seq = serverSeq
        if (seq != null && seq > 0) return "mls:$normalizedGroup:$seq"
        val prefix = "mls:$normalizedGroup:"
        val idValue = id.lowercase()
        if (!idValue.startsWith(prefix)) return null
        val parsed = idValue.removePrefix(prefix).toLongOrNull() ?: return null
        return if (parsed > 0) idValue else null
    }
    val candidate = protocolId ?: id.takeIf { isHex32(it) }
    return candidate?.lowercase()?.takeIf { isHex32(it) }
}

/** Builds the stable reaction target for an MLS group message sequence. */
fun groupReactionTargetRef(groupIdHex: String, seq: Long?): String? =
    seq?.takeIf { it > 0 }?.let { "mls:${groupIdHex.lowercase()}:$it" }

/** True for a 32-character lowercase-or-uppercase hexadecimal identifier. */
fun isHex32(value: String): Boolean =
    value.length == 32 && value.all {
        it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
    }

/** Validates the protocol bounds of a reaction target reference. */
fun isValidReactionTarget(target: String): Boolean {
    val bytes = target.toByteArray(Charsets.UTF_8)
    return bytes.isNotEmpty() &&
        bytes.size <= MAX_REACTION_TARGET_BYTES &&
        bytes.all { it in 0x21..0x7e }
}

/** Validates a reaction emoji against the protocol allow-list. */
fun isValidReactionEmoji(emoji: String): Boolean =
    emoji in REACTION_EMOJIS && emoji.toByteArray(Charsets.UTF_8).size <= MAX_REACTION_EMOJI_BYTES

/** Validates replacement text against the normal message bounds and emptiness. */
fun isValidEditText(text: String): Boolean =
    text.isNotEmpty() &&
        text.codePointCount(0, text.length) <= MAX_EDIT_TEXT_SCALARS &&
        text.toByteArray(Charsets.UTF_8).size <= MAX_EDIT_TEXT_BYTES

/** Returns a user-facing edit validation error, or null for usable replacement text. */
fun editMessageTextError(text: String): String? = when {
    text.isBlank() -> "Write a message first."
    !isValidEditText(text) ->
        "Messages are limited to $MAX_EDIT_TEXT_SCALARS characters and $MAX_EDIT_TEXT_BYTES bytes."
    else -> null
}

/**
 * True when long-press should offer Edit for this message on this device: an
 * outgoing, unexpired text bubble with a stable target reference. Attachments,
 * voice notes, and messages without a protocol/sequence target are excluded.
 */
fun ChatMessage.isEditableOnThisDevice(now: Long = System.currentTimeMillis()): Boolean =
    outgoing &&
        status != MessageStatus.CANCELLED &&
        kind == "text" &&
        attachment == null &&
        text.isNotBlank() &&
        !isExpired(now) &&
        reactionTargetRef() != null

/** Text for the subtle edited marker, or null when the message was never edited. */
fun ChatMessage.editedMarker(): String? =
    if ((editedAt ?: 0) > 0) EDITED_MARKER else null

/**
 * Applies one sender's reaction toggle: the same emoji removes their reaction,
 * a different emoji replaces it, and a new emoji is appended. Each sender holds
 * at most one reaction per target.
 */
fun toggleReactionForSender(
    current: List<MessageReaction>,
    senderIdHex: String,
    emoji: String,
): List<MessageReaction> {
    if (!isValidReactionEmoji(emoji)) return current
    val sender = senderIdHex.trim().lowercase()
    if (sender.isEmpty()) return current
    val existing = current.firstOrNull { it.senderIdHex.equals(sender, ignoreCase = true) }
    return when {
        existing == null -> current + MessageReaction(sender, emoji)
        existing.emoji == emoji -> current.filterNot {
            it.senderIdHex.equals(sender, ignoreCase = true)
        }
        else -> current.map {
            if (it.senderIdHex.equals(sender, ignoreCase = true)) it.copy(emoji = emoji) else it
        }
    }
}

/**
 * Aggregates one target's reactions into ordered chips. Counts distinct senders
 * per emoji so corrupted duplicate entries cannot inflate a chip.
 */
fun reactionChipsFor(
    reactions: List<MessageReaction>,
    selfIdHex: String,
): List<ReactionChip> {
    val sendersByEmoji = LinkedHashMap<String, MutableList<String>>()
    for (reaction in reactions) {
        if (reaction.emoji !in REACTION_EMOJIS) continue
        val sender = reaction.senderIdHex.trim().lowercase()
        if (sender.isEmpty()) continue
        val senders = sendersByEmoji.getOrPut(reaction.emoji) { mutableListOf() }
        if (sender !in senders) senders += sender
    }
    return REACTION_EMOJIS.mapNotNull { emoji ->
        val senders = sendersByEmoji[emoji] ?: return@mapNotNull null
        ReactionChip(
            emoji = emoji,
            count = senders.size,
            selfReacted = senders.any { it.equals(selfIdHex, ignoreCase = true) },
        )
    }
}

/** Aggregated reaction chips for one stored message. */
fun PersistedState.reactionChipsFor(
    message: ChatMessage,
    selfIdHex: String,
): List<ReactionChip> {
    val target = message.reactionTargetRef() ?: return emptyList()
    return reactionChipsFor(reactionsByMessage[target].orEmpty(), selfIdHex)
}

/** Reaction state for one message target, or an empty list. */
fun PersistedState.reactionsFor(message: ChatMessage): List<MessageReaction> {
    val target = message.reactionTargetRef() ?: return emptyList()
    return reactionsByMessage[target].orEmpty()
}

/** A quote reference supplied when sending a text or attachment message. */
data class ReplyTo(
    val senderIdHex: String,
    val preview: String,
)

@Serializable
data class SessionRecord(
    val peerIdHex: String,
    val sessionIdHex: String,
    val state: String,
    val updatedAt: Long = 0,
    /** Envelope crypto suite: 1 classic, 2 PQXDH. */
    val suite: Int = 1,
)

/**
 * One already-encrypted envelope waiting to be acknowledged by the relay.
 *
 * The session state that produced [envelope] is persisted in the same
 * [PersistedState] write, before the envelope is sent. Retries must resend this
 * exact ciphertext instead of encrypting again; encrypting again after a crash
 * would reuse the ratchet chain step and therefore the AES-GCM nonce.
 */
@Serializable
data class PendingSend(
    val messageId: String,
    val chatIdHex: String,
    val recipientIdHex: String,
    val envelopeId: String,
    val envelope: String,
    val createdAt: Long = 0,
)

@Serializable
data class PendingMlsSend(
    val groupIdHex: String,
    val kind: String,
    val recipientIdHex: String? = null,
    val messageId: String,
    val ciphertext: String,
    val epoch: Long,
    val createdAt: Long = 0,
)

/**
 * One already-encrypted reaction control body waiting to reach the relay.
 *
 * Direct reactions store the ratchet envelope; group reactions store the MLS
 * ciphertext, epoch, and message ID. Both are retried with the exact same bytes
 * so a failed send never reuses a ratchet chain step or GCM nonce.
 */
@Serializable
data class PendingReaction(
    val id: String,
    val chatIdHex: String,
    val targetRef: String,
    val emoji: String,
    /** `direct` for the ratchet envelope, `mls` for an MLS application message. */
    val kind: String = "direct",
    val envelopeId: String = "",
    val envelope: String = "",
    val ciphertext: String = "",
    val epoch: Long = 0,
    val messageId: String = "",
    val createdAt: Long = 0,
)

/**
 * One already-encrypted edit control body waiting to reach the relay.
 *
 * Direct edits store the ratchet envelope; group edits store the MLS ciphertext,
 * epoch, and message ID. Retries resend these exact bytes so a failed send never
 * reuses a ratchet chain step or GCM nonce.
 */
@Serializable
data class PendingEdit(
    val id: String,
    val chatIdHex: String,
    val targetRef: String,
    val text: String,
    /** `direct` for the ratchet envelope, `mls` for an MLS application message. */
    val kind: String = "direct",
    val envelopeId: String = "",
    val envelope: String = "",
    val ciphertext: String = "",
    val epoch: Long = 0,
    val messageId: String = "",
    val createdAt: Long = 0,
)

/**
 * Durable state for an attachment upload that has not reached its message yet.
 *
 * The ciphertext staging file and local encrypted copy survive a failed chunk
 * PUT. A retry with the same source resumes at [nextChunk]; the relay chunk
 * endpoint is idempotent by the per-chunk SHA-256 header.
 */
@Serializable
data class PendingAttachmentUpload(
    val uploadId: String,
    /** Stable identity of the picked source (content URI or file path). */
    val sourceKey: String,
    /**
     * SHA-256 of the plaintext bytes that were staged from [sourceKey].
     *
     * A source URI can be reused with different content and the same size, so
     * resuming an upload must compare this digest with the current source.
     * Empty for rows written by older builds; those are never resumed.
     */
    val sourceContentSha256: String = "",
    /** Conversation key: the peer id, or `group:<groupId>`. */
    val chatKey: String,
    val peerIdHex: String,
    val groupIdHex: String? = null,
    val blobId: String,
    val uploadToken: String,
    val nextChunk: Int = 0,
    val plaintextSize: Long,
    val ciphertextSize: Long,
    val plaintextSha256: String,
    val ciphertextSha256: String,
    val key: String,
    val noncePrefix: String,
    val ciphertextPath: String,
    val localPath: String? = null,
    val mime: String,
    val fileName: String? = null,
    val kind: String = "file",
    val durationMs: Long? = null,
    /** `unknown` until the first chunk probe, then `chunk` or `legacy`. */
    val mode: String = "unknown",
    val createdAt: Long = 0,
    /**
     * Set once the relay confirmed completion. A completed blob must never be
     * cancelled by a stale upload token, and the UI may still retry the final
     * message/grant step without destroying the committed ciphertext.
     */
    val serverCommitted: Boolean = false,
)

@Serializable
data class PersistedServerState(
    val serverUrl: String = "",
    val mlsState: String = "",
    val serverName: String = "",
    val serverIdHex: String = "",
    val serverFingerprintHex: String = "",
    val tlsFingerprintHex: String = "",
    /** How [tlsFingerprintHex] was first trusted; see [TlsPinSource]. */
    val tlsPinSource: TlsPinSource = TlsPinSource.NONE,
    val serverRole: String = "",
    val serverProfileVersion: Long = 0,
    /**
     * Sticky PQ-04 upgrade marker for this relay: true after a dual-signed v2
     * hello or profile was accepted. A later v1 relay document is a downgrade.
     */
    val serverPqSignatures: Boolean = false,
    /**
     * Sticky PQ-02 upgrade marker for this relay: true after the relay
     * advertised `pqxdh` and this device published a v2 prekey bundle. A relay
     * that later stops advertising it must not silently downgrade the client.
     */
    val serverPqxdh: Boolean = false,
    /**
     * Sticky MET-13 upgrade marker for this relay: true after a v2 session was
     * established. A later relay document that stops offering
     * `header-confidentiality` is a visible downgrade, not a v1 default.
     */
    val serverHeaderConfidentiality: Boolean = false,
    val serverAvatarId: String = "",
    val serverAvatarHash: String = "",
    val serverAvatarPath: String = "",
    val token: String = "",
    val tokenExpiresAt: Long = 0,
    val prekeys: StoredPrekeys? = null,
    /**
     * Generated prekey material staged for upload. It stays here until the
     * relay accepts the signed update, so a crash or failed upload retries the
     * same SPK/OPK generation instead of creating a conflicting id.
     */
    val pendingPrekeys: StoredPrekeys? = null,
    val contacts: List<Contact> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val sessions: List<SessionRecord> = emptyList(),
    val pendingSends: List<PendingSend> = emptyList(),
    val pendingMlsSends: List<PendingMlsSend> = emptyList(),
    val pendingReactions: List<PendingReaction> = emptyList(),
    val reactionsByMessage: Map<String, List<MessageReaction>> = emptyMap(),
    val pendingEdits: List<PendingEdit> = emptyList(),
    /** In-flight attachment uploads, resumable per server. */
    val pendingAttachmentUploads: List<PendingAttachmentUpload> = emptyList(),
    val pendingProfilePeers: List<String> = emptyList(),
    val groups: List<StoredGroup> = emptyList(),
    /**
     * Owner IDs committed by out-of-band group invite links, used only until
     * the first signed group state is stored. Scoped to this server.
     */
    val trustedGroupOwnerIds: Map<String, String> = emptyMap(),
    /**
     * Verified membership events per group, oldest first and bounded by
     * [MAX_GROUP_SYSTEM_EVENTS_PER_GROUP]. Scoped to this server.
     */
    val groupEventsByGroup: Map<String, List<GroupSystemEvent>> = emptyMap(),
    val blockedPeerIds: List<String> = emptyList(),
    val mutedPeerIds: List<String> = emptyList(),
    /** Per-conversation mute deadlines; [MUTE_UNTIL_ALWAYS] means permanent. */
    val mutedUntilByPeer: Map<String, Long> = emptyMap(),
    val archivedPeerIds: List<String> = emptyList(),
    val disappearingByPeer: Map<String, Long> = emptyMap(),
    val burnAfterReadByPeer: Map<String, Long> = emptyMap(),
    /** Unsent composer text per conversation, scoped to this server. */
    val draftsByPeer: Map<String, String> = emptyMap(),
    /**
     * Locally pinned message ids per conversation, scoped to this server.
     *
     * The list is newest-pinned first and holds at most
     * [MAX_PINNED_MESSAGES_PER_CONVERSATION] ids. Pins never leave the device:
     * they are not part of any relay request and other members cannot see them.
     */
    val pinnedMessageIdsByConversation: Map<String, List<String>> = emptyMap(),
    val lastProcessedSeq: Long = 0,
    val lastAckedSeq: Long = 0,
    val nextPrekeyId: Long = 1,
    /**
     * Counter for PQ one-time prekey ids. The wire id is
     * `PQ_ONE_TIME_PREKEY_ID_FLAG | nextPqPrekeyId`, so the two id spaces stay
     * disjoint. Advanced before the upload, like [nextPrekeyId].
     */
    val nextPqPrekeyId: Long = 1,
    val profileSyncPending: Boolean = false,
    val backgroundSync: Boolean = false,
    /**
     * True after a reviewed address change until the person acknowledges that
     * setup and group invite links created before the move still point at the
     * old address. Invite links are never revoked automatically.
     */
    val inviteLinksMayBeStale: Boolean = false,
)

data class ServerSummary(
    val id: String,
    val name: String,
    val url: String,
    val role: String,
    val active: Boolean,
    val backgroundSync: Boolean,
    val unread: Int,
    /** Absolute path to the locally cached server photo, or blank when none. */
    val avatarPath: String = "",
)

/** Verified public contact facts shown before a contact is added. */
data class ContactPreview(
    val synaIdHex: String,
    val synaIdHuman: String,
    val displayName: String,
    val avatarPath: String,
    val signingPublic: String,
    val profileVersion: Long,
    val alreadyContact: Boolean,
)

/** Verified public server facts shown before an admission is committed. */
data class ServerJoinPreview(
    val serverUrl: String,
    val serverIdHex: String,
    val serverFingerprintHex: String,
    val tlsFingerprintHex: String,
    val name: String,
    val claimed: Boolean,
    val setupRequired: Boolean,
)

data class CreatedInvite(
    val inviteId: String,
    val code: String,
    val link: String,
    val expiresAt: Long,
    val maxUses: Int,
)

data class InviteSummary(
    val inviteId: String,
    val createdAt: Long,
    val expiresAt: Long,
    val maxUses: Int,
    val uses: Int,
    val status: String,
)

data class CreatedGroupInvite(
    val inviteId: String,
    val code: String,
    val link: String,
    val expiresAt: Long,
    val maxUses: Int,
    val createdAt: Long = 0,
)

data class GroupInviteSummary(
    val inviteId: String,
    val createdAt: Long,
    val expiresAt: Long,
    val maxUses: Int,
    val uses: Int,
    val status: String,
)

data class GroupJoinRequest(
    val requestId: String,
    val groupIdHex: String,
    val synaIdHex: String,
    val inviteId: String,
    val createdAt: Long,
    val status: String,
    val decidedBy: String? = null,
    val decidedAt: Long? = null,
)

/** The group preview returned once a group invite becomes a pending request. */
data class GroupInviteRedemption(
    val groupIdHex: String,
    val name: String,
    val ownerIdHex: String,
    val requestId: String,
    val status: String,
)

data class BannedUser(
    val synaIdHex: String,
    val bannedBy: String,
    val createdAt: Long,
    val reason: String?,
)

data class ServerMemberSummary(
    val synaIdHex: String,
    val role: String,
    val createdAt: Long,
    val displayName: String,
    val avatarIdHex: String = "",
    val avatarHashHex: String = "",
)

@Serializable
data class PersistedState(
    val version: Int = 2,
    val identity: StoredIdentity? = null,
    val activeServerId: String = "",
    val mlsState: String = "",
    val serverStates: Map<String, PersistedServerState> = emptyMap(),
    val prekeys: StoredPrekeys? = null,
    /** Active server's prekey material staged for upload; see [PersistedServerState]. */
    val pendingPrekeys: StoredPrekeys? = null,
    val serverUrl: String = "",
    val serverName: String = "",
    val serverIdHex: String = "",
    val serverFingerprintHex: String = "",
    val tlsFingerprintHex: String = "",
    /** How [tlsFingerprintHex] was first trusted; see [TlsPinSource]. */
    val tlsPinSource: TlsPinSource = TlsPinSource.NONE,
    val serverRole: String = "",
    val serverProfileVersion: Long = 0,
    /**
     * Sticky PQ-04 upgrade marker for this relay: true after a dual-signed v2
     * hello or profile was accepted. A later v1 relay document is a downgrade.
     */
    val serverPqSignatures: Boolean = false,
    /**
     * Sticky PQ-02 upgrade marker for this relay: true after the relay
     * advertised `pqxdh` and this device published a v2 prekey bundle. A relay
     * that later stops advertising it must not silently downgrade the client.
     */
    val serverPqxdh: Boolean = false,
    /**
     * Sticky MET-13 upgrade marker for this relay: true after a v2 session was
     * established. A later relay document that stops offering
     * `header-confidentiality` is a visible downgrade, not a v1 default.
     */
    val serverHeaderConfidentiality: Boolean = false,
    val serverAvatarId: String = "",
    val serverAvatarHash: String = "",
    val serverAvatarPath: String = "",
    val token: String = "",
    val tokenExpiresAt: Long = 0,
    val contacts: List<Contact> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val sessions: List<SessionRecord> = emptyList(),
    val pendingSends: List<PendingSend> = emptyList(),
    val pendingMlsSends: List<PendingMlsSend> = emptyList(),
    val pendingReactions: List<PendingReaction> = emptyList(),
    val reactionsByMessage: Map<String, List<MessageReaction>> = emptyMap(),
    val pendingEdits: List<PendingEdit> = emptyList(),
    /** In-flight attachment uploads for the active server. */
    val pendingAttachmentUploads: List<PendingAttachmentUpload> = emptyList(),
    val pendingProfilePeers: List<String> = emptyList(),
    val settings: Settings = Settings(),
    val groups: List<StoredGroup> = emptyList(),
    /**
     * Owner IDs committed by out-of-band group invite links for the active
     * server, used only until the first signed group state is stored.
     */
    val trustedGroupOwnerIds: Map<String, String> = emptyMap(),
    /**
     * Verified membership events per group for the active server, oldest
     * first and bounded by [MAX_GROUP_SYSTEM_EVENTS_PER_GROUP].
     */
    val groupEventsByGroup: Map<String, List<GroupSystemEvent>> = emptyMap(),
    val blockedPeerIds: List<String> = emptyList(),
    val mutedPeerIds: List<String> = emptyList(),
    /** Per-conversation mute deadlines; [MUTE_UNTIL_ALWAYS] means permanent. */
    val mutedUntilByPeer: Map<String, Long> = emptyMap(),
    val archivedPeerIds: List<String> = emptyList(),
    val disappearingByPeer: Map<String, Long> = emptyMap(),
    val burnAfterReadByPeer: Map<String, Long> = emptyMap(),
    /** Unsent composer text per conversation, scoped to this server. */
    val draftsByPeer: Map<String, String> = emptyMap(),
    /**
     * Locally pinned message ids per conversation, newest-pinned first. See
     * [MAX_PINNED_MESSAGES_PER_CONVERSATION]. Local-only and never sent.
     */
    val pinnedMessageIdsByConversation: Map<String, List<String>> = emptyMap(),
    val lastProcessedSeq: Long = 0,
    val lastAckedSeq: Long = 0,
    val nextPrekeyId: Long = 1,
    /**
     * Counter for PQ one-time prekey ids. The wire id is
     * `PQ_ONE_TIME_PREKEY_ID_FLAG | nextPqPrekeyId`, so the two id spaces stay
     * disjoint. Advanced before the upload, like [nextPrekeyId].
     */
    val nextPqPrekeyId: Long = 1,
    val onboardingComplete: Boolean = false,
    val profileSyncPending: Boolean = false,
    val backgroundSync: Boolean = false,
    /**
     * True after a reviewed address change until the person acknowledges that
     * setup and group invite links created before the move still point at the
     * old address. Invite links are never revoked automatically.
     */
    val inviteLinksMayBeStale: Boolean = false,
)

enum class Phase { LOADING, ONBOARDING, READY, FATAL }

/** Number of hexadecimal characters in a SHA-256 certificate fingerprint. */
const val TLS_FINGERPRINT_HEX_LENGTH = 64

/**
 * Normalizes a certificate SHA-256 fingerprint for storage and comparison.
 *
 * Accepts lowercase or uppercase hexadecimal with optional `:` separators and
 * whitespace, and returns lowercase bare hex. Anything that is not exactly one
 * SHA-256 digest returns null, so a malformed value can never match a real pin.
 */
fun normalizeTlsFingerprint(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null
    val builder = StringBuilder(TLS_FINGERPRINT_HEX_LENGTH)
    for (character in value) {
        when (character) {
            ':', '-', ' ', '\t', '\n', '\r' -> Unit
            in '0'..'9', in 'a'..'f' -> builder.append(character)
            in 'A'..'F' -> builder.append(character.lowercaseChar())
            else -> return null
        }
    }
    return builder.toString().takeIf { it.length == TLS_FINGERPRINT_HEX_LENGTH }
}

/** True only when both inputs normalize to the same SHA-256 fingerprint. */
fun tlsFingerprintsMatch(first: String?, second: String?): Boolean {
    val left = normalizeTlsFingerprint(first) ?: return false
    val right = normalizeTlsFingerprint(second) ?: return false
    return left == right
}

/**
 * Derives the 16-byte Syna server ID from its Ed25519 public key.
 *
 * The relay's signed hello includes both values. A certificate probe does not
 * yet have a trusted TLS pin, so it must derive the ID from the public key and
 * compare that derived value to the locally stored server ID; trusting the
 * `server_id` field alone would let any key sign a hello that merely claims it.
 * Returns null for a key that is not 32 bytes.
 */
fun serverIdFromPublicKey(publicKey: ByteArray): String? =
    serverIdentityDigest("server-id", publicKey)?.copyOfRange(0, 16)?.toHex()

/**
 * Derives the 16-byte Syna server identity fingerprint from its public key.
 * Used alongside [serverIdFromPublicKey] to bind a probed hello to the server
 * previously saved on this device.
 */
fun serverFingerprintFromPublicKey(publicKey: ByteArray): String? =
    serverIdentityDigest("server-fp", publicKey)?.copyOfRange(0, 16)?.toHex()

private fun serverIdentityDigest(label: String, publicKey: ByteArray): ByteArray? {
    if (publicKey.size != 32) return null
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("Syna/v0.1/$label".toByteArray(Charsets.UTF_8))
    digest.update(0)
    digest.update(publicKey)
    return digest.digest()
}

/**
 * How the currently stored TLS certificate fingerprint was first trusted.
 *
 * The provenance is deliberately local-only and survives restarts. A pin is
 * not proof that the server operator was verified: only comparing the
 * fingerprint out of band makes that strong claim. [NONE] is the
 * backward-compatible value for older state and for connections without a
 * recorded certificate.
 */
@Serializable
enum class TlsPinSource {
    /** No pin is recorded, or the state predates provenance tracking. */
    NONE,

    /** The fingerprint came from a setup or invite QR/link scanned by the user. */
    SCANNED,

    /** HTTPS trust-on-first-use: the certificate was accepted without a scan. */
    FIRST_USE,

    /** A changed certificate was reviewed and explicitly accepted in the app. */
    ROTATION,

    /** The pin was first recorded while changing the server address. */
    ADDRESS_CHANGE,
}

/**
 * Chooses the provenance for a pin recorded by the connect flow.
 *
 * A scanned fingerprint always wins because it came from an out-of-band link.
 * A connection that trusts an unknown certificate for the first time is
 * [TlsPinSource.FIRST_USE]. Reconnecting to an existing pin keeps its history.
 */
fun tlsPinSourceAfterConnect(
    scannedFingerprint: Boolean,
    trustingFirstUse: Boolean,
    previousSource: TlsPinSource,
): TlsPinSource = when {
    scannedFingerprint -> TlsPinSource.SCANNED
    trustingFirstUse -> TlsPinSource.FIRST_USE
    else -> previousSource
}

/**
 * Chooses provenance when a flow writes a pin. A blank new pin clears the
 * source, the same certificate keeps its provenance, and a previously
 * unpinned or changed certificate records [recordedSource].
 */
fun tlsPinSourceAfterRecording(
    previousFingerprint: String?,
    newFingerprint: String?,
    previousSource: TlsPinSource,
    recordedSource: TlsPinSource,
): TlsPinSource {
    if (newFingerprint.isNullOrBlank()) return TlsPinSource.NONE
    if (previousFingerprint.isNullOrBlank()) return recordedSource
    return if (tlsFingerprintsMatch(previousFingerprint, newFingerprint)) {
        previousSource
    } else {
        recordedSource
    }
}

/** How a certificate change should be handled after a signed hello probe. */
enum class TlsPinRotationVerdict {
    /** The observed certificate still matches the pin; nothing to review. */
    NO_ROTATION,

    /** Same signed server identity and a new certificate: ask the user to review. */
    REVIEW_SAME_SERVER,

    /** The signed hello names another server: refuse and require re-adding. */
    REFUSE_DIFFERENT_SERVER,

    /** The hello signature or fingerprints could not be verified: fail closed. */
    REFUSE_UNVERIFIED,
}

/**
 * Decides whether a pinned-certificate mismatch is a safe rotation candidate.
 *
 * A new certificate is reviewable only after the caller has verified the signed
 * `/v1/server` hello over the observed certificate and the hello names the same
 * server ID that is stored on this device. A changed server ID is always
 * refused; the caller must remove the server and add it again.
 */
fun tlsPinRotationVerdict(
    storedServerId: String,
    observedServerId: String?,
    helloVerified: Boolean,
    pinnedFingerprint: String?,
    observedFingerprint: String?,
): TlsPinRotationVerdict {
    val pinned = normalizeTlsFingerprint(pinnedFingerprint)
        ?: return TlsPinRotationVerdict.REFUSE_UNVERIFIED
    val observed = normalizeTlsFingerprint(observedFingerprint)
        ?: return TlsPinRotationVerdict.REFUSE_UNVERIFIED
    if (pinned == observed) return TlsPinRotationVerdict.NO_ROTATION
    if (!helloVerified) return TlsPinRotationVerdict.REFUSE_UNVERIFIED
    if (storedServerId.isBlank() ||
        observedServerId.isNullOrBlank() ||
        !storedServerId.equals(observedServerId, ignoreCase = true)
    ) {
        return TlsPinRotationVerdict.REFUSE_DIFFERENT_SERVER
    }
    return TlsPinRotationVerdict.REVIEW_SAME_SERVER
}

/**
 * A verified certificate change waiting for explicit user trust.
 *
 * Produced only after a credential-free probe fetched the new certificate's
 * signed hello. The request is held in memory and is never persisted, so a
 * restart re-runs the verification instead of trusting an old decision.
 */
data class PinRotationRequest(
    val oldTlsFingerprint: String,
    val newTlsFingerprint: String,
    val serverId: String,
    val observedServerId: String,
    val serverName: String,
    val host: String,
    val baseUrl: String,
    val identityMatches: Boolean,
) {
    /** Only a same-identity rotation may ever show a trust action. */
    val canTrust: Boolean get() = identityMatches
}

/**
 * Gates an explicit re-pin. The user must confirm, the stored server ID must
 * still match both the request and the freshly observed hello, and the freshly
 * observed certificate must be exactly the reviewed fingerprint.
 */
fun canConfirmTlsPinRotation(
    request: PinRotationRequest,
    storedServerId: String,
    observedServerId: String?,
    observedFingerprint: String?,
    userConfirmed: Boolean,
): Boolean {
    if (!userConfirmed || !request.identityMatches) return false
    if (request.serverId.isBlank() ||
        storedServerId.isBlank() ||
        !request.serverId.equals(storedServerId, ignoreCase = true) ||
        !request.serverId.equals(observedServerId.orEmpty(), ignoreCase = true)
    ) {
        return false
    }
    return tlsFingerprintsMatch(request.newTlsFingerprint, observedFingerprint)
}

data class UiSnapshot(
    val phase: Phase = Phase.LOADING,
    val state: PersistedState = PersistedState(),
    val connected: Boolean = false,
    val busy: Boolean = false,
    val busyLabel: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val syncError: String? = null,
    val identityHex: String = "",
    val identityHuman: String = "",
    val identityName: String = "",
    val identitySigningPublic: String = "",
    val identityAvatarPath: String = "",
    val typingPeers: Set<String> = emptySet(),
    /** Verified certificate rotation waiting for explicit user trust. */
    val pinRotation: PinRotationRequest? = null,
    /**
     * Index-only chat-list previews keyed by conversation id (MET-02).
     *
     * Each entry comes from [EncryptedStateDatabase.conversationSummaries]:
     * the count is read from the blind index and only the newest row per
     * conversation is decrypted. An absent entry means the preview has not
     * loaded yet (or the conversation has no rows), not that history is empty.
     * Unread counts stay in [state] because direction and read state are
     * sealed.
     */
    val conversationPreviews: Map<String, StoredConversationSummary> = emptyMap(),
) {
    val identityReady: Boolean get() = state.identity != null
    val serverReady: Boolean get() = state.serverUrl.isNotBlank() && state.token.isNotBlank()
}

fun PersistedState.toServerState(): PersistedServerState = PersistedServerState(
    serverUrl = serverUrl,
    mlsState = mlsState,
    serverName = serverName,
    serverIdHex = serverIdHex,
    serverFingerprintHex = serverFingerprintHex,
    tlsFingerprintHex = tlsFingerprintHex,
    tlsPinSource = tlsPinSource,
    serverRole = serverRole,
    serverProfileVersion = serverProfileVersion,
    serverPqSignatures = serverPqSignatures,
    serverPqxdh = serverPqxdh,
    serverHeaderConfidentiality = serverHeaderConfidentiality,
    serverAvatarId = serverAvatarId,
    serverAvatarHash = serverAvatarHash,
    serverAvatarPath = serverAvatarPath,
    token = token,
    tokenExpiresAt = tokenExpiresAt,
    prekeys = prekeys,
    pendingPrekeys = pendingPrekeys,
    contacts = contacts,
    messages = messages,
    sessions = sessions,
    pendingSends = pendingSends,
    pendingMlsSends = pendingMlsSends,
    pendingReactions = pendingReactions,
    reactionsByMessage = reactionsByMessage,
    pendingEdits = pendingEdits,
    pendingAttachmentUploads = pendingAttachmentUploads,
    pendingProfilePeers = pendingProfilePeers,
    groups = groups,
    trustedGroupOwnerIds = trustedGroupOwnerIds,
    groupEventsByGroup = groupEventsByGroup,
    blockedPeerIds = blockedPeerIds,
    mutedPeerIds = mutedPeerIds,
    mutedUntilByPeer = mutedUntilByPeer,
    archivedPeerIds = archivedPeerIds,
    disappearingByPeer = disappearingByPeer,
    burnAfterReadByPeer = burnAfterReadByPeer,
    draftsByPeer = draftsByPeer,
    pinnedMessageIdsByConversation = pinnedMessageIdsByConversation,
    lastProcessedSeq = lastProcessedSeq,
    lastAckedSeq = lastAckedSeq,
    nextPrekeyId = nextPrekeyId,
    nextPqPrekeyId = nextPqPrekeyId,
    profileSyncPending = profileSyncPending,
    backgroundSync = backgroundSync,
    inviteLinksMayBeStale = inviteLinksMayBeStale,
)

fun PersistedState.withServerState(state: PersistedServerState): PersistedState = copy(
    serverUrl = state.serverUrl,
    mlsState = state.mlsState,
    serverName = state.serverName,
    serverIdHex = state.serverIdHex,
    serverFingerprintHex = state.serverFingerprintHex,
    tlsFingerprintHex = state.tlsFingerprintHex,
    tlsPinSource = state.tlsPinSource,
    serverRole = state.serverRole,
    serverProfileVersion = state.serverProfileVersion,
    serverPqSignatures = state.serverPqSignatures,
    serverPqxdh = state.serverPqxdh,
    serverHeaderConfidentiality = state.serverHeaderConfidentiality,
    serverAvatarId = state.serverAvatarId,
    serverAvatarHash = state.serverAvatarHash,
    serverAvatarPath = state.serverAvatarPath,
    token = state.token,
    tokenExpiresAt = state.tokenExpiresAt,
    prekeys = state.prekeys,
    pendingPrekeys = state.pendingPrekeys,
    contacts = state.contacts,
    messages = state.messages,
    sessions = state.sessions,
    pendingSends = state.pendingSends,
    pendingMlsSends = state.pendingMlsSends,
    pendingReactions = state.pendingReactions,
    reactionsByMessage = state.reactionsByMessage,
    pendingEdits = state.pendingEdits,
    pendingAttachmentUploads = state.pendingAttachmentUploads,
    pendingProfilePeers = state.pendingProfilePeers,
    groups = state.groups,
    trustedGroupOwnerIds = state.trustedGroupOwnerIds,
    groupEventsByGroup = state.groupEventsByGroup,
    blockedPeerIds = state.blockedPeerIds,
    mutedPeerIds = state.mutedPeerIds,
    mutedUntilByPeer = state.mutedUntilByPeer,
    archivedPeerIds = state.archivedPeerIds,
    disappearingByPeer = state.disappearingByPeer,
    burnAfterReadByPeer = state.burnAfterReadByPeer,
    draftsByPeer = state.draftsByPeer,
    pinnedMessageIdsByConversation = state.pinnedMessageIdsByConversation,
    lastProcessedSeq = state.lastProcessedSeq,
    lastAckedSeq = state.lastAckedSeq,
    nextPrekeyId = state.nextPrekeyId,
    nextPqPrekeyId = state.nextPqPrekeyId,
    profileSyncPending = state.profileSyncPending,
    backgroundSync = state.backgroundSync,
    inviteLinksMayBeStale = state.inviteLinksMayBeStale,
)

/**
 * Selects the persisted active server. The flat fields normally mirror the active
 * server; an active snapshot can temporarily exist in [serverStates] while a
 * background sweep has the inactive server loaded.
 *
 * Mute state is normalized on every restore: expired timed mutes are dropped and
 * legacy [PersistedState.mutedPeerIds] entries without a deadline migrate to a
 * permanent mute.
 */
fun PersistedState.restoreActiveServer(
    now: Long = System.currentTimeMillis(),
): PersistedState {
    val base = normalizeMutes(now)
    val targetId = base.activeServerId.ifBlank { base.serverIdHex }
    if (targetId.isBlank()) return base
    val snapshot = base.serverStates[targetId]
    return when {
        snapshot == null -> if (base.activeServerId == targetId) {
            base
        } else {
            base.copy(activeServerId = targetId)
        }
        base.serverIdHex == targetId -> base.copy(
            activeServerId = targetId,
            serverStates = base.serverStates - targetId,
        )
        else -> base.copy(
            activeServerId = targetId,
            serverStates = base.serverStates - targetId,
        ).withServerState(snapshot)
    }
}

/**
 * Normalizes both mute representations for this server.
 *
 * Expired timed mutes are pruned so the map cannot grow without bound, and a
 * legacy [mutedPeerIds] entry with no map entry becomes a permanent mute. An
 * explicit deadline always wins for entries that are still active.
 */
fun PersistedServerState.normalizeMutes(
    now: Long = System.currentTimeMillis(),
): PersistedServerState {
    val normalized = normalizeMuteState(mutedPeerIds, mutedUntilByPeer, now)
    return if (normalized.legacyIds == mutedPeerIds &&
        normalized.untilByPeer == mutedUntilByPeer
    ) {
        this
    } else {
        copy(
            mutedPeerIds = normalized.legacyIds,
            mutedUntilByPeer = normalized.untilByPeer,
        )
    }
}

/** Normalizes the active server and every saved server snapshot. */
fun PersistedState.normalizeMutes(
    now: Long = System.currentTimeMillis(),
): PersistedState {
    val normalized = normalizeMuteState(mutedPeerIds, mutedUntilByPeer, now)
    val snapshots = if (serverStates.isEmpty()) {
        serverStates
    } else {
        serverStates.mapValues { (_, server) -> server.normalizeMutes(now) }
    }
    if (normalized.legacyIds == mutedPeerIds &&
        normalized.untilByPeer == mutedUntilByPeer &&
        snapshots == serverStates
    ) {
        return this
    }
    return copy(
        mutedPeerIds = normalized.legacyIds,
        mutedUntilByPeer = normalized.untilByPeer,
        serverStates = snapshots,
    )
}

private data class NormalizedMuteState(
    val legacyIds: List<String>,
    val untilByPeer: Map<String, Long>,
)

private fun normalizeMuteState(
    mutedPeerIds: List<String>,
    mutedUntilByPeer: Map<String, Long>,
    now: Long,
): NormalizedMuteState {
    val active = mutedUntilByPeer.filterValues { it > now }
    val missing = mutedPeerIds
        .asSequence()
        .filter { it.isNotBlank() }
        .filterNot { it in active }
        .distinct()
        .toList()
    val untilByPeer = if (missing.isEmpty()) {
        active
    } else {
        active + missing.associateWith { MUTE_UNTIL_ALWAYS }
    }
    // The deadline map is authoritative when it has an entry for a conversation.
    // Keep legacy IDs only for permanent mutes so an older app still sees them.
    val legacyIds = mutedPeerIds
        .filter { it.isNotBlank() }
        .filter { it !in active || active[it] == MUTE_UNTIL_ALWAYS }
        .distinct()
    return NormalizedMuteState(legacyIds = legacyIds, untilByPeer = untilByPeer)
}

/**
 * True while notifications for [peerId] should be suppressed. Legacy entries in
 * [PersistedState.mutedPeerIds] remain permanent; timed mutes last only while
 * their deadline is strictly after [now].
 */
fun PersistedState.isMutedNow(
    peerId: String,
    now: Long = System.currentTimeMillis(),
): Boolean {
    if (peerId in mutedPeerIds) return true
    val until = mutedUntilByPeer[peerId] ?: return false
    return until > now
}

/**
 * Label for a mute deadline: the selected duration while active, "Always" for a
 * permanent mute, "Off" when unset, and "expired" once the deadline passed.
 */
fun muteLabel(
    until: Long,
    now: Long = System.currentTimeMillis(),
): String = when {
    until <= 0L -> "Off"
    until == MUTE_UNTIL_ALWAYS -> "Always"
    until <= now -> "expired"
    until - now > 24L * MUTE_HOUR_MS -> "1 week"
    until - now > MUTE_HOUR_MS -> "8 hours"
    else -> "1 hour"
}

/**
 * Maps a mute-duration menu choice in hours to a deadline. Null and 0 turn the
 * mute off, -1 is permanent, and a positive value adds that many hours to [now].
 */
fun mutedUntilForSelection(option: Int?, now: Long): Long = when {
    option == null || option == 0 -> 0L
    option == MUTE_DURATION_ALWAYS -> MUTE_UNTIL_ALWAYS
    option > 0 -> now + option.toLong() * MUTE_HOUR_MS
    else -> throw IllegalArgumentException("Choose off, 1 hour, 8 hours, 1 week, or always.")
}

fun PersistedState.serverSummaries(): List<ServerSummary> {
    val summaries = mutableListOf<ServerSummary>()
    if (serverIdHex.isNotBlank()) {
        summaries += ServerSummary(
            id = serverIdHex,
            name = serverName.ifBlank { serverUrl },
            url = serverUrl,
            role = serverRole,
            active = true,
            backgroundSync = backgroundSync,
            unread = totalUnread(),
            avatarPath = serverAvatarPath,
        )
    }
    for ((id, server) in serverStates) {
        if (id == serverIdHex) continue
        summaries += ServerSummary(
            id = id,
            name = server.serverName.ifBlank { server.serverUrl },
            url = server.serverUrl,
            role = server.serverRole,
            active = false,
            backgroundSync = server.backgroundSync,
            unread = server.messages.count { !it.outgoing && !it.read },
            avatarPath = server.serverAvatarPath,
        )
    }
    return summaries.sortedWith(compareByDescending<ServerSummary> { it.active }.thenBy { it.name.lowercase() })
}

fun PersistedState.contactFor(peerIdHex: String): Contact? =
    contacts.firstOrNull { it.synaIdHex == peerIdHex }

/** Contacts shown in the address book; hidden peers remain for groups/sessions. */
fun PersistedState.visibleContacts(): List<Contact> = contacts.filterNot { it.hidden }

/** Hides a contact and drops only their 1:1 conversation from local history. */
fun PersistedState.hideContactConversation(peerIdHex: String): PersistedState = copy(
    contacts = contacts.map {
        if (it.synaIdHex == peerIdHex) it.copy(hidden = true) else it
    },
    messages = messages.filterNot { it.peerIdHex == peerIdHex },
    draftsByPeer = draftsByPeer - peerIdHex,
    pinnedMessageIdsByConversation = pinnedMessageIdsByConversation - peerIdHex,
)

fun PersistedState.messagesFor(
    peerIdHex: String,
    now: Long = System.currentTimeMillis(),
): List<ChatMessage> =
    messages
        .filter { it.peerIdHex == peerIdHex && !it.isExpired(now) }
        .sortedBy { it.timestamp }

fun PersistedState.totalUnread(now: Long = System.currentTimeMillis()): Int =
    messages.count { !it.outgoing && !it.read && !it.isExpired(now) }

fun PersistedState.unreadCount(
    peerIdHex: String,
    now: Long = System.currentTimeMillis(),
): Int =
    messages.count {
        it.peerIdHex == peerIdHex && !it.outgoing && !it.read && !it.isExpired(now)
    }

fun PersistedState.lastMessageFor(
    peerIdHex: String,
    now: Long = System.currentTimeMillis(),
): ChatMessage? =
    messages
        .filter { it.peerIdHex == peerIdHex && !it.isExpired(now) }
        .maxByOrNull { it.timestamp }

fun PersistedState.peerIdsWithMessages(): Set<String> =
    messages.map { it.peerIdHex }.toSet()

/**
 * Resolves a conversation's display name. A local nickname overrides a
 * contact's signed display name for 1:1 chats; group names always remain the
 * signed group name.
 */
fun PersistedState.displayNameFor(peerIdHex: String): String {
    val contact = contactFor(peerIdHex)
    if (contact != null) {
        return settings.nicknameFor(serverIdHex, peerIdHex) ?: contact.displayName
    }
    return groupFor(peerIdHex)?.name ?: "Syna user"
}

/** Maximum reply-preview length in Unicode scalar values. */
const val MAX_REPLY_PREVIEW_SCALARS = 200

/** Maximum reply-preview length in UTF-8 bytes. */
const val MAX_REPLY_PREVIEW_BYTES = 800

/**
 * Shortened Syna ID used when a sender has no signed display name on this
 * device.
 */
fun shortSynaId(senderIdHex: String): String {
    val trimmed = senderIdHex.trim()
    if (trimmed.isEmpty()) return "Unknown sender"
    return if (trimmed.length <= 12) trimmed else trimmed.take(12) + "…"
}

/**
 * Resolves the display name for a quoted sender: the local user, a current
 * contact name (with a local nickname overriding it), or a shortened Syna ID.
 */
fun PersistedState.replySenderNameFor(
    senderIdHex: String,
    selfIdHex: String,
    selfName: String,
): String {
    if (senderIdHex.equals(selfIdHex, ignoreCase = true)) {
        return selfName.trim().ifBlank { "You" }
    }
    val contact = contactFor(senderIdHex)
    val contactName = if (contact != null) {
        settings.nicknameFor(serverIdHex, senderIdHex) ?: contact.displayName
    } else {
        ""
    }
    return contactName.trim().ifBlank { shortSynaId(senderIdHex) }
}

/**
 * Builds one/two-line preview text for quoting [message]. Attachment-only
 * messages never expose attachment metadata beyond a friendly label.
 */
fun replyPreviewFor(message: ChatMessage): String {
    val raw = message.text.takeIf { it.isNotBlank() }
        ?: when (message.kind) {
            "image" -> message.attachment?.fileName?.takeIf { it.isNotBlank() } ?: "Photo"
            "voice" -> "Voice message"
            "file" -> message.attachment?.fileName?.takeIf { it.isNotBlank() } ?: "File"
            else -> "Message"
        }
    return sanitizeReplyPreview(raw)
}

/**
 * Resolves the Syna ID of a message's author. 1:1 messages do not store a
 * per-message sender, so incoming messages use the conversation peer and
 * outgoing messages use the local identity.
 */
fun ChatMessage.quotedSenderId(conversationId: String, selfIdHex: String): String =
    senderIdHex?.takeIf { it.isNotBlank() }
        ?: if (outgoing) selfIdHex else conversationId

/** Builds the wire reply reference for quoting this message. */
fun ChatMessage.asReplyTo(conversationId: String, selfIdHex: String): ReplyTo =
    ReplyTo(
        senderIdHex = quotedSenderId(conversationId, selfIdHex),
        preview = replyPreviewFor(this),
    )

/**
 * Normalizes a preview to one line and truncates it to the protocol limits.
 * Control characters and bidi overrides are replaced with spaces because the
 * encrypted reply field rejects them.
 */
internal fun sanitizeReplyPreview(raw: String): String {
    val cleaned = buildString(raw.length) {
        val points = raw.codePoints().iterator()
        while (points.hasNext()) {
            val point = points.next()
            if (Character.isISOControl(point) || isBidiFormatting(point)) {
                append(' ')
            } else {
                appendCodePoint(point)
            }
        }
    }.replace(Regex("\\s+"), " ").trim()
    if (cleaned.isEmpty()) return "Message"
    val output = StringBuilder()
    var scalars = 0
    var bytes = 0
    var index = 0
    while (index < cleaned.length) {
        val point = cleaned.codePointAt(index)
        val chars = Character.charCount(point)
        val encodedSize = String(Character.toChars(point)).toByteArray(Charsets.UTF_8).size
        if (scalars == MAX_REPLY_PREVIEW_SCALARS ||
            bytes + encodedSize > MAX_REPLY_PREVIEW_BYTES
        ) {
            break
        }
        output.appendCodePoint(point)
        scalars += 1
        bytes += encodedSize
        index += chars
    }
    return output.toString().trim().ifBlank { "Message" }
}

private fun isBidiFormatting(codePoint: Int): Boolean =
    codePoint == 0x061C ||
        codePoint == 0x200E ||
        codePoint == 0x200F ||
        codePoint in 0x202A..0x202E ||
        codePoint in 0x2066..0x2069

/** Maximum draft length in Unicode scalar values; matches the message limit. */
const val MAX_DRAFT_SCALARS = 8_000

/** Maximum draft length in UTF-8 bytes; matches the message limit. */
const val MAX_DRAFT_BYTES = 16_000

/** Maximum number of scalars shown in a one-line draft preview. */
const val MAX_DRAFT_PREVIEW_SCALARS = 120

/**
 * Bounds raw composer text to the message limits without adding or removing
 * meaningful whitespace. Characters beyond either limit are dropped whole, so
 * a surrogate pair is never split.
 */
fun boundDraftText(text: String): String {
    if (text.isEmpty()) return text
    var scalars = 0
    var bytes = 0
    var index = 0
    val output = StringBuilder(minOf(text.length, MAX_DRAFT_SCALARS))
    while (index < text.length) {
        val point = text.codePointAt(index)
        val encodedSize = utf8Length(point)
        if (scalars >= MAX_DRAFT_SCALARS || bytes + encodedSize > MAX_DRAFT_BYTES) break
        output.appendCodePoint(point)
        scalars += 1
        bytes += encodedSize
        index += Character.charCount(point)
    }
    return output.toString()
}

/**
 * Returns the bounded draft that should be persisted, or null for input that
 * is empty or only whitespace.
 */
fun draftTextOrNull(text: String): String? =
    boundDraftText(text).takeIf { it.isNotBlank() }

/**
 * One-line preview for a conversation draft, or null when the draft is blank.
 * Control and bidi formatting characters are replaced exactly like reply
 * previews so the Chats row cannot be spoofed or split into a second line.
 */
fun draftPreviewFor(
    text: String,
    maxScalars: Int = MAX_DRAFT_PREVIEW_SCALARS,
): String? {
    if (text.isBlank()) return null
    val cleaned = buildString(text.length) {
        val points = text.codePoints().iterator()
        while (points.hasNext()) {
            val point = points.next()
            if (Character.isISOControl(point) || isBidiFormatting(point)) {
                append(' ')
            } else {
                appendCodePoint(point)
            }
        }
    }.replace(Regex("\\s+"), " ").trim()
    if (cleaned.isEmpty()) return null
    val limit = maxScalars.coerceAtLeast(1)
    val output = StringBuilder()
    var scalars = 0
    var index = 0
    while (index < cleaned.length && scalars < limit) {
        val point = cleaned.codePointAt(index)
        output.appendCodePoint(point)
        scalars += 1
        index += Character.charCount(point)
    }
    return output.toString()
}

private fun utf8Length(codePoint: Int): Int = when {
    codePoint < 0x80 -> 1
    codePoint < 0x800 -> 2
    // Malformed lone surrogates are encoded as a single replacement byte.
    codePoint in 0xD800..0xDFFF -> 1
    codePoint < 0x10000 -> 3
    else -> 4
}

/** Maximum conversations one forward action may target. */
const val MAX_FORWARD_TARGETS = 10

/** A conversation offered by the forward picker. */
data class ForwardTarget(
    val conversationId: String,
    val name: String,
    val isGroup: Boolean,
    val avatarPath: String = "",
    /**
     * Relay server this target was listed for. Sends pass it as
     * `expectedServerId`, so a server switch after the picker rendered cannot
     * route the share to the same peer id on another server.
     */
    val serverIdHex: String = "",
)

/** Success or failure for one target of a multi-conversation forward. */
data class ForwardOutcome(
    val targetIdHex: String,
    val targetName: String,
    val success: Boolean,
)

/**
 * Adds or removes [targetId] from a forward selection.
 *
 * The current conversation, blank ids, and duplicates are ignored. Once
 * [maxTargets] conversations are selected, further additions are ignored so the
 * picker can never queue more sends than the cap.
 */
fun toggleForwardTargetId(
    selectedIds: List<String>,
    targetId: String,
    excludedConversationId: String? = null,
    maxTargets: Int = MAX_FORWARD_TARGETS,
): List<String> {
    val current = selectedIds
        .filter { it.isNotBlank() && it != excludedConversationId }
        .distinct()
    if (targetId.isBlank() || targetId == excludedConversationId) return current
    if (targetId in current) return current.filterNot { it == targetId }
    if (current.size >= maxTargets.coerceAtLeast(0)) return current
    return current + targetId
}

/**
 * User-facing result for a multi-conversation forward. Only counts and target
 * names are used; message text and attachment names never appear here.
 */
fun forwardBatchSummary(outcomes: List<ForwardOutcome>): String {
    if (outcomes.isEmpty()) return "Nothing was forwarded."
    val sent = outcomes.count { it.success }
    val failed = outcomes.size - sent
    return when {
        failed == 0 -> "Forwarded to $sent."
        sent == 0 -> if (outcomes.size == 1) {
            "Forwarding failed."
        } else {
            "Forwarding failed for all ${outcomes.size} conversations."
        }
        else -> {
            val names = outcomes
                .filterNot { it.success }
                .map { it.targetName.trim().ifBlank { "one conversation" } }
            val shown = names.take(2).joinToString(", ")
            val remaining = names.size - 2
            buildString {
                append("Forwarded to $sent of ${outcomes.size}. Failed: ")
                append(shown)
                if (remaining > 0) append(" and $remaining more")
                append(".")
            }
        }
    }
}

/**
 * Visible contacts and joined groups that can receive a forwarded message,
 * excluding the conversation it came from.
 */
fun PersistedState.forwardTargets(excludeConversationId: String? = null): List<ForwardTarget> {
    val targetServerId = serverIdHex.ifBlank { activeServerId }
    val contacts = visibleContacts()
        .filter { it.synaIdHex != excludeConversationId }
        .map {
            ForwardTarget(
                conversationId = it.synaIdHex,
                name = it.displayName,
                isGroup = false,
                avatarPath = it.avatarPath,
                serverIdHex = targetServerId,
            )
        }
    val groups = groups
        .filter { !it.left && it.groupIdHex != excludeConversationId }
        .map {
            ForwardTarget(
                conversationId = it.groupIdHex,
                name = it.name,
                isGroup = true,
                avatarPath = it.avatarPath,
                serverIdHex = targetServerId,
            )
        }
    return (contacts + groups).sortedWith(
        compareBy<ForwardTarget> { it.name.lowercase() }.thenBy { it.isGroup },
    )
}

/**
 * True when a stored message can be forwarded: text, image, file, or voice
 * with content present. Profile and control bodies never become stored rows,
 * and unknown kinds are rejected instead of leaking protocol data.
 */
fun ChatMessage.isForwardable(): Boolean = when (kind) {
    "text" -> text.isNotBlank()
    "image", "file", "voice" -> attachment != null
    else -> false
}

/**
 * True when this stored row is a chat message that may be pinned locally.
 *
 * Only regular text, image, file, and voice rows qualify. Protocol control
 * bodies (reactions, edits, profile updates, receipts) are never stored as
 * chat rows with these kinds, and unknown kinds are refused so they cannot
 * leak control data into the pinned list.
 */
fun canPinMessage(message: ChatMessage): Boolean = when (message.kind) {
    "text" -> message.text.isNotBlank()
    "image", "file", "voice" -> message.attachment != null
    else -> false
}

/** Locally pinned message ids for one conversation, newest-pinned first. */
fun PersistedState.pinnedMessageIdsFor(conversationId: String): List<String> =
    pinnedMessageIdsByConversation[conversationId].orEmpty()

/**
 * Pins or unpins one message in a conversation.
 *
 * A pinned id toggles off. Otherwise the message must still exist in
 * [conversationId], be unexpired at [now], and satisfy [canPinMessage]. New
 * pins are inserted at the front, so [pinnedMessageIdsFor] is newest-first; the
 * oldest pin is dropped when the [MAX_PINNED_MESSAGES_PER_CONVERSATION] cap is
 * reached. Stale pins are pruned for every conversation as part of the update.
 * No network or relay state is involved: pins are local to this device.
 */
fun PersistedState.togglePinnedMessage(
    conversationId: String,
    messageId: String,
    now: Long = System.currentTimeMillis(),
): PersistedState {
    val conversation = conversationId.trim()
    val id = messageId.trim()
    if (conversation.isEmpty() || id.isEmpty()) return this
    val base = prunePinnedMessages(now)
    val existing = base.pinnedMessageIdsFor(conversation)
    if (id in existing) {
        val remaining = existing.filterNot { it == id }
        val map = if (remaining.isEmpty()) {
            base.pinnedMessageIdsByConversation - conversation
        } else {
            base.pinnedMessageIdsByConversation + (conversation to remaining)
        }
        return base.copy(pinnedMessageIdsByConversation = map)
    }
    val message = base.messages.firstOrNull {
        it.id == id && it.peerIdHex == conversation
    } ?: return base
    if (message.isExpired(now) || !canPinMessage(message)) return base
    val updated = (listOf(id) + existing)
        .distinct()
        .take(MAX_PINNED_MESSAGES_PER_CONVERSATION)
    return base.copy(
        pinnedMessageIdsByConversation =
            base.pinnedMessageIdsByConversation + (conversation to updated),
    )
}

/**
 * Resolves a conversation's pins to live chat rows in pin order, newest first.
 * Missing, expired, and non-pinnable rows are skipped without changing state;
 * [prunePinnedMessages] performs the corresponding cleanup.
 */
fun PersistedState.resolvePinnedMessages(
    conversationId: String,
    now: Long = System.currentTimeMillis(),
): List<ChatMessage> {
    val conversation = conversationId.trim()
    if (conversation.isEmpty()) return emptyList()
    val rowsById = messages.asSequence()
        .filter {
            it.peerIdHex == conversation &&
                !it.isExpired(now) &&
                canPinMessage(it)
        }
        .associateBy { it.id }
    return pinnedMessageIdsFor(conversation)
        .asSequence()
        .distinct()
        .mapNotNull { rowsById[it] }
        .take(MAX_PINNED_MESSAGES_PER_CONVERSATION)
        .toList()
}

/**
 * Drops pinned ids whose message was deleted, cleared, expired, evicted by the
 * history cap, or is not a pinnable chat row. Empty conversation entries are
 * removed and duplicates/overflow are trimmed while preserving pin order.
 */
fun PersistedState.prunePinnedMessages(
    now: Long = System.currentTimeMillis(),
): PersistedState {
    if (pinnedMessageIdsByConversation.isEmpty()) return this
    val validIdsByConversation = messages.asSequence()
        .filter {
            it.peerIdHex in pinnedMessageIdsByConversation &&
                !it.isExpired(now) &&
                canPinMessage(it)
        }
        .groupBy { it.peerIdHex }
        .mapValues { (_, rows) -> rows.mapTo(HashSet()) { it.id } }
    val pruned = LinkedHashMap<String, List<String>>()
    for ((conversation, ids) in pinnedMessageIdsByConversation) {
        if (conversation.isBlank()) continue
        val valid = validIdsByConversation[conversation] ?: continue
        val kept = ids.asSequence()
            .filter { it.isNotBlank() && it in valid }
            .distinct()
            .take(MAX_PINNED_MESSAGES_PER_CONVERSATION)
            .toList()
        if (kept.isNotEmpty()) pruned[conversation] = kept
    }
    return if (pruned == pinnedMessageIdsByConversation) {
        this
    } else {
        copy(pinnedMessageIdsByConversation = pruned)
    }
}

fun PersistedState.groupFor(groupIdHex: String): StoredGroup? =
    groups.firstOrNull { it.groupIdHex == groupIdHex }

fun PersistedState.isGroupConversation(id: String): Boolean = groupFor(id) != null

/**
 * Appends one message while enforcing the local history cap.
 *
 * Messages that still have an outbox entry are never evicted; they are kept
 * first and the remaining slots are filled with the newest trimmable messages.
 */
fun appendMessageLimited(
    messages: List<ChatMessage>,
    message: ChatMessage,
    pendingMessageIds: Set<String>,
    limit: Int,
): List<ChatMessage> {
    val combined = messages + message
    if (combined.size <= limit) return combined
    val protected = combined.filter { it.id in pendingMessageIds || it.id == message.id }
    val remaining = (limit - protected.size).coerceAtLeast(0)
    val trimmable = combined.filterNot { it.id in pendingMessageIds || it.id == message.id }
    val kept = if (remaining > 0) trimmable.takeLast(remaining) else emptyList()
    return (kept + protected).sortedBy { it.timestamp }
}

/** Fallback for a burn message that is never opened (or never acknowledged). */
const val BURN_SENDER_FALLBACK_MS: Long = 24L * 60 * 60 * 1000

/**
 * True when a burn message has no per-message deadline yet but is older than the
 * fallback window.
 *
 * 1:1 incoming messages wait for a read receipt and are excluded. Outgoing
 * messages and incoming group messages have no receipt-based completion in v1
 * (groups have no per-member receipts), so the fallback bounds their retention.
 */
fun ChatMessage.burnFallbackExpired(now: Long): Boolean =
    (outgoing || groupIdHex != null) &&
        burnAfterReadMs > 0 &&
        expiresAt == 0L &&
        now - timestamp >= BURN_SENDER_FALLBACK_MS

/** True when a message's TTL or burn fallback has elapsed. */
fun ChatMessage.isExpired(now: Long = System.currentTimeMillis()): Boolean =
    expiresAt in 1..now || burnFallbackExpired(now)

/**
 * Removes exactly one local message row and any outbox entries it still owns.
 * Conversation membership, group state, and the server history are untouched.
 */
fun PersistedState.withoutLocalMessage(messageId: String): PersistedState {
    val targetRef = messages.firstOrNull { it.id == messageId }?.reactionTargetRef()
    return copy(
        messages = messages.filterNot { it.id == messageId },
        pendingSends = pendingSends.filterNot { it.messageId == messageId },
        pendingMlsSends = pendingMlsSends.filterNot { it.messageId == messageId },
        pendingEdits = if (targetRef == null) {
            pendingEdits
        } else {
            pendingEdits.filterNot { it.targetRef == targetRef }
        },
        pinnedMessageIdsByConversation = pinnedMessageIdsByConversation
            .mapValues { (_, ids) -> ids.filterNot { it == messageId } }
            .filterValues { it.isNotEmpty() },
    )
}

/**
 * Drops queued edits whose target is no longer an unexpired outgoing text
 * message in local history (deleted, cleared, expired, or evicted). Used when
 * persisting the active server state and when switching servers.
 */
fun prunePendingEdits(
    messages: List<ChatMessage>,
    pendingEdits: List<PendingEdit>,
    now: Long = System.currentTimeMillis(),
): List<PendingEdit> {
    if (pendingEdits.isEmpty()) return pendingEdits
    val targets = messages.asSequence()
        .filter { it.outgoing && it.kind == "text" && !it.isExpired(now) }
        .mapNotNull { it.reactionTargetRef() }
        .toSet()
    return pendingEdits.filter { it.targetRef in targets }
}

/**
 * Marks the newest incoming message in [conversationId] unread without
 * touching receipts. Returns null when the conversation has no incoming
 * message.
 */
fun PersistedState.markLatestIncomingUnread(
    conversationId: String,
    now: Long = System.currentTimeMillis(),
): PersistedState? {
    val latest = messages
        .filter {
            it.peerIdHex == conversationId && !it.outgoing && !it.isExpired(now)
        }
        .maxByOrNull { it.timestamp }
        ?: return null
    return copy(
        messages = messages.map {
            if (it.id == latest.id) it.copy(read = false) else it
        },
    )
}


/** One-time migration from the old 1.0 interface-scale default. */
internal fun PersistedState.migrateDefaultUiScale(): PersistedState {
    val current = settings
    return if (!current.uiScaleConfigured && current.uiScale == 1.0f) {
        copy(settings = current.copy(uiScale = 0.90f, uiScaleConfigured = true))
    } else {
        this
    }
}
