package com.syna.app.ui.next.state.home

/**
 * App-lock UI state.
 *
 * This object is deliberately presentation-only. It never stores the expected
 * PIN and never performs cryptographic work: milestone 4 hands a secret to the
 * platform-backed verifier and returns a new state. The preview host uses
 * [AppLockPolicy] to demonstrate retry and lockout without writing any secret
 * down in a screen.
 */
enum class AppLockMode {
    PIN,
    PASSCODE,
}

data class AppLockUiState(
    val mode: AppLockMode = AppLockMode.PIN,
    val displayName: String = "",
    val pinLength: Int = 6,
    val entered: String = "",
    val passcode: String = "",
    val passcodeVisible: Boolean = false,
    val error: String? = null,
    val attemptsLeft: Int = AppLockPolicy.MAX_ATTEMPTS,
    val lockoutSeconds: Int = 0,
    val biometricAvailable: Boolean = true,
    val biometricBusy: Boolean = false,
    val unlocking: Boolean = false,
    val unlocked: Boolean = false,
    /** The platform device credential is the verifier; no app PIN is stored. */
    val deviceCredentialOnly: Boolean = false,
) {
    val enteredCount: Int get() = entered.length
    val isLockedOut: Boolean get() = lockoutSeconds > 0
    val canEnterDigits: Boolean get() = !isLockedOut && !unlocking && !unlocked
    val canSubmitPin: Boolean
        get() = canEnterDigits && entered.length == pinLength
    val canSubmitPasscode: Boolean
        get() = !isLockedOut && !unlocking && !unlocked && passcode.isNotBlank()
    val effectiveBiometric: Boolean
        get() = biometricAvailable && !isLockedOut && !unlocked
    val attemptsLabel: String
        get() = when (attemptsLeft) {
            0 -> "No attempts left"
            1 -> "1 attempt left"
            else -> "$attemptsLeft attempts left"
        }
    val pinSemantics: String
        get() = "PIN entry, $enteredCount of $pinLength digits entered"
    val lockoutLabel: String
        get() = "Try again in ${formatLockout(lockoutSeconds)}"
    val showError: Boolean
        get() = error != null || isLockedOut
}

object AppLockPolicy {
    const val MAX_ATTEMPTS: Int = 5
    const val PIN_LENGTH: Int = 6
    const val BASE_LOCKOUT_SECONDS: Int = 30

    /**
     * A mock retry schedule: 30 seconds, then one minute, then two. A real
     * verifier would use a persisted monotonic deadline, not this countdown.
     */
    fun lockoutSecondsFor(attempts: Int): Int {
        val over = (attempts - MAX_ATTEMPTS).coerceAtLeast(0)
        return BASE_LOCKOUT_SECONDS shl over.coerceAtMost(3)
    }
}

sealed interface AppLockAttempt {
    data object Unlocked : AppLockAttempt
    data class Wrong(val attemptsLeft: Int) : AppLockAttempt
    data class LockedOut(val seconds: Int) : AppLockAttempt
}

/**
 * Pure attempt reducer used by the preview and by unit tests. It does not claim
 * to be the real verifier; it models the transitions the lock screen renders.
 */
fun evaluateAppLockAttempt(
    submitted: String,
    expected: String,
    attemptsLeft: Int,
): AppLockAttempt {
    if (submitted == expected) return AppLockAttempt.Unlocked
    val remaining = (attemptsLeft - 1).coerceAtLeast(0)
    return if (remaining == 0) {
        AppLockAttempt.LockedOut(AppLockPolicy.lockoutSecondsFor(AppLockPolicy.MAX_ATTEMPTS))
    } else {
        AppLockAttempt.Wrong(remaining)
    }
}

fun formatLockout(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    val minutes = safe / 60
    val rest = safe % 60
    return if (minutes > 0) {
        "%d:%02d".format(minutes, rest)
    } else {
        "0:%02d".format(rest)
    }
}

/** Digits are presented in a fixed 3×4 pad; the middle cell is biometric. */
val AppLockKeypadRows: List<List<String>> = listOf(
    listOf("1", "2", "3"),
    listOf("4", "5", "6"),
    listOf("7", "8", "9"),
    listOf("biometric", "0", "backspace"),
)

data class AppLockCallbacks(
    val onDigit: (String) -> Unit = {},
    val onBackspace: () -> Unit = {},
    val onSubmitPin: () -> Unit = {},
    val onPasscodeChange: (String) -> Unit = {},
    val onTogglePasscodeVisibility: () -> Unit = {},
    val onUnlockPasscode: () -> Unit = {},
    val onBiometric: () -> Unit = {},
    val onSwitchMode: (AppLockMode) -> Unit = {},
    val onLockoutFinished: () -> Unit = {},
    val onContinue: () -> Unit = {},
    val onOpenDeviceSecurity: () -> Unit = {},
    val onDisableLock: () -> Unit = {},
)
