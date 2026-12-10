package com.syna.app.data

/**
 * Pure decisions for the user-facing push switch (MET-06).
 *
 * The relay stores one UnifiedPush wake endpoint per identity. Keeping it is a
 * privacy trade: the distributor sees wake timing and frequency, so the user
 * must be able to remove it without signing out. This object holds the rules so
 * they can be tested without Android or a network.
 */
object PushDeliveryPolicy {
    /** What to do with the relay endpoint when the switch changes. */
    enum class ToggleAction {
        /** Keep or create the endpoint. */
        REGISTER,

        /** Delete the endpoint from the relay; delivery falls back to the app. */
        UNREGISTER,

        /** Nothing to do: no session, or the state already matches. */
        NONE,
    }

    /**
     * Whether the endpoint should be maintained at all.
     *
     * All three conditions are required: the user has not disabled push, a
     * distributor gave us an endpoint, and there is a live relay session to
     * register it with.
     */
    fun shouldMaintainEndpoint(
        enabled: Boolean,
        hasEndpoint: Boolean,
        hasSession: Boolean,
    ): Boolean = enabled && hasEndpoint && hasSession

    /**
     * The action a switch transition requires.
     *
     * Disabling always tries to unregister, even when no endpoint is cached
     * locally: the relay may still hold one from an earlier launch, and leaving
     * it behind would contradict the setting.
     */
    fun toggleAction(
        wasEnabled: Boolean,
        enabled: Boolean,
        hasSession: Boolean,
    ): ToggleAction = when {
        !hasSession -> ToggleAction.NONE
        wasEnabled == enabled -> ToggleAction.NONE
        enabled -> ToggleAction.REGISTER
        else -> ToggleAction.UNREGISTER
    }
}
