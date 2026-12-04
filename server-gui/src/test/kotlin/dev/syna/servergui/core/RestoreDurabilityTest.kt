package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

class RestoreDurabilityTest {
    private val directory = Files.createTempDirectory("syna-gui-durability")

    @AfterTest
    fun cleanUp() {
        Durability.listener = null
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `staged files and directories are forced before the complete journal flag`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live").also(::writeLiveData)
        val events = mutableListOf<String>()
        Durability.listener = { events += it }

        val result = RestoreRunner(
            SafetyBackup { _, parent ->
                val safety = writeBackupFolder(
                    parent.resolve("syna-backup-20261201-030303"),
                    databaseBytes = "safety database".toByteArray(),
                    tls = false,
                    manifestTls = false,
                    blobFiles = emptyMap(),
                    avatarFiles = emptyMap(),
                    kind = "safety",
                )
                BackupResult(success = true, destination = safety, message = "safety")
            },
        ).restore(restoreTestConfig(live), backup, live)

        Durability.listener = null
        assertTrue(result.success, result.message)
        val initial = events.indexOf("file:restore-journal")
        val complete = events.indexOf("file:restore-journal-complete")
        assertTrue(initial >= 0, events.joinToString())
        assertTrue(complete > initial, events.joinToString())
        // Every tree staged a file and forced its directory before the flag.
        assertTrue(
            events.take(complete).any { it.startsWith("file:staged-blobs") },
            events.joinToString(),
        )
        assertTrue(
            events.take(complete).any { it.startsWith("file:staged-tls") },
            events.joinToString(),
        )
        assertTrue(
            events.take(complete).any { it.startsWith("dir:") },
            events.joinToString(),
        )
        // The destination parents are forced after the swaps and before complete.
        assertTrue(
            events.take(complete).count { it.startsWith("dir:live") } >= 3,
            events.joinToString(),
        )
    }

    @Test
    fun `journal write forces its temporary file and parent directory`() {
        val live = directory.resolve("live").also(Files::createDirectories)
        val events = mutableListOf<String>()
        Durability.listener = { events += it }
        val journalPath = RestoreJournalStore.pathFor(live.resolve("syna.db"))
        RestoreJournalStore.write(
            journalPath,
            RestoreJournal(
                source = "backup",
                complete = true,
                components = emptyList(),
            ),
        )
        Durability.listener = null

        assertTrue(events.contains("file:restore-journal-complete"), events.joinToString())
        assertTrue(events.any { it.startsWith("dir:") }, events.joinToString())
    }
}
