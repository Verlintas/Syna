package com.syna.app.ui.glass

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.graphics.Color

/**
 * Preview-only mock data. Nothing here touches the repository, network or
 * encrypted state; the debug activity owns it for the duration of the demo.
 */

enum class GlassMessageKind { TEXT, VOICE }

data class GlassMessage(
    val id: String,
    val text: String = "",
    val fromMe: Boolean,
    val time: String,
    val read: Boolean = false,
    val kind: GlassMessageKind = GlassMessageKind.TEXT,
    val voiceSeconds: Int = 0,
    val sender: String? = null,
)

data class GlassConversation(
    val id: String,
    val name: String,
    val initials: String,
    val preview: String,
    val time: String,
    val avatarColors: List<Color>,
    val unread: Int = 0,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val online: Boolean = false,
    val isGroup: Boolean = false,
    val typing: Boolean = false,
    val presence: String = "Available",
    val autoReply: String = "Sounds good. Talk soon.",
    val autoReplySender: String? = null,
)

val MockConversations: List<GlassConversation> = listOf(
    GlassConversation(
        id = "mira",
        name = "Mira Laurent",
        initials = "ML",
        preview = "I'll bring the camera that makes me look mysterious.",
        time = "09:42",
        avatarColors = listOf(Color(0xFFE86050), Color(0xFFF3A168)),
        unread = 2,
        pinned = true,
        online = true,
        typing = true,
        presence = "Online now",
        autoReply = "Seven it is. I'll wear the coat you like.",
    ),
    GlassConversation(
        id = "atlas",
        name = "Atlas Studio",
        initials = "AS",
        preview = "Noah: Uploaded the final type specimens for the winter issue.",
        time = "08:12",
        avatarColors = listOf(Color(0xFF7861DB), Color(0xFF69B7D9)),
        muted = true,
        isGroup = true,
        presence = "6 members",
        autoReply = "Noted — I'll pull the alternates before the press check.",
        autoReplySender = "Noah",
    ),
    GlassConversation(
        id = "elias",
        name = "Elias Chen",
        initials = "EC",
        preview = "Voice note · 0:42",
        time = "Yesterday",
        avatarColors = listOf(Color(0xFF2E9F84), Color(0xFF69CFB0)),
        unread = 1,
        online = true,
        presence = "Online now",
        autoReply = "Perfect. I'll send the master over tonight.",
    ),
    GlassConversation(
        id = "sunday",
        name = "Sunday Table",
        initials = "ST",
        preview = "Sofia: I booked the window table for six. Bring something to share.",
        time = "Tue",
        avatarColors = listOf(Color(0xFFD97945), Color(0xFFE6A1A6)),
        unread = 4,
        isGroup = true,
        presence = "8 members",
        autoReply = "Adding you to the list. No crumbs on the tablecloth.",
        autoReplySender = "Sofia",
    ),
    GlassConversation(
        id = "nadia",
        name = "Nadia Okafor",
        initials = "NO",
        preview = "Sent you the keys for the Berlin apartment. Safe travels.",
        time = "Mon",
        avatarColors = listOf(Color(0xFF8B63D8), Color(0xFFD17EAF)),
        presence = "Last seen 18m ago",
        autoReply = "Anytime. Tell Berlin I said hello.",
    ),
)

val PreviewProfileName = "Mira Laurent"
val PreviewProfileInitials = "ML"
val PreviewSynaId = "SYNA · 7F3A · 92C1 · 4D08"
val PreviewHandle = "syna.id/mira.laurent"

/**
 * Holds the in-memory message state for the preview, keyed by conversation so
 * switching tabs does not lose a message the demo just sent.
 */
class GlassPreviewSession {
    private val threads = mutableStateMapOf<String, SnapshotStateList<GlassMessage>>()
    private val typingByConversation = mutableStateMapOf<String, Boolean>()
    private val draftByConversation = mutableStateMapOf<String, String>()

    fun messages(conversation: GlassConversation): SnapshotStateList<GlassMessage> =
        threads.getOrPut(conversation.id) {
            initialThread(conversation.id).toMutableStateList()
        }

    fun isTyping(conversation: GlassConversation): Boolean =
        typingByConversation.getOrPut(conversation.id) { conversation.typing }

    fun draft(conversation: GlassConversation): String =
        draftByConversation[conversation.id].orEmpty()

    fun setDraft(conversation: GlassConversation, text: String) {
        if (text.isEmpty()) {
            draftByConversation.remove(conversation.id)
        } else {
            draftByConversation[conversation.id] = text
        }
    }

    fun send(conversation: GlassConversation, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        messages(conversation).add(
            GlassMessage(
                id = "${conversation.id}-out-${System.nanoTime()}",
                text = trimmed,
                fromMe = true,
                time = "Now",
                read = false,
            ),
        )
        typingByConversation[conversation.id] = true
    }

    fun deliverReply(conversation: GlassConversation) {
        messages(conversation).add(
            GlassMessage(
                id = "${conversation.id}-in-${System.nanoTime()}",
                text = conversation.autoReply,
                fromMe = false,
                time = "Now",
                sender = conversation.autoReplySender,
            ),
        )
        typingByConversation[conversation.id] = false
    }
}

private fun initialThread(conversationId: String): List<GlassMessage> = when (conversationId) {
    "mira" -> listOf(
        GlassMessage(
            id = "mira-1",
            text = "Morning, you. I found the little bookshop by the canal — the one with the green door.",
            fromMe = false,
            time = "09:32",
        ),
        GlassMessage(
            id = "mira-2",
            text = "The one that smells like rain and old paper? I'm already jealous.",
            fromMe = true,
            time = "09:34",
            read = true,
        ),
        GlassMessage(
            id = "mira-3",
            text = "Exactly that one. I bought you a postcard. The owner asked if we were eloping.",
            fromMe = false,
            time = "09:36",
        ),
        GlassMessage(
            id = "mira-4",
            text = "Only if the postcard has a lighthouse on it.",
            fromMe = true,
            time = "09:37",
            read = true,
        ),
        GlassMessage(
            id = "mira-5",
            fromMe = false,
            time = "09:39",
            kind = GlassMessageKind.VOICE,
            voiceSeconds = 18,
        ),
        GlassMessage(
            id = "mira-6",
            text = "Meet me at the darkroom at seven? I'll bring coffee.",
            fromMe = true,
            time = "09:41",
            read = true,
        ),
        GlassMessage(
            id = "mira-7",
            text = "I'll be there. Bring the camera that makes me look mysterious.",
            fromMe = false,
            time = "09:42",
        ),
    )

    "atlas" -> listOf(
        GlassMessage(
            id = "atlas-1",
            text = "Uploaded the final type specimens for the winter issue. The hairlines are singing.",
            fromMe = false,
            time = "08:12",
            sender = "Noah",
        ),
        GlassMessage(
            id = "atlas-2",
            text = "Beautiful. I'll set the cover tonight and send proofs in the morning.",
            fromMe = false,
            time = "08:14",
            sender = "Iris",
        ),
        GlassMessage(
            id = "atlas-3",
            text = "I'll review the proofs before the press check.",
            fromMe = true,
            time = "08:20",
            read = true,
        ),
    )

    "elias" -> listOf(
        GlassMessage(
            id = "elias-1",
            fromMe = false,
            time = "Yesterday",
            kind = GlassMessageKind.VOICE,
            voiceSeconds = 42,
        ),
        GlassMessage(
            id = "elias-2",
            text = "Listened twice. The coda is perfect.",
            fromMe = true,
            time = "21:20",
            read = true,
        ),
        GlassMessage(
            id = "elias-3",
            text = "That's the take we're keeping, then.",
            fromMe = false,
            time = "21:22",
        ),
    )

    "sunday" -> listOf(
        GlassMessage(
            id = "sunday-1",
            text = "I booked the window table for six. Bring something to share.",
            fromMe = false,
            time = "Tue 18:05",
            sender = "Sofia",
        ),
        GlassMessage(
            id = "sunday-2",
            text = "I'm bringing the burnt basque cheesecake. Trust me.",
            fromMe = false,
            time = "Tue 18:11",
            sender = "Marcus",
        ),
        GlassMessage(
            id = "sunday-3",
            text = "I'll bring the good olive oil and a loaf that deserves it.",
            fromMe = true,
            time = "Tue 18:16",
            read = true,
        ),
    )

    "nadia" -> listOf(
        GlassMessage(
            id = "nadia-1",
            text = "Sent you the keys for the Berlin apartment. Safe travels.",
            fromMe = false,
            time = "Mon 07:47",
        ),
        GlassMessage(
            id = "nadia-2",
            text = "You're a lifesaver. I owe you a very long lunch.",
            fromMe = true,
            time = "Mon 07:52",
            read = true,
        ),
        GlassMessage(
            id = "nadia-3",
            text = "And a very good bottle of wine.",
            fromMe = true,
            time = "Mon 07:52",
            read = true,
        ),
    )

    else -> emptyList()
}
