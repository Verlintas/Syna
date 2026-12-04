package dev.syna.servergui.core

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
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
    val version: Int = RestoreJournalStore.CURRENT_VERSION,
    val source: String,
    val safetyBackup: String? = null,
    val complete: Boolean = false,
    val components: List<RestoreJournalComponent>,
)

internal object RestoreJournalStore {
    const val CURRENT_VERSION: Int = 1
    const val MAX_JOURNAL_BYTES: Long = 1024L * 1024L
    const val MAX_COMPONENTS: Int = 16
    val SUPPORTED_VERSIONS: Set<Int> = setOf(CURRENT_VERSION)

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
        if (Files.isSymbolicLink(path)) {
            throw RestoreException("The restore journal is a symbolic link: $path")
        }
        val temporary = Files.createTempFile(parent, ".syna-restore-journal-", ".tmp")
        try {
            Files.writeString(
                temporary,
                json.encodeToString(RestoreJournal.serializer(), journal),
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            // The journal is the only record of where previous copies live.
            // Force it before the rename and force the parent after it.
            Durability.fsyncFile(
                temporary,
                if (journal.complete) "restore-journal-complete" else "restore-journal",
            )
            moveRestorePath(temporary, path, replace = true)
            Durability.fsyncParent(path)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    fun read(path: Path): RestoreJournal {
        if (Files.isSymbolicLink(path)) {
            throw RestoreException("The restore journal is a symbolic link: $path")
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw RestoreException("The restore journal is not a regular file: $path")
        }
        val size = Files.size(path)
        if (size > MAX_JOURNAL_BYTES) {
            throw RestoreException(
                "The restore journal is larger than $MAX_JOURNAL_BYTES bytes.",
            )
        }
        val journal = json.decodeFromString(RestoreJournal.serializer(), Files.readString(path))
        if (journal.version !in SUPPORTED_VERSIONS) {
            throw RestoreException(
                "The restore journal uses unsupported version ${journal.version}.",
            )
        }
        if (journal.components.size > MAX_COMPONENTS) {
            throw RestoreException(
                "The restore journal lists more than $MAX_COMPONENTS components.",
            )
        }
        return journal
    }
}

data class RestoreRecoveryResult(
    val recovered: Boolean = false,
    val message: String? = null,
    val problems: List<String> = emptyList(),
)

/**
 * Replays an interrupted restore from its journal. Destructive work is only
 * performed after the journal has been proven to describe this configuration:
 * every destination is a configured live path, and every staging/previous path
 * is a direct `.syna-restore-*` sibling. Orphans without a journal are reported
 * and left untouched; they are never adopted automatically.
 */
internal object RestoreRecovery {
    private data class LiveDestination(
        val path: Path,
        val label: String,
        val database: Boolean,
    )

    private val recoveryLock = Any()

    fun recover(config: AppConfig): RestoreRecoveryResult = synchronized(recoveryLock) {
        recoverLocked(config)
    }

    private fun recoverLocked(config: AppConfig): RestoreRecoveryResult {
        val normalized = config.normalized()
        val destinations = try {
            destinations(normalized)
        } catch (error: Exception) {
            return RestoreRecoveryResult(
                problems = listOf(
                    "Could not check for an interrupted restore: " +
                        (error.message ?: "invalid live path"),
                ),
            )
        }
        val database = destinations.firstOrNull { it.database }?.path
            ?: return RestoreRecoveryResult(
                problems = listOf("Could not resolve the live database path."),
            )
        val layoutProblems = destinations.mapNotNull { destination ->
            pathSymlinkProblem(destination.path, destination.label)?.let { problem ->
                "$problem Run recovery only after fixing the live path layout."
            }
        }
        if (layoutProblems.isNotEmpty()) {
            return RestoreRecoveryResult(problems = layoutProblems)
        }

        val journalPath = database.parent?.resolve(RESTORE_JOURNAL_NAME)
        if (journalPath != null && pathExistsNoFollow(journalPath)) {
            if (Files.isSymbolicLink(journalPath)) {
                return RestoreRecoveryResult(
                    problems = listOf("The restore journal is a symbolic link: $journalPath"),
                )
            }
            if (!Files.isRegularFile(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                return RestoreRecoveryResult(
                    problems = listOf("The restore journal is not a regular file: $journalPath"),
                )
            }
            return recoverJournal(journalPath, normalized, destinations)
        }
        return cleanOrphans(destinations)
    }

    private fun recoverJournal(
        journalPath: Path,
        config: AppConfig,
        destinations: List<LiveDestination>,
    ): RestoreRecoveryResult {
        if (Files.isSymbolicLink(journalPath)) {
            return RestoreRecoveryResult(
                problems = listOf("The restore journal is a symbolic link: $journalPath"),
            )
        }
        if (!isOwnedByCurrentUser(journalPath)) {
            return RestoreRecoveryResult(
                problems = listOf("The restore journal is not owned by the current user: $journalPath"),
            )
        }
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

        val validationProblems = validateJournal(journal, config, destinations)
        if (validationProblems.isNotEmpty()) {
            return RestoreRecoveryResult(
                problems = validationProblems.map { "Refused to use $journalPath: $it" },
            )
        }
        val permissionProblems = destinations.mapNotNull { destination ->
            worldWritableParentProblem(destination.path, destination.label)
        }
        if (permissionProblems.isNotEmpty()) {
            return RestoreRecoveryResult(problems = permissionProblems)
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
                runCatching {
                    Files.deleteIfExists(journalPath)
                    Durability.fsyncParent(journalPath)
                }.onFailure { problems += "Could not remove $journalPath: ${it.message ?: "I/O error"}" }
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
            runCatching {
                Files.deleteIfExists(journalPath)
                Durability.fsyncParent(journalPath)
            }.onFailure { problems += "Could not remove $journalPath: ${it.message ?: "I/O error"}" }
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

    private fun validateJournal(
        journal: RestoreJournal,
        config: AppConfig,
        destinations: List<LiveDestination>,
    ): List<String> {
        val problems = mutableListOf<String>()
        if (journal.version !in RestoreJournalStore.SUPPORTED_VERSIONS) {
            problems += "unsupported journal version ${journal.version}"
        }
        if (journal.components.isEmpty()) {
            problems += "the journal has no components"
        }
        if (journal.components.size > RestoreJournalStore.MAX_COMPONENTS) {
            problems += "the journal has too many components"
        }

        val byPath = destinations.associateBy { it.path.toAbsolutePath().normalize() }
        val seen = mutableSetOf<Path>()
        journal.components.forEach { component ->
            val destination = journalPath(component.destination)
            val staging = journalPath(component.staging)
            val previous = journalPath(component.previous)
            if (destination == null || staging == null || previous == null) {
                problems += "component ${component.label} has a non-absolute path"
                return@forEach
            }
            val live = byPath[destination]
            if (live == null) {
                problems += "destination $destination is not one of the configured live paths"
                return@forEach
            }
            if (!seen.add(destination)) {
                problems += "destination $destination appears more than once"
            }
            if (component.database != live.database) {
                problems += "component ${component.label} mislabels the live path type"
            }
            val name = destination.fileName?.toString() ?: run {
                problems += "destination $destination has no file name"
                return@forEach
            }
            val parent = destination.parent
            if (parent == null) {
                problems += "destination $destination has no parent directory"
                return@forEach
            }
            fun checkSibling(path: Path, expectedPrefixes: List<String>, kind: String): Boolean {
                if (path.parent != parent) {
                    problems += "$kind path $path is not a direct sibling of $destination"
                    return false
                }
                val fileName = path.fileName?.toString().orEmpty()
                if (expectedPrefixes.none { fileName.startsWith(it) }) {
                    problems += "$kind path $path does not use the expected .syna-restore-* name"
                    return false
                }
                if (pathExistsNoFollow(path)) {
                    if (Files.isSymbolicLink(path)) {
                        problems += "$kind path $path is a symbolic link"
                        return false
                    }
                    val isDirectory = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                    val isRegular = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    if (component.database && !isRegular) {
                        problems += "$kind path $path is not a regular database file"
                        return false
                    }
                    if (!component.database && !isDirectory) {
                        problems += "$kind path $path is not a directory"
                        return false
                    }
                }
                return true
            }

            val stagingPrefixes = if (component.database) {
                listOf(
                    ".syna-restore-db-$name-",
                    // Older builds used one prefix for every component.
                    ".syna-restore-$name-",
                )
            } else {
                listOf(
                    ".syna-restore-staging-$name-",
                    ".syna-restore-$name-",
                )
            }
            checkSibling(staging, stagingPrefixes, "staging")
            checkSibling(previous, listOf(".syna-restore-old-$name-"), "previous")
        }
        return problems
    }

    private fun journalPath(raw: String): Path? = runCatching {
        val path = Path.of(raw)
        if (!path.isAbsolute) null else path.toAbsolutePath().normalize()
    }.getOrNull()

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
            Durability.fsyncParent(destination)
            if (component.database) {
                moveSqliteSidecars(previous, destination)
                Durability.fsyncParent(destination)
            }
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
            Durability.fsyncParent(destination)
        }
        deleteRestorePath(staging)
    }

    private fun cleanupComponent(component: RestoreJournalComponent) {
        deleteRestorePath(Path.of(component.staging))
        val previous = Path.of(component.previous)
        deleteRestorePath(previous)
        if (component.database) deleteSqliteSidecars(previous)
        Durability.fsyncParent(previous)
    }

    private fun cleanOrphans(destinations: List<LiveDestination>): RestoreRecoveryResult {
        val problems = mutableListOf<String>()

        destinations.forEach { destination ->
            val parent = destination.path.parent ?: return@forEach
            val name = destination.path.fileName?.toString() ?: return@forEach
            if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return@forEach
            worldWritableParentProblem(destination.path, destination.label)?.let { problem ->
                problems += problem
                return@forEach
            }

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
                // Adopting an unjournaled copy cannot prove which path it came
                // from or whether it is complete. Leave it and require an
                // explicit restore from the safety backup.
                problems += "Found leftover previous copies without a restore journal at " +
                    old.joinToString(", ") + "; they were left unchanged."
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
                    if (Files.isSymbolicLink(staging)) {
                        problems += "Refused to follow the restore staging symbolic link $staging."
                    } else {
                        deleteRestorePath(staging)
                    }
                } catch (error: Exception) {
                    problems += "Could not remove the incomplete restore staging path $staging: " +
                        (error.message ?: "I/O error")
                }
            }
        }

        return RestoreRecoveryResult(
            recovered = false,
            problems = problems,
        )
    }

    private fun destinations(config: AppConfig): List<LiveDestination> {
        val live = config.resolveLivePaths()
        return buildList {
            add(LiveDestination(live.database, "database path", database = true))
            live.tlsDirectory?.let { add(LiveDestination(it, "TLS directory", database = false)) }
            add(LiveDestination(live.blobDirectory, "blob directory", database = false))
            add(LiveDestination(live.avatarDirectory, "avatar directory", database = false))
        }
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
            if (Files.isSymbolicLink(source) ||
                !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw RestoreException("Refusing to move a non-regular SQLite sidecar: $source")
            }
            moveRestorePath(source, to.resolveSibling("$toName$suffix"), replace = true)
        }
    }
}
