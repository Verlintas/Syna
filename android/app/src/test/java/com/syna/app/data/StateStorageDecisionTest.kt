package com.syna.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StateStorageDecisionTest {
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun emptyInstallStartsEmpty() {
        assertEquals(
            StateStorageStart.EMPTY,
            decideStateStorageStart(
                databaseExists = false,
                migrationComplete = false,
                legacyFileExists = false,
            ),
        )
    }

    @Test
    fun legacyFileWithoutDatabaseIsMigrated() {
        assertEquals(
            StateStorageStart.MIGRATE_LEGACY,
            decideStateStorageStart(
                databaseExists = false,
                migrationComplete = false,
                legacyFileExists = true,
            ),
        )
    }

    @Test
    fun completedDatabaseIgnoresLegacyFile() {
        assertEquals(
            StateStorageStart.DATABASE,
            decideStateStorageStart(
                databaseExists = true,
                migrationComplete = true,
                legacyFileExists = true,
            ),
        )
        assertEquals(
            StateStorageStart.DATABASE,
            decideStateStorageStart(
                databaseExists = true,
                migrationComplete = true,
                legacyFileExists = false,
            ),
        )
    }

    @Test
    fun incompleteDatabaseMigratesLegacyFileAgain() {
        assertEquals(
            StateStorageStart.MIGRATE_LEGACY,
            decideStateStorageStart(
                databaseExists = true,
                migrationComplete = false,
                legacyFileExists = true,
            ),
        )
        assertEquals(
            StateStorageStart.DATABASE,
            decideStateStorageStart(
                databaseExists = true,
                migrationComplete = false,
                legacyFileExists = false,
            ),
        )
    }

    @Test
    fun databaseWithCommittedStateIsNeverOverwrittenByLegacyFile() {
        // F7 scenario B: the marker read used to run the v2 message migration
        // before this decision. A DB that already holds a committed state is
        // newer than state.bin even when the marker is still false.
        assertEquals(
            StateStorageStart.DATABASE,
            decideStateStorageStart(
                databaseExists = true,
                migrationComplete = false,
                legacyFileExists = true,
                databaseHasCommittedState = true,
            ),
        )
        assertEquals(
            StateStorageStart.MIGRATE_LEGACY,
            decideStateStorageStart(
                databaseExists = true,
                migrationComplete = false,
                legacyFileExists = true,
                databaseHasCommittedState = false,
            ),
        )
    }

    @Test
    fun schemaThreeKeepsMessageCiphertextAadAtVersionTwo() {
        assertEquals(3, STATE_DB_SCHEMA_VERSION)
        assertEquals(2, STATE_MESSAGE_AAD_VERSION)
        assertEquals(1, STATE_META_SERVER_AAD_VERSION)
    }

    @Test
    fun v2ToV3PlanRefreshesSnapshotWithoutResplittingGoodLiveRows() {
        // A good split live state may still point at the v1 legacy snapshot.
        // Re-running the v1 split here would delete the live message rows.
        val plan = planPayloadHashMigration(
            saveWasInProgress = false,
            liveFailures = 0,
            snapshotReadable = true,
            snapshotLegacyEmbedded = true,
        )
        assertFalse(plan.promoteSnapshot)
        assertFalse(plan.resplitMessages)
        assertTrue(plan.refreshSnapshot)
    }

    @Test
    fun v2ToV3PlanPromotesAReadableSnapshotAfterCrashOrCorruption() {
        val afterCrash = planPayloadHashMigration(
            saveWasInProgress = true,
            liveFailures = 0,
            snapshotReadable = true,
            snapshotLegacyEmbedded = false,
        )
        assertTrue(afterCrash.promoteSnapshot)
        assertFalse(afterCrash.resplitMessages)
        assertTrue(afterCrash.refreshSnapshot)

        val afterCorruption = planPayloadHashMigration(
            saveWasInProgress = false,
            liveFailures = 1,
            snapshotReadable = true,
            snapshotLegacyEmbedded = true,
        )
        assertTrue(afterCorruption.promoteSnapshot)
        assertTrue(afterCorruption.resplitMessages)
        assertFalse(afterCorruption.refreshSnapshot)
    }

    @Test
    fun v2ToV3PlanFailsClosedWithoutAReadableSnapshot() {
        assertThrows(SecureStoreException::class.java) {
            planPayloadHashMigration(
                saveWasInProgress = true,
                liveFailures = 0,
                snapshotReadable = false,
                snapshotLegacyEmbedded = false,
            )
        }
        assertThrows(SecureStoreException::class.java) {
            planPayloadHashMigration(
                saveWasInProgress = false,
                liveFailures = 2,
                snapshotReadable = false,
                snapshotLegacyEmbedded = false,
            )
        }
    }

    @Test
    fun currentSchemaIsAccepted() {
        validateStateDatabaseSchemaVersion(STATE_DB_SCHEMA_VERSION)
    }

    @Test
    fun futureSchemaIsRejected() {
        assertThrows(StateMigrationException::class.java) {
            validateStateDatabaseSchemaVersion(STATE_DB_SCHEMA_VERSION + 1)
        }
        assertThrows(StateMigrationException::class.java) {
            validateStateDatabaseSchemaVersion(99)
        }
    }

    @Test
    fun nonPositiveSchemaIsRejected() {
        assertThrows(StateMigrationException::class.java) {
            validateStateDatabaseSchemaVersion(0)
        }
        assertThrows(StateMigrationException::class.java) {
            validateStateDatabaseSchemaVersion(-1)
        }
    }

    @Test
    fun futurePayloadVersionIsVisibleBeforeMigrationRejectsIt() {
        assertEquals(99, persistedStateVersionOrNull("""{"version":99}""", codec))
        assertEquals(2, persistedStateVersionOrNull("""{"version":2}""", codec))
        assertNull(persistedStateVersionOrNull("""{"version":"nope"}""", codec))
        assertNull(persistedStateVersionOrNull("not json", codec))
        assertThrows(StateMigrationException::class.java) {
            migratePersistedStateJson("""{"version":99}""", codec)
        }
    }
}
