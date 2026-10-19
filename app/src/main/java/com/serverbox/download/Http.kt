package com.serverbox.download

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Shared HTTP helpers for every catalog and download source (jars, Modrinth, icons). */
internal object Http {

    const val UA = "NyxHost/0.1"

    fun get(url: String): String {
        val connection = openConnection(url)
        return try {
            connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }

    fun getBytes(url: String): ByteArray {
        val connection = openConnection(url)
        return try {
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    fun openConnection(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            connect()
            if (responseCode !in 200..299) {
                disconnect()
                throw IllegalStateException("El servidor respondió HTTP $responseCode")
            }
        }

    fun downloadTo(
        dest: File,
        url: String,
        expectedHash: String,
        onProgress: (String, Float) -> Unit,
        hashAlgorithm: String = "SHA-256",
    ) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.part")
        val connection = openConnection(url)
        val total = connection.contentLengthLong
        val digest = if (expectedHash.isNotBlank()) MessageDigest.getInstance(hashAlgorithm) else null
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
                        digest?.update(buffer, 0, read)
                        done += read
                        if (total > 0) {
                            // One callback per integer percent instead of one per 64 KB.
                            val percent = (done * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress("", done.toFloat() / total)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            tmp.delete()
            throw IllegalStateException("Descarga fallida: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
        // Truncated responses used to be renamed into place and only failed much later.
        if (total > 0 && done != total) {
            tmp.delete()
            throw IllegalStateException("Descarga incompleta: ${done}/${total} bytes")
        }
        if (digest != null) {
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(expectedHash, ignoreCase = true)) {
                tmp.delete()
                throw IllegalStateException("La verificación $hashAlgorithm falló")
            }
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }
}
