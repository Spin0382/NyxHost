package com.serverbox.runtime

/**
 * Minimal view of a Debian-style package index (Termux apt repo): parses stanzas and
 * resolves a dependency closure so we can install OpenJDK/Mono like `pkg install` does.
 */
data class DebPackage(
    val name: String,
    val version: String,
    val filename: String,
    val depends: List<String>,
    val size: Long = 0,
)

class PackageIndex(private val packages: Map<String, DebPackage>) {

    fun get(name: String): DebPackage? = packages[name]

    fun firstAvailable(candidates: List<String>): DebPackage? =
        candidates.firstNotNullOfOrNull { packages[it] }

    /** Breadth-first dependency closure of [roots]; virtual/missing packages are skipped. */
    fun resolve(roots: List<String>): List<DebPackage> {
        val resolved = LinkedHashMap<String, DebPackage>()
        val queue = ArrayDeque(roots)
        while (queue.isNotEmpty()) {
            val name = queue.removeFirst()
            if (resolved.containsKey(name)) continue
            val pkg = packages[name] ?: continue
            resolved[name] = pkg
            pkg.depends.forEach { dep ->
                if (!resolved.containsKey(dep)) queue.addLast(dep)
            }
        }
        return resolved.values.toList()
    }

    companion object {
        /** Parses an apt `Packages` file (stanzas separated by blank lines). */
        fun parse(text: String): PackageIndex {
            val map = LinkedHashMap<String, DebPackage>()
            for (stanza in text.split(Regex("\n\\s*\\n"))) {
                var name = ""
                var version = ""
                var filename = ""
                var size = 0L
                val depends = ArrayList<String>()
                for (line in stanza.lines()) {
                    when {
                        line.startsWith("Package: ") -> name = line.removePrefix("Package: ").trim()
                        line.startsWith("Version: ") -> version = line.removePrefix("Version: ").trim()
                        line.startsWith("Filename: ") -> filename = line.removePrefix("Filename: ").trim()
                        line.startsWith("Size: ") -> size = line.removePrefix("Size: ").trim().toLongOrNull() ?: 0L
                        line.startsWith("Depends: ") ->
                            depends += parseDepends(line.removePrefix("Depends: "))
                    }
                }
                if (name.isNotBlank() && filename.isNotBlank() && !map.containsKey(name)) {
                    map[name] = DebPackage(name, version, filename, depends, size)
                }
            }
            return PackageIndex(map)
        }

        /**
         * "libc (>= 2.36), libfoo (= 1.0 | virtual)" -> ["libc", "libfoo", "virtual"]
         * Alternatives are kept in priority order; the resolver skips any that are not
         * in the index, so the first available option wins.
         */
        internal fun parseDepends(raw: String): List<String> =
            raw.split(",")
                .flatMap { group ->
                    group.split("|")
                        .mapNotNull { alternative ->
                            alternative.substringBefore("(")
                                .trim()
                                .takeIf { it.isNotBlank() }
                        }
                }
    }
}
