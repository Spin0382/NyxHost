package com.serverbox.runtime

import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream

/**
 * Extracts Termux .deb packages into an app-private prefix.
 *
 * A .deb is an `ar` archive containing `data.tar.{xz,gz}`; we unpack the latter and map
 * `data/data/com.termux/files/usr/...` onto `<prefix>/usr/...` so Termux-built binaries
 * (OpenJDK, Mono) run from our own directory.
 */
object DebExtractor {

    private const val TERMUX_PREFIX = "data/data/com.termux/files/"

    /** Extracts [deb] into [prefixRoot], returning the relative paths written. */
    fun extract(deb: File, prefixRoot: File): Int {
        var written = 0
        // Canonicalize the prefix once: doing it per entry costs a realpath syscall each.
        val rootPath = prefixRoot.canonicalPath
        RandomAccessFile(deb, "r").use { archive ->
            val magic = ByteArray(8)
            archive.readFully(magic)
            require(magic.decodeToString() == "!<arch>\n") { "No es un .deb válido" }
            while (archive.filePointer < archive.length()) {
                val header = ByteArray(60)
                archive.readFully(header)
                val name = header.decodeToString(0, 16).trimEnd(' ', '/')
                val size = header.decodeToString(48, 58).trim().toIntOrNull() ?: 0
                val start = archive.filePointer
                if (name.startsWith("data.tar")) {
                    archive.seek(start)
                    written = extractDataTar(archive, name, prefixRoot, rootPath)
                    break
                }
                archive.seek(start + size + (size and 1)) // entries are even-padded
            }
        }
        return written
    }

    private fun extractDataTar(archive: RandomAccessFile, name: String, prefixRoot: File, rootPath: String): Int {
        val raw = object : InputStream() {
            override fun read(): Int = archive.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = archive.read(b, off, len)
        }
        // Buffering matters: XZ/GZIP pull a few bytes per call, and every call went
        // straight to RandomAccessFile before.
        val buffered = java.io.BufferedInputStream(raw, 64 * 1024)
        val stream = when {
            name.endsWith(".xz") -> XZInputStream(buffered)
            name.endsWith(".gz") -> GZIPInputStream(buffered)
            else -> buffered
        }
        return stream.use { extractTar(it, prefixRoot, rootPath) }
    }

    /** Minimal ustar/GNU tar reader: regular files, directories and symlinks. */
    internal fun extractTar(input: java.io.InputStream, prefixRoot: File): Int =
        extractTar(input, prefixRoot, prefixRoot.canonicalPath)

    internal fun extractTar(input: java.io.InputStream, prefixRoot: File, rootPath: String): Int {
        val scratch = ByteArray(8 * 1024)
        val copyBuffer = ByteArray(64 * 1024)
        var count = 0
        val header = ByteArray(512)
        var longName: String? = null
        var longLink: String? = null
        while (readFully(input, header)) {
            if (header.all { it == 0.toByte() }) break
            var name = header.decodeToString(0, 100).substringBefore('\u0000')
            val prefix = header.decodeToString(345, 500).substringBefore('\u0000')
            val size = header.decodeToString(124, 136).trim().substringBefore('\u0000').toIntOrNull(8) ?: 0
            val mode = header.decodeToString(100, 108).trim().substringBefore('\u0000').toIntOrNull(8) ?: 0
            val type = header[156].toInt().toChar()
            var linkName = header.decodeToString(157, 257).substringBefore('\u0000')

            if (type == 'L') { // GNU long name carried in the next entry
                longName = readString(input, size)
                skipFully(input, padding(size), scratch)
                continue
            }
            if (type == 'K') { // GNU long link target carried in the next entry
                longLink = readString(input, size)
                skipFully(input, padding(size), scratch)
                continue
            }
            if (type == 'x' || type == 'g') {
                skipFully(input, size + padding(size), scratch)
                continue
            }
            if (longName != null) {
                name = longName
                longName = null
            }
            if (longLink != null) {
                linkName = longLink
                longLink = null
            }
            if (prefix.isNotBlank()) name = "$prefix/$name"

            val target = resolve(prefixRoot, rootPath, name)
            if (target == null) {
                skipFully(input, size + padding(size), scratch)
                continue
            }

            when (type) {
                '5' -> target.mkdirs()
                '2' -> {
                    target.parentFile?.mkdirs()
                    // deleteIfExists also removes dangling links, which File.exists()
                    // reports as absent and would then make createSymbolicLink fail.
                    runCatching { java.nio.file.Files.deleteIfExists(target.toPath()) }
                    java.nio.file.Files.createSymbolicLink(
                        target.toPath(),
                        patchLink(linkName, prefixRoot).toPath(),
                    )
                }
                else -> {
                    target.parentFile?.mkdirs()
                    copyExactly(input, target.outputStream(), size, copyBuffer)
                    skipFully(input, padding(size), scratch)
                    if (mode and 0b001_001_001 != 0) target.setExecutable(true, false)
                }
            }
            count++
        }
        return count
    }

    /** Maps an archive path onto [prefixRoot]; rejects anything escaping the prefix. */
    internal fun resolve(prefixRoot: File, entryName: String): File? =
        resolve(prefixRoot, prefixRoot.canonicalPath, entryName)

    internal fun resolve(prefixRoot: File, rootPath: String, entryName: String): File? {
        var rel = entryName.replace('\\', '/')
        while (rel.startsWith("./")) rel = rel.removePrefix("./")
        rel = rel.removePrefix("/")
        if (rel.startsWith(TERMUX_PREFIX)) rel = rel.removePrefix(TERMUX_PREFIX)
        if (rel.isBlank() || rel.split('/').any { it == ".." }) return null
        val target = File(prefixRoot, rel)
        return if (target.canonicalPath.startsWith(rootPath + File.separator)) target else null
    }

    /** Termux symlinks may point into /data/data/com.termux/files; repoint them to our prefix. */
    private fun patchLink(link: String, prefixRoot: File): File {
        if (link.startsWith("/$TERMUX_PREFIX")) {
            return File(prefixRoot, link.removePrefix("/$TERMUX_PREFIX"))
        }
        return File(link)
    }

    private fun padding(size: Int): Int = (512 - size % 512) % 512

    private fun readFully(input: java.io.InputStream, buffer: ByteArray): Boolean {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    private fun readString(input: java.io.InputStream, size: Int): String {
        val bytes = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(bytes, read, size - read)
            if (n < 0) break
            read += n
        }
        return bytes.decodeToString().substringBefore('\u0000')
    }

    private fun skipFully(input: java.io.InputStream, count: Int, scratch: ByteArray) {
        var remaining = count.toLong()
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
                continue
            }
            // One-byte reads here cost a full decompression step per byte.
            val n = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (n < 0) break
            remaining -= n
        }
    }

    private fun copyExactly(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        size: Int,
        buffer: ByteArray,
    ) {
        output.use { out ->
            var remaining = size
            while (remaining > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (n < 0) throw java.io.EOFException("Deb truncado: faltan $remaining bytes")
                out.write(buffer, 0, n)
                remaining -= n
            }
        }
    }
}
