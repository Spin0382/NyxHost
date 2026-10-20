package com.serverbox.download

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Shared HTTP helpers for every catalog and download source (jars, Modrinth, icons). */
internal object Http {

    const val UA = "NyxHost/0.1"

    private class HttpStatusException(val code: Int, url: String) :
        IOException("El servidor respondió HTTP $code para $url")

    private val destLocks = ConcurrentHashMap<String, Any>()

    fun get(url: String): String = withRetry(url) { connection ->
        connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    fun getBytes(url: String): ByteArray = withRetry(url) { connection ->
        connection.inputStream.use { it.readBytes() }
    }

    private inline fun <T> withRetry(url: String, block: (HttpURLConnection) -> T): T {
        var last: IOException? = null
        repeat(2) { attempt ->
            var connection: HttpURLConnection? = null
            try {
                connection = openRawConnection(url)
                return block(connection)
            } catch (e: IOException) {
                last = e
                val retryable = (e as? HttpStatusException)?.let { it.code >= 500 || it.code == 429 } ?: true
                if (!retryable || attempt == 1) throw e
                Thread.sleep(250L)
            } finally {
                connection?.disconnect()
            }
        }
        throw last ?: IOException("No se pudo conectar con $url")
    }

    private fun openRawConnection(url: String, rangeFrom: Long? = null): HttpURLConnection {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Encoding", "identity")
            if (rangeFrom != null && rangeFrom > 0) {
                setRequestProperty("Range", "bytes=$rangeFrom-")
            }
            connect()
        }
        val code = connection.responseCode
        if (code !in 200..299 && code != HttpURLConnection.HTTP_PARTIAL && code != 416) {
            connection.disconnect()
            throw HttpStatusException(code, url)
        }
        return connection
    }

    fun downloadTo(
        dest: File,
        url: String,
        expectedHash: String,
        onProgress: (String, Float) -> Unit,
        hashAlgorithm: String = "SHA-256",
        expectedSize: Long = -1,
    ) {
        // Two parallel addon downloads must never append to the same .part file.
        val lock = destLocks.computeIfAbsent(dest.absolutePath) { Any() }
        synchronized(lock) {
            downloadLocked(dest, url, expectedHash, onProgress, hashAlgorithm, expectedSize)
        }
    }

    private fun downloadLocked(
        dest: File,
        url: String,
        expectedHash: String,
        onProgress: (String, Float) -> Unit,
        hashAlgorithm: String,
        expectedSize: Long,
    ) {
        if (expectedHash.isNotBlank() && dest.isFile && dest.length() > 0 &&
            matchesHash(dest, expectedHash, hashAlgorithm)
        ) {
            onProgress("", 1f)
            return
        }
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.part")
        // Without a hash, only a known size makes a resumed file trustworthy enough to keep.
        if (expectedHash.isBlank() && expectedSize <= 0) tmp.delete()
        if (expectedSize > 0 && tmp.isFile && tmp.length() > expectedSize) tmp.delete()

        if (expectedHash.isNotBlank() && tmp.isFile && tmp.length() > 0 &&
            matchesHash(tmp, expectedHash, hashAlgorithm)
        ) {
            rename(tmp, dest)
            onProgress("", 1f)
            return
        }
        // Some catalogs publish only a size; accepting an exact-size part is the best
        // available check and avoids re-downloading an entire modpack after an app kill.
        if (expectedHash.isBlank() && expectedSize > 0 && tmp.isFile && tmp.length() == expectedSize) {
            rename(tmp, dest)
            onProgress("", 1f)
            return
        }

        var existing = tmp.takeIf { it.isFile }?.length() ?: 0L
        var connection = openRawConnection(url, if (existing > 0) existing else null)
        var code = connection.responseCode
        if (code == 416 && existing > 0) {
            connection.disconnect()
            tmp.delete()
            existing = 0
            connection = openRawConnection(url)
            code = connection.responseCode
        }
        if (code !in 200..299 && code != HttpURLConnection.HTTP_PARTIAL) {
            val status = code
            connection.disconnect()
            throw HttpStatusException(status, url)
        }
        if (code == HttpURLConnection.HTTP_PARTIAL && existing <= 0) {
            connection.disconnect()
            throw HttpStatusException(code, url)
        }
        val append = code == HttpURLConnection.HTTP_PARTIAL && existing > 0
        if (!append && existing > 0) {
            tmp.delete()
            existing = 0
        }

        val contentLength = connection.contentLengthLong
        var total = if (append && contentLength > 0) existing + contentLength else contentLength
        if (append) {
            val range = parseContentRange(connection.getHeaderField("Content-Range"))
            if (range == null || range.first != existing) {
                connection.disconnect()
                throw IllegalStateException("El servidor devolvió un rango inválido para $url")
            }
            if (range.third > 0) {
                if (range.second >= range.third) {
                    connection.disconnect()
                    throw IllegalStateException("El servidor devolvió un rango fuera de tamaño para $url")
                }
                total = range.third
            }
        }

        val digest = if (expectedHash.isNotBlank()) MessageDigest.getInstance(hashAlgorithm) else null
        if (append && digest != null) {
            tmp.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
        }
        var done = existing
        if (existing > 0 && total > 0) onProgress("", done.toFloat() / total)
        try {
            connection.inputStream.use { input ->
                FileOutputStream(tmp, append).buffered(64 * 1024).use { output ->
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
            throw IllegalStateException("Descarga fallida: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
        // Truncated responses used to be renamed into place and only failed much later.
        if (total > 0 && done != total) {
            throw IllegalStateException("Descarga incompleta: ${done}/${total} bytes")
        }
        if (expectedSize > 0 && done != expectedSize) {
            if (done > expectedSize) tmp.delete()
            throw IllegalStateException("Tamaño incorrecto: ${done}/${expectedSize} bytes")
        }
        if (digest != null) {
            val actual = hex(digest.digest())
            if (!actual.equals(expectedHash, ignoreCase = true)) {
                tmp.delete()
                throw IllegalStateException("La verificación $hashAlgorithm falló")
            }
        }
        rename(tmp, dest)
        onProgress("", 1f)
    }

    /** `bytes start-end/total` (total may be `*`). */
    internal fun parseContentRange(value: String?): Triple<Long, Long, Long>? {
        if (value == null) return null
        val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE).find(value)
            ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeIf { it != "*" }?.toLongOrNull() ?: 0L
        if (start < 0 || end < start) return null
        return Triple(start, end, total)
    }

    private fun rename(tmp: File, dest: File) {
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    private fun matchesHash(file: File, expected: String, algorithm: String): Boolean = runCatching {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        hex(digest.digest()).equals(expected, ignoreCase = true)
    }.getOrDefault(false)

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
