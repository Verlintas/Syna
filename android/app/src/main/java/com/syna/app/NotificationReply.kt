package com.syna.app

import com.syna.app.data.PersistedState

/**
 * Pure policy for notification direct replies.
 *
 * Android notification code lives in [SynaDeliveryService] and
 * [NotificationReplyReceiver]; this file stays free of Android imports so the
 * validation and routing rules can be exercised by JVM unit tests.
 */

const val MESSAGE_NOTIFICATION_CHANNEL_ID = "syna-messages"

/** Maximum accepted server id length in UTF-16 code units. */
const val MAX_REPLY_SERVER_ID_CHARS = 256

/** Maximum accepted conversation id length in UTF-16 code units. */
const val MAX_REPLY_CONVERSATION_ID_CHARS = 256

/** Same text limit as [com.syna.app.data.SynaRepository.sendMessage]. */
const val MAX_REPLY_TEXT_SCALARS = 8_000

/** Same UTF-8 byte limit as [com.syna.app.data.SynaRepository.sendMessage]. */
const val MAX_REPLY_TEXT_BYTES = 16_000

/** Intent and RemoteInput contract shared by the notifier and the receiver. */
object NotificationReplyContract {
    const val ACTION_SEND_REPLY = "com.syna.app.action.SEND_REPLY"
    const val REMOTE_INPUT_KEY = "com.syna.app.remoteinput.REPLY_TEXT"
    const val REMOTE_INPUT_LABEL = "Reply"
    const val EXTRA_SERVER_ID = "com.syna.app.extra.REPLY_SERVER_ID"
    const val EXTRA_CONVERSATION_ID = "com.syna.app.extra.REPLY_CONVERSATION_ID"
    const val EXTRA_TEXT = "com.syna.app.extra.REPLY_TEXT"
}

enum class ReplyTarget { PEER, GROUP }

/** A validated reply, already trimmed and bounded. */
data class NotificationReply(
    val serverId: String,
    val conversationId: String,
    val text: String,
    val isGroup: Boolean,
) {
    val target: ReplyTarget
        get() = NotificationReplyPolicy.targetFor(isGroup)
}

/** Where a validated reply must be sent. */
data class ReplyDestination(
    val target: ReplyTarget,
    val conversationId: String,
)

enum class ReplyRejection {
    MISSING_SERVER_ID,
    SERVER_ID_TOO_LONG,
    MISSING_CONVERSATION_ID,
    CONVERSATION_ID_TOO_LONG,
    EMPTY_TEXT,
    TEXT_TOO_LONG,
}

sealed interface ReplyValidation {
    data class Valid(val reply: NotificationReply) : ReplyValidation

    data class Invalid(val reason: ReplyRejection) : ReplyValidation
}

/** Privacy-safe failure copy. It never receives or repeats message text. */
data class ReplyFailureCopy(
    val title: String,
    val text: String,
)

object NotificationReplyPolicy {
    /**
     * Validates the untrusted extras delivered by the notification receiver.
     * Text is trimmed before the length checks so a whitespace-only reply is
     * rejected and the accepted value is exactly what will be sent.
     */
    fun validate(
        serverId: String?,
        conversationId: String?,
        text: String?,
        isGroup: Boolean = false,
    ): ReplyValidation {
        val server = serverId?.trim().orEmpty()
        if (server.isEmpty()) return ReplyValidation.Invalid(ReplyRejection.MISSING_SERVER_ID)
        if (server.length > MAX_REPLY_SERVER_ID_CHARS) {
            return ReplyValidation.Invalid(ReplyRejection.SERVER_ID_TOO_LONG)
        }

        val conversation = conversationId?.trim().orEmpty()
        if (conversation.isEmpty()) {
            return ReplyValidation.Invalid(ReplyRejection.MISSING_CONVERSATION_ID)
        }
        if (conversation.length > MAX_REPLY_CONVERSATION_ID_CHARS) {
            return ReplyValidation.Invalid(ReplyRejection.CONVERSATION_ID_TOO_LONG)
        }

        val body = text?.trim().orEmpty()
        if (body.isEmpty()) return ReplyValidation.Invalid(ReplyRejection.EMPTY_TEXT)
        if (body.codePointCount(0, body.length) > MAX_REPLY_TEXT_SCALARS) {
            return ReplyValidation.Invalid(ReplyRejection.TEXT_TOO_LONG)
        }
        if (body.toByteArray(Charsets.UTF_8).size > MAX_REPLY_TEXT_BYTES) {
            return ReplyValidation.Invalid(ReplyRejection.TEXT_TOO_LONG)
        }

        return ReplyValidation.Valid(
            NotificationReply(
                serverId = server,
                conversationId = conversation,
                text = body,
                isGroup = isGroup,
            ),
        )
    }

    /**
     * Direct reply is only offered for a child notification that belongs to the
     * active server while the repository is ready, and only for a conversation
     * the repository can still route.
     */
    fun isEligible(
        serverId: String,
        activeServerId: String,
        repositoryReady: Boolean,
        conversationExists: Boolean,
    ): Boolean {
        if (!repositoryReady || !conversationExists) return false
        val server = serverId.trim()
        val active = activeServerId.trim()
        return server.isNotEmpty() && active.isNotEmpty() && server.equals(active, ignoreCase = true)
    }

    fun targetFor(isGroup: Boolean): ReplyTarget =
        if (isGroup) ReplyTarget.GROUP else ReplyTarget.PEER

    fun destinationFor(conversationId: String, isGroup: Boolean): ReplyDestination =
        ReplyDestination(target = targetFor(isGroup), conversationId = conversationId)

    /**
     * Minimal failure copy for the shade. It intentionally has no parameter for
     * message text so the user's reply can never be echoed into a notification.
     */
    fun failureCopy(hideDetails: Boolean): ReplyFailureCopy = if (hideDetails) {
        ReplyFailureCopy(
            title = "Syna",
            text = "Reply not sent. Open Syna to try again.",
        )
    } else {
        ReplyFailureCopy(
            title = "Reply not sent",
            text = "Open Syna to try again.",
        )
    }

    /**
     * The flat state mirrors the active server; [PersistedState.activeServerId]
     * covers the background-sync window where an inactive snapshot is loaded.
     */
    fun activeServerIdFor(state: PersistedState): String =
        state.serverIdHex
            .ifBlank { state.activeServerId }
            .ifBlank { state.serverUrl }
            .trim()
}
