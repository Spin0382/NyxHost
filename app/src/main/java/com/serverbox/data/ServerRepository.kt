package com.serverbox.data

import com.serverbox.engine.Core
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
 * Server index facade. State and disk live in the Rust core (opaque handle):
 * write-then-rename, `.bak`/`.corrupt` recovery and symlink-safe directory deletion.
 * The UI keeps seeing the same [ServerConfig] via JSON.
 */
class ServerRepository(private val root: File) {

    private val handle = Core.nativeRepoOpen(root.absolutePath)
    private val json = Json { ignoreUnknownKeys = true }

    fun list(): List<ServerConfig> = json.decodeFromString(Core.nativeRepoList(handle))

    /** Reads the index once so the core cache is warm at startup. */
    fun preload() {
        list()
    }

    fun get(id: String): ServerConfig? = list().firstOrNull { it.id == id }

    fun save(config: ServerConfig) {
        stageSave(config)
        flush()
    }

    /** Applies [config] to the core cache only; disk is left to [flush]. */
    fun stageSave(config: ServerConfig) {
        Core.nativeRepoStageSave(handle, json.encodeToString(config))
    }

    /** Persists the current cache (write-then-rename + `.bak`). */
    fun flush() {
        Core.nativeRepoFlush(handle)
    }

    fun delete(id: String) {
        Core.nativeRepoDelete(handle, id)
    }

    fun rootDirFor(id: String): File = File(root, id).apply { mkdirs() }

    /** Path without creating the directory: probing what is installed must not write. */
    fun dirPathFor(id: String): File = File(root, id)

    fun dirSizeBytes(id: String): Long = dirSize(File(root, id))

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
