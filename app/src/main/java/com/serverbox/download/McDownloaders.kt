package com.serverbox.download

import com.serverbox.engine.Engines
import com.serverbox.model.ServerFlavor
import com.serverbox.runtime.Elf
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
import java.util.zip.ZipFile

/**
 * Downloads Minecraft servers of every supported flavor from their official sources
 * (PaperMC API, Purpur API, Mojang manifest, Fabric meta, Forge/NeoForge maven,
 * Pumpkin GitHub releases).
 */
object McDownloaders {

    private const val FILL = "https://fill.papermc.io/v3"
    private const val FORGE_PROMOS =
        "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json"

    private val json = Json { ignoreUnknownKeys = true }
    private val metadataCache = HashMap<String, Pair<Any, Long>>()

    private fun <T : Any> cached(key: String, ttlMs: Long = 10 * 60_000L, block: () -> T): T {
        synchronized(metadataCache) {
            val now = System.currentTimeMillis()
            val hit = metadataCache[key]
            if (hit != null && now - hit.second < ttlMs) {
                @Suppress("UNCHECKED_CAST")
                return hit.first as T
            }
            val value = block()
            metadataCache[key] = value to now
            return value
        }
    }

    /** Stable versions for the version picker, newest first. */
    suspend fun stableVersions(flavor: ServerFlavor): List<String> = withContext(Dispatchers.IO) {
        when (flavor) {
            ServerFlavor.PAPER -> fillVersions("paper")
            ServerFlavor.FOLIA -> fillVersions("folia")
            ServerFlavor.PURPUR -> purpurVersions()
            ServerFlavor.VANILLA -> mojangReleases()
            ServerFlavor.FABRIC -> fabricGames()
                .filter { it["stable"]?.jsonPrimitive?.boolean == true }
                .map { it.getValue("version").jsonPrimitive.content }
            ServerFlavor.FORGE -> forgePromotions().keys
                .mapNotNull { forgeMcFromPromo(it) }
                .distinct()
                .sortedWith(versionOrder)
                .reversed()
            ServerFlavor.NEOFORGE -> neoforgeMcVersions()
            ServerFlavor.PUMPKIN -> emptyList()
        }
    }

    /** Major Java release Mojang declares for [mcVersion] (blank = latest release). */
    suspend fun requiredJavaMajor(mcVersion: String): Int? = withContext(Dispatchers.IO) {
        runCatching {
            val manifest = mojangManifest()
            val releases = releaseObjects(manifest)
            val chosen = if (mcVersion.isBlank()) {
                releases.firstOrNull()
            } else {
                releases.firstOrNull { it["id"]?.jsonPrimitive?.contentOrNull == mcVersion }
            } ?: return@runCatching null
            val versionJson = cachedVersionJson(chosen.getValue("url").jsonPrimitive.content)
            versionJson["javaVersion"]?.jsonObject
                ?.get("majorVersion")?.jsonPrimitive?.int
        }.getOrNull()
    }

    /** Installs the server for [flavor] into [dir]; jar-based flavors save `server.jar`. */
    /** [loaderVersion] pins the loader like a modpack does (fabric-loader / forge / neoforge). */
    suspend fun install(
        flavor: ServerFlavor,
        mcVersion: String,
        dir: File,
        javaPath: String?,
        onProgress: (String, Float) -> Unit,
        loaderVersion: String = "",
    ) = withContext(Dispatchers.IO) {
        when (flavor) {
            ServerFlavor.PAPER -> papermc("paper", mcVersion, dir, onProgress)
            ServerFlavor.FOLIA -> papermc("folia", mcVersion, dir, onProgress)
            ServerFlavor.PURPUR -> purpur(mcVersion, dir, onProgress)
            ServerFlavor.VANILLA -> vanilla(mcVersion, dir, onProgress)
            ServerFlavor.FABRIC -> fabric(mcVersion, dir, onProgress, loaderVersion)
            ServerFlavor.FORGE -> forge(mcVersion, dir, javaPath, onProgress, loaderVersion)
            ServerFlavor.NEOFORGE -> neoforge(mcVersion, dir, javaPath, onProgress, loaderVersion)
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
        val sha256 = download.getValue("checksums").jsonObject.getValue("sha256").jsonPrimitive.content
        val url = download.getValue("url").jsonPrimitive.content
        val size = download["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: -1
        onProgress("Descargando $project $version…", 0f)
        downloadTo(File(dir, "server.jar"), url, sha256, onProgress, expectedSize = size)
        onProgress("$project $version listo", 1f)
    }

    private fun purpur(requested: String, dir: File, onProgress: (String, Float) -> Unit) {
        // One API call instead of two: the old chain fetched the version list twice.
        val available = purpurVersions()
        val version = requested.takeIf { it.isNotBlank() && available.contains(it) }
            ?: available.firstOrNull()
            ?: throw IllegalStateException("No hay versiones publicadas de Purpur")
        val latest = json.parseToJsonElement(get("https://api.purpurmc.org/v2/purpur/$version/latest"))
            .jsonObject
        val build = latest.getValue("build").jsonPrimitive.int
        val md5 = latest["md5"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (md5.isBlank()) throw IllegalStateException("Purpur no publicó checksum para $version")
        onProgress("Descargando Purpur $version…", 0f)
        downloadTo(
            File(dir, "server.jar"),
            "https://api.purpurmc.org/v2/purpur/$version/$build/download",
            md5,
            onProgress,
            hashAlgorithm = "MD5",
        )
        onProgress("Purpur $version listo", 1f)
    }

    private fun vanilla(requested: String, dir: File, onProgress: (String, Float) -> Unit) {
        val releases = releaseObjects(mojangManifest())
        val chosen = releases.firstOrNull { it["id"]?.jsonPrimitive?.contentOrNull == requested }
            ?: releases.firstOrNull()
            ?: throw IllegalStateException("Minecraft ${requested.ifBlank { "latest" }} no existe")
        val id = chosen.getValue("id").jsonPrimitive.content
        val versionJson = cachedVersionJson(chosen.getValue("url").jsonPrimitive.content)
        val server = versionJson.getValue("downloads").jsonObject.getValue("server").jsonObject
        onProgress("Descargando Vanilla $id…", 0f)
        downloadTo(
            File(dir, "server.jar"),
            server.getValue("url").jsonPrimitive.content,
            server.getValue("sha1").jsonPrimitive.content,
            onProgress,
            hashAlgorithm = "SHA-1",
            expectedSize = server["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: -1,
        )
    }

    private fun fabric(requested: String, dir: File, onProgress: (String, Float) -> Unit, loaderHint: String = "") {
        val version = requested.ifBlank {
            fabricGames().firstOrNull { it["stable"]?.jsonPrimitive?.boolean == true }
                ?.getValue("version")?.jsonPrimitive?.content
                ?: throw IllegalStateException("Fabric no publica una versión estable")
        }
        val loaderVersion = loaderHint.ifBlank {
            val loaders = fabricLoaders()
            val loader = loaders.firstOrNull { it["stable"]?.jsonPrimitive?.boolean == true }
                ?: loaders.firstOrNull()
                ?: throw IllegalStateException("No hay builds de Fabric Loader")
            loader.getValue("version").jsonPrimitive.content
        }
        val installerVersion = cached("fabric-installer") {
            val installer = json.parseToJsonElement(get("https://meta.fabricmc.net/v2/versions/installer"))
                .jsonArray.map { it.jsonObject }
                .firstOrNull { it["stable"]?.jsonPrimitive?.boolean == true }
                ?: throw IllegalStateException("No hay builds del instalador de Fabric")
            installer.getValue("version").jsonPrimitive.content
        }
        onProgress("Descargando Fabric $version…", 0f)
        val jar = File(dir, "server.jar")
        downloadTo(
            jar,
            "https://meta.fabricmc.net/v2/versions/loader/$version/$loaderVersion/$installerVersion/server/jar",
            "", onProgress,
        )
        // Fabric does not publish a checksum for this generated jar. At least reject an
        // HTML error page or a truncated ZIP before reporting the install as successful.
        validateJar(jar)
    }

    private fun forge(requested: String, dir: File, javaPath: String?, onProgress: (String, Float) -> Unit, forgeHint: String = "") {
        val promos = forgePromotions()
        val mcVersion = requested.ifBlank {
            promos.keys.mapNotNull { forgeMcFromPromo(it) }.maxWithOrNull(versionOrder)
                ?: throw IllegalStateException("Forge no publica versiones")
        }
        val forgeVersion = if (forgeHint.isBlank()) {
            promos["$mcVersion-recommended"]?.jsonPrimitive?.contentOrNull
                ?: promos["$mcVersion-latest"]?.jsonPrimitive?.contentOrNull
                ?: throw IllegalStateException("No hay Forge para Minecraft $mcVersion")
        } else {
            forgeHint
        }
        // Maven artifact ids for Forge always carry the Minecraft prefix (e.g. 1.20.1-47.2.1).
        val artifact = if ('-' in forgeVersion) forgeVersion else "$mcVersion-$forgeVersion"
        onProgress("Descargando instalador de Forge…", 0f)
        val installer = File(dir, "forge-installer.jar")
        val url = "https://maven.minecraftforge.net/net/minecraftforge/forge/$artifact/forge-$artifact-installer.jar"
        downloadTo(installer, url, fetchSha1(url), onProgress, hashAlgorithm = "SHA-1")
        try {
            runInstaller(installer, dir, javaPath, onProgress)
        } finally {
            installer.delete()
        }
    }

    private fun neoforge(requested: String, dir: File, javaPath: String?, onProgress: (String, Float) -> Unit, neoHint: String = "") {
        val mc = requested.ifBlank {
            neoforgeMcVersions().firstOrNull() ?: "1.21.1"
        }
        val chosen = if (neoHint.isNotBlank()) {
            neoHint
        } else {
            val prefix = neoforgeMcPrefix(mc)
            neoforgeLoaderVersions().filter { it.startsWith(prefix) }.maxWithOrNull(versionOrder)
                ?: throw IllegalStateException("No hay NeoForge para Minecraft $mc")
        }
        onProgress("Descargando instalador de NeoForge…", 0f)
        val installer = File(dir, "neoforge-installer.jar")
        val url =
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/$chosen/neoforge-$chosen-installer.jar"
        downloadTo(installer, url, fetchSha1(url), onProgress, hashAlgorithm = "SHA-1")
        try {
            runInstaller(installer, dir, javaPath, onProgress)
        } finally {
            installer.delete()
        }
    }

    private fun pumpkin(dir: File, onProgress: (String, Float) -> Unit) {
        if (Elf.aptArch != "aarch64") {
            throw IllegalStateException("Pumpkin solo publica un binario Android para arm64")
        }
        val release = cached("pumpkin-release", 10 * 60_000L) {
            json.parseToJsonElement(
                get("https://api.github.com/repos/Pumpkin-MC/Pumpkin/releases/latest"),
            ).jsonObject
        }
        val asset = release["assets"]?.jsonArray
            ?.map { it.jsonObject }
            ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == "pumpkin-aarch64-android" }
            ?: throw IllegalStateException("Pumpkin no publicó el binario Android arm64")
        val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Pumpkin no publicó URL de descarga")
        val digest = asset["digest"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(':')
            ?: throw IllegalStateException("Pumpkin no publicó checksum SHA-256")
        val size = asset["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: -1
        onProgress("Descargando Pumpkin…", 0f)
        val dest = File(dir, "pumpkin")
        downloadTo(dest, url, digest, onProgress, expectedSize = size)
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
        try {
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
        } finally {
            if (process.isAlive) runCatching { process.destroyForcibly() }
        }
    }

    // --- shared helpers ------------------------------------------------------

    /** Stable Minecraft versions published by a PaperMC project (paper, folia), newest first. */
    private fun fillVersions(project: String): List<String> = cached("fill-$project") {
        val versions = json.parseToJsonElement(get("$FILL/projects/$project")).jsonObject
            .getValue("versions").jsonObject
            .values
            .flatMap { it.jsonArray.map { v -> v.jsonPrimitive.content } }
        versions.filterNot { it.contains('-') }
            .sortedWith(versionOrder)
            .reversed()
    }

    /** Stable Minecraft versions published by Purpur, newest first. */
    private fun purpurVersions(): List<String> = cached("purpur") {
        json.parseToJsonElement(get("https://api.purpurmc.org/v2/purpur")).jsonObject
            .getValue("versions").jsonArray.map { it.jsonPrimitive.content }
            .filterNot { it.contains('-') }
            .sortedWith(versionOrder)
            .reversed()
    }

    private fun mojangManifest(): kotlinx.serialization.json.JsonObject = cached("mojang-manifest") {
        json.parseToJsonElement(
            get("https://launchermeta.mojang.com/mc/game/version_manifest.json"),
        ).jsonObject
    }

    private fun fabricGames(): List<kotlinx.serialization.json.JsonObject> = cached("fabric-games") {
        json.parseToJsonElement(get("https://meta.fabricmc.net/v2/versions/game"))
            .jsonArray.map { it.jsonObject }
    }

    private fun fabricLoaders(): List<kotlinx.serialization.json.JsonObject> = cached("fabric-loaders") {
        json.parseToJsonElement(get("https://meta.fabricmc.net/v2/versions/loader"))
            .jsonArray.map { it.jsonObject }
    }

    private fun cachedVersionJson(url: String): kotlinx.serialization.json.JsonObject = cached(url, 60 * 60_000L) {
        json.parseToJsonElement(get(url)).jsonObject
    }

    private fun releaseObjects(
        manifest: kotlinx.serialization.json.JsonObject,
    ): List<kotlinx.serialization.json.JsonObject> =
        manifest.getValue("versions").jsonArray.map { it.jsonObject }
            .filter { it["type"]?.jsonPrimitive?.contentOrNull == "release" }

    /** Mojang's release list, newest first. */
    private fun mojangReleases(): List<String> =
        releaseObjects(mojangManifest()).map { it.getValue("id").jsonPrimitive.content }

    private fun neoforgeLoaderVersions(): List<String> = cached("neoforge-loaders") {
        val raw = json.parseToJsonElement(
            get("https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/neoforge"),
        )
        val versions = (raw as? kotlinx.serialization.json.JsonObject)
            ?.get("versions")?.jsonArray?.map { it.jsonPrimitive.content }
            ?: raw.jsonArray.map { it.jsonPrimitive.content }
        versions.filterNot { Regex("alpha|beta|rc", RegexOption.IGNORE_CASE).containsMatchIn(it) }
    }

    /**
     * NeoForge versions mirror the Minecraft version (1.21.1 -> 21.1.x), except the
     * initial 1.20.1 fork whose builds kept the old 47.x numbering.
     */
    internal fun neoforgeMcPrefix(mc: String): String {
        if (mc == "1.20.1") return "47."
        val parts = mc.split(".")
        return if (parts.firstOrNull() == "1" && parts.size > 1) {
            parts[1] + "." + (parts.getOrNull(2)?.let { "$it." } ?: "")
        } else {
            "$mc."
        }
    }

    /** Minecraft versions with a stable NeoForge build, newest first. */
    private fun neoforgeMcVersions(): List<String> {
        val loaders = neoforgeLoaderVersions()
        return mojangReleases().filter { mc ->
            val prefix = neoforgeMcPrefix(mc)
            loaders.any { it.startsWith(prefix) }
        }
    }

    private fun forgePromotions(): Map<String, kotlinx.serialization.json.JsonElement> =
        cached("forge-promos") {
            json.parseToJsonElement(get(FORGE_PROMOS)).jsonObject.getValue("promos").jsonObject
        }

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

    private fun get(url: String): String = Http.get(url)

    /** Forge/NeoForge maven publish a sidecar `.sha1` next to every installer. */
    private fun fetchSha1(url: String): String {
        val text = runCatching { get("$url.sha1") }.getOrElse {
            throw IllegalStateException("No se pudo obtener el checksum de ${url.substringAfterLast('/')}", it)
        }
        val hash = text.trim().substringBefore(' ').substringBefore('\n').trim()
        if (!Regex("^[0-9a-fA-F]{40}$").matches(hash)) {
            throw IllegalStateException("Checksum inválido para ${url.substringAfterLast('/')}")
        }
        return hash
    }

    private fun validateJar(file: File) {
        val valid = runCatching {
            ZipFile(file).use { zip -> zip.size() > 0 }
        }.getOrDefault(false)
        if (!valid) {
            file.delete()
            throw IllegalStateException("El jar descargado está vacío o dañado")
        }
    }

    private fun downloadTo(
        dest: File,
        url: String,
        expectedHash: String,
        onProgress: (String, Float) -> Unit,
        hashAlgorithm: String = "SHA-256",
        expectedSize: Long = -1,
    ) = Http.downloadTo(dest, url, expectedHash, onProgress, hashAlgorithm, expectedSize)
}
