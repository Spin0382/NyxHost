package com.serverbox.data

import com.serverbox.model.ServerConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * File-backed store: an index JSON plus one directory per server holding its world/files.
 * Pure JVM so it is unit-testable.
 */
class ServerRepository(private val root: File) {

    private val indexFile = File(root, "servers.json")
    private val lock = Any()
    private val json = Json {
        prettyPrint = true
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

    fun delete(id: String) = synchronized(lock) {
        val current = cache ?: load()
        persist(current.filterNot { it.id == id })
        deleteRecursively(File(root, id))
        Unit
    }

    fun rootDirFor(id: String): File = File(root, id).apply { mkdirs() }

    fun dirSizeBytes(id: String): Long = dirSize(File(root, id))

    private fun load(): List<ServerConfig> {
        if (!indexFile.isFile) return emptyList()
        return runCatching { json.decodeFromString<List<ServerConfig>>(indexFile.readText()) }
            .getOrElse { emptyList() }
    }

    private fun persist(list: List<ServerConfig>) {
        cache = list
        indexFile.writeText(json.encodeToString(list))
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
        // Symlinks may point into the shared runtime prefix; they are not part of the server.
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) return 0L
        if (file.isFile) return file.length()
        if (!file.isDirectory) return 0L
        return file.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }
}
