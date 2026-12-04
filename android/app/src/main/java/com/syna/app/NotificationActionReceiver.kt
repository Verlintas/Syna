package com.syna.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.syna.app.data.NotificationIdentityEpoch
import com.syna.app.data.Phase

/**
 * Receives "Mark read" and "Archive" taps from a child message notification.
 *
 * This is retained only for PendingIntents minted by older app versions. Such
 * intents carry no process/identity epoch, so they fail closed and never mutate
 * read or archive state. New notifications target [SynaNotificationReceiver].
 *
 * The receiver is not exported and is reached only through an explicit,
 * immutable PendingIntent. It validates the untrusted extras, drops an action
 * for a server that is no longer active, and asks the foreground delivery
 * service to perform it on the service's own scope. The service intent carries
 * only the action and the two ids; no message text exists on this path.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Legacy notifications predate the epoch. A missing or stale epoch must
        // never mark read or archive; the content intent can still open Syna.
        val epoch = intent.getStringExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH)
            ?: return
        if (!NotificationIdentityEpoch.matches(epoch)) return

        val validation = NotificationActionPolicy.validate(
            action = intent.action,
            serverId = intent.getStringExtra(NotificationActionContract.EXTRA_SERVER_ID),
            conversationId = intent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_ID),
        )
        val action = (validation as? NotificationActionValidation.Valid) ?: return

        // When the repository is already ready, drop a notification whose
        // server was switched away before the tap. If the service is not
        // running the snapshot is still LOADING and the service performs the
        // same check after restoring.
        val snapshot = (context.applicationContext as? SynaApplication)
            ?.repository
            ?.snapshot
            ?.value
        if (snapshot != null &&
            snapshot.phase == Phase.READY &&
            snapshot.state.onboardingComplete
        ) {
            val kind = NotificationActionPolicy.conversationKindFor(
                snapshot.state,
                action.conversationId,
            )
            if (!NotificationActionPolicy.isEligible(
                    serverId = action.serverId,
                    activeServerId = NotificationReplyPolicy.activeServerIdFor(snapshot.state),
                    repositoryReady = true,
                    conversationKind = kind,
                )
            ) {
                return
            }
        }

        val serviceIntent = Intent(context, SynaDeliveryService::class.java).apply {
            this.action = action.action.intentAction
            setPackage(context.packageName)
            putExtra(NotificationActionContract.EXTRA_SERVER_ID, action.serverId)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_ID, action.conversationId)
            putExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH, epoch)
        }
        runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
    }
}
