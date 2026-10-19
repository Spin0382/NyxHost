package com.serverbox.download

import com.serverbox.data.AddonFiles
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModrinthTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `facets join loaders with OR and sections with AND`() {
        val facets = Modrinth.facets("mod", listOf("fabric"), "1.21.4")
        assertEquals("[[\"project_type:mod\"],[\"categories:fabric\"],[\"versions:1.21.4\"]]", facets)
    }

    @Test
    fun `plugin flavors accept their parent loaders`() {
        assertEquals(listOf("purpur", "paper"), Modrinth.loadersFor(com.serverbox.model.ServerFlavor.PURPUR))
        assertEquals(listOf("folia", "paper"), Modrinth.loadersFor(com.serverbox.model.ServerFlavor.FOLIA))
        assertEquals(listOf("paper"), Modrinth.loadersFor(com.serverbox.model.ServerFlavor.PAPER))
        assertTrue(Modrinth.loadersFor(com.serverbox.model.ServerFlavor.VANILLA).isEmpty())
        assertTrue(Modrinth.isPluginFlavor(com.serverbox.model.ServerFlavor.FOLIA))
        assertFalse(Modrinth.isPluginFlavor(com.serverbox.model.ServerFlavor.FABRIC))
    }

    @Test
    fun `parses a search hit`() {
        val hit = Modrinth.parseHit(
            json.parseToJsonElement(
                """
                {"project_id":"AABB","slug":"lithium","title":"Lithium",
                 "description":"No-compromises game logic optimization",
                 "icon_url":"https://cdn.modrinth.com/x.webp","downloads":12345}
                """.trimIndent(),
            ).let { it as kotlinx.serialization.json.JsonObject },
        )
        assertEquals("AABB", hit.projectId)
        assertEquals("lithium", hit.slug)
        assertEquals(12345L, hit.downloads)
    }

    @Test
    fun `version parsing keeps primary file hashes and required deps`() {
        val version = Modrinth.parseVersion(
            json.parseToJsonElement(
                """
                {"id":"v1","project_id":"P","version_number":"1.2.3","version_type":"release",
                 "date_published":"2026-01-02T00:00:00Z",
                 "game_versions":["1.21.4"],"loaders":["fabric"],
                 "files":[
                   {"filename":"secondary.jar","url":"https://x/s.jar","primary":false,"size":1,"hashes":{"sha1":"bbb"}},
                   {"filename":"best.jar","url":"https://x/b.jar","primary":true,"size":2,"hashes":{"sha1":"aaa"}}
                 ],
                 "dependencies":[
                   {"project_id":"DEP","dependency_type":"required"},
                   {"project_id":"OPT","dependency_type":"optional"}
                 ]}
                """.trimIndent(),
            ).let { it as kotlinx.serialization.json.JsonObject },
        )
        assertEquals("best.jar", version.fileName)
        assertEquals("aaa", version.sha1)
        assertEquals(listOf("DEP"), version.requiredProjectIds)
    }

    private fun version(number: String, stability: String, published: String) = Modrinth.AddonVersion(
        versionId = number,
        projectId = "P",
        versionNumber = number,
        stability = stability,
        fileName = "$number.jar",
        fileUrl = "https://x/$number.jar",
        sha1 = "",
        size = 0,
        published = published,
        gameVersions = listOf("1.21.4"),
        loaders = listOf("fabric"),
        requiredProjectIds = emptyList(),
    )

    @Test
    fun `pickBest prefers newest release then beta then alpha`() {
        val older = version("1.0", "release", "2025-01-01T00:00:00Z")
        val newer = version("1.1", "release", "2026-01-01T00:00:00Z")
        val beta = version("2.0-beta", "beta", "2027-01-01T00:00:00Z")
        assertEquals(newer, Modrinth.pickBest(listOf(older, beta, newer)))
        assertEquals(beta, Modrinth.pickBest(listOf(beta)))
        assertEquals(older, Modrinth.pickBest(listOf(version("0.9-alpha", "alpha", "2028-01-01T00:00:00Z"), older)))
        assertNull(Modrinth.pickBest(emptyList()))
    }

    @Test
    fun `disabled suffix toggles without touching the original name`() {
        assertEquals("lithium.jar.disabled", AddonFiles.toggleName("lithium.jar"))
        assertEquals("lithium.jar", AddonFiles.toggleName("lithium.jar.disabled"))
        assertTrue(AddonFiles.isDisabled("lithium.jar.DISABLED"))
        assertEquals("lithium.jar", AddonFiles.stripDisabled("lithium.jar.DISABLED"))
    }

    @Test
    fun `sanitize strips paths and control characters`() {
        assertEquals("evil.jar", AddonFiles.sanitize("../../evil.jar"))
        assertEquals("evil.jar", AddonFiles.sanitize("C:\\mods\\evil.jar"))
        assertEquals("_x.jar", AddonFiles.sanitize("\u0000x.jar"))
        assertEquals("addon.jar", AddonFiles.sanitize("   "))
    }

    @Test
    fun `uniqueName appends counters before the extension`() {
        val existing = setOf("lithium.jar", "lithium (1).jar")
        assertEquals("lithium.jar", AddonFiles.uniqueName(emptySet(), "lithium.jar"))
        assertEquals("lithium (2).jar", AddonFiles.uniqueName(existing, "lithium.jar"))
        assertEquals("noext (1)", AddonFiles.uniqueName(setOf("noext"), "noext"))
    }
}
