package dev.syna.servergui.core

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Small fsync seam. The restore path must not report a completed swap before
 * the journal, every staged file, and the destination parents reach stable
 * storage. Tests install [listener] and assert the ordering.
 */
internal object Durability {
    /** Test seam; called after each successful force. */
    @Volatile
    var listener: ((String) -> Unit)? = null

    fun fsyncFile(path: Path, label: String = path.fileName?.toString().orEmpty()) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return
        runCatching {
            FileChannel.open(path, StandardOpenOption.WRITE).use { channel ->
                channel.force(true)
            }
            listener?.invoke("file:$label")
        }
    }

    fun fsyncDirectory(path: Path, label: String = path.fileName?.toString().orEmpty()) {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return
        // Opening a directory for read works on POSIX and is a harmless no-op
        // where the platform refuses it.
        runCatching {
            FileChannel.open(path, StandardOpenOption.READ).use { channel ->
                channel.force(true)
            }
            listener?.invoke("dir:$label")
        }
    }

    fun fsyncParent(path: Path) {
        path.parent?.let { fsyncDirectory(it, it.fileName?.toString().orEmpty()) }
    }
}
