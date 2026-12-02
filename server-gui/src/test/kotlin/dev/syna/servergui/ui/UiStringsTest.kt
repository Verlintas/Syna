package dev.syna.servergui.ui

import dev.syna.servergui.core.LanguagePreference
import dev.syna.servergui.core.UiLanguage
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class UiStringsTest {
    private val english = UiStrings.of(UiLanguage.ENGLISH)
    private val chinese = UiStrings.of(UiLanguage.SIMPLIFIED_CHINESE)

    @Test
    fun `english and chinese resources cover every string key`() {
        val keys = StringKey.entries.toSet()

        assertEquals(keys, UiStrings.englishResources().keys)
        assertEquals(keys, UiStrings.simplifiedChineseResources().keys)
        assertTrue(UiStrings.englishResources().values.none { it.isBlank() })
        assertTrue(UiStrings.simplifiedChineseResources().values.none { it.isBlank() })
    }

    @Test
    fun `core surfaces are translated`() {
        assertNotEquals(english[StringKey.NAV_OVERVIEW], chinese[StringKey.NAV_OVERVIEW])
        assertNotEquals(english[StringKey.STATUS_RUNNING], chinese[StringKey.STATUS_RUNNING])
        assertNotEquals(english[StringKey.BACKUP_SECTION], chinese[StringKey.BACKUP_SECTION])
        assertNotEquals(english[StringKey.RESTORE_SECTION], chinese[StringKey.RESTORE_SECTION])
        assertNotEquals(
            english[StringKey.AUTO_BACKUP_SECTION],
            chinese[StringKey.AUTO_BACKUP_SECTION],
        )
        assertNotEquals(english[StringKey.SETTINGS_SAVED], chinese[StringKey.SETTINGS_SAVED])
        assertNotEquals(english[StringKey.WIZARD_STEP1_TITLE], chinese[StringKey.WIZARD_STEP1_TITLE])
        assertNotEquals(
            english[StringKey.ACTION_DISMISS_CONFIG_DESC],
            chinese[StringKey.ACTION_DISMISS_CONFIG_DESC],
        )
        assertNotEquals(english[StringKey.LOGS_EMPTY_TITLE], chinese[StringKey.LOGS_EMPTY_TITLE])
    }

    @Test
    fun `a missing chinese entry falls back to english`() {
        val partial = UiStrings.ofMaps(
            language = UiLanguage.SIMPLIFIED_CHINESE,
            primary = mapOf(StringKey.NAV_OVERVIEW to "概览"),
        )

        assertEquals("概览", partial[StringKey.NAV_OVERVIEW])
        assertEquals("Settings", partial[StringKey.NAV_SETTINGS])
        assertEquals("Copy", partial[StringKey.BUTTON_COPY])
    }

    @Test
    fun `a key missing from both languages falls back to its stable name`() {
        val empty = UiStrings.ofMaps(
            language = UiLanguage.SIMPLIFIED_CHINESE,
            primary = emptyMap(),
            fallback = emptyMap(),
        )

        assertEquals(StringKey.NAV_LOGS.name, empty[StringKey.NAV_LOGS])
    }

    @Test
    fun `format templates substitute values in both languages`() {
        assertEquals("Step 2 of 3", english.format(StringKey.WIZARD_STEP_OF, 2, 3))
        assertEquals("第 2 步，共 3 步", chinese.format(StringKey.WIZARD_STEP_OF, 2, 3))

        assertEquals("Keep newest (1–30)", english.format(StringKey.KEEP_NEWEST_LABEL, 30))
        assertEquals("保留最新份数（1–30）", chinese.format(StringKey.KEEP_NEWEST_LABEL, 30))

        assertEquals("Every 8 hours", english.intervalLabel(8))
        assertEquals("每 8 小时", chinese.intervalLabel(8))
        assertEquals("Daily", english.intervalLabel(24))
        assertEquals("每天", chinese.intervalLabel(24))

        assertEquals("Never", english.backupTime(null))
        assertEquals("从未", chinese.backupTime(null))
    }

    @Test
    fun `system language follows chinese locales and otherwise falls back to english`() {
        assertEquals(
            UiLanguage.SIMPLIFIED_CHINESE,
            LanguagePreference.SYSTEM.resolveLanguage(Locale.SIMPLIFIED_CHINESE),
        )
        assertEquals(
            UiLanguage.SIMPLIFIED_CHINESE,
            LanguagePreference.SYSTEM.resolveLanguage(Locale.forLanguageTag("zh-TW")),
        )
        assertEquals(
            UiLanguage.ENGLISH,
            LanguagePreference.SYSTEM.resolveLanguage(Locale.ENGLISH),
        )
        assertEquals(
            UiLanguage.ENGLISH,
            LanguagePreference.SYSTEM.resolveLanguage(Locale.FRANCE),
        )
        assertEquals(
            UiLanguage.SIMPLIFIED_CHINESE,
            LanguagePreference.SIMPLIFIED_CHINESE.resolveLanguage(Locale.ENGLISH),
        )
        assertEquals(
            UiLanguage.ENGLISH,
            LanguagePreference.ENGLISH.resolveLanguage(Locale.SIMPLIFIED_CHINESE),
        )
    }
}
