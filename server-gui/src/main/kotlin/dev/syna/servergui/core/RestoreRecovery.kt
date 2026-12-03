package dev.syna.servergui.core

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val RESTORE_JOURNAL_NAME = ".syna-restore-journal.json"

@Serializable
internal data class RestoreJournalComponent(
    val label: String,
    val destination: String,
    val staging: String,
    val previous: String,
    val hadPrevious: Boolean,
    val database: Boolean = false,
)

@Serializable
internal data class RestoreJournal(
    val version: Int = 1,
    val source: String,
    val safetyBackup: String? = null,
    val complete: Boolean = false,
    val components: List<RestoreJournalComponent>,
)

internal object RestoreJournalStore {
    private val json = Json {
        prettyPrint = true
    }

    fun pathFor(database: Path): Path {
        val parent = database.toAbsolutePath().normalize().parent
            ?: throw RestoreException("The live database path has no parent directory.")
        return parent.resolve(RESTORE_JOURNAL_NAME)
    }

    fun write(path: Path, journal: RestoreJournal) {
        val parent = path.parent
            ?: throw RestoreException("The restore journal path has no parent directory.")
        Files.createDirectories(parent)
        val temporary = Files.createTempFile(parent, ".syna-restore-journal-", ".tmp")
        try {
            Files.writeString(
                temporary,
                json.encodeToString(RestoreJournal.serializer(), journal),
            )
            moveRestorePath(temporary, path, replace = true)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    fun read(path: Path): RestoreJournal =
        json.decodeFromString(RestoreJournal.serializer(), Files.readString(path))
}

internal data class RestoreRecoveryResult(
    val recovered: Boolean = false,
    val message: String? = null,
    val problems: List<String> = emptyList(),
)

/**
 * Replays an interrupted restore from its journal, or cleans up older leftover
 * swap folders when no journal is available. Live data is only changed when
 * there is a previous copy that can be restored.
 */
internal object RestoreRecovery {
    private data class LiveDestination(
        val path: Path,
        val database: Boolean,
    )

    fun recover(config: AppConfig): RestoreRecoveryResult {
        val normalized = config.normalized()
        val database = runCatching {
            PlatformPaths.resolveUserPath(normalized.databasePath)
        }.getOrElse {
            return RestoreRecoveryResult(
                problems = listOf(
                    "Could not check for an interrupted restore: " +
                        (it.message ?: "invalid database path"),
                ),
            )
        }

        val journalPath = database.parent?.resolve(RESTORE_JOURNAL_NAME)
        if (journalPath != null && Files.isRegularFile(journalPath, LinkOption.NOFOLLOW_LINKS)) {
            return recoverJournal(journalPath)
        }
        return cleanOrphans(destinations(normalized))
    }

    private fun recoverJournal(journalPath: Path): RestoreRecoveryResult {
        val journal = try {
            RestoreJournalStore.read(journalPath)
        } catch (error: Exception) {
            return RestoreRecoveryResult(
                problems = listOf(
                    "Could not read $journalPath: " +
                        (error.message ?: error::class.simpleName.orEmpty()),
                ),
            )
        }

        if (journal.complete) {
            val problems = mutableListOf<String>()
            journal.components.forEach { component ->
                try {
                    cleanupComponent(component)
                } catch (error: Exception) {
                    problems += "Could not clean up ${component.label}: " +
                        (error.message ?: "I/O error")
                }
            }
            if (problems.isEmpty()) {
                runCatching { Files.deleteIfExists(journalPath) }
                    .onFailure { problems += "Could not remove $journalPath: ${it.message ?: "I/O error"}" }
            }
            return RestoreRecoveryResult(
                recovered = problems.isEmpty(),
                message = if (problems.isEmpty()) {
                    "Cleaned up the leftover files from a completed restore."
                } else {
                    null
                },
                problems = problems,
            )
        }

        val problems = rollback(journal).toMutableList()
        if (problems.isEmpty()) {
            runCatching { Files.deleteIfExists(journalPath) }
                .onFailure { problems += "Could not remove $journalPath: ${it.message ?: "I/O error"}" }
        }
        return RestoreRecoveryResult(
            recovered = problems.isEmpty(),
            message = if (problems.isEmpty()) {
                "Recovered the previous live data from an interrupted restore."
            } else {
                "An interrupted restore could not be fully recovered. " +
                    "The pre-restore safety backup is at ${journal.safetyBackup ?: "an unavailable path"}."
            },
            problems = problems,
        )
    }

    fun rollback(journal: RestoreJournal): List<String> {
        val problems = mutableListOf<String>()
        journal.components.asReversed().forEach { component ->
            try {
                rollbackComponent(component)
            } catch (error: Exception) {
                problems += "Could not recover ${component.label} at ${component.destination}: " +
                    (error.message ?: "I/O error")
            }
        }
        return problems
    }

    private fun rollbackComponent(component: RestoreJournalComponent) {
        val destination = Path.of(component.destination).toAbsolutePath().normalize()
        val staging = Path.of(component.staging).toAbsolutePath().normalize()
        val previous = Path.of(component.previous).toAbsolutePath().normalize()

        if (pathExistsNoFollow(previous)) {
            deleteRestorePath(destination)
            if (component.database) deleteSqliteSidecars(destination)
            moveRestorePath(previous, destination)
            if (component.database) moveSqliteSidecars(previous, destination)
        } else if (!component.hadPrevious) {
            deleteRestorePath(destination)
            if (component.database) deleteSqliteSidecars(destination)
        } else if (!pathExistsNoFollow(destination)) {
            throw IOException(
                "Both the live path and its previous copy are missing: $destination",
            )
        }
        if (component.database &&
            !pathExistsNoFollow(previous) &&
            pathExistsNoFollow(destination)
        ) {
            // A crash can happen after the old sidecars were moved aside but
            // before the old database file itself was moved.
            moveSqliteSidecars(previous, destination)
        }
        deleteRestorePath(staging)
    }

    private fun cleanupComponent(component: RestoreJournalComponent) {
        deleteRestorePath(Path.of(component.staging))
        val previous = Path.of(component.previous)
        deleteRestorePath(previous)
        if (component.database) deleteSqliteSidecars(previous)
    }

    private fun cleanOrphans(destinations: List<LiveDestination>): RestoreRecoveryResult {
        val problems = mutableListOf<String>()
        var recovered = false

        destinations.forEach { destination ->
            val parent = destination.path.parent ?: return@forEach
            val name = destination.path.fileName?.toString() ?: return@forEach
            if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return@forEach

            val entries = try {
                Files.list(parent).use { stream -> stream.sorted().toList() }
            } catch (error: Exception) {
                problems += "Could not inspect $parent for leftover restore files: " +
                    (error.message ?: "I/O error")
                return@forEach
            }

            val oldPrefix = ".syna-restore-old-$name-"
            val old = entries.filter { it.fileName.toString().startsWith(oldPrefix) }
            if (old.isNotEmpty()) {
                try {
                    val chosen = old.maxByOrNull {
                        runCatching { Files.getLastModifiedTime(it).toMillis() }.getOrDefault(0L)
                    } ?: old.first()
                    deleteRestorePath(destination.path)
                    if (destination.database) deleteSqliteSidecars(destination.path)
                    moveRestorePath(chosen, destination.path)
                    if (destination.database) moveSqliteSidecars(chosen, destination.path)
                    recovered = true
                    old.forEach { candidate ->
                        if (candidate != chosen && pathExistsNoFollow(candidate)) {
                            deleteRestorePath(candidate)
                        }
                        if (destination.database && candidate != chosen) {
                            deleteSqliteSidecars(candidate)
                        }
                    }
                } catch (error: Exception) {
                    problems += "Could not recover the previous $name at ${destination.path}: " +
                        (error.message ?: "I/O error")
                }
            }

            val stagingPrefixes = listOf(
                ".syna-restore-staging-$name-",
                ".syna-restore-db-$name-",
                // Older builds used this prefix for tree staging folders.
                ".syna-restore-$name-",
            )
            val leftovers = entries.filter { entry ->
                val fileName = entry.fileName.toString()
                stagingPrefixes.any { fileName.startsWith(it) } ||
                    (fileName.startsWith(".syna-restore-journal-") && fileName.endsWith(".tmp")) ||
                    (destination.database &&
                        fileName.startsWith(".syna-restore-") &&
                        fileName.endsWith(".db.tmp"))
            }
            leftovers.forEach { staging ->
                try {
                    deleteRestorePath(staging)
                } catch (error: Exception) {
                    problems += "Could not remove the incomplete restore staging path $staging: " +
                        (error.message ?: "I/O error")
                }
            }
        }

        return RestoreRecoveryResult(
            recovered = recovered,
            message = when {
                recovered -> "Recovered the previous live data from an interrupted restore."
                else -> null
            },
            problems = problems,
        )
    }

    private fun destinations(config: AppConfig): List<LiveDestination> {
        fun resolve(raw: String): Path? = runCatching {
            if (raw.isBlank()) null else PlatformPaths.resolveUserPath(raw)
        }.getOrNull()

        return listOfNotNull(
            resolve(config.databasePath)?.let { LiveDestination(it, database = true) },
            resolve(config.tlsDirectory)?.let { LiveDestination(it, database = false) },
            resolve(config.blobDirectory)?.let { LiveDestination(it, database = false) },
            resolve(config.avatarDirectory)?.let { LiveDestination(it, database = false) },
        )
    }
}

internal fun moveRestorePath(source: Path, destination: Path, replace: Boolean = false) {
    val options = buildList {
        add(StandardCopyOption.ATOMIC_MOVE)
        if (replace) add(StandardCopyOption.REPLACE_EXISTING)
    }.toTypedArray()
    try {
        Files.move(source, destination, *options)
    } catch (_: AtomicMoveNotSupportedException) {
        val fallback = buildList {
            if (replace) add(StandardCopyOption.REPLACE_EXISTING)
        }.toTypedArray()
        Files.move(source, destination, *fallback)
    }
}

internal fun deleteRestorePath(path: Path) {
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
    if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
        Files.deleteIfExists(path)
        return
    }
    Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
        override fun visitFile(
            file: Path,
            attributes: BasicFileAttributes,
        ): FileVisitResult {
            Files.deleteIfExists(file)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(
            directory: Path,
            error: IOException?,
        ): FileVisitResult {
            if (error != null) throw error
            Files.deleteIfExists(directory)
            return FileVisitResult.CONTINUE
        }
    })
}

internal fun sqliteSidecars(database: Path): List<Path> {
    val name = database.fileName?.toString() ?: return emptyList()
    return listOf("-wal", "-shm", "-journal").map { suffix ->
        database.resolveSibling("$name$suffix")
    }
}

internal fun deleteSqliteSidecars(database: Path) {
    sqliteSidecars(database).forEach { Files.deleteIfExists(it) }
}

internal fun moveSqliteSidecars(from: Path, to: Path) {
    val fromName = from.fileName?.toString() ?: return
    val toName = to.fileName?.toString() ?: return
    listOf("-wal", "-shm", "-journal").forEach { suffix ->
        val source = from.resolveSibling("$fromName$suffix")
        if (Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            moveRestorePath(source, to.resolveSibling("$toName$suffix"), replace = true)
        }
    }
}
