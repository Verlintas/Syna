package com.syna.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardPolicyTest {
    @Test
    fun messageAndIdentityClipsAreSensitive() {
        assertTrue(ClipboardPolicy.isSensitive(ClipContentKind.MESSAGE))
        assertTrue(ClipboardPolicy.isSensitive(ClipContentKind.SYNA_ID))
        assertTrue(ClipboardPolicy.isSensitive(ClipContentKind.INVITE_LINK))
        assertTrue(ClipboardPolicy.isSensitive(ClipContentKind.TLS_FINGERPRINT))
    }

    @Test
    fun diagnosticsAreNotMarkedSensitive() {
        assertFalse(ClipboardPolicy.isSensitive(ClipContentKind.DIAGNOSTICS))
    }

    @Test
    fun sensitiveMetadataOnlyOnAndroid13AndLater() {
        assertTrue(ClipboardPolicy.shouldMarkSensitive(ClipContentKind.MESSAGE, 33))
        assertTrue(ClipboardPolicy.shouldMarkSensitive(ClipContentKind.MESSAGE, 36))
        assertFalse(ClipboardPolicy.shouldMarkSensitive(ClipContentKind.MESSAGE, 32))
        assertFalse(ClipboardPolicy.shouldMarkSensitive(ClipContentKind.DIAGNOSTICS, 34))
    }

    @Test
    fun labelsNeverCarryMessageText() {
        assertEquals("Message", ClipboardPolicy.labelFor(ClipContentKind.MESSAGE))
        assertEquals("Syna ID", ClipboardPolicy.labelFor(ClipContentKind.SYNA_ID))
        assertFalse(ClipboardPolicy.labelFor(ClipContentKind.MESSAGE).contains("hello"))
    }

    @Test
    fun extraKeyMatchesThePlatformConstant() {
        assertEquals("android.content.extra.IS_SENSITIVE", ClipboardPolicy.EXTRA_IS_SENSITIVE)
    }
}