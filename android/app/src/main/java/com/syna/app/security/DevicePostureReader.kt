package com.syna.app.security

import android.content.Context
import android.os.Build
import android.util.Log

/**
 * Reads advisory device-posture inputs (CLI-04).
 *
 * Everything here is best-effort and non-blocking: a hidden system property
 * simply means that check is skipped. The app never refuses to run because of a
 * posture finding, and identity/keys are never gated on it.
 */
object DevicePostureReader {
    private const val TAG = "SynaPosture"

    fun read(context: Context): DevicePostureReport {
        val appDebuggable = runCatching {
            (context.applicationContext.applicationInfo.flags and
                android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        }.getOrDefault(false)
        val input = DevicePostureInput(
            buildTags = Build.TAGS,
            buildType = Build.TYPE,
            fingerprint = Build.FINGERPRINT,
            verifiedBootState = systemProperty("ro.boot.verifiedbootstate"),
            debuggableProperty = systemProperty("ro.debuggable")?.trim()?.let { it == "1" },
            appDebuggable = appDebuggable,
            securityPatch = Build.VERSION.SECURITY_PATCH,
            isEmulator = isEmulator(),
        )
        return DevicePosture.evaluate(input)
    }

    /** `ro.boot.verifiedbootstate` is not part of the SDK; read it reflectively. */
    private fun systemProperty(name: String): String? = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val get = clazz.getMethod("get", String::class.java)
        (get.invoke(null, name) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrElse { error ->
        Log.d(TAG, "System property $name unavailable: ${error.javaClass.simpleName}")
        null
    }

    private fun isEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT.lowercase()
        val model = Build.MODEL.lowercase()
        val product = Build.PRODUCT.lowercase()
        val hardware = Build.HARDWARE.lowercase()
        return fingerprint.startsWith("generic") ||
            fingerprint.contains("emulator") ||
            model.contains("sdk_gphone") ||
            model.contains("emulator") ||
            product.contains("sdk") ||
            hardware.contains("goldfish") ||
            hardware.contains("ranchu")
    }
}
