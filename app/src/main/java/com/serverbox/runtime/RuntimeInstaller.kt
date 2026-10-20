package com.serverbox.runtime

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import org.tukaani.xz.XZInputStream

class InstallException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A mirror that delivers bytes too slowly; the installer retries on the next one. */
private class SlowMirrorException(message: String) : Exception(message)

/**
 * Installs Termux-built runtimes (OpenJDK for Minecraft, Mono for Terraria) into an
 * app-private prefix, exactly like $pkg install$ does: apt index -> dependency closure
 * -> download .deb files -> extract into $<filesDir>/prefix$.
 *
 * Mirrors are tried in order and the fastest one is remembered, so a slow CDN cannot
 * turn a 50 MB runtime into an hour-long download.
 */
class RuntimeInstaller(
    private val prefixDir: File,
    private val cacheDir: File,
) {

    private val arch: String by lazy { Elf.aptArch }
    private val incomplete = File(prefixDir.parentFile, "${prefixDir.name}.incomplete")
    private val mirrorFile = File(cacheDir, "apt-mirror")
    private val indexLock = Any()
    private val installLock = Any()

    private var cachedIndex: Pair<String, PackageIndex>? = null
    private var cachedIndexAt = 0L

    val javaBin: File get() = File(prefixDir, "usr/bin/java")
    val monoBin: File get() = File(prefixDir, "usr/bin/mono")
    private val monoSgen: File get() = File(prefixDir, "usr/bin/mono-sgen")
    val prefixPath: String get() = prefixDir.absolutePath

    /** Older prefixes may lack the $mono$ symlink but still have the real binary. */
    fun monoExecutable(): File? = monoBin.takeIf { it.isFile } ?: monoSgen.takeIf { it.isFile }

    fun isJavaInstalled(): Boolean {
        val java = javaExecutable() ?: return false
        if (!isUsable(java)) return false
        val jdk = runCatching { java.canonicalFile.parentFile?.parentFile }.getOrNull() ?: return false
        return nonEmpty(File(jdk, "lib/modules")) && nonEmpty(File(jdk, "lib/server/libjvm.so"))
    }

    /** Termux openjdk has no usr/bin/java; the deb postinst creates it and we do not run it. */
    fun javaExecutable(): File? = javaBin.takeIf { it.isFile } ?: javaFallback()

    /** Major release of the JVM currently linked in the prefix (null when missing). */
    fun installedJavaMajor(): Int? {
        val java = javaExecutable() ?: return null
        val path = runCatching { java.canonicalFile.absolutePath }.getOrNull() ?: return null
        return majorFromPath(path)
    }

    private fun majorFromPath(path: String): Int? =
        Regex("(?:java|jdk|openjdk)-(\\d+)").find(path)?.groupValues?.get(1)?.toIntOrNull()

    private fun javaFallback(): File? =
        File(prefixDir, "usr/lib/jvm").listFiles()
            ?.asSequence()
            ?.map { File(it, "bin/java") }
            ?.filter { it.isFile }
            ?.maxByOrNull { majorFromPath(it.absolutePath) ?: 0 }

    /** A prefix interrupted mid-extraction has the binary but not the BCL. */
    fun isMonoInstalled(): Boolean =
        monoExecutable()?.let { isUsable(it) } == true &&
            nonEmpty(File(prefixDir, "usr/lib/mono/4.5/mscorlib.dll")) &&
            nonEmpty(File(prefixDir, "usr/etc/mono/4.5/machine.config"))

    private fun nonEmpty(file: File): Boolean = file.isFile && file.length() > 0

    /** True when the next install must wipe the prefix (foreign ABI or interrupted run). */
    fun needsRebuild(): Boolean =
        incomplete.isFile || listOfNotNull(javaExecutable(), monoExecutable())
            .any { it.isFile && Elf.isForeign(it) }

    /** A runtime from another ABI looks installed but cannot be executed here. */
    private fun isUsable(bin: File): Boolean =
        bin.isFile && bin.canExecute() && !Elf.isForeign(bin)

    /**
     * Java preference follows Mojang's metadata: 1.20.5+ needs 21 and 26.x needs 25.
     * [requiredMajor] lets the caller pass the exact value fetched from the version JSON.
     * Newer fallbacks are allowed, but never an older JVM than the server requires.
     */
    fun installJava(
        mcVersion: String = "",
        requiredMajor: Int? = null,
        onProgress: (String, Float) -> Unit,
    ) = install(javaCandidates(mcVersion, requiredMajor), onProgress)

    internal fun javaCandidates(mcVersion: String, requiredMajor: Int? = null): List<String> {
        val required = requiredMajor?.takeIf { it > 0 } ?: recommendedJavaMajor(mcVersion)
        val order = when {
            required >= 25 -> listOf(25)
            required >= 21 -> listOf(21, 25)
            else -> listOf(17, 21, 25)
        }
        return order.map { "openjdk-$it" }
    }

    /** Offline fallback when Mojang's version JSON cannot be fetched. */
    internal fun recommendedJavaMajor(mcVersion: String): Int {
        if (mcVersion.isBlank()) return 25
        val parts = mcVersion.split(".")
        val major = parts.firstOrNull()?.toIntOrNull() ?: return 25
        // Calendar versions (26.x+) all ship the latest JVM requirement.
        if (major != 1) return 25
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
        return if (minor >= 21 || (minor == 20 && patch >= 5)) 21 else 17
    }

    fun installMono(onProgress: (String, Float) -> Unit) = install(listOf("mono"), onProgress)

    private fun install(candidates: List<String>, onProgress: (String, Float) -> Unit): List<DebPackage> =
        synchronized(installLock) { installLocked(candidates, onProgress) }

    private fun installLocked(candidates: List<String>, onProgress: (String, Float) -> Unit): List<DebPackage> {
        val (repo, index) = fetchIndex(candidates)
        val root = index.firstAvailable(candidates)
            ?: throw InstallException("El repositorio no publica ninguno de: ${candidates.joinToString()}")
        val closure = index.resolve(listOf(root.name))
        if (closure.isEmpty()) throw InstallException("No se pudo resolver dependencias de ${root.name}")

        // Download everything before touching the prefix: a dropped connection must not
        // destroy a runtime that currently works.
        val debs = ArrayList<Pair<DebPackage, File>>(closure.size)
        closure.forEachIndexed { position, pkg ->
            val deb = cachedDeb(pkg) ?: downloadFromMirrors(pkg, repo) { done, total ->
                val fraction = if (total > 0) done.toFloat() / total else 0f
                onProgress(pkg.name, (position + fraction) / closure.size * 0.7f)
            }
            debs += pkg to deb
        }

        // A prefix left behind by another ABI cannot run here (ENOEXEC on launch).
        val foreign = listOfNotNull(javaExecutable(), monoExecutable())
            .any { it.isFile && Elf.isForeign(it) }
        val rebuild = incomplete.isFile || foreign
        incomplete.parentFile?.mkdirs()
        incomplete.writeText("installing")
        if (rebuild && !prefixDir.deleteRecursively() && prefixDir.exists()) {
            throw InstallException("No se pudo limpiar el runtime anterior.")
        }
        prefixDir.mkdirs()

        debs.forEachIndexed { position, (pkg, deb) ->
            try {
                DebExtractor.extract(deb, prefixDir)
            } catch (e: Exception) {
                throw InstallException("Error extrayendo ${pkg.name}: ${e.message}", e)
            }
            onProgress(pkg.name, 0.7f + 0.3f * (position + 1) / debs.size)
        }
        ensureExecutableBits()
        if (candidates.any { it.startsWith("openjdk") }) linkJava(closure.first().name)
        verifyInstall(candidates)
        incomplete.delete()
        pruneCache()
        return closure
    }

    /** Recreates (or repoints) the usr/bin/java alternative the deb postinst would make. */
    private fun linkJava(rootName: String) {
        val jvmRoot = File(prefixDir, "usr/lib/jvm")
        val expectedVersion = Regex("openjdk-(\\d+)").find(rootName)?.groupValues?.get(1)
        val jdks = jvmRoot.listFiles()
            ?.filter { File(it, "bin/java").isFile }
            ?.sortedByDescending { majorFromPath(it.absolutePath) ?: 0 }
            .orEmpty()
        val jdk = expectedVersion
            ?.let { version -> jdks.firstOrNull { it.name == "java-$version-openjdk" } }
            ?: jdks.firstOrNull()
            ?: return
        val target = File("../lib/jvm/${jdk.name}/bin/java").toPath()
        javaBin.parentFile?.mkdirs()
        // Only replace our own symlink; never clobber a real java binary.
        if (java.nio.file.Files.isSymbolicLink(javaBin.toPath())) {
            if (runCatching { java.nio.file.Files.readSymbolicLink(javaBin.toPath()) }.getOrNull() == target) {
                return
            }
            runCatching { java.nio.file.Files.deleteIfExists(javaBin.toPath()) }
        } else if (javaBin.exists()) {
            return
        }
        runCatching { java.nio.file.Files.createSymbolicLink(javaBin.toPath(), target) }
    }

    /** Catches a prefix that has the right ELF but cannot actually start. */
    private fun verifyInstall(candidates: List<String>) {
        if (candidates.contains("mono")) {
            val mono = monoExecutable()
                ?: throw InstallException("Mono no quedó instalado correctamente.")
            val mscorlib = File(prefixDir, "usr/lib/mono/4.5/mscorlib.dll")
            val machineConfig = File(prefixDir, "usr/etc/mono/4.5/machine.config")
            if (!nonEmpty(mscorlib) || !nonEmpty(machineConfig)) {
                throw InstallException("La instalación de Mono está incompleta.")
            }
            val process = try {
                ProcessBuilder(mono.absolutePath, "--version")
                    .redirectErrorStream(true)
                    .apply { runtimeEnv(mono).forEach { (key, value) -> environment()[key] = value } }
                    .start()
            } catch (e: Exception) {
                throw InstallException("Mono no se puede ejecutar en este dispositivo.", e)
            }
            val finished = process.waitFor(15, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            val output = process.inputStream.bufferedReader().readText()
            if (!finished || process.exitValue() != 0) {
                throw InstallException("Mono no se ejecuta en este dispositivo: ${output.take(160)}")
            }
        }
        if (candidates.any { it.startsWith("openjdk") }) {
            val java = javaExecutable()
            val jdk = java?.let { runCatching { it.canonicalFile.parentFile?.parentFile }.getOrNull() }
            val required = listOf("lib/libjli.so", "lib/modules", "lib/server/libjvm.so", "lib/jvm.cfg")
            if (!isJavaInstalled() || jdk == null || required.any { !nonEmpty(File(jdk, it)) }) {
                throw InstallException("La instalación de Java está incompleta.")
            }
            val requiredMajor = candidates.firstNotNullOfOrNull {
                Regex("openjdk-(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull()
            }
            if (requiredMajor != null && (installedJavaMajor() ?: 0) < requiredMajor) {
                throw InstallException("Java $requiredMajor no quedó activo en el runtime.")
            }
        }
    }

    private fun runtimeEnv(mono: File): Map<String, String> {
        val usr = mono.parentFile?.parentFile?.absolutePath ?: return emptyMap()
        val tmp = File(usr, "tmp").apply { mkdirs() }
        val home = File(usr, "home").apply { mkdirs() }
        return mapOf(
            "LD_LIBRARY_PATH" to "$usr/lib:$usr/lib64",
            "PATH" to "$usr/bin:/system/bin",
            "TMPDIR" to tmp.absolutePath,
            "HOME" to home.absolutePath,
            "LANG" to "C.UTF-8",
            "LC_ALL" to "C.UTF-8",
            "MONO_CFG_DIR" to "$usr/etc",
            "MONO_GAC_PREFIX" to usr,
            "MONO_PATH" to "$usr/lib/mono/4.5:$usr/lib/mono",
        )
    }

    // --- apt index -----------------------------------------------------------

    /** Returns the mirror that answered quickly and the parsed index. */
    private fun fetchIndex(candidates: List<String>): Pair<String, PackageIndex> {
        synchronized(indexLock) {
            val cached = cachedIndex
            if (cached != null &&
                System.currentTimeMillis() - cachedIndexAt < INDEX_TTL_MS &&
                cached.second.firstAvailable(candidates) != null
            ) {
                return cached
            }
        }
        var last: Exception? = null
        val packages = "dists/stable/main/binary-$arch/Packages"
        for (repo in orderedMirrors()) {
            val index = try {
                val connection = openConnection("$repo$packages")
                try {
                    connection.inputStream.use { input ->
                        PackageIndex.read(input, System.currentTimeMillis() + 30_000)
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                last = e
                continue
            }
            if (index.firstAvailable(candidates) != null) {
                synchronized(indexLock) {
                    cachedIndex = repo to index
                    cachedIndexAt = System.currentTimeMillis()
                }
                if (mirrorFile.takeIf { it.isFile }?.readText()?.trim() != repo) {
                    mirrorFile.parentFile?.mkdirs()
                    runCatching { mirrorFile.writeText(repo) }
                }
                return repo to index
            }
        }
        throw InstallException("No se pudo conectar con el servidor de paquetes. Revisa tu conexión.", last)
    }

    private fun orderedMirrors(): List<String> {
        val saved = mirrorFile.takeIf { it.isFile }?.let { runCatching { it.readText().trim() }.getOrNull() }
        return if (saved != null && MIRRORS.contains(saved)) {
            listOf(saved) + MIRRORS.filter { it != saved }
        } else {
            MIRRORS
        }
    }

    // --- downloads -----------------------------------------------------------

    private fun downloadFromMirrors(
        pkg: DebPackage,
        preferredRepo: String,
        onBytes: (Long, Long) -> Unit,
    ): File {
        var last: Exception? = null
        for (repo in (listOf(preferredRepo) + orderedMirrors()).distinct()) {
            try {
                val file = download(repo, pkg, onBytes)
                if (repo != preferredRepo) {
                    runCatching { mirrorFile.writeText(repo) }
                }
                return file
            } catch (e: Exception) {
                // download() removes only its own .part; never touch other installers' cache.
                last = e
            }
        }
        throw InstallException("Descarga fallida de ${pkg.name}: ${last?.message}", last)
    }

    private fun download(repo: String, pkg: DebPackage, onBytes: (Long, Long) -> Unit): File {
        cacheDir.mkdirs()
        val target = File(cacheDir, debName(pkg))
        val part = File(cacheDir, "${target.name}.part")
        part.delete()
        val connection = openConnection("$repo${pkg.filename}")
        val total = connection.contentLengthLong
        var windowStart = System.currentTimeMillis()
        var windowBytes = 0L
        var done = 0L
        try {
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        windowBytes += read
                        val now = System.currentTimeMillis()
                        if (now - windowStart >= 10_000) {
                            val speed = windowBytes * 1000 / (now - windowStart)
                            // A mirror that trickles is worse than retrying elsewhere.
                            if (speed < MIN_BYTES_PER_SECOND && (total <= 0 || done < total * 9 / 10)) {
                                throw SlowMirrorException("$repo va demasiado lento")
                            }
                            windowStart = now
                            windowBytes = 0
                        }
                        // 100 updates per package instead of one per 64 KB.
                        val percent = if (total > 0) (done * 100 / total).toInt() else 0
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onBytes(done, total)
                        }
                    }
                    onBytes(done, total)
                }
            }
            if (total > 0 && done != total) {
                throw InstallException("Descarga incompleta de ${pkg.name}: $done/$total bytes")
            }
            if (pkg.sha256.isNotBlank()) {
                val actual = sha256(part)
                if (!actual.equals(pkg.sha256, ignoreCase = true)) {
                    throw InstallException("SHA-256 incorrecto para ${pkg.name}")
                }
            }
        } catch (e: Exception) {
            part.delete()
            throw if (e is SlowMirrorException) e
            else InstallException("Descarga fallida de ${pkg.name}: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        return target
    }

    private fun debName(pkg: DebPackage): String = "${pkg.name}_${pkg.version}_$arch.deb"

    private fun cachedDeb(pkg: DebPackage): File? {
        val cached = File(cacheDir, debName(pkg))
        if (!cached.isFile || cached.length() <= 0) return null
        // A deb interrupted by an old build can be non-empty but truncated.
        if (pkg.size > 0 && cached.length() != pkg.size) {
            cached.delete()
            return null
        }
        if (pkg.sha256.isNotBlank() && !sha256(cached).equals(pkg.sha256, ignoreCase = true)) {
            cached.delete()
            return null
        }
        return cached
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    /** Drops legacy/other-ABI debs; Terraria zips and other cache files are untouched. */
    private fun pruneCache() {
        cacheDir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val stale = file.name.endsWith(".deb.part") ||
                (file.name.endsWith(".deb") && !file.name.endsWith("_$arch.deb"))
            if (stale) file.delete()
        }
    }

    private fun ensureExecutableBits() {
        File(prefixDir, "usr/bin").listFiles()?.forEach { it.setExecutable(true, false) }
        File(prefixDir, "usr/libexec").listFiles()?.forEach { it.setExecutable(true, false) }
    }

    private fun openConnection(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ServerBox/0.1")
            connect()
            if (responseCode !in 200..299) {
                disconnect()
                throw InstallException("El servidor respondió HTTP $responseCode para $url")
            }
        }

    companion object {
        private const val MIN_BYTES_PER_SECOND = 24_000L
        private const val INDEX_TTL_MS = 30 * 60 * 1000L

        private val MIRRORS = listOf(
            "https://packages.termux.dev/apt/termux-main/",
            "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main/",
            "https://mirrors.bfsu.edu.cn/termux/apt/termux-main/",
            "https://mirror.mwt.me/termux/main/",
        )
    }
}
