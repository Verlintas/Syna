package com.syna.app

import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.syna.app.data.PushRegistrationStatus
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * Receives UnifiedPush connector events on a non-exported service.
 *
 * A push message is only a wake hint. The payload may name a mailbox or group,
 * but Syna never parses message content from it, never renders a notification
 * from it, and never logs the endpoint. All message notification selection
 * still happens in [SynaDeliveryService] from authenticated WebSocket/REST
 * data, so a push cannot duplicate a notification.
 */
class SynaPushService : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val application = application as SynaApplication
        application.repository.onUnifiedPushEndpoint(endpoint.url, instance)
    }

    override fun onMessage(message: PushMessage, instance: String) {
        // Intentionally ignore content. Start the existing delivery service and
        // a bounded in-process sync window; both use the authenticated relay
        // channels for the actual data.
        wakeDelivery()
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        PushRegistrationStatus.markFailed(reason.name.lowercase())
    }

    override fun onUnregistered(instance: String) {
        val application = application as SynaApplication
        application.repository.onUnifiedPushUnregistered()
        PushRegistrationStatus.markUnavailable("distributor unregistered")
    }

    override fun onTempUnavailable(instance: String) {
        // The connector may call onNewEndpoint with a temporary fallback
        // endpoint. Until then the foreground service keeps delivering.
        PushRegistrationStatus.markFailed("distributor temporarily unavailable")
    }

    private fun wakeDelivery() {
        val application = application as SynaApplication
        application.repository.wakeFromPush()
        val intent = Intent(this, SynaDeliveryService::class.java)
            .putExtra(EXTRA_PUSH_WAKE, true)
        runCatching { ContextCompat.startForegroundService(this, intent) }
            .onFailure { failure ->
                // Android 12+ may refuse a background FGS start. The repository
                // wake window above still polls while this process is alive.
                Log.i(TAG, "Push delivery service start deferred: ${failure.javaClass.simpleName}")
            }
    }

    companion object {
        const val EXTRA_PUSH_WAKE = "com.syna.app.extra.PUSH_WAKE"
        private const val TAG = "SynaPush"
    }
}
