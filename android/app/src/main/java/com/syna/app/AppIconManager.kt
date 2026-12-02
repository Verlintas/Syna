package com.syna.app

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.edit

/** Outcome of a launcher icon change attempt. */
data class AppIconChangeResult(
    val choice: AppIconChoice,
    /** True when Android confirms the selected alias is enabled. */
    val applied: Boolean,
    /** A user-facing warning when the change applied only partially. */
    val message: String? = null,
)

/**
 * Switches the launcher entry between the manifest's [AppIconChoice] aliases.
 *
 * All six aliases target [MainActivity]. A switch enables the requested alias
 * first and only then disables the other known aliases, so a failure cannot
 * leave the launcher with zero entries. Calls use
 * [PackageManager.DONT_KILL_APP] so the running process is not restarted.
 *
 * The choice is a display preference stored in app-private SharedPreferences.
 * Every component name comes from the fixed [AppIconChoice] catalog; this class
 * never accepts a component name or package name from caller or stored data.
 *
 * PackageManager calls are lightweight binder calls, but callers should invoke
 * [currentChoice] and [select] from a background dispatcher.
 *
 * Launcher artwork and replacement details: `android/LAUNCHER_ICONS.md`.
 */
object AppIconManager {
    private const val TAG = "SynaAppIcon"
    private const val PREFERENCES_NAME = "syna_launcher_icon"
    private const val SELECTED_ALIAS_KEY = "selected_alias"
    private val COMPONENT_INFO_FLAGS =
        PackageManager.MATCH_DISABLED_COMPONENTS or
            PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS

    /** Stable list for the picker; order is the catalog order. */
    fun options(): List<AppIconChoice> = AppIconChoice.entries

    /**
     * Reads the stored choice, verifies that its alias is enabled, and makes
     * Android's state match the resolved choice.
     *
     * If the stored value is missing, unknown, or points at a disabled alias,
     * [resolveAppIconChoice] falls back to [AppIconChoice.DEFAULT]. The returned
     * value is always the alias this method tried to make authoritative.
     */
    fun currentChoice(context: Context): AppIconChoice {
        val appContext = context.applicationContext ?: context
        val preferences = preferences(appContext)
        val stored = try {
            preferences.getString(SELECTED_ALIAS_KEY, null)
        } catch (failure: ClassCastException) {
            // A corrupted/older preference type is treated like no selection.
            null
        }
        val packageManager = appContext.packageManager
        val enabled = enabledAliasSimpleNames(packageManager, appContext.packageName)
        val choice = resolveAppIconChoice(stored, enabled)

        if (stored != choice.storageValue) persistSelection(preferences, choice)
        if (enabled != setOf(choice.aliasSimpleName)) {
            val result = applyChoice(appContext, choice)
            if (!result.applied) {
                Log.w(TAG, "Could not reconcile the launcher icon: ${result.message}")
            }
        }
        return choice
    }

    /**
     * Enables [choice] and disables every other launcher alias. The returned
     * choice is always a catalog entry. A failed switch leaves the previous
     * alias(es) untouched, or restores the default alias if none are enabled.
     */
    fun select(context: Context, choice: AppIconChoice): AppIconChangeResult {
        val appContext = context.applicationContext ?: context
        return applyChoice(appContext, choice)
    }

    private fun applyChoice(
        context: Context,
        choice: AppIconChoice,
    ): AppIconChangeResult {
        val packageManager = context.packageManager
        val packageName = context.packageName
        val target = component(packageName, choice)

        if (activityEnabled(packageManager, target) == null) {
            return AppIconChangeResult(
                choice = choice,
                applied = false,
                message = "This version of Syna does not include that launcher icon. " +
                    "The previous icon is still selected.",
            )
        }

        val enableFailure = setComponentState(
            packageManager,
            target,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
        )
        if (enableFailure != null) {
            Log.w(TAG, "Enabling ${choice.aliasSimpleName} failed", enableFailure)
            ensureSomeAliasEnabled(packageManager, packageName)
            return AppIconChangeResult(
                choice = choice,
                applied = false,
                message = "Android did not allow the launcher icon to change. " +
                    "The previous icon is still selected.",
            )
        }

        if (!isAliasEnabled(packageManager, target)) {
            Log.w(TAG, "Android reported ${choice.aliasSimpleName} as still disabled")
            ensureSomeAliasEnabled(packageManager, packageName)
            return AppIconChangeResult(
                choice = choice,
                applied = false,
                message = "Android did not enable the selected launcher icon. " +
                    "The previous icon is still selected.",
            )
        }

        // The target is enabled now, so disabling the rest cannot leave zero
        // launcher entries. Keep going if one alias is stuck: the selected icon
        // still works, and currentChoice() retries the cleanup on the next read.
        var stuckAlias: AppIconChoice? = null
        for (other in AppIconChoice.entries) {
            if (other == choice) continue
            val failure = setComponentState(
                packageManager,
                component(packageName, other),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            )
            if (failure != null) {
                Log.w(TAG, "Disabling ${other.aliasSimpleName} failed", failure)
                if (stuckAlias == null) stuckAlias = other
            }
        }

        if (!isAliasEnabled(packageManager, target)) {
            Log.w(TAG, "${choice.aliasSimpleName} became disabled after cleanup")
            ensureSomeAliasEnabled(packageManager, packageName)
            return AppIconChangeResult(
                choice = choice,
                applied = false,
                message = "Android did not keep the selected launcher icon. " +
                    "The previous icon is still selected.",
            )
        }

        persistSelection(preferences(context), choice)
        return AppIconChangeResult(
            choice = choice,
            applied = true,
            message = stuckAlias?.let {
                "The icon changed, but Android kept another launcher icon enabled. " +
                    "Restart your launcher or try again."
            },
        )
    }

    /**
     * Last-resort safety net: if Android reports no enabled launcher alias,
     * enable the default alias (then any known alias if the default is somehow
     * unavailable). Never throws.
     */
    private fun ensureSomeAliasEnabled(
        packageManager: PackageManager,
        packageName: String,
    ) {
        if (enabledAliasSimpleNames(packageManager, packageName).isNotEmpty()) return
        val candidates = listOf(AppIconChoice.DEFAULT) +
            AppIconChoice.entries.filter { it != AppIconChoice.DEFAULT }
        for (candidate in candidates) {
            val failure = setComponentState(
                packageManager,
                component(packageName, candidate),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            )
            if (failure == null && isAliasEnabled(packageManager, component(packageName, candidate))) {
                return
            }
        }
        Log.e(TAG, "No launcher alias could be enabled")
    }

    private fun enabledAliasSimpleNames(
        packageManager: PackageManager,
        packageName: String,
    ): Set<String> = AppIconChoice.entries
        .filterTo(LinkedHashSet()) { choice ->
            isAliasEnabled(packageManager, component(packageName, choice))
        }
        .mapTo(LinkedHashSet()) { it.aliasSimpleName }

    private fun component(packageName: String, choice: AppIconChoice): ComponentName =
        ComponentName(packageName, appIconAliasClassName(packageName, choice))

    /**
     * Resolves the alias's effective state. A DEFAULT setting follows the
     * manifest declaration, which is why [activityEnabled] is queried in that
     * case. Disabled-user and disabled-until-used aliases count as disabled.
     */
    private fun isAliasEnabled(
        packageManager: PackageManager,
        component: ComponentName,
    ): Boolean {
        val setting = try {
            packageManager.getComponentEnabledSetting(component)
        } catch (failure: SecurityException) {
            return false
        } catch (failure: IllegalArgumentException) {
            return false
        }
        return when (setting) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ->
                activityEnabled(packageManager, component) == true
            else -> false
        }
    }

    /**
     * Returns the manifest `enabled` value for a declared alias, or null when
     * the alias is absent or cannot be queried. Disabled components are
     * included explicitly: three aliases start with `android:enabled="false"`,
     * and without this flag getActivityInfo can hide them from the app that
     * needs to switch to them.
     *
     * It deliberately does not use the component override, so DEFAULT can be
     * resolved against the manifest.
     */
    private fun activityEnabled(
        packageManager: PackageManager,
        component: ComponentName,
    ): Boolean? = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getActivityInfo(
                component,
                PackageManager.ComponentInfoFlags.of(COMPONENT_INFO_FLAGS.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getActivityInfo(component, COMPONENT_INFO_FLAGS)
        }
        info.enabled
    } catch (failure: PackageManager.NameNotFoundException) {
        null
    } catch (failure: SecurityException) {
        null
    } catch (failure: IllegalArgumentException) {
        null
    }

    /**
     * Returns the thrown failure, or null on success. Only the documented
     * PackageManager failures are tolerated; programming errors still surface.
     */
    private fun setComponentState(
        packageManager: PackageManager,
        component: ComponentName,
        state: Int,
    ): RuntimeException? = try {
        packageManager.setComponentEnabledSetting(
            component,
            state,
            PackageManager.DONT_KILL_APP,
        )
        null
    } catch (failure: SecurityException) {
        failure
    } catch (failure: IllegalArgumentException) {
        failure
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun persistSelection(context: Context, choice: AppIconChoice) {
        persistSelection(preferences(context), choice)
    }

    private fun persistSelection(
        preferences: SharedPreferences,
        choice: AppIconChoice,
    ) {
        preferences.edit { putString(SELECTED_ALIAS_KEY, choice.storageValue) }
    }
}
