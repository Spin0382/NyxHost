package com.serverbox.download

import com.serverbox.model.ServerFlavor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.net.URLEncoder

/**
 * Modrinth API v2 (search, versions, projects). Public catalog, no key needed; [Http]
 * sets the required User-Agent. Loaders map to search `categories` facets and to the
 * `loaders` filter of the versions endpoint (plugins also match their parent loaders).
 */
object Modrinth {

    private const val BASE = "https://api.modrinth.com/v2"

    private val json = Json { ignoreUnknownKeys = true }

    data class Hit(
        val projectId: String,
        val slug: String,
        val title: String,
        val description: String,
        val iconUrl: String?,
        val downloads: Long,
    )

    data class SearchPage(val hits: List<Hit>, val totalHits: Int)

    data class AddonVersion(
        val versionId: String,
        val projectId: String,
        val versionNumber: String,
        val stability: String,
        val fileName: String,
        val fileUrl: String,
        val sha1: String,
        val size: Long,
        val published: String,
        val gameVersions: List<String>,
        val loaders: List<String>,
        val requiredProjectIds: List<String>,
    )

    fun isPluginFlavor(flavor: ServerFlavor): Boolean =
        flavor == ServerFlavor.PAPER || flavor == ServerFlavor.PURPUR || flavor == ServerFlavor.FOLIA

    /** Can this flavor load Modrinth content at all? (Vanilla/Pumpkin cannot.) */
    fun supportsAddons(flavor: ServerFlavor): Boolean = loadersFor(flavor).isNotEmpty()

    fun loadersFor(flavor: ServerFlavor): List<String> = when (flavor) {
        ServerFlavor.FABRIC -> listOf("fabric")
        ServerFlavor.FORGE -> listOf("forge")
        ServerFlavor.NEOFORGE -> listOf("neoforge")
        ServerFlavor.PAPER -> listOf("paper")
        ServerFlavor.PURPUR -> listOf("purpur", "paper")
        ServerFlavor.FOLIA -> listOf("folia", "paper")
        ServerFlavor.VANILLA, ServerFlavor.PUMPKIN -> emptyList()
    }

    suspend fun search(
        query: String,
        projectType: String,
        loaders: List<String>,
        gameVersion: String,
        offset: Int = 0,
        limit: Int = 20,
    ): SearchPage = withContext(Dispatchers.IO) {
        val facetJson = facets(projectType, loaders, gameVersion)
        // No query = browse mode: most downloaded first, like the store fronts do.
        val index = if (query.isBlank()) "downloads" else "relevance"
        val url = "$BASE/search?query=${enc(query)}&facets=${enc(facetJson)}" +
            "&index=$index&limit=$limit&offset=$offset"
        val root = json.parseToJsonElement(Http.get(url)).jsonObject
        val hits = root.getValue("hits").jsonArray.map { parseHit(it.jsonObject) }
        SearchPage(hits, root.getValue("total_hits").jsonPrimitive.int)
    }

    /** Versions for a project; empty [loaders]/[gameVersion] mean "no filter" (modpacks). */
    suspend fun versions(
        slugOrId: String,
        loaders: List<String> = emptyList(),
        gameVersion: String = "",
    ): List<AddonVersion> = withContext(Dispatchers.IO) {
        val params = buildList {
            if (loaders.isNotEmpty()) add("loaders=" + enc(jsonArrayOf(loaders)))
            if (gameVersion.isNotBlank()) add("game_versions=" + enc(jsonArrayOf(listOf(gameVersion))))
        }
        val url = "$BASE/project/$slugOrId/version" + if (params.isEmpty()) "" else "?" + params.joinToString("&")
        json.parseToJsonElement(Http.get(url)).jsonArray.map { parseVersion(it.jsonObject) }
    }

    suspend fun bestVersion(
        slugOrId: String,
        loaders: List<String> = emptyList(),
        gameVersion: String = "",
    ): AddonVersion? = pickBest(versions(slugOrId, loaders, gameVersion))

    /** Prefer newest stable > beta > alpha; ISO-8601 dates compare lexicographically. */
    fun pickBest(list: List<AddonVersion>): AddonVersion? =
        list.filter { it.stability == "release" }.maxByOrNull { it.published }
            ?: list.filter { it.stability == "beta" }.maxByOrNull { it.published }
            ?: list.maxByOrNull { it.published }

    /** Titles for dependency ids (one request; falls back to the id itself). */
    suspend fun projectNames(ids: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyMap()
        runCatching {
            val param = enc(jsonArrayOf(ids))
            json.parseToJsonElement(Http.get("$BASE/projects?ids=$param")).jsonArray.associate {
                val project = it.jsonObject
                project.getValue("id").jsonPrimitive.content to project.getValue("title").jsonPrimitive.content
            }
        }.getOrDefault(emptyMap())
    }

    // --- parsing helpers (also unit-tested) ----------------------------------

    internal fun facets(projectType: String, loaders: List<String>, gameVersion: String): String {
        val parts = buildList {
            add(listOf("project_type:$projectType"))
            if (loaders.isNotEmpty()) add(loaders.map { "categories:$it" })
            if (gameVersion.isNotBlank()) add(listOf("versions:$gameVersion"))
        }
        return parts.joinToString(prefix = "[", postfix = "]", separator = ",") { group ->
            group.joinToString(prefix = "[", postfix = "]", separator = ",") { "\"$it\"" }
        }
    }

    internal fun jsonArrayOf(values: List<String>): String =
        values.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }

    internal fun parseHit(hit: JsonObject): Hit = Hit(
        projectId = hit.getValue("project_id").jsonPrimitive.content,
        slug = hit["slug"]?.jsonPrimitive?.contentOrNull ?: hit.getValue("project_id").jsonPrimitive.content,
        title = hit.getValue("title").jsonPrimitive.content,
        description = hit["description"]?.jsonPrimitive?.contentOrNull ?: "",
        iconUrl = hit["icon_url"]?.jsonPrimitive?.contentOrNull,
        downloads = hit["downloads"]?.jsonPrimitive?.long ?: 0L,
    )

    internal fun parseVersion(version: JsonObject): AddonVersion {
        val files = version.getValue("files").jsonArray.map { it.jsonObject }
        val file = files.firstOrNull { it["primary"]?.jsonPrimitive?.contentOrNull == "true" } ?: files.first()
        val dependencies = version["dependencies"]?.jsonArray ?: JsonArray(emptyList())
        return AddonVersion(
            versionId = version.getValue("id").jsonPrimitive.content,
            projectId = version.getValue("project_id").jsonPrimitive.content,
            versionNumber = version.getValue("version_number").jsonPrimitive.content,
            stability = version["version_type"]?.jsonPrimitive?.contentOrNull ?: "release",
            fileName = file.getValue("filename").jsonPrimitive.content,
            fileUrl = file.getValue("url").jsonPrimitive.content,
            sha1 = file["hashes"]?.jsonObject?.get("sha1")?.jsonPrimitive?.contentOrNull ?: "",
            size = file["size"]?.jsonPrimitive?.long ?: 0L,
            published = version["date_published"]?.jsonPrimitive?.contentOrNull ?: "",
            gameVersions = version["game_versions"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
            loaders = version["loaders"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
            requiredProjectIds = dependencies.mapNotNull { dep ->
                val obj = dep.jsonObject
                if (obj["dependency_type"]?.jsonPrimitive?.contentOrNull == "required") {
                    obj["project_id"]?.jsonPrimitive?.contentOrNull
                } else {
                    null
                }
            },
        )
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
