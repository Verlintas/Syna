package com.syna.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TST-11: the device-independent half of the TEE failure-class matrix.
 *
 * These tests model what the app does for each class. Hardware-backed levels,
 * physical StrongBox availability, and a real key invalidation (for example by
 * changing the lock screen) still need an instrumented device run; see
 * docs/security/android-endpoint.md.
 */
class KeystoreFailureMatrixTest {
    @Test
    fun strongBoxUnavailableWalksToTheNextConfiguration() {
        assertEquals(
            KeystoreFailureClass.CONFIGURATION_REJECTED,
            KeystoreFailureClass.fromExceptionName(
                "android.security.keystore.StrongBoxUnavailableException",
            ),
        )
        val plan = KeystoreFailureMatrix.decide(
            KeystoreFailureClass.CONFIGURATION_REJECTED,
            attemptsRemaining = 1,
        )
        assertEquals(KeystoreRecovery.TRY_NEXT_CONFIGURATION, plan.recovery)
        assertTrue(plan.retryNextConfiguration)
        assertFalse(plan.stateWasReset)
        assertFalse(plan.rekeyed)
    }

    @Test
    fun exhaustedStrongBoxFallbackFailsClosedWithoutWipingState() {
        val plan = KeystoreFailureMatrix.decide(
            KeystoreFailureClass.CONFIGURATION_REJECTED,
            attemptsRemaining = 0,
        )
        assertEquals(KeystoreRecovery.FAIL_CLOSED, plan.recovery)
        assertFalse(plan.retryNextConfiguration)
        assertFalse(plan.stateWasReset)
        assertFalse(plan.keyUsableNow)
        assertTrue(plan.userMessage.contains("not reset"))
    }

    @Test
    fun lockedDeviceWaitsForUnlockInsteadOfRekeying() {
        assertEquals(
            KeystoreFailureClass.LOCKED_DEVICE,
            KeystoreFailureClass.fromExceptionName(
                "android.security.keystore.UserNotAuthenticatedException",
            ),
        )
        val plan = KeystoreFailureMatrix.decide(
            KeystoreFailureClass.LOCKED_DEVICE,
            attemptsRemaining = 0,
        )
        assertEquals(KeystoreRecovery.WAIT_FOR_DEVICE_UNLOCK, plan.recovery)
        assertFalse(plan.keyUsableNow)
        assertFalse(plan.stateReadableNow)
        assertFalse(plan.rekeyed)
        assertFalse(plan.stateWasReset)
        assertTrue(plan.userMessage.contains("Unlock"))
    }

    @Test
    fun keyInvalidationFailsClosedWithoutResettingState() {
        for (signal in listOf(
            "android.security.keystore.KeyPermanentlyInvalidatedException",
            "java.security.UnrecoverableKeyException",
        )) {
            assertEquals(KeystoreFailureClass.KEY_INVALIDATED, KeystoreFailureClass.fromExceptionName(signal))
            val plan = KeystoreFailureMatrix.decide(
                KeystoreFailureClass.KEY_INVALIDATED,
                attemptsRemaining = 4,
            )
            assertEquals(KeystoreRecovery.FAIL_CLOSED, plan.recovery)
            assertFalse(plan.retryNextConfiguration)
            assertFalse(plan.rekeyed)
            assertFalse(plan.stateWasReset)
            assertFalse(plan.stateReadableNow)
            assertTrue(plan.userMessage.contains("remove local data"))
        }
    }

    @Test
    fun unknownFailureStillNeverResetsState() {
        assertEquals(
            KeystoreFailureClass.UNKNOWN,
            KeystoreFailureClass.fromExceptionName("java.security.GeneralSecurityException"),
        )
        val retry = KeystoreFailureMatrix.decide(
            KeystoreFailureClass.UNKNOWN,
            attemptsRemaining = 1,
        )
        assertEquals(KeystoreRecovery.TRY_NEXT_CONFIGURATION, retry.recovery)
        val closed = KeystoreFailureMatrix.decide(
            KeystoreFailureClass.UNKNOWN,
            attemptsRemaining = 0,
        )
        assertEquals(KeystoreRecovery.FAIL_CLOSED, closed.recovery)
        assertFalse(closed.stateWasReset)
        assertFalse(closed.rekeyed)
    }

    @Test
    fun everyFailureClassHasADecisionAndNoDecisionResetsState() {
        for (failure in KeystoreFailureClass.entries) {
            val plan = KeystoreFailureMatrix.decide(failure, attemptsRemaining = 0)
            assertEquals(failure, plan.failure)
            assertFalse(plan.stateWasReset)
            assertFalse(plan.rekeyed)
        }
    }

    @Test
    fun legacyStateMigrationKeepsTheExistingKey() {
        val plan = LegacyStateMigration.plan()
        assertTrue(plan.usesExistingKeyAlias)
        assertFalse(plan.createsNewKey)
        assertFalse(plan.rekeysOnFailure)
        assertTrue(plan.archivesOriginal)
        // A key-invalidated migration therefore uses the fail-closed row: the
        // old state.bin is evidence, not a reason to mint a replacement key.
        val failure = KeystoreFailureMatrix.decide(
            KeystoreFailureClass.KEY_INVALIDATED,
            attemptsRemaining = 0,
        )
        assertEquals(KeystoreRecovery.FAIL_CLOSED, failure.recovery)
        assertFalse(failure.stateReadableNow)
    }
}
