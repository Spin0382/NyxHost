package com.serverbox.runtime

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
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

    private fun javaFallback(): File? =
        File(prefixDir, "usr/lib/jvm").listFiles()
            ?.asSequence()
            ?.map { File(it, "bin/java") }
            ?.firstOrNull { it.isFile }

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
     * Java preference mirrors the community Termux scripts: 1.20.5+ prefers OpenJDK 21,
     * everything else OpenJDK 17 first. Falls back to the other, then to newer releases.
     */
    fun installJava(mcVersion: String = "", onProgress: (String, Float) -> Unit) = install(
        javaCandidates(mcVersion),
        onProgress,
    )

    internal fun javaCandidates(mcVersion: String): List<String> {
        val parts = mcVersion.split(".")
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
        val prefer21 = minor >= 21 || (minor == 20 && patch >= 5)
        val primary = if (prefer21) listOf("openjdk-21") else listOf("openjdk-17")
        val secondary = if (prefer21) listOf("openjdk-17") else listOf("openjdk-21")
        return primary + secondary + listOf("openjdk-25")
    }

    fun installMono(onProgress: (String, Float) -> Unit) = install(listOf("mono"), onProgress)

    private fun install(candidates: List<String>, onProgress: (String, Float) -> Unit): List<DebPackage> {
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

    /** Recreates the usr/bin/java alternative that the deb postinst would have made. */
    private fun linkJava(rootName: String) {
        if (javaBin.isFile) return
        val jvmRoot = File(prefixDir, "usr/lib/jvm")
        val expected = when {
            rootName.contains("21") -> "java-21-openjdk"
            rootName.contains("17") -> "java-17-openjdk"
            rootName.contains("25") -> "java-25-openjdk"
            else -> null
        }
        val jdk = listOfNotNull(expected)
            .map { File(jvmRoot, it) }
            .firstOrNull { File(it, "bin/java").isFile }
            ?: jvmRoot.listFiles()?.firstOrNull { File(it, "bin/java").isFile }
            ?: return
        javaBin.parentFile?.mkdirs()
        runCatching { java.nio.file.Files.deleteIfExists(javaBin.toPath()) }
        runCatching {
            java.nio.file.Files.createSymbolicLink(
                javaBin.toPath(),
                File("../lib/jvm/${jdk.name}/bin/java").toPath(),
            )
        }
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
        var last: Exception? = null
        val packages = "dists/stable/main/binary-$arch/Packages"
        for (repo in orderedMirrors()) {
            val text = try {
                readText("$repo$packages", 30_000)
            } catch (e: Exception) {
                last = e
                continue
            }
            val index = PackageIndex.parse(text)
            if (index.firstAvailable(candidates) != null) {
                mirrorFile.parentFile?.mkdirs()
                runCatching { mirrorFile.writeText(repo) }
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

    private fun readText(url: String, deadlineMs: Long): String {
        val connection = openConnection(url)
        try {
            connection.inputStream.use { input ->
                val deadline = System.currentTimeMillis() + deadlineMs
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (System.currentTimeMillis() > deadline) {
                        throw SlowMirrorException("El servidor de paquetes tarda demasiado")
                    }
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                }
                return out.toByteArray().decodeToString()
            }
        } finally {
            connection.disconnect()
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
                last = e
                cacheDir.listFiles()?.forEach { if (it.name.endsWith(".part")) it.delete() }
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
        return cached
    }

    /** Drops legacy/other-ABI debs; Terraria zips and other cache files are untouched. */
    private fun pruneCache() {
        cacheDir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val stale = file.name.endsWith(".part") ||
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

        private val MIRRORS = listOf(
            "https://packages.termux.dev/apt/termux-main/",
            "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main/",
            "https://mirrors.bfsu.edu.cn/termux/apt/termux-main/",
            "https://mirror.mwt.me/termux/main/",
        )
    }
}
