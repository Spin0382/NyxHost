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

    /** Official dedicated server builds published by Re-Logic (newest first).
     *  1.4.6.x is not listed: its dedicated server needs the native GNS_Wrapper library,
     *  shipped only for x86_64, and crashes on ARM with DllNotFoundException at startup. */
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
            val buffer = ByteArray(64 * 1024)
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
                    target.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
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
        if (!cached.isFile || cached.length() == 0L) return null
        val marker = File(cacheDir, version.zipName + COMPLETE_SUFFIX)
        // The marker alone is not proof: a zip corrupted after the marker was written
        // would still be extracted and fail halfway. Opening it reads the central
        // directory and rejects truncation without decompressing the whole archive.
        return runCatching {
            java.util.zip.ZipFile(cached).use { zip ->
                if (zip.size() == 0) error("zip vacío")
            }
            if (!marker.isFile) marker.writeText("ok")
            cached
        }.getOrElse {
            cached.delete()
            marker.delete()
            null
        }
    }

    private fun downloadZip(version: Release, onProgress: (String, Float) -> Unit): File {
        cacheDir.mkdirs()
        val target = File(cacheDir, version.zipName)
        val marker = File(cacheDir, version.zipName + COMPLETE_SUFFIX)
        val tmp = File(cacheDir, version.zipName + ".part")
        marker.delete()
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
        var done = 0L
        try {
            connection.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (total > 0) {
                            val percent = (done * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(version.zipName, done.toFloat() / total)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            tmp.delete()
            throw InstallException("Descarga de Terraria fallida: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
        if (total > 0 && done != total) {
            tmp.delete()
            throw InstallException("Descarga de Terraria incompleta: $done/$total bytes")
        }
        // Download into .part and only then rename: a killed download can never leave a
        // truncated file under the real name.
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        marker.writeText("ok")
        return target
    }

    private companion object {
        const val COMPLETE_SUFFIX = ".complete"
    }
}
