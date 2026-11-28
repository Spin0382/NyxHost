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
 * Fachada del índice de servidores. El estado y el disco viven en el core Rust
 * (handle opaco): write-then-rename, `.bak`/`.corrupt` recovery y borrado seguro de
 * directorios. La UI sigue viendo los mismos [ServerConfig] de siempre vía JSON.
 */
class ServerRepository(private val root: File) {

    private val handle = Core.nativeRepoOpen(root.absolutePath)
    private val json = Json { ignoreUnknownKeys = true }

    fun list(): List<ServerConfig> = json.decodeFromString(Core.nativeRepoList(handle))

    /** Lee el índice una vez para dejar caliente el cache del core en el arranque. */
    fun preload() {
        list()
    }

    fun get(id: String): ServerConfig? = list().firstOrNull { it.id == id }

    fun save(config: ServerConfig) {
        stageSave(config)
        flush()
    }

    /** Aplica [config] solo al cache del core; el disco queda para [flush]. */
    fun stageSave(config: ServerConfig) {
        Core.nativeRepoStageSave(handle, json.encodeToString(config))
    }

    /** Lleva el cache actual al índice (write-then-rename + `.bak`). */
    fun flush() {
        Core.nativeRepoFlush(handle)
    }

    fun delete(id: String) {
        Core.nativeRepoDelete(handle, id)
    }

    fun rootDirFor(id: String): File = File(root, id).apply { mkdirs() }

    /** Ruta sin crear el directorio: sondear si algo ya está instalado no debe escribir. */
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
