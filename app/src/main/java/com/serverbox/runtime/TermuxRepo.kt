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
        fun parse(text: String): PackageIndex = read(text.byteInputStream())

        /**
         * Streams an apt `Packages` index straight into the map. The Termux index is a few
         * MB; reading it whole and splitting with a regex peaked at ~20 MB of heap on a
         * 2 GB device, so we consume it line by line instead.
         */
        fun read(input: java.io.InputStream, deadline: Long = Long.MAX_VALUE): PackageIndex {
            val map = LinkedHashMap<String, DebPackage>()
            var name = ""
            var version = ""
            var filename = ""
            var size = 0L
            var depends = ArrayList<String>()

            fun commit() {
                if (name.isNotBlank() && filename.isNotBlank() && !map.containsKey(name)) {
                    map[name] = DebPackage(name, version, filename, depends, size)
                }
                name = ""
                version = ""
                filename = ""
                size = 0L
                depends = ArrayList()
            }

            input.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (System.currentTimeMillis() > deadline) {
                        throw java.io.IOException("El servidor de paquetes tarda demasiado")
                    }
                    when {
                        line.isBlank() -> commit()
                        line.startsWith("Package: ") -> name = line.removePrefix("Package: ").trim()
                        line.startsWith("Version: ") -> version = line.removePrefix("Version: ").trim()
                        line.startsWith("Filename: ") -> filename = line.removePrefix("Filename: ").trim()
                        line.startsWith("Size: ") -> size = line.removePrefix("Size: ").trim().toLongOrNull() ?: 0L
                        line.startsWith("Depends: ") ->
                            depends += parseDepends(line.removePrefix("Depends: "))
                    }
                }
            }
            commit()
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
