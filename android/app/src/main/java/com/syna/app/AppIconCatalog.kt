package com.syna.app

/**
 * The complete, app-known list of launcher icon choices.
 *
 * Each entry maps to one `activity-alias` in `AndroidManifest.xml` that targets
 * [MainActivity]. The alias simple names are stable and are the only component
 * names [AppIconManager] will ever enable or disable; nothing here comes from
 * user input.
 *
 * Resource replacement details: `android/LAUNCHER_ICONS.md`.
 */
enum class AppIconChoice(
    /** Value persisted in app-private SharedPreferences. Stable across releases. */
    val storageValue: String,
    /** Label shown in the in-app icon picker. */
    val label: String,
    /** Simple class name of the matching `activity-alias` in the manifest. */
    val aliasSimpleName: String,
) {
    BLACK_BLEND("black_blend", "Black · Blend", "LauncherBlackBlend"),
    BLACK_MELTING("black_melting", "Black · Melting", "LauncherBlackMelting"),
    WHITE_BLEND("white_blend", "White · Blend", "LauncherWhiteBlend"),
    WHITE_WAVE("white_wave", "White · Wave", "LauncherWhiteWave"),
    SPECIAL_GOLD("special_gold", "Special · Gold", "LauncherSpecialGold"),
    SPECIAL_TRANS("special_trans", "Special · Trans", "LauncherSpecialTrans"),
    ;

    companion object {
        /** The alias enabled in the manifest on a fresh install. */
        val DEFAULT: AppIconChoice = BLACK_MELTING

        val aliasSimpleNames: Set<String> =
            entries.mapTo(LinkedHashSet()) { it.aliasSimpleName }

        /** Exact lookup; unknown or tampered values return null. */
        fun fromStorageValue(value: String?): AppIconChoice? {
            if (value.isNullOrEmpty()) return null
            return entries.firstOrNull { it.storageValue == value }
        }

        /** Exact lookup for a manifest alias simple name; never a prefix match. */
        fun fromAliasSimpleName(value: String?): AppIconChoice? {
            if (value.isNullOrEmpty()) return null
            return entries.firstOrNull { it.aliasSimpleName == value }
        }
    }
}

/** Fully qualified class name for a launcher alias in [packageName]. */
fun appIconAliasClassName(packageName: String, choice: AppIconChoice): String =
    "$packageName.${choice.aliasSimpleName}"

/**
 * Picks the icon the app should show from the persisted value and the aliases
 * Android currently reports as enabled.
 *
 * A stored choice only wins when its alias is actually enabled. Every other
 * state (missing value, unknown value, disabled stored alias, zero enabled
 * aliases, or several enabled aliases) falls back to [AppIconChoice.DEFAULT].
 * [AppIconManager] then enables that default first and disables every other
 * known alias, so the launcher is never left without an icon.
 */
fun resolveAppIconChoice(
    storedValue: String?,
    enabledAliasSimpleNames: Set<String>,
): AppIconChoice {
    val stored = AppIconChoice.fromStorageValue(storedValue) ?: return AppIconChoice.DEFAULT
    return if (stored.aliasSimpleName in enabledAliasSimpleNames) {
        stored
    } else {
        AppIconChoice.DEFAULT
    }
}
