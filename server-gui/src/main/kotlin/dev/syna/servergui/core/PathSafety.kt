package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission

/**
 * Compares paths where symlinked parents and `..` segments must not hide an
 * overlap. The nearest existing ancestor is resolved so a path that does not
 * exist yet is compared against its real parent.
 */
internal fun comparablePath(path: Path): Path {
    val absolute = path.toAbsolutePath().normalize()
    val missing = ArrayDeque<Path>()
    var candidate: Path? = absolute
    while (candidate != null) {
        val real = runCatching { candidate.toRealPath() }.getOrNull()
        if (real != null) {
            var resolved: Path = real
            for (name in missing.toList().asReversed()) {
                resolved = resolved.resolve(name)
            }
            return resolved.normalize()
        }
        candidate.fileName?.let { missing.addLast(it) }
        candidate = candidate.parent
    }
    return absolute
}

internal fun pathsOverlap(first: Path, second: Path): Boolean {
    val a = comparablePath(first)
    val b = comparablePath(second)
    return a == b || a.startsWith(b) || b.startsWith(a)
}

internal fun pathIsSameOrInside(child: Path, parent: Path): Boolean =
    comparablePath(child).startsWith(comparablePath(parent))

/**
 * Returns a plain-language error when two live data paths are equal, or one is
 * an ancestor or descendant of the other. [paths] are label/path pairs.
 */
internal fun livePathOverlap(paths: List<Pair<String, Path>>): String? {
    for (firstIndex in 0 until paths.lastIndex) {
        val (firstLabel, first) = paths[firstIndex]
        for (secondIndex in firstIndex + 1 until paths.size) {
            val (secondLabel, second) = paths[secondIndex]
            if (pathsOverlap(first, second)) {
                return "The $firstLabel and the $secondLabel must not overlap. " +
                    "Choose separate locations for the live database, TLS, blob, and avatar paths."
            }
        }
    }
    return null
}

internal fun pathExistsNoFollow(path: Path): Boolean =
    Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)

/**
 * Returns the first dangling symbolic link in [path]. A dangling link exists
 * as a link but its target does not; resolving the nearest existing ancestor
 * alone would silently treat the unresolved remainder as ordinary path names.
 */
internal fun danglingSymlinkComponent(path: Path): Path? {
    val absolute = path.toAbsolutePath().normalize()
    val root = absolute.root ?: return null
    var current = root
    for (name in root.relativize(absolute)) {
        current = current.resolve(name)
        if (Files.isSymbolicLink(current) && !Files.exists(current)) {
            return current
        }
    }
    return null
}

/**
 * Rejects paths whose own entry or direct parent is a symbolic link, and any
 * dangling link anywhere in the chain. Resolvable system-level symlinks such as
 * macOS `/var` stay usable; swapping a direct parent or leaf is what changes
 * where the GUI writes.
 */
internal fun pathSymlinkProblem(path: Path, label: String): String? {
    danglingSymlinkComponent(path)?.let {
        return "The $label contains a dangling symbolic link: $it"
    }
    val absolute = path.toAbsolutePath().normalize()
    if (Files.isSymbolicLink(absolute)) {
        return "The $label is a symbolic link: $absolute"
    }
    val parent = absolute.parent
    if (parent != null && Files.isSymbolicLink(parent)) {
        return "The $label has a symbolic-link parent: $parent"
    }
    return null
}

/** True when the file's owner is the current user (fail closed on errors). */
internal fun isOwnedByCurrentUser(path: Path): Boolean {
    val user = System.getProperty("user.name")?.takeIf { it.isNotBlank() } ?: return false
    val owner = runCatching { Files.getOwner(path).name }.getOrNull() ?: return false
    return if (PlatformPaths.isWindows) {
        owner.equals(user, ignoreCase = true) ||
            owner.endsWith("\\$user", ignoreCase = true) ||
            owner.endsWith("/$user", ignoreCase = true)
    } else {
        owner == user
    }
}

/**
 * Group- or world-writable live parents let another local account replace the
 * database or tree between recovery and use. Returns a plain-language problem
 * or null when the parent is private (or the platform has no POSIX modes).
 */
internal fun worldWritableParentProblem(path: Path, label: String): String? {
    if (PlatformPaths.isWindows) return null
    val parent = path.toAbsolutePath().normalize().parent ?: return null
    if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return null
    val view = Files.getFileAttributeView(parent, PosixFileAttributeView::class.java)
        ?: return null
    val permissions = runCatching { view.readAttributes().permissions() }.getOrNull()
        ?: return null
    val shared = setOf(PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE)
    return if (permissions.any { it in shared }) {
        "The $label is inside a group- or world-writable directory: $parent. " +
            "Move the live data into a directory only this account can write."
    } else {
        null
    }
}
