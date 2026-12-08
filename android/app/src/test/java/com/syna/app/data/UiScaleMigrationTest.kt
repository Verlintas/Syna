package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiScaleMigrationTest {
    @Test
    fun `old unconfigured 1_0 default becomes 0_9 once`() {
        val migrated = PersistedState(
            settings = Settings(uiScale = 1.0f, uiScaleConfigured = false),
        ).migrateDefaultUiScale()
        assertEquals(0.90f, migrated.settings.uiScale, 0.0001f)
        assertTrue(migrated.settings.uiScaleConfigured)
    }

    @Test
    fun `explicit 1_0 choice is not changed`() {
        val state = PersistedState(
            settings = Settings(uiScale = 1.0f, uiScaleConfigured = true),
        )
        assertEquals(state, state.migrateDefaultUiScale())
    }

    @Test
    fun `a custom unconfigured scale is kept`() {
        val state = PersistedState(
            settings = Settings(uiScale = 0.85f, uiScaleConfigured = false),
        )
        val migrated = state.migrateDefaultUiScale()
        assertEquals(0.85f, migrated.settings.uiScale, 0.0001f)
        assertFalse(migrated.settings.uiScaleConfigured)
    }
}
