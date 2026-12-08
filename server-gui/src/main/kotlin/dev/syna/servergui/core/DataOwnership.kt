package dev.syna.servergui.core

import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Lifetime lock for one server data directory. It is held by the GUI process
 * (and any test supervisor) from first use until shutdown, so a second GUI, a
 * surviving relay, or a restore cannot mutate the same live paths at once.
 */
internal class DataDirectoryLock private constructor(
    val directory: Path,
    val file: Path,
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {
    override fun close() {
        runCatching { lock.release() }
        runCatching { channel.close() }
    }

    companion object {
        const val LOCK_FILE_NAME = ".syna-gui.lock"
        const val RELAY_PID_FILE_NAME = ".syna-server.pid"

        /** Returns null when another process (or another supervisor) owns it. */
        fun acquire(dataDirectory: Path): DataDirectoryLock? {
            val directory = dataDirectory.toAbsolutePath().normalize()
            Files.createDirectories(directory)
            val file = directory.resolve(LOCK_FILE_NAME)
            if (Files.isSymbolicLink(file)) {
                throw IllegalStateException("The data-directory lock is a symbolic link: $file")
            }
            val channel = FileChannel.open(
                file,
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
            )
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (error: Exception) {
                channel.close()
                throw error
            }
            if (lock == null) {
                channel.close()
                return null
            }
            try {
                val text = "pid=${ProcessHandle.current().pid()}\n"
                channel.truncate(0)
                channel.position(0)
                channel.write(ByteBuffer.wrap(text.toByteArray(StandardCharsets.UTF_8)))
                channel.force(true)
            } catch (error: Exception) {
                runCatching { lock.release() }
                channel.close()
                throw error
            }
            return DataDirectoryLock(directory, file, channel, lock)
        }

        /** PID recorded in an existing lock file, for diagnostics only. */
        fun recordedOwnerPid(dataDirectory: Path): Long? {
            val file = dataDirectory.toAbsolutePath().normalize().resolve(LOCK_FILE_NAME)
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
            return runCatching {
                Files.readString(file).lineSequence()
                    .firstOrNull { it.startsWith("pid=") }
                    ?.removePrefix("pid=")
                    ?.toLongOrNull()
            }.getOrNull()
        }

        fun relayPidFile(dataDirectory: Path): Path =
            dataDirectory.toAbsolutePath().normalize().resolve(RELAY_PID_FILE_NAME)

        fun readRelayPid(dataDirectory: Path): Long? {
            val file = relayPidFile(dataDirectory)
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
            return runCatching { Files.readString(file).trim().toLongOrNull() }.getOrNull()
        }

        fun writeRelayPid(dataDirectory: Path, pid: Long) {
            val file = relayPidFile(dataDirectory)
            if (Files.isSymbolicLink(file)) return
            runCatching {
                Files.writeString(
                    file,
                    "$pid\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                )
                Durability.fsyncParent(file)
            }
        }

        fun clearRelayPid(dataDirectory: Path, pid: Long? = null) {
            val file = relayPidFile(dataDirectory)
            if (Files.isSymbolicLink(file)) return
            if (pid != null && readRelayPid(dataDirectory) != pid) return
            runCatching { Files.deleteIfExists(file) }
        }
    }
}

/** True when [pid] names a live process other than this JVM. */
internal fun foreignProcessAlive(pid: Long?): Boolean {
    if (pid == null || pid <= 0L) return false
    if (pid == ProcessHandle.current().pid()) return false
    return runCatching { ProcessHandle.of(pid).map { it.isAlive }.orElse(false) }.getOrDefault(false)
}

/**
 * TCP connect probe for a relay that survived a GUI crash or belongs to
 * another data directory. It does not send application bytes.
 */
internal fun probeRelayListening(
    bindAddress: String,
    timeoutMillis: Int = 250,
): Boolean {
    val separator = bindAddress.lastIndexOf(':')
    if (separator <= 0 || separator == bindAddress.lastIndex) return false
    val rawHost = bindAddress.substring(0, separator).removePrefix("[").removeSuffix("]")
    val host = when (rawHost) {
        "0.0.0.0" -> "127.0.0.1"
        "::", "" -> "::1"
        else -> rawHost
    }
    val port = bindAddress.substring(separator + 1).toIntOrNull() ?: return false
    return runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMillis)
            true
        }
    }.getOrDefault(false)
}

/**
 * Environment isolation for relay/backup children. Every inherited `SYNA_*`
 * value is dropped before the GUI supplies only the mode it intends, so shell
 * exports such as `SYNA_ALLOW_INSECURE_BIND=1` or `SYNA_BACKUP_DIR` cannot
 * change the child's behavior behind the GUI's back.
 */
internal object ChildEnvironment {
    fun sanitize(
        base: Map<String, String>,
        overrides: Map<String, String>,
    ): SanitizedEnvironment {
        val environment = LinkedHashMap(base)
        val removed = mutableListOf<String>()
        environment.keys
            .filter { it.startsWith("SYNA_") }
            .forEach { name ->
                environment.remove(name)
                if (base[name]?.isNotBlank() == true && name !in overrides) {
                    removed += name
                }
            }
        environment.putAll(overrides)
        return SanitizedEnvironment(environment, removed.sorted())
    }
}

data class SanitizedEnvironment(
    val values: Map<String, String>,
    val ignoredOverrides: List<String>,
)
