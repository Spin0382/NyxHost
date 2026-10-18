package com.serverbox.runtime

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Installs the official Terraria dedicated server (terraria.org) into a server directory,
 * extracting only the `Linux` build — the same files the Termux community scripts use
 * with `mono --server --gc=sgen -O=all TerrariaServer.exe`.
 */
class TerrariaInstaller(private val cacheDir: File) {

    data class Release(val build: String, val label: String) {
        val zipName: String get() = "terraria-server-$build.zip"
        val zipUrl: String
            get() = "https://terraria.org/api/download/pc-dedicated-server/terraria-server-$build.zip"
        val exeRelative: String get() = "Linux/TerrariaServer.exe"
    }

    /** Official dedicated server builds published by Re-Logic (newest first). */
    val releases = listOf(
        Release("1458", "1.4.5.8"),
        Release("1449", "1.4.4.9"),
        Release("1436", "1.4.3.6"),
    )

    fun release(build: String): Release =
        releases.firstOrNull { it.build == build } ?: releases.first()

    val release: Release get() = releases.first()

    fun isInstalled(serverDir: File, build: String = release.build): Boolean =
        File(serverDir, release(build).exeRelative).isFile

    /** Downloads (or reuses the cached zip) and extracts the Linux server into [serverDir]. */
    fun installInto(serverDir: File, build: String = release.build, onProgress: (String, Float) -> Unit) {
        val version = release(build)
        val zip = cachedZip(version) ?: downloadZip(version, onProgress)
        serverDir.mkdirs()
        var extracted = 0
        var totalBytes = 0L
        var doneBytes = 0L
        // Keep the `Linux/` subfolder: the server is launched as
        // `mono Linux/TerrariaServer.exe`, exactly like the community Termux scripts.
        val buildPrefix = "${version.build}/"
        val linuxPrefix = "$buildPrefix" + "Linux/"

        java.util.zip.ZipFile(zip).use { archive ->
            val entries = archive.entries().asSequence()
                .filter { !it.isDirectory && it.name.startsWith(linuxPrefix) }
                .toList()
            totalBytes = entries.sumOf { it.size }
            for (entry in entries) {
                val rel = entry.name.removePrefix(buildPrefix)
                if (rel.isBlank() || rel.split('/').any { it == ".." }) continue
                // Match the community-proven layout: drop the bundled mono runtime files.
                val base = rel.substringAfterLast('/')
                if (base.startsWith("System") || base.startsWith("Mono") ||
                    base == "monoconfig" || base == "mscorlib.dll"
                ) {
                    continue
                }
                val target = File(serverDir, rel)
                target.parentFile?.mkdirs()
                archive.getInputStream(entry).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                target.setExecutable(true, false)
                extracted++
                doneBytes += entry.size
                onProgress(rel, if (totalBytes > 0) doneBytes.toFloat() / totalBytes else 0f)
            }
        }
        if (extracted == 0) {
            throw InstallException("El zip de Terraria no contenía el build de Linux")
        }
    }

    // --- zip cache/download --------------------------------------------------

    private fun cachedZip(version: Release): File? {
        val cached = File(cacheDir, version.zipName)
        return cached.takeIf { it.isFile && it.length() > 0 }
    }

    private fun downloadZip(version: Release, onProgress: (String, Float) -> Unit): File {
        cacheDir.mkdirs()
        val target = File(cacheDir, version.zipName)
        val connection = (URL(version.zipUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ServerBox/0.1")
            connect()
            if (responseCode !in 200..299) {
                disconnect()
                throw InstallException("terraria.org respondió HTTP $responseCode")
            }
        }
        val total = connection.contentLengthLong
        try {
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        onProgress(version.zipName, if (total > 0) done.toFloat() / total else 0f)
                    }
                }
            }
        } catch (e: Exception) {
            target.delete()
            throw InstallException("Descarga de Terraria fallida: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
        return target
    }
}
