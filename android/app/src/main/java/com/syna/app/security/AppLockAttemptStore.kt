package com.syna.app.security

import android.content.Context

/**
 * Persists [AppLockThrottleState] in app-private preferences.
 *
 * The value is not secret: it is a counter and a deadline, and it must survive
 * process death to make the cooldown real. Nothing about the device credential
 * or a PIN is stored. The platform remains the verifier; this only limits how
 * often a dismissed prompt may be retried.
 */
class AppLockAttemptStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun load(nowMs: Long = System.currentTimeMillis()): AppLockThrottleState {
        val state = AppLockThrottleState(
            failedAttempts = prefs.getInt(PREF_FAILURES, 0),
            lockedUntilMs = prefs.getLong(PREF_LOCKED_UNTIL, 0L),
        )
        return AppLockThrottle.afterCooldown(state, nowMs)
    }

    fun recordFailure(nowMs: Long = System.currentTimeMillis()): AppLockThrottleState {
        val next = AppLockThrottle.onFailure(load(nowMs), nowMs)
        save(next)
        return next
    }

    fun recordSuccess() {
        save(AppLockThrottle.onSuccess())
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private fun save(state: AppLockThrottleState) {
        prefs.edit()
            .putInt(PREF_FAILURES, state.failedAttempts)
            .putLong(PREF_LOCKED_UNTIL, state.lockedUntilMs)
            .apply()
    }

    private companion object {
        const val PREFERENCES = "syna-app-lock-attempts"
        const val PREF_FAILURES = "failed-attempts"
        const val PREF_LOCKED_UNTIL = "locked-until-ms"
    }
}
