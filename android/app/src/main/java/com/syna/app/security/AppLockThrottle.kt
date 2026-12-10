package com.syna.app.security

/**
 * Pure retry throttle for the app-lock credential prompt (CLI-03).
 *
 * Syna's app lock delegates the actual verification to Android
 * (`KeyguardManager.createConfirmDeviceCredentialIntent`), and the platform
 * already throttles device-credential attempts. A dismissed prompt, however,
 * can be retried as fast as the user can tap "Unlock". This cooldown adds a
 * persistent, monotonic-deadline backoff on top so a shoulder-surfer cannot
 * brute-force a short PIN by cancelling and retrying, and so a killed process
 * does not reset the counter.
 *
 * The state is plain data; [AppLockAttemptStore] persists it in app-private
 * preferences. No PIN, passcode or hash of one is ever stored.
 */
data class AppLockThrottleState(
    val failedAttempts: Int = 0,
    /** Wall-clock millisecond deadline; 0 means no cooldown. */
    val lockedUntilMs: Long = 0L,
) {
    fun remainingMs(nowMs: Long): Long = (lockedUntilMs - nowMs).coerceAtLeast(0L)

    fun isLockedOut(nowMs: Long): Boolean = remainingMs(nowMs) > 0L
}

object AppLockThrottle {
    /** Failures tolerated before a cooldown starts. */
    const val FREE_ATTEMPTS = 3

    /** Base cooldown, doubled per extra failure. */
    const val BASE_COOLDOWN_MS = 30_000L

    /** Upper bound so a user is never locked out indefinitely. */
    const val MAX_COOLDOWN_MS = 15 * 60_000L

    /** Records one failed credential confirmation at [nowMs]. */
    fun onFailure(state: AppLockThrottleState, nowMs: Long): AppLockThrottleState {
        val failures = state.failedAttempts + 1
        return if (failures <= FREE_ATTEMPTS) {
            AppLockThrottleState(failedAttempts = failures, lockedUntilMs = state.lockedUntilMs)
        } else {
            AppLockThrottleState(
                failedAttempts = failures,
                lockedUntilMs = nowMs + cooldownFor(failures),
            )
        }
    }

    /** Records a successful unlock and clears the counter. */
    fun onSuccess(): AppLockThrottleState = AppLockThrottleState()

    fun cooldownFor(failures: Int): Long {
        val over = (failures - FREE_ATTEMPTS - 1).coerceAtLeast(0)
        return (BASE_COOLDOWN_MS shl over.coerceAtMost(5)).coerceAtMost(MAX_COOLDOWN_MS)
    }

    /** True when the prompt may be shown now. */
    fun canAttempt(state: AppLockThrottleState, nowMs: Long): Boolean = !state.isLockedOut(nowMs)

    /**
     * Decays the counter once a cooldown has fully elapsed, so one past mistake
     * does not permanently lower the daily budget.
     */
    fun afterCooldown(state: AppLockThrottleState, nowMs: Long): AppLockThrottleState =
        if (state.lockedUntilMs > 0L && nowMs >= state.lockedUntilMs) {
            AppLockThrottleState(failedAttempts = FREE_ATTEMPTS, lockedUntilMs = 0L)
        } else {
            state
        }
}
