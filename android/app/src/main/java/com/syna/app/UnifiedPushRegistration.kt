package com.syna.app

import android.content.Context
import android.util.Log
import com.syna.app.data.PushRegistrationPhase
import com.syna.app.data.PushRegistrationStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.unifiedpush.android.connector.UnifiedPush

/**
 * Registers this app with an installed UnifiedPush distributor.
 *
 * There is no Google/Firebase fallback. When no distributor is installed the
 * app keeps its existing WebSocket/REST foreground-service delivery and the
 * Settings sheet reports that push is unavailable. One connector instance
 * ("syna") is enough for the whole app: a wake request only tells the app to
 * sync, so it is not bound to one server or identity.
 */
object UnifiedPushRegistration {
    const val INSTANCE: String = "syna"
    private const val TAG = "SynaPush"
    private const val DISTRIBUTOR_LABEL = "Syna notifications"
    private const val REGISTRATION_TIMEOUT_MS = 20_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var timeoutJob: Job? = null

    /** Selects the saved or first available distributor and registers. */
    fun ensureRegistered(context: Context) {
        val appContext = context.applicationContext
        val distributors = runCatching { UnifiedPush.getDistributors(appContext) }
            .getOrDefault(emptyList())
        if (distributors.isEmpty()) {
            timeoutJob?.cancel()
            PushRegistrationStatus.markUnavailable("no distributor installed")
            return
        }
        val distributor = UnifiedPush.getSavedDistributor(appContext)
            ?.takeIf { it in distributors }
            ?: distributors.first()
        runCatching {
            UnifiedPush.saveDistributor(appContext, distributor)
            UnifiedPush.register(
                context = appContext,
                instance = INSTANCE,
                messageForDistributor = DISTRIBUTOR_LABEL,
                vapid = null,
            )
            if (PushRegistrationStatus.state.value.phase != PushRegistrationPhase.ACTIVE) {
                PushRegistrationStatus.markRegistering(distributor)
                timeoutJob?.cancel()
                timeoutJob = scope.launch {
                    delay(REGISTRATION_TIMEOUT_MS)
                    if (PushRegistrationStatus.state.value.phase ==
                        PushRegistrationPhase.REGISTERING
                    ) {
                        PushRegistrationStatus.markUnavailable("distributor did not respond")
                    }
                }
            }
        }.onFailure { failure ->
            // Never log the endpoint or any distributor registration material.
            Log.w(TAG, "UnifiedPush registration could not start: ${failure.javaClass.simpleName}")
            PushRegistrationStatus.markUnavailable("registration failed to start")
        }
    }

    /** Unregisters the app-wide connector instance, best effort. */
    fun unregister(context: Context) {
        timeoutJob?.cancel()
        runCatching { UnifiedPush.unregister(context.applicationContext, INSTANCE) }
            .onFailure { failure ->
                Log.w(TAG, "UnifiedPush unregister failed: ${failure.javaClass.simpleName}")
            }
        PushRegistrationStatus.markUnavailable("unregistered")
    }
}
