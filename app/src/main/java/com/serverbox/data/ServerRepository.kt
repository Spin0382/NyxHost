package com.serverbox.data

import com.serverbox.model.ServerConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * File-backed store: an index JSON plus one directory per server holding its world/files.
 * Pure JVM so it is unit-testable.
 */
class ServerRepository(private val root: File) {

    private val indexFile = File(root, "servers.json")
    private val lock = Any()
    private val json = Json {
        // No prettyPrint: the index is machine-only and rewriting it is on the hot path.
        ignoreUnknownKeys = true
    }

    @Volatile
    private var cache: List<ServerConfig>? = null

    init {
        root.mkdirs()
    }

    fun list(): List<ServerConfig> = synchronized(lock) {
        cache ?: load().also { cache = it }
    }

    fun get(id: String): ServerConfig? = list().firstOrNull { it.id == id }

    fun save(config: ServerConfig) = synchronized(lock) {
        val current = cache ?: load()
        val next = if (current.any { it.id == config.id }) {
            current.map { if (it.id == config.id) config else it }
        } else {
            current + config
        }
        persist(next)
    }

    fun delete(id: String) {
        synchronized(lock) {
            val current = cache ?: load()
            persist(current.filterNot { it.id == id })
        }
        // Walking a world directory must not block reads of the index.
        deleteRecursively(File(root, id))
    }

    fun rootDirFor(id: String): File = File(root, id).apply { mkdirs() }

    fun dirSizeBytes(id: String): Long = dirSize(File(root, id))

    private fun load(): List<ServerConfig> {
        if (!indexFile.isFile) return emptyList()
        readIndex(indexFile)?.let { return it }

        // Keep a copy of the unreadable file for manual recovery, then try the last good
        // backup instead of silently starting with an empty list (which the next save
        // would persist over every server definition).
        runCatching {
            indexFile.copyTo(File(root, "servers.json.corrupt"), overwrite = true)
        }
        val backup = File(root, "servers.json.bak")
        val recovered = readIndex(backup)
        if (recovered != null) {
            runCatching { backup.copyTo(indexFile, overwrite = true) }
            return recovered
        }
        return emptyList()
    }

    private fun readIndex(file: File): List<ServerConfig>? =
        runCatching { json.decodeFromString<List<ServerConfig>>(file.readText()) }.getOrNull()

    private fun persist(list: List<ServerConfig>) {
        val encoded = json.encodeToString(list)
        // Keep the previous complete index: a corrupt write can be recovered on next start.
        if (indexFile.isFile && indexFile.length() > 0) {
            runCatching { indexFile.copyTo(File(root, "servers.json.bak"), overwrite = true) }
        }
        // Write-then-rename: a kill mid-write must not leave a truncated index behind.
        val tmp = File(root, "servers.json.tmp")
        tmp.writeText(encoded)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(encoded)
            tmp.delete()
        }
        cache = list
    }

    private fun deleteRecursively(file: File) {
        // A server dir may contain symlinks into the shared runtime prefix.
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) {
            file.delete()
            return
        }
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        file.delete()
    }

    private fun dirSize(file: File): Long {
        var total = 0L
        runCatching {
            Files.walkFileTree(
                file.toPath(),
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isRegularFile) total += attrs.size()
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(path: Path, exc: IOException): FileVisitResult =
                        FileVisitResult.CONTINUE
                },
            )
        }
        return total
    }
}
