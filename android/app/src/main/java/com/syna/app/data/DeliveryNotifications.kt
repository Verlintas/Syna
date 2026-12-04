package com.syna.app.data

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-local identity epoch for notification reply/action PendingIntents.
 *
 * A notification posted before a process restart (or before a local wipe)
 * carries an epoch that no longer matches, so a stale PendingIntent cannot
 * mutate another identity's state. The token is deliberately not persisted:
 * a new process always starts with a fresh epoch, and the delivery service
 * clears stale notifications when it starts.
 */
object NotificationIdentityEpoch {
    const val EXTRA_DELIVERY_EPOCH = "com.syna.app.extra.DELIVERY_EPOCH"

    private val epoch = AtomicReference(newToken())

    fun current(): String = epoch.get()

    fun rotate(): String = newToken().also { epoch.set(it) }

    fun matches(supplied: String?): Boolean {
        val value = supplied?.trim().orEmpty()
        if (value.isEmpty()) return false
        return constantTimeEquals(value, epoch.get())
    }

    private fun newToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.toHex()
    }
}

/**
 * Nonce that makes the exported MainActivity's navigation extras internally
 * created only. It is stored in app-private preferences so launcher shortcuts
 * survive a process restart; a server switch or wipe rotates it and invalidates
 * every PendingIntent created before the change.
 */
object NavigationIntentTrust {
    const val EXTRA_NAVIGATION_NONCE = "com.syna.app.extra.NAVIGATION_NONCE"

    private const val PREFERENCES = "syna-navigation"
    private const val PREF_NONCE = "pending-intent-nonce"

    fun append(context: Context, intent: Intent): Intent {
        intent.putExtra(EXTRA_NAVIGATION_NONCE, secret(context))
        return intent
    }

    fun isTrusted(context: Context, intent: Intent): Boolean {
        val suppliedNonce = intent.getStringExtra(EXTRA_NAVIGATION_NONCE)
        val storedNonce = runCatching { secret(context) }.getOrNull()
        return NavigationIntentPolicy.isTrusted(
            hasNavigationExtras = true,
            suppliedNonce = suppliedNonce,
            expectedNonce = storedNonce,
            suppliedEpoch = intent.getStringExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH),
            expectedEpoch = NotificationIdentityEpoch.current(),
        )
    }

    fun rotate(context: Context) {
        getPreferences(context).edit().putString(PREF_NONCE, newToken()).commit()
    }

    private fun secret(context: Context): String {
        val prefs = getPreferences(context)
        prefs.getString(PREF_NONCE, null)?.takeIf { it.length >= 32 }?.let { return it }
        val generated = newToken()
        prefs.edit().putString(PREF_NONCE, generated).commit()
        return generated
    }

    private fun getPreferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun newToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.toHex()
    }
}

/**
 * Pure decision for an intent carrying navigation/server-switch/read extras.
 *
 * Missing ids are harmless and handled separately by the caller. Once
 * navigation extras exist, the intent must carry either the app-private nonce
 * used by launcher shortcuts or the current process notification epoch.
 */
internal object NavigationIntentPolicy {
    fun isTrusted(
        hasNavigationExtras: Boolean,
        suppliedNonce: String?,
        expectedNonce: String?,
        suppliedEpoch: String?,
        expectedEpoch: String?,
    ): Boolean {
        if (!hasNavigationExtras) return true
        if (matches(suppliedNonce, expectedNonce)) return true
        return matches(suppliedEpoch, expectedEpoch)
    }

    private fun matches(supplied: String?, expected: String?): Boolean {
        val value = supplied?.trim().orEmpty()
        val target = expected?.trim().orEmpty()
        if (value.isEmpty() || target.isEmpty()) return false
        return constantTimeEquals(value, target)
    }
}

internal fun constantTimeEquals(first: String, second: String): Boolean =
    MessageDigest.isEqual(
        first.toByteArray(Charsets.UTF_8),
        second.toByteArray(Charsets.UTF_8),
    )

/**
 * Notification/dedupe cleanup and preference names shared with
 * [com.syna.app.SynaDeliveryService].
 *
 * Name/server/message metadata lives in the `syna-delivery` preferences so a
 * process restart can avoid replaying old alerts. Wiping an account or removing
 * the last server must delete that file even when the delivery service is not
 * running.
 */
object DeliveryNotifications {
    const val PREFERENCES = "syna-delivery"
    const val PREF_SEEN_MESSAGE_KEYS = "seen-message-keys"
    const val PREF_HIGH_WATER_PREFIX = "high-water:"

    private const val REPLY_FAILURE_NOTIFICATION_ID_BASE = 2_100_000

    /** Cancels message/summary/reply-failure notifications and clears dedupe metadata. */
    fun clearAll(context: Context) {
        cancelMessageNotifications(context)
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        NotificationIdentityEpoch.rotate()
        NavigationIntentTrust.rotate(context)
    }

    /**
     * Clears only one server's notifications and dedupe entries. Used when a
     * non-last server is removed while other notifications remain valid.
     */
    fun clearServer(context: Context, serverId: String, conversationIds: Iterable<String>) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager != null) {
            for (conversationId in conversationIds) {
                if (conversationId.isBlank()) continue
                manager.cancel(notificationIdFor(serverId, conversationId))
                manager.cancel(replyFailureNotificationIdFor(serverId, conversationId))
            }
            manager.cancel(notificationSummaryIdFor(serverId))
        }
        clearServerDedupe(context, serverId)
    }

    fun clearServerDedupe(context: Context, serverId: String) {
        if (serverId.isBlank()) return
        val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val prefix = "$serverId:"
        val existing = prefs.getString(PREF_SEEN_MESSAGE_KEYS, null)
        val kept = existing
            ?.split('\n')
            ?.filter { it.isNotBlank() && !it.startsWith(prefix) }
            ?: emptyList()
        val editor = prefs.edit()
        if (kept.isEmpty()) {
            editor.remove(PREF_SEEN_MESSAGE_KEYS)
        } else {
            editor.putString(PREF_SEEN_MESSAGE_KEYS, kept.joinToString("\n"))
        }
        editor.remove(highWaterPreferenceKey(serverId)).commit()
    }

    fun highWaterPreferenceKey(serverId: String): String = PREF_HIGH_WATER_PREFIX + serverId

    fun replyFailureNotificationIdFor(serverId: String, conversationId: String): Int {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("reply-failure\u0000$serverId\u0000$conversationId".toByteArray(Charsets.UTF_8))
        var hash = 0
        for (index in 0 until 4) {
            hash = (hash shl 8) or (digest[index].toInt() and 0xff)
        }
        return REPLY_FAILURE_NOTIFICATION_ID_BASE + ((hash and 0x7fffffff) % 1_000_000)
    }

    private fun cancelMessageNotifications(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (active in manager.activeNotifications) {
            if (active.id >= MESSAGE_NOTIFICATION_ID_BASE) {
                manager.cancel(active.id)
            }
        }
    }
}
