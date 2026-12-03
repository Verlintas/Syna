package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path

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
