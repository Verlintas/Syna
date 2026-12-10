package com.syna.app.security

/**
 * One Keystore configuration attempt for a new key.
 *
 * Existing keys are never re-created, so these attempts only describe the
 * creation path of a key that does not exist yet.
 */
data class KeyConfigAttempt(
    val strongBox: Boolean,
    val unlockedDeviceRequired: Boolean,
)

/**
 * Pure key-binding matrix (CLI-01 / CLI-03 / CLI-11).
 *
 * New keys try StrongBox first, then fall back to the normal TEE/software
 * provider. Each configuration also tries `setUnlockedDeviceRequired(true)`
 * first and drops it only when the device cannot satisfy it (for example a
 * device with no secure lock screen). The list is ordered from safest to most
 * compatible so [KeystoreKeys] can walk it without extra branching.
 *
 * Auth binding is deliberately *not* applied to the state or message-hash key:
 * the delivery foreground service decrypts state while the app UI is locked and
 * the device credential prompt is what unlocks Syna. An auth-bound key would
 * make background receipt fail closed, so the decision is recorded here and in
 * `docs/security/android-endpoint.md` instead of being silently omitted.
 */
object KeyBindingMatrix {
    /** StrongBox was introduced in API 28. */
    const val STRONGBOX_MIN_API = 28

    /** `setUnlockedDeviceRequired` was introduced in API 28. */
    const val UNLOCKED_DEVICE_MIN_API = 28

    /** `setUserAuthenticationParameters` was introduced in API 30. */
    const val AUTH_BINDING_MIN_API = 30

    /**
     * Ordered creation attempts for an AES-GCM state/attachment key.
     *
     * @param apiLevel `Build.VERSION.SDK_INT`
     * @param strongBoxSupported `PackageManager.FEATURE_STRONGBOX_KEYSTORE`
     */
    fun aesGcmAttempts(apiLevel: Int, strongBoxSupported: Boolean): List<KeyConfigAttempt> {
        val attempts = mutableListOf<KeyConfigAttempt>()
        val canUseStrongBox = strongBoxSupported && apiLevel >= STRONGBOX_MIN_API
        val canRequireUnlocked = apiLevel >= UNLOCKED_DEVICE_MIN_API
        if (canUseStrongBox) {
            if (canRequireUnlocked) attempts += KeyConfigAttempt(strongBox = true, unlockedDeviceRequired = true)
            attempts += KeyConfigAttempt(strongBox = true, unlockedDeviceRequired = false)
        }
        if (canRequireUnlocked) attempts += KeyConfigAttempt(strongBox = false, unlockedDeviceRequired = true)
        attempts += KeyConfigAttempt(strongBox = false, unlockedDeviceRequired = false)
        return attempts
    }

    /**
     * Records the auth-binding decision for an at-rest key.
     *
     * @param authBindingRequested the app-lock preference is on
     * @param backgroundDecryptionRequired the delivery service needs the key
     *   while the UI lock overlay is up
     */
    fun decideAuthBinding(
        apiLevel: Int,
        authBindingRequested: Boolean,
        backgroundDecryptionRequired: Boolean,
    ): AuthBindingDecision {
        if (!authBindingRequested) {
            return AuthBindingDecision(
                bound = false,
                reason = "User authentication is not requested for this key.",
            )
        }
        if (backgroundDecryptionRequired) {
            return AuthBindingDecision(
                bound = false,
                reason = "Background delivery decrypts state while Syna is locked, so an " +
                    "auth-bound key would stop notifications. Keep the key non-auth-bound " +
                    "and rely on the device-credential app lock.",
            )
        }
        if (apiLevel < AUTH_BINDING_MIN_API) {
            return AuthBindingDecision(
                bound = false,
                reason = "User-authentication key binding needs API 30 or newer.",
            )
        }
        return AuthBindingDecision(
            bound = true,
            reason = "No background decryption is required; bind the key to the device credential.",
        )
    }
}

data class AuthBindingDecision(
    val bound: Boolean,
    val reason: String,
)
