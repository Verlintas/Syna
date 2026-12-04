package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assume.assumeFalse

class RestoreJournalSecurityTest {
    private val directory = Files.createTempDirectory("syna-gui-journal-security")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private fun live(): Path = directory.resolve("live").also(::writeLiveData)

    private fun journal(
        live: Path,
        destination: Path = live.resolve("blobs"),
        staging: Path = live.resolve(".syna-restore-staging-blobs-journal"),
        previous: Path = live.resolve(".syna-restore-old-blobs-journal"),
        complete: Boolean = false,
        version: Int = RestoreJournalStore.CURRENT_VERSION,
    ) = RestoreJournal(
        version = version,
        source = directory.resolve("backup").toString(),
        complete = complete,
        components = listOf(
            RestoreJournalComponent(
                label = "blobs",
                destination = destination.toString(),
                staging = staging.toString(),
                previous = previous.toString(),
                hadPrevious = true,
                database = false,
            ),
        ),
    )

    private fun writeJournal(live: Path, journal: RestoreJournal) {
        RestoreJournalStore.write(
            RestoreJournalStore.pathFor(live.resolve("syna.db")),
            journal,
        )
    }

    @Test
    fun `rejects an unknown journal version without touching live data`() {
        val live = live()
        val before = snapshotTree(live)
        writeJournal(live, journal(live, version = 99))

        val recovery = RestoreRecovery.recover(restoreTestConfig(live))

        assertFalse(recovery.recovered)
        assertTrue(
            recovery.problems.any { it.contains("Could not read") && it.contains("unsupported version") },
            recovery.problems.joinToString(),
        )
        assertTrue(snapshotTree(live).keys.containsAll(before.keys))
    }

    @Test
    fun `refuses a journal destination outside the configured live paths`() {
        val live = live()
        val canary = directory.resolve("canary").also(Files::createDirectories)
        Files.writeString(canary.resolve("do-not-delete"), "keep")
        writeJournal(
            live,
            journal(
                live,
                destination = canary,
                staging = canary.resolve(".syna-restore-staging-canary-journal"),
                previous = canary.resolve(".syna-restore-old-canary-journal"),
            ),
        )

        val recovery = RestoreRecovery.recover(restoreTestConfig(live))

        assertFalse(recovery.recovered)
        assertTrue(
            recovery.problems.any { it.contains("not one of the configured live paths") },
            recovery.problems.joinToString(),
        )
        assertTrue(Files.isRegularFile(canary.resolve("do-not-delete")))
    }

    @Test
    fun `refuses a previous path that is not an expected restore sibling`() {
        val live = live()
        val important = live.resolve("important-data")
        Files.writeString(important, "keep me")
        writeJournal(
            live,
            journal(
                live,
                staging = live.resolve(".syna-restore-staging-blobs-journal"),
                previous = important,
            ),
        )

        val recovery = RestoreRecovery.recover(restoreTestConfig(live))

        assertFalse(recovery.recovered)
        assertTrue(
            recovery.problems.any { it.contains("expected .syna-restore-*") },
            recovery.problems.joinToString(),
        )
        assertTrue(Files.isRegularFile(important))
        assertTrue(Files.isRegularFile(live.resolve("blobs/stale.bin")))
    }

    @Test
    fun `refuses a symlinked previous copy and leaves its target intact`() {
        assumeFalse("symlink test", PlatformPaths.isWindows)

        val live = live()
        val canary = directory.resolve("canary-target").also(Files::createDirectories)
        Files.writeString(canary.resolve("keep"), "keep")
        val previous = live.resolve(".syna-restore-old-blobs-journal")
        try {
            Files.createSymbolicLink(previous, canary)
        } catch (_: Exception) {
            assumeFalse("symlinks unavailable", true)
        }
        writeJournal(
            live,
            journal(
                live,
                staging = live.resolve(".syna-restore-staging-blobs-journal"),
                previous = previous,
            ),
        )

        val recovery = RestoreRecovery.recover(restoreTestConfig(live))

        assertFalse(recovery.recovered)
        assertTrue(
            recovery.problems.any { it.contains("symbolic link") },
            recovery.problems.joinToString(),
        )
        assertTrue(Files.isRegularFile(canary.resolve("keep")))
        assertTrue(Files.isRegularFile(live.resolve("blobs/stale.bin")))
    }

    @Test
    fun `rejects a symlinked journal file`() {
        assumeFalse("symlink test", PlatformPaths.isWindows)

        val live = live()
        val target = directory.resolve("malicious-journal.json")
        Files.writeString(target, "{}")
        Files.createSymbolicLink(
            restoreTestConfig(live).let { RestoreJournalStore.pathFor(Path.of(it.databasePath)) },
            target,
        )

        val recovery = RestoreRecovery.recover(restoreTestConfig(live))

        assertFalse(recovery.recovered)
        assertTrue(
            recovery.problems.any { it.contains("journal is a symbolic link") },
            recovery.problems.joinToString(),
        )
    }

    @Test
    fun `refuses recovery under a world-writable live parent`() {
        assumeFalse("POSIX permissions test", PlatformPaths.isWindows)

        val live = live()
        Files.setPosixFilePermissions(live, PosixFilePermissions.fromString("rwxrwxrwx"))
        writeJournal(
            live,
            journal(
                live,
                staging = live.resolve(".syna-restore-staging-blobs-journal"),
                previous = live.resolve(".syna-restore-old-blobs-journal"),
                complete = true,
            ),
        )

        val recovery = RestoreRecovery.recover(restoreTestConfig(live))

        assertFalse(recovery.recovered)
        assertTrue(
            recovery.problems.any { it.contains("world-writable") },
            recovery.problems.joinToString(),
        )
    }

    @Test
    fun `rejects an oversized journal before decoding it`() {
        val live = live()
        val journalPath = RestoreJournalStore.pathFor(live.resolve("syna.db"))
        Files.writeString(
            journalPath,
            Json.encodeToString(
                RestoreJournal.serializer(),
                journal(live, complete = true),
            ) + " ".repeat((RestoreJournalStore.MAX_JOURNAL_BYTES + 1).toInt()),
        )

        val recovery = RestoreRecovery.recover(restoreTestConfig(live))

        assertFalse(recovery.recovered)
        assertTrue(
            recovery.problems.any { it.contains("larger than") },
            recovery.problems.joinToString(),
        )
    }
}
