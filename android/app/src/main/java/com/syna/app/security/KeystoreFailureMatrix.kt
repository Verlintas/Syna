package com.syna.app.security

/**
 * Pure model of the Android Keystore failure classes Syna can distinguish
 * without a device (TST-11).
 *
 * The platform classes are named as strings so this stays a plain JVM test:
 * `android.security.keystore.*` exceptions are not available in local unit
 * tests, and constructing them there would test the stub jar, not the device.
 * [fromExceptionName] accepts either a simple name or a fully qualified one.
 */
enum class KeystoreFailureClass(
    val platformSignals: List<String>,
) {
    /**
     * A creation attempt was rejected. StrongBoxUnavailableException is the
     * documented StrongBox fallback; the parameter/provider rejections are the
     * same "try the next matrix row" path in [KeystoreKeys].
     */
    CONFIGURATION_REJECTED(
        listOf(
            "StrongBoxUnavailableException",
            "InvalidAlgorithmParameterException",
            "ProviderException",
        ),
    ),

    /** The key requires an unlocked device and the device is locked. */
    LOCKED_DEVICE(
        listOf(
            "UserNotAuthenticatedException",
            "KeyUserNotAuthenticatedException",
        ),
    ),

    /** The key exists but can never be used again (lock-screen change, etc.). */
    KEY_INVALIDATED(
        listOf(
            "KeyPermanentlyInvalidatedException",
            "UnrecoverableKeyException",
        ),
    ),

    /** Any other provider failure; still never resets state silently. */
    UNKNOWN(emptyList()),
    ;

    companion object {
        fun fromExceptionName(name: String): KeystoreFailureClass {
            val simple = name.substringAfterLast('.').substringBefore('$')
            return entries.firstOrNull { simple in it.platformSignals } ?: UNKNOWN
        }
    }
}

/** What the app does after a key failure. */
enum class KeystoreRecovery {
    /** Walk to the next row of [KeyBindingMatrix.aesGcmAttempts]. */
    TRY_NEXT_CONFIGURATION,

    /** Wait for the user to unlock the device; the key is still valid. */
    WAIT_FOR_DEVICE_UNLOCK,

    /** Stop and require an explicit destructive reset; never silently wipe. */
    FAIL_CLOSED,
}

/**
 * A recovery decision for one failure.
 *
 * [stateWasReset] is always false here: the at-rest state is the only copy of
 * the identity and there is no recovery path, so no automatic key-loss handler
 * may delete it.
 */
data class KeystoreFailurePlan(
    val failure: KeystoreFailureClass,
    val recovery: KeystoreRecovery,
    val retryNextConfiguration: Boolean,
    val keyUsableNow: Boolean,
    val stateReadableNow: Boolean,
    val stateWasReset: Boolean,
    val rekeyed: Boolean,
    val userMessage: String,
)

/**
 * The failure-class matrix. Creation failures fall forward through the binding
 * matrix; key-use failures fail closed or wait, and key invalidation is never
 * turned into a silent re-key.
 */
object KeystoreFailureMatrix {
    fun decide(
        failure: KeystoreFailureClass,
        attemptsRemaining: Int,
    ): KeystoreFailurePlan = when (failure) {
        KeystoreFailureClass.CONFIGURATION_REJECTED -> {
            if (attemptsRemaining > 0) {
                KeystoreFailurePlan(
                    failure = failure,
                    recovery = KeystoreRecovery.TRY_NEXT_CONFIGURATION,
                    retryNextConfiguration = true,
                    keyUsableNow = false,
                    stateReadableNow = false,
                    stateWasReset = false,
                    rekeyed = false,
                    userMessage = "Trying the next Android Keystore configuration.",
                )
            } else {
                failClosed(
                    failure,
                    "No usable Android Keystore configuration. Existing Syna state was not reset.",
                )
            }
        }

        KeystoreFailureClass.LOCKED_DEVICE -> KeystoreFailurePlan(
            failure = failure,
            recovery = KeystoreRecovery.WAIT_FOR_DEVICE_UNLOCK,
            retryNextConfiguration = false,
            // Not usable while locked, but valid again after unlock: this is
            // not key loss and must not trigger a re-key or a wipe.
            keyUsableNow = false,
            stateReadableNow = false,
            stateWasReset = false,
            rekeyed = false,
            userMessage = "Unlock the device to read Syna's encrypted state.",
        )

        KeystoreFailureClass.KEY_INVALIDATED -> failClosed(
            failure,
            "The local encryption key is no longer usable. Syna will not reset the " +
                "state automatically; remove local data to start over.",
        )

        KeystoreFailureClass.UNKNOWN -> {
            if (attemptsRemaining > 0) {
                KeystoreFailurePlan(
                    failure = failure,
                    recovery = KeystoreRecovery.TRY_NEXT_CONFIGURATION,
                    retryNextConfiguration = true,
                    keyUsableNow = false,
                    stateReadableNow = false,
                    stateWasReset = false,
                    rekeyed = false,
                    userMessage = "Trying the next Android Keystore configuration.",
                )
            } else {
                failClosed(
                    failure,
                    "The Android Keystore key could not be used. Existing Syna state was not reset.",
                )
            }
        }
    }

    private fun failClosed(
        failure: KeystoreFailureClass,
        message: String,
    ): KeystoreFailurePlan = KeystoreFailurePlan(
        failure = failure,
        recovery = KeystoreRecovery.FAIL_CLOSED,
        retryNextConfiguration = false,
        keyUsableNow = false,
        stateReadableNow = false,
        stateWasReset = false,
        rekeyed = false,
        userMessage = message,
    )
}

/**
 * How a legacy `state.bin`/`state.bin.prev` migration touches keys.
 *
 * The migration is a format move, not a key rotation: it opens the old file
 * with the existing state alias and saves into the database under the same
 * key. A key-invalidation failure during migration therefore uses the
 * [KeystoreFailureClass.KEY_INVALIDATED] row (fail closed), not the
 * configuration-fallback row.
 */
data class LegacyStateMigrationPlan(
    val usesExistingKeyAlias: Boolean,
    val createsNewKey: Boolean,
    val rekeysOnFailure: Boolean,
    val archivesOriginal: Boolean,
)

object LegacyStateMigration {
    fun plan(): LegacyStateMigrationPlan = LegacyStateMigrationPlan(
        usesExistingKeyAlias = true,
        createsNewKey = false,
        rekeysOnFailure = false,
        archivesOriginal = true,
    )
}
