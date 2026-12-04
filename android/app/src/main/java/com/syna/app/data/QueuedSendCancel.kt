package com.syna.app.data

/** Why [PersistedState.cancelQueuedSend] refused to cancel a message. */
internal enum class QueuedSendCancelRejection {
    WRONG_SERVER,
    NOT_FOUND,
    NOT_QUEUED,
    IN_FLIGHT,
}

/**
 * Result of cancelling one queued outgoing message.
 *
 * The encrypted outbox entry is removed, but the ratchet/MLS state is copied
 * unchanged: rolling it back would reuse a chain step and nonce. The cancelled
 * message remains in local history.
 */
internal sealed class QueuedSendCancelResult {
    data class Cancelled(
        val state: PersistedState,
        /**
         * Pending attachment uploads that belonged to this message. Their
         * staging files are removed locally; a blob still referenced by the
         * cancelled message (or another message) is never deleted.
         */
        val discardedUploads: List<PendingAttachmentUpload>,
    ) : QueuedSendCancelResult()

    data class Rejected(val reason: QueuedSendCancelRejection) : QueuedSendCancelResult()
}

/** User-facing rejection text for a refused queued-message cancel. */
internal fun queuedSendCancelMessage(reason: QueuedSendCancelRejection): String = when (reason) {
    QueuedSendCancelRejection.WRONG_SERVER -> "This conversation belongs to another server."
    QueuedSendCancelRejection.NOT_FOUND -> "That message is no longer available."
    QueuedSendCancelRejection.NOT_QUEUED -> "Only a queued message can be cancelled."
    QueuedSendCancelRejection.IN_FLIGHT ->
        "This message is already sending and can no longer be cancelled."
}

/**
 * Removes exactly one queued message from the durable outbox and marks it
 * [MessageStatus.CANCELLED].
 *
 * A direct message removes its [PendingSend] entries. An MLS group message
 * removes [PendingMlsSend] entries that carry this message's id or protocol id
 * (never a commit/welcome for another operation). Queued reactions and edits
 * targeting the same stable message reference in the same conversation are
 * dropped as well; entries for other messages are untouched. A status of
 * [MessageStatus.SENDING] is in flight and is always refused.
 *
 * Pending attachment uploads are matched by blob id plus the queueing
 * conversation, so an upload for a different chat cannot be discarded by id
 * alone. The caller deletes only the returned uploads' staging files.
 */
internal fun PersistedState.cancelQueuedSend(
    messageId: String,
    expectedServerId: String? = null,
): QueuedSendCancelResult {
    if (expectedServerId != null &&
        !expectedServerId.trim().equals(serverIdHex.trim(), ignoreCase = true)
    ) {
        return QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.WRONG_SERVER)
    }
    val normalizedId = messageId.trim()
    if (normalizedId.isEmpty()) {
        return QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.NOT_FOUND)
    }
    val message = messages.firstOrNull { it.id == normalizedId }
        ?: return QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.NOT_FOUND)
    if (!message.outgoing) {
        return QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.NOT_QUEUED)
    }
    when (message.status) {
        MessageStatus.QUEUED -> Unit
        MessageStatus.SENDING ->
            return QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.IN_FLIGHT)
        else -> return QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.NOT_QUEUED)
    }

    val conversationId = message.groupIdHex ?: message.peerIdHex
    val targetRef = message.reactionTargetRef()
    val protocolId = message.protocolId
    val attachmentBlobId = message.attachment?.blobId
    val discardedUploads = if (attachmentBlobId.isNullOrBlank()) {
        emptyList()
    } else {
        pendingAttachmentUploads.filter { upload ->
            upload.blobId.equals(attachmentBlobId, ignoreCase = true) &&
                upload.peerIdHex.equals(message.peerIdHex, ignoreCase = true) &&
                if (message.groupIdHex == null) {
                    upload.groupIdHex == null
                } else {
                    upload.groupIdHex?.equals(message.groupIdHex, ignoreCase = true) == true
                }
        }
    }
    val discardedUploadIds = discardedUploads.map { it.uploadId }.toSet()

    val updated = copy(
        messages = messages.map {
            if (it.id == message.id) it.copy(status = MessageStatus.CANCELLED) else it
        },
        // A direct send may have several recipient envelopes (legacy group
        // fan-out). Every entry for this exact local message id belongs to it.
        pendingSends = pendingSends.filterNot { it.messageId == message.id },
        pendingMlsSends = pendingMlsSends.filterNot { pending ->
            // Only application entries carrying this exact message id or
            // protocol id are cancelled; commits/welcomes never match.
            pending.groupIdHex.equals(message.groupIdHex.orEmpty(), ignoreCase = true) &&
                (pending.messageId == message.id ||
                    (protocolId != null && pending.messageId == protocolId))
        },
        pendingReactions = if (targetRef == null) {
            pendingReactions
        } else {
            pendingReactions.filterNot {
                it.chatIdHex.equals(conversationId, ignoreCase = true) &&
                    it.targetRef == targetRef
            }
        },
        pendingEdits = if (targetRef == null) {
            pendingEdits
        } else {
            pendingEdits.filterNot {
                it.chatIdHex.equals(conversationId, ignoreCase = true) &&
                    it.targetRef == targetRef
            }
        },
        pendingAttachmentUploads = pendingAttachmentUploads.filterNot {
            it.uploadId in discardedUploadIds
        },
    )
    return QueuedSendCancelResult.Cancelled(updated, discardedUploads)
}
