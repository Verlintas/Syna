package com.syna.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.syna.app.data.NotificationIdentityEpoch
import com.syna.app.data.Phase
import java.security.MessageDigest

/**
 * Receives the text filled into a notification's RemoteInput.
 *
 * This is retained only for PendingIntents minted by older app versions. Such
 * intents carry no process/identity epoch, so they fail closed and never send.
 * New notifications target [SynaNotificationReceiver] instead.
 *
 * The receiver is not exported and is only reached through an explicit
 * PendingIntent. It validates the untrusted extras, drops replies for a server
 * that is no longer active, and hands the accepted IDs/text to the foreground
 * delivery service, which performs the actual suspend send on its own scope.
 */
class NotificationReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != NotificationReplyContract.ACTION_SEND_REPLY) return
        // Legacy notifications predate the epoch. A missing or stale epoch must
        // never mutate identity state; the content intent can still open Syna.
        val epoch = intent.getStringExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH)
            ?: return
        if (!NotificationIdentityEpoch.matches(epoch)) return

        val remoteInput = RemoteInput.getResultsFromIntent(intent)
        val validation = NotificationReplyPolicy.validate(
            serverId = intent.getStringExtra(NotificationReplyContract.EXTRA_SERVER_ID),
            conversationId = intent.getStringExtra(NotificationReplyContract.EXTRA_CONVERSATION_ID),
            text = remoteInput
                ?.getCharSequence(NotificationReplyContract.REMOTE_INPUT_KEY)
                ?.toString(),
        )
        val reply = (validation as? ReplyValidation.Valid)?.reply ?: return

        val snapshot = (context.applicationContext as? SynaApplication)
            ?.repository
            ?.snapshot
            ?.value
        if (snapshot != null &&
            snapshot.phase == Phase.READY &&
            snapshot.state.onboardingComplete
        ) {
            val activeServerId = NotificationReplyPolicy.activeServerIdFor(snapshot.state)
            if (!NotificationReplyPolicy.isEligible(
                    serverId = reply.serverId,
                    activeServerId = activeServerId,
                    repositoryReady = true,
                    conversationExists = true,
                )
            ) {
                // The user switched servers after this notification was posted.
                // Drop silently: never send this text to the new server and
                // never log it.
                return
            }
        }

        val serviceIntent = Intent(context, SynaDeliveryService::class.java).apply {
            action = NotificationReplyContract.ACTION_SEND_REPLY
            setPackage(context.packageName)
            putExtra(NotificationReplyContract.EXTRA_SERVER_ID, reply.serverId)
            putExtra(NotificationReplyContract.EXTRA_CONVERSATION_ID, reply.conversationId)
            putExtra(NotificationReplyContract.EXTRA_TEXT, reply.text)
            putExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH, epoch)
        }
        runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
            .onFailure {
                postReplyFailureNotification(
                    context = context,
                    serverId = reply.serverId,
                    conversationId = reply.conversationId,
                    hideDetails = snapshot?.state?.settings?.hideNotificationDetails ?: true,
                )
            }
    }
}

/** Stable failure id, disjoint from child ids and per-server summaries. */
internal fun replyFailureNotificationIdFor(serverId: String, conversationId: String): Int {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("reply-failure\u0000$serverId\u0000$conversationId".toByteArray(Charsets.UTF_8))
    var hash = 0
    for (index in 0 until 4) {
        hash = (hash shl 8) or (digest[index].toInt() and 0xff)
    }
    return REPLY_FAILURE_NOTIFICATION_ID_BASE + ((hash and 0x7fffffff) % 1_000_000)
}

/**
 * Posts or updates a minimal failure notice. It deliberately takes no message
 * text, so a reply can never be echoed into the shade or a log.
 */
internal fun postReplyFailureNotification(
    context: Context,
    serverId: String,
    conversationId: String,
    hideDetails: Boolean,
): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.POST_NOTIFICATIONS,
        ) != PackageManager.PERMISSION_GRANTED
    ) {
        return false
    }
    val notificationId = replyFailureNotificationIdFor(serverId, conversationId)
    ensureMessageChannel(context)
    val contentIntent = PendingIntent.getActivity(
        context,
        notificationId,
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(SynaNavigation.EXTRA_PEER_ID, conversationId)
            putExtra(SynaNavigation.EXTRA_SERVER_ID, serverId)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val copy = NotificationReplyPolicy.failureCopy(hideDetails)
    val notification = NotificationCompat.Builder(context, MESSAGE_NOTIFICATION_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(copy.title)
        .setContentText(copy.text)
        .setContentIntent(contentIntent)
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setCategory(NotificationCompat.CATEGORY_ERROR)
        .setVisibility(
            if (hideDetails) NotificationCompat.VISIBILITY_SECRET
            else NotificationCompat.VISIBILITY_PRIVATE,
        )
        .setShowWhen(false)
        .build()
    return runCatching {
        NotificationManagerCompat.from(context).notify(notificationId, notification)
        true
    }.getOrDefault(false)
}

internal fun cancelReplyFailureNotification(
    context: Context,
    serverId: String,
    conversationId: String,
) {
    NotificationManagerCompat.from(context)
        .cancel(replyFailureNotificationIdFor(serverId, conversationId))
}

/** Idempotent fallback for the rare start-service failure before onCreate. */
private fun ensureMessageChannel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    if (manager.getNotificationChannel(MESSAGE_NOTIFICATION_CHANNEL_ID) != null) return
    manager.createNotificationChannel(
        NotificationChannel(
            MESSAGE_NOTIFICATION_CHANNEL_ID,
            "Messages",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "New message alerts without message content."
        },
    )
}

private const val REPLY_FAILURE_NOTIFICATION_ID_BASE = 2_100_000
