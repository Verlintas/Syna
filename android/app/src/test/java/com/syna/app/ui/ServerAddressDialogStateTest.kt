package com.syna.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressDialogStateTest {
    @Test
    fun addressMustBeCheckedBeforeApplyIsEnabled() {
        val state = serverAddressDialogUiState(
            hasPreview = false,
            tlsChanged = false,
            acceptTlsChange = false,
            busy = false,
            currentServerIsHttp = false,
        )

        assertFalse(state.canApply)
        assertTrue(state.statusText.contains("Check the address"))
        assertTrue(state.applyStateDescription.contains("until the address is checked"))
    }

    @Test
    fun changedCertificateDisablesApplyUntilConfirmed() {
        val unchecked = serverAddressDialogUiState(
            hasPreview = true,
            tlsChanged = true,
            acceptTlsChange = false,
            busy = false,
            currentServerIsHttp = false,
        )
        val checked = serverAddressDialogUiState(
            hasPreview = true,
            tlsChanged = true,
            acceptTlsChange = true,
            busy = false,
            currentServerIsHttp = false,
        )

        assertFalse(unchecked.canApply)
        assertTrue(unchecked.statusText.contains("certificate"))
        assertTrue(checked.canApply)
        assertTrue(checked.statusText.contains("Ready"))
    }

    @Test
    fun busyAndPlainHttpKeepApplyDisabledAndExplainWhy() {
        val busy = serverAddressDialogUiState(
            hasPreview = true,
            tlsChanged = false,
            acceptTlsChange = false,
            busy = true,
            currentServerIsHttp = false,
        )
        val http = serverAddressDialogUiState(
            hasPreview = true,
            tlsChanged = false,
            acceptTlsChange = true,
            busy = false,
            currentServerIsHttp = true,
        )

        assertFalse(busy.canApply)
        assertTrue(busy.applyStateDescription.contains("Wait"))
        assertFalse(http.canApply)
        assertTrue(http.statusText.contains("plain HTTP"))
        assertTrue(http.applyStateDescription.contains("plain HTTP"))
    }
}
