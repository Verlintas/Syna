package dev.syna.servergui.core

import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Persisted GUI language choice. [SYSTEM] follows the operating system locale
 * and falls back to English when the locale is not Chinese.
 */
@Serializable
enum class LanguagePreference {
    SYSTEM,
    ENGLISH,
    SIMPLIFIED_CHINESE,
    ;

    fun resolveLanguage(systemLocale: Locale = Locale.getDefault()): UiLanguage = when (this) {
        SYSTEM -> if (systemLocale.language.equals("zh", ignoreCase = true)) {
            UiLanguage.SIMPLIFIED_CHINESE
        } else {
            UiLanguage.ENGLISH
        }
        ENGLISH -> UiLanguage.ENGLISH
        SIMPLIFIED_CHINESE -> UiLanguage.SIMPLIFIED_CHINESE
    }
}

/** A language the GUI can actually render. English is the fallback. */
enum class UiLanguage(val locale: Locale) {
    ENGLISH(Locale.ENGLISH),
    SIMPLIFIED_CHINESE(Locale.SIMPLIFIED_CHINESE),
}
