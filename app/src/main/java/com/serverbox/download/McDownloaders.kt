package com.serverbox.download

import com.serverbox.engine.Engines
import com.serverbox.model.ServerFlavor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads Minecraft servers of every supported flavor from their official sources
 * (PaperMC API, Purpur API, Mojang manifest, Fabric meta, Forge/NeoForge maven,
 * Pumpkin GitHub releases).
 */
object McDownloaders {

    private const val UA = "ServerBox/0.1"
    private const val FILL = "https://fill.papermc.io/v3"
    private const val FORGE_PROMOS =
        "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json"

    private val json = Json { ignoreUnknownKeys = true }

    /** Stable versions for the version picker, newest first. */
    suspend fun stableVersions(flavor: ServerFlavor): List<String> = withContext(Dispatchers.IO) {
        when (flavor) {
            ServerFlavor.FABRIC -> {
                val games = json.parseToJsonElement(get("https://meta.fabricmc.net/v2/versions/game"))
                    .jsonArray.map { it.jsonObject }
                games.filter { it["stable"]?.jsonPrimitive?.boolean == true }
                    .map { it.getValue("version").jsonPrimitive.content }
            }
            ServerFlavor.FORGE -> forgePromotions().keys
                .mapNotNull { forgeMcFromPromo(it) }
                .distinct()
                .sortedWith(versionOrder)
                .reversed()
            ServerFlavor.PURPUR -> purpurVersions()
            else -> fillVersions(if (flavor == ServerFlavor.FOLIA) "folia" else "paper")
        }
    }

    /** Installs the server for [flavor] into [dir]; jar-based flavors save `server.jar`. */
    suspend fun install(
        flavor: ServerFlavor,
        mcVersion: String,
        dir: File,
        javaPath: String?,
        onProgress: (String, Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        when (flavor) {
            ServerFlavor.PAPER -> papermc("paper", mcVersion, dir, onProgress)
            ServerFlavor.FOLIA -> papermc("folia", mcVersion, dir, onProgress)
            ServerFlavor.PURPUR -> purpur(mcVersion, dir, onProgress)
            ServerFlavor.VANILLA -> vanilla(mcVersion, dir, onProgress)
            ServerFlavor.FABRIC -> fabric(mcVersion, dir, onProgress)
            ServerFlavor.FORGE -> forge(mcVersion, dir, javaPath, onProgress)
            ServerFlavor.NEOFORGE -> neoforge(mcVersion, dir, javaPath, onProgress)
            ServerFlavor.PUMPKIN -> pumpkin(dir, onProgress)
        }
    }

    // --- flavors -------------------------------------------------------------

    private fun papermc(project: String, requested: String, dir: File, onProgress: (String, Float) -> Unit) {
        val version = requested.ifBlank { fillVersions(project).firstOrNull() }
            ?: throw IllegalStateException("No hay versiones publicadas de $project")
        val latest = json.parseToJsonElement(
            get("$FILL/projects/$project/versions/$version/builds/latest"),
        ).jsonObject
        val download = latest.getValue("downloads").jsonObject.values.first().jsonObject
        val name = download.getValue("name").jsonPrimitive.content
        val sha256 = download.getValue("checksums").jsonObject.getValue("sha256").jsonPrimitive.content
        val url = download.getValue("url").jsonPrimitive.content
        onProgress("Descargando $project $version…", 0f)
        downloadTo(File(dir, "server.jar"), url, sha256, onProgress)
        onProgress("$project $version listo", 1f)
    }

    private fun purpur(requested: String, dir: File, onProgress: (String, Float) -> Unit) {
        // One API call instead of two: the old chain fetched the version list twice.
        val available = purpurVersions()
        val version = requested.takeIf { it.isNotBlank() && available.contains(it) }
            ?: available.firstOrNull()
            ?: throw IllegalStateException("No hay versiones publicadas de Purpur")
        val latest = json.parseToJsonElement(get("https://api.purpurmc.org/v2/purpur/$version/latest"))
            .jsonObject.getValue("build").jsonPrimitive.int
        onProgress("Descargando Purpur $version…", 0f)
        downloadTo(
            File(dir, "server.jar"),
            "https://api.purpurmc.org/v2/purpur/$version/$latest/download",
            "", onProgress,
        )
        onProgress("Purpur $version listo", 1f)
    }

    private fun vanilla(requested: String, dir: File, onProgress: (String, Float) -> Unit) {
        val manifest = json.parseToJsonElement(
            get("https://launchermeta.mojang.com/mc/game/version_manifest.json"),
        ).jsonObject
        val releases = manifest.getValue("versions").jsonArray.map { it.jsonObject }
            .filter { it["type"]?.jsonPrimitive?.contentOrNull == "release" }
        val chosen = releases.firstOrNull { it["id"]?.jsonPrimitive?.contentOrNull == requested }
            ?: releases.firstOrNull()
            ?: throw IllegalStateException("Minecraft ${requested.ifBlank { "latest" }} no existe")
        val id = chosen.getValue("id").jsonPrimitive.content
        val versionJson = json.parseToJsonElement(get(chosen.getValue("url").jsonPrimitive.content)).jsonObject
        val server = versionJson.getValue("downloads").jsonObject.getValue("server").jsonObject
        onProgress("Descargando Vanilla $id…", 0f)
        downloadTo(
            File(dir, "server.jar"),
            server.getValue("url").jsonPrimitive.content,
            server.getValue("sha1").jsonPrimitive.content,
            onProgress,
            hashAlgorithm = "SHA-1",
        )
    }

    private fun fabric(requested: String, dir: File, onProgress: (String, Float) -> Unit) {
        val version = requested.ifBlank {
            json.parseToJsonElement(get("https://meta.fabricmc.net/v2/versions/game"))
                .jsonArray.map { it.jsonObject }
                .firstOrNull { it["stable"]?.jsonPrimitive?.boolean == true }
                ?.getValue("version")?.jsonPrimitive?.content
                ?: throw IllegalStateException("Fabric no publica una versión estable")
        }
        val loaders = json.parseToJsonElement(get("https://meta.fabricmc.net/v2/versions/loader"))
            .jsonArray.map { it.jsonObject }
        val loader = loaders.firstOrNull { it["stable"]?.jsonPrimitive?.boolean == true }
            ?: loaders.firstOrNull()
            ?: throw IllegalStateException("No hay builds de Fabric Loader")
        val installer = json.parseToJsonElement(get("https://meta.fabricmc.net/v2/versions/installer"))
            .jsonArray.map { it.jsonObject }
            .firstOrNull { it["stable"]?.jsonPrimitive?.boolean == true }
            ?: throw IllegalStateException("No hay builds del instalador de Fabric")
        val loaderVersion = loader.getValue("version").jsonPrimitive.content
        val installerVersion = installer.getValue("version").jsonPrimitive.content
        onProgress("Descargando Fabric $version…", 0f)
        downloadTo(
            File(dir, "server.jar"),
            "https://meta.fabricmc.net/v2/versions/loader/$version/$loaderVersion/$installerVersion/server/jar",
            "", onProgress,
        )
    }

    private fun forge(requested: String, dir: File, javaPath: String?, onProgress: (String, Float) -> Unit) {
        val promos = forgePromotions()
        val mcVersion = requested.ifBlank {
            promos.keys.mapNotNull { forgeMcFromPromo(it) }.maxWithOrNull(versionOrder)
                ?: throw IllegalStateException("Forge no publica versiones")
        }
        val forgeVersion = promos["$mcVersion-recommended"]?.jsonPrimitive?.contentOrNull
            ?: promos["$mcVersion-latest"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("No hay Forge para Minecraft $mcVersion")
        onProgress("Descargando instalador de Forge…", 0f)
        val installer = File(dir, "forge-installer.jar")
        downloadTo(
            installer,
            "https://maven.minecraftforge.net/net/minecraftforge/forge/$forgeVersion/forge-$forgeVersion-installer.jar",
            "", onProgress,
        )
        runInstaller(installer, dir, javaPath, onProgress)
        installer.delete()
    }

    private fun neoforge(requested: String, dir: File, javaPath: String?, onProgress: (String, Float) -> Unit) {
        val raw = json.parseToJsonElement(
            get("https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/neoforge"),
        )
        val versions = (raw as? kotlinx.serialization.json.JsonObject)
            ?.get("versions")?.jsonArray?.map { it.jsonPrimitive.content }
            ?: raw.jsonArray.map { it.jsonPrimitive.content }
        val clean = versions.filterNot { Regex("alpha|beta|rc", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        val mc = requested.ifBlank { fillVersions("paper").firstOrNull() ?: "1.21.1" }
        val parts = mc.split(".")
        val prefix = if (parts.firstOrNull() == "1" && parts.size > 1) {
            parts[1] + "." + (parts.getOrNull(2)?.let { "$it." } ?: "")
        } else {
            "$mc."
        }
        val chosen = clean.filter { it.startsWith(prefix) }.maxWithOrNull(versionOrder)
            ?: throw IllegalStateException("No hay NeoForge para Minecraft $mc")
        onProgress("Descargando instalador de NeoForge…", 0f)
        val installer = File(dir, "neoforge-installer.jar")
        downloadTo(
            installer,
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/$chosen/neoforge-$chosen-installer.jar",
            "", onProgress,
        )
        runInstaller(installer, dir, javaPath, onProgress)
        installer.delete()
    }

    private fun pumpkin(dir: File, onProgress: (String, Float) -> Unit) {
        onProgress("Descargando Pumpkin…", 0f)
        val dest = File(dir, "pumpkin")
        downloadTo(
            dest,
            "https://github.com/Pumpkin-MC/Pumpkin/releases/latest/download/pumpkin-aarch64-android",
            "", onProgress,
        )
        dest.setExecutable(true, false)
    }

    /** Runs a Forge/NeoForge installer headlessly: `java -jar installer --installServer`. */
    private fun runInstaller(installer: File, dir: File, javaPath: String?, onProgress: (String, Float) -> Unit) {
        val java = javaPath ?: throw IllegalStateException("Se necesita Java para instalar Forge/NeoForge")
        onProgress("Instalando…", 0.85f)
        val env = Engines.runtimeEnv(File(java))
        val tmp = env["TMPDIR"] ?: dir.absolutePath
        val builder = ProcessBuilder(
            java, "-Djava.io.tmpdir=$tmp", "-jar", installer.name, "--installServer",
        )
            .directory(dir)
            .redirectErrorStream(true)
        env.forEach { (key, value) -> builder.environment()[key] = value }
        val process = builder.start()
        var lastEmit = 0L
        process.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                // The Forge installer prints dozens of lines per second; the label only
                // needs to feel alive, so it is emitted at most every 250 ms.
                val now = System.currentTimeMillis()
                if (line.isNotBlank() && now - lastEmit >= 250) {
                    lastEmit = now
                    onProgress(line.take(90), 0.9f)
                }
            }
        }
        val code = process.waitFor()
        if (code != 0) throw IllegalStateException("El instalador terminó con código $code")
    }

    // --- shared helpers ------------------------------------------------------

    /** Stable Minecraft versions published by a PaperMC project (paper, folia), newest first. */
    private fun fillVersions(project: String): List<String> {
        val versions = json.parseToJsonElement(get("$FILL/projects/$project")).jsonObject
            .getValue("versions").jsonObject
            .values
            .flatMap { it.jsonArray.map { v -> v.jsonPrimitive.content } }
        return versions.filterNot { it.contains('-') }
            .sortedWith(versionOrder)
            .reversed()
    }

    /** Stable Minecraft versions published by Purpur, newest first. */
    private fun purpurVersions(): List<String> =
        json.parseToJsonElement(get("https://api.purpurmc.org/v2/purpur")).jsonObject
            .getValue("versions").jsonArray.map { it.jsonPrimitive.content }
            .filterNot { it.contains('-') }
            .sortedWith(versionOrder)
            .reversed()

    private fun forgePromotions(): Map<String, kotlinx.serialization.json.JsonElement> =
        json.parseToJsonElement(get(FORGE_PROMOS)).jsonObject.getValue("promos").jsonObject

    private fun forgeMcFromPromo(key: String): String? =
        Regex("^(\\d+\\.\\d+(?:\\.\\d+)?)-(?:recommended|latest)$").find(key)?.groupValues?.get(1)

    internal val versionOrder = Comparator<String> { a, b ->
        val left = a.split(".").map { it.toIntOrNull() ?: 0 }
        val right = b.split(".").map { it.toIntOrNull() ?: 0 }
        val diff = left.zip(right).firstOrNull { (x, y) -> x != y }
        when (diff) {
            null -> left.size.compareTo(right.size)
            else -> diff.first.compareTo(diff.second)
        }
    }

    private fun downloadTo(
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

    private fun get(url: String): String {
        val connection = openConnection(url)
        return try {
            connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: String): HttpURLConnection =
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
}
