package com.syna.app

import com.syna.app.data.PersistedState
import com.syna.app.data.contactFor
import com.syna.app.data.groupFor

/**
 * Pure policy for notification actions that act without opening the app.
 *
 * Android notification code lives in [SynaDeliveryService] and
 * [NotificationActionReceiver]; this file stays free of Android imports so the
 * untrusted-extras validation, active-server check, and 1:1/group routing can
 * be exercised by JVM unit tests.
 */

/** Maximum accepted action server id length in UTF-16 code units. */
const val MAX_NOTIFICATION_ACTION_ID_CHARS = 256

/** Intent contract shared by the notifier, receiver, and delivery service. */
object NotificationActionContract {
    const val ACTION_MARK_READ = "com.syna.app.action.MARK_READ"
    const val ACTION_ARCHIVE = "com.syna.app.action.ARCHIVE"
    const val EXTRA_SERVER_ID = "com.syna.app.extra.ACTION_SERVER_ID"
    const val EXTRA_CONVERSATION_ID = "com.syna.app.extra.ACTION_CONVERSATION_ID"
}

/** Supported child-notification actions, in stable request-code order. */
enum class NotificationAction(
    val intentAction: String,
    val label: String,
) {
    MARK_READ(NotificationActionContract.ACTION_MARK_READ, "Mark read"),
    ARCHIVE(NotificationActionContract.ACTION_ARCHIVE, "Archive");

    companion object {
        /** Resolves only the exact canonical action strings this app posts. */
        fun fromIntentAction(action: String?): NotificationAction? =
            entries.firstOrNull { it.intentAction == action }
    }
}

/** A conversation that may receive notification actions. */
enum class NotificationConversationKind { DIRECT, GROUP }

enum class NotificationActionRejection {
    UNKNOWN_ACTION,
    MISSING_SERVER_ID,
    SERVER_ID_TOO_LONG,
    MISSING_CONVERSATION_ID,
    CONVERSATION_ID_TOO_LONG,
}

sealed interface NotificationActionValidation {
    /** Validated, trimmed ids that are safe to hand to the service. */
    data class Valid(
        val action: NotificationAction,
        val serverId: String,
        val conversationId: String,
    ) : NotificationActionValidation

    data class Invalid(val reason: NotificationActionRejection) : NotificationActionValidation
}

object NotificationActionPolicy {
    /**
     * Validates the untrusted extras delivered by a notification action.
     *
     * Ids are trimmed before the bounds check so the accepted values are
     * exactly what the service will use. Nothing here reads or logs message
     * content; the action path never carries any.
     */
    fun validate(
        action: String?,
        serverId: String?,
        conversationId: String?,
    ): NotificationActionValidation {
        val parsedAction = NotificationAction.fromIntentAction(action)
            ?: return NotificationActionValidation.Invalid(
                NotificationActionRejection.UNKNOWN_ACTION,
            )

        val server = serverId?.trim().orEmpty()
        if (server.isEmpty()) {
            return NotificationActionValidation.Invalid(
                NotificationActionRejection.MISSING_SERVER_ID,
            )
        }
        if (server.length > MAX_NOTIFICATION_ACTION_ID_CHARS) {
            return NotificationActionValidation.Invalid(
                NotificationActionRejection.SERVER_ID_TOO_LONG,
            )
        }

        val conversation = conversationId?.trim().orEmpty()
        if (conversation.isEmpty()) {
            return NotificationActionValidation.Invalid(
                NotificationActionRejection.MISSING_CONVERSATION_ID,
            )
        }
        if (conversation.length > MAX_NOTIFICATION_ACTION_ID_CHARS) {
            return NotificationActionValidation.Invalid(
                NotificationActionRejection.CONVERSATION_ID_TOO_LONG,
            )
        }

        return NotificationActionValidation.Valid(
            action = parsedAction,
            serverId = server,
            conversationId = conversation,
        )
    }

    /**
     * Resolves a conversation only when it exists in the supplied (active
     * server) snapshot. Groups win over contacts on the unlikely id collision,
     * matching reply routing.
     */
    fun conversationKindFor(
        state: PersistedState,
        conversationId: String,
    ): NotificationConversationKind? {
        val id = conversationId.trim()
        if (id.isEmpty()) return null
        return when {
            state.groupFor(id) != null -> NotificationConversationKind.GROUP
            state.contactFor(id) != null -> NotificationConversationKind.DIRECT
            else -> null
        }
    }

    /**
     * Actions are offered and executed only for a conversation that still
     * exists on the active server. A server switch after the notification was
     * posted drops the action silently.
     */
    fun isEligible(
        serverId: String,
        activeServerId: String,
        repositoryReady: Boolean,
        conversationKind: NotificationConversationKind?,
    ): Boolean {
        if (!repositoryReady || conversationKind == null) return false
        val server = serverId.trim()
        val active = activeServerId.trim()
        return server.isNotEmpty() && active.isNotEmpty() &&
            server.equals(active, ignoreCase = true)
    }

    /**
     * Stable PendingIntent request code for one notification id and action.
     * Child notification ids stay below 1,002,000, so this stays well inside
     * the Int range while remaining disjoint from reply/dismiss request codes.
     */
    fun requestCodeFor(notificationId: Int, action: NotificationAction): Int =
        notificationId * ACTION_REQUEST_CODE_STRIDE + ACTION_REQUEST_CODE_OFFSET + action.ordinal

    private const val ACTION_REQUEST_CODE_STRIDE = 8
    private const val ACTION_REQUEST_CODE_OFFSET = 1
}
