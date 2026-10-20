package com.serverbox.download

import com.serverbox.model.ServerFlavor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.ZipFile

/**
 * Installs a Modrinth modpack (.mrpack): the pack's own loader/server jar, every file with
 * `env.server != "unsupported"`, and the `overrides/` + `server-overrides/` folders.
 * Paths from the zip are validated so a malicious pack cannot escape the server folder.
 */
object ModpackInstaller {

    data class PackFile(
        val path: String,
        val url: String,
        val hash: String,
        val algorithm: String,
        val size: Long = -1,
        val required: Boolean = true,
    )

    data class PackIndex(
        val name: String,
        val mcVersion: String,
        val flavor: ServerFlavor,
        val loaderVersion: String,
        val files: List<PackFile>,
        val archive: File,
    )

    /** Downloads the .mrpack, reads `modrinth.index.json` and prepares the install plan. */
    suspend fun readIndex(
        version: Modrinth.AddonVersion,
        dir: File,
        onProgress: (String, Float) -> Unit,
    ): PackIndex = withContext(Dispatchers.IO) {
        onProgress("Descargando pack…", 0f)
        val archive = File(dir, "pack.mrpack")
        Http.downloadTo(
            archive,
            version.fileUrl,
            version.sha1,
            { _, fraction -> onProgress("Descargando pack…", fraction * 0.9f) },
            expectedSize = version.size,
        )
        try {
            val indexText = ZipFile(archive).use { zip ->
                val entry = zip.getEntry("modrinth.index.json")
                    ?: throw IllegalStateException("El pack no contiene modrinth.index.json")
                zip.getInputStream(entry).use { it.readBytes().decodeToString() }
            }
            parseIndex(indexText, archive, version.fileName)
        } catch (e: Exception) {
            archive.delete()
            throw e
        }
    }

    internal fun parseIndex(jsonText: String, archive: File, fallbackName: String): PackIndex {
        val root = Json.parseToJsonElement(jsonText).jsonObject
        val deps = root["dependencies"]?.jsonObject
            ?: throw IllegalStateException("El pack no declara dependencias")
        val mcVersion = deps["minecraft"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("El pack no fija la versión de Minecraft")
        val (flavor, loaderVersion) = when {
            deps.containsKey("fabric-loader") ->
                ServerFlavor.FABRIC to deps["fabric-loader"]?.jsonPrimitive?.contentOrNull.orEmpty()

            deps.containsKey("forge") ->
                ServerFlavor.FORGE to deps["forge"]?.jsonPrimitive?.contentOrNull.orEmpty()

            deps.containsKey("neoforge") ->
                ServerFlavor.NEOFORGE to deps["neoforge"]?.jsonPrimitive?.contentOrNull.orEmpty()

            deps.containsKey("quilt-loader") -> throw IllegalStateException("Los packs de Quilt aún no están soportados")
            else -> throw IllegalStateException("El pack no indica un loader compatible")
        }
        val files = root["files"]?.jsonArray.orEmpty().mapNotNull { parseFile(it.jsonObject) }
        val name = root["name"]?.jsonPrimitive?.contentOrNull ?: fallbackName
        return PackIndex(name, mcVersion, flavor, loaderVersion, files, archive)
    }

    private fun parseFile(obj: JsonObject): PackFile? {
        val env = obj["env"]?.jsonObject
        if (env?.get("server")?.jsonPrimitive?.contentOrNull == "unsupported") return null
        val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return null
        val url = obj["downloads"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull ?: return null
        if (!isSafeRelative(path)) return null
        val hashes = obj["hashes"]?.jsonObject
        val sha1 = hashes?.get("sha1")?.jsonPrimitive?.contentOrNull.orEmpty()
        val sha512 = hashes?.get("sha512")?.jsonPrimitive?.contentOrNull.orEmpty()
        val serverEnv = env?.get("server")?.jsonPrimitive?.contentOrNull
        return PackFile(
            path = path,
            url = url,
            hash = sha1.ifBlank { sha512 },
            algorithm = if (sha1.isNotBlank()) "SHA-1" else "SHA-512",
            size = obj["fileSize"]?.jsonPrimitive?.longOrNull ?: -1,
            // Modrinth defaults to required; only an explicit "optional" may be skipped.
            required = serverEnv != "optional",
        )
    }

    /** No absolute paths, no backslashes, no `..` segments (zip-slip protection). */
    internal fun isSafeRelative(path: String): Boolean {
        if (path.isBlank() || path.startsWith("/") || path.contains('\\')) return false
        return path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    /**
     * Loader + server files + overrides. Returns console warnings for skipped pack files;
     * the temporary .mrpack is always removed.
     */
    suspend fun installInto(
        index: PackIndex,
        dir: File,
        javaPath: String?,
        onProgress: (String, Float) -> Unit,
    ): List<String> = withContext(Dispatchers.IO) {
        val warnings = ConcurrentLinkedQueue<String>()
        val progressLock = Any()
        fun report(label: String, fraction: Float) {
            synchronized(progressLock) { onProgress(label, fraction) }
        }
        try {
            report("Instalando ${index.flavor.label} ${index.mcVersion}…", 0f)
            McDownloaders.install(
                index.flavor,
                index.mcVersion,
                dir,
                javaPath,
                { label, fraction -> report(label, fraction * 0.45f) },
                index.loaderVersion,
            )
            val total = index.files.size.coerceAtLeast(1)
            val gate = Semaphore(3)
            coroutineScope {
                index.files.mapIndexed { number, file ->
                    async {
                        gate.withPermit {
                            val share = 0.45f + 0.4f * number / total
                            report("Archivos del pack (${number + 1}/${index.files.size})…", share)
                            if (file.hash.isBlank()) {
                                if (file.required) {
                                    throw IllegalStateException(
                                        "El archivo obligatorio ${file.path} no tiene checksum",
                                    )
                                }
                                warnings += "Omitido ${file.path.substringAfterLast('/')}: sin checksum"
                            } else {
                                try {
                                    Http.downloadTo(
                                        File(dir, file.path),
                                        file.url,
                                        file.hash,
                                        { _, _ -> },
                                        file.algorithm,
                                        file.size,
                                    )
                                } catch (e: Exception) {
                                    if (file.required) {
                                        throw IllegalStateException(
                                            "No se pudo instalar ${file.path}: ${e.message}",
                                            e,
                                        )
                                    }
                                    warnings += "Omitido ${file.path.substringAfterLast('/')}: ${e.message}"
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
            report("Extrayendo overrides…", 0.85f)
            extractOverrides(index.archive, dir)
            report("Pack listo", 1f)
        } finally {
            index.archive.delete()
        }
        warnings.toList()
    }

    private fun extractOverrides(archive: File, dir: File) {
        val prefixes = listOf("overrides/", "server-overrides/")
        ZipFile(archive).use { zip ->
            val selected = zip.entries().asSequence()
                .filter { !it.isDirectory && prefixes.any { prefix -> it.name.startsWith(prefix) } }
                .sortedBy { if (it.name.startsWith("overrides/")) 0 else 1 } // server-overrides win
                .toList()
            for (entry in selected) {
                val relative = entry.name.removePrefix(
                    if (entry.name.startsWith("server-overrides/")) "server-overrides/" else "overrides/",
                )
                if (!isSafeRelative(relative)) continue
                val target = File(dir, relative)
                target.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }
}
