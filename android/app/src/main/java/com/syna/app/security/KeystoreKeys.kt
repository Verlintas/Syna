package com.syna.app.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * Creates and inspects the non-exportable Android Keystore keys used for
 * at-rest state and attachments.
 *
 * Creation tries StrongBox first and falls back to the normal provider on
 * devices that advertise but cannot use it. Existing keys are returned as-is:
 * no install is ever re-keyed, because a failed re-key would destroy the local
 * identity. The security level is read back with `KeyInfo.getSecurityLevel()`
 * (API 31+) or `isInsideSecureHardware()` (older) so the app can surface a
 * software-backed warning instead of claiming hardware protection blindly.
 *
 * `setUnlockedDeviceRequired(true)` is attempted first so the key is unusable
 * while the device is locked; it is dropped only when the platform rejects it
 * (no secure lock screen). Auth-bound keys are intentionally not created for
 * these aliases: background delivery must decrypt state while the UI is locked.
 */
object KeystoreKeys {
    private const val TAG = "SynaKeystore"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    /** Cache so diagnostics do not re-instantiate KeyFactory on every frame. */
    @Volatile
    private var cachedLevels: Map<String, KeySecurityLevel> = emptyMap()

    fun clearCache() {
        cachedLevels = emptyMap()
    }

    /**
     * Returns an existing AES-256/GCM key under [alias] or creates one.
     *
     * Never throws for a StrongBox/unlocked-device rejection: it walks
     * [KeyBindingMatrix.aesGcmAttempts] and keeps the last working config.
     */
    @Synchronized
    fun aesGcmKey(
        context: Context,
        alias: String,
        authBinding: AuthBindingDecision = AuthBindingDecision(false, ""),
    ): SecretKey {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.let { store ->
            val existing = runCatching { store.getKey(alias, null) }.getOrNull()
            if (existing is SecretKey) return existing
        }
        val strongBoxSupported = runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        }.getOrDefault(false)
        val attempts = KeyBindingMatrix.aesGcmAttempts(
            apiLevel = Build.VERSION.SDK_INT,
            strongBoxSupported = strongBoxSupported,
        )
        var lastFailure: Throwable? = null
        for (attempt in attempts) {
            val created = runCatching {
                generateAesGcm(alias, attempt, authBinding)
            }
            created.getOrNull()?.let { key ->
                cacheLevel(alias, describe(key))
                return key
            }
            val failure = created.exceptionOrNull()
            lastFailure = failure
            if (failure != null) {
                // StrongBoxUnavailableException, InvalidAlgorithmParameterException
                // and ProviderException all mean "try the next matrix row".
                Log.i(TAG, "Keystore attempt $attempt rejected: ${failure.javaClass.simpleName}")
            }
        }
        throw ProviderException(
            "No usable Android Keystore configuration for $alias.",
            lastFailure,
        )
    }

    private fun generateAesGcm(
        alias: String,
        attempt: KeyConfigAttempt,
        authBinding: AuthBindingDecision,
    ): SecretKey {
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
        if (attempt.strongBox) builder.setIsStrongBoxBacked(true)
        if (attempt.unlockedDeviceRequired) builder.setUnlockedDeviceRequired(true)
        if (authBinding.bound && Build.VERSION.SDK_INT >= KeyBindingMatrix.AUTH_BINDING_MIN_API) {
            builder.setUserAuthenticationParameters(
                0,
                KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(builder.build())
        return generator.generateKey()
    }

    /** HMAC-SHA256 key used for message-row `payload_hash`, plus optionally user auth. */
    @Synchronized
    fun hmacSha256Key(
        context: Context,
        alias: String,
        authBinding: AuthBindingDecision = AuthBindingDecision(false, ""),
    ): SecretKey {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.let { store ->
            val existing = runCatching { store.getKey(alias, null) }.getOrNull()
            if (existing is SecretKey) return existing
        }
        val strongBoxSupported = runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        }.getOrDefault(false)
        val attempts = KeyBindingMatrix.aesGcmAttempts(
            apiLevel = Build.VERSION.SDK_INT,
            strongBoxSupported = strongBoxSupported,
        )
        var lastFailure: Throwable? = null
        for (attempt in attempts) {
            val created = runCatching {
                val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                if (attempt.strongBox) builder.setIsStrongBoxBacked(true)
                if (attempt.unlockedDeviceRequired) builder.setUnlockedDeviceRequired(true)
                if (authBinding.bound &&
                    Build.VERSION.SDK_INT >= KeyBindingMatrix.AUTH_BINDING_MIN_API
                ) {
                    builder.setUserAuthenticationParameters(
                        0,
                        KeyProperties.AUTH_DEVICE_CREDENTIAL,
                    )
                }
                val generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
                    ANDROID_KEYSTORE,
                )
                generator.init(builder.build())
                generator.generateKey()
            }
            created.getOrNull()?.let { key ->
                cacheLevel(alias, describe(key))
                return key
            }
            lastFailure = created.exceptionOrNull()
            if (lastFailure != null) {
                Log.i(
                    TAG,
                    "HMAC Keystore attempt $attempt rejected: " +
                        "${lastFailure.javaClass.simpleName}",
                )
            }
        }
        throw ProviderException(
            "No usable Android Keystore configuration for $alias.",
            lastFailure,
        )
    }

    /**
     * Reads the protection level of an existing key, or [KeySecurityLevel.UNKNOWN]
     * when the alias is absent or the platform cannot report it.
     */
    fun securityLevelOf(alias: String): KeySecurityLevel {
        cachedLevels[alias]?.let { return it }
        val store = runCatching {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        }.getOrNull() ?: return KeySecurityLevel.UNKNOWN
        val key = runCatching { store.getKey(alias, null) }.getOrNull() as? SecretKey
            ?: return KeySecurityLevel.UNKNOWN
        return describe(key).also { cacheLevel(alias, it) }
    }

    /** Describes a key without needing a KeyStore lookup. */
    fun describe(key: SecretKey): KeySecurityLevel = runCatching {
        val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
        val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            KeySecurityLevel.fromSecurityLevel(info.securityLevel)
        } else {
            @Suppress("DEPRECATION")
            KeySecurityLevel.fromSecureHardwareFlag(info.isInsideSecureHardware)
        }
    }.getOrDefault(KeySecurityLevel.UNKNOWN)

    private fun cacheLevel(alias: String, level: KeySecurityLevel) {
        cachedLevels = cachedLevels + (alias to level)
    }
}
