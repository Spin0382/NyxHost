package com.serverbox.download

import com.serverbox.model.ServerFlavor
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModpackInstallerTest {

    private val index = """
        {
          "formatVersion": 1,
          "name": "Fabulously Optimized",
          "dependencies": { "minecraft": "1.21.4", "fabric-loader": "0.16.9" },
          "files": [
            { "path": "mods/lithium.jar", "downloads": ["https://cdn.modrinth.com/data/lithium.jar"],
              "hashes": { "sha1": "aaa", "sha512": "bbb" }, "fileSize": 123,
              "env": { "client": "required", "server": "required" } },
            { "path": "mods/sodium.jar", "downloads": ["https://cdn.modrinth.com/data/sodium.jar"],
              "hashes": { "sha1": "ccc" }, "env": { "client": "required", "server": "unsupported" } },
            { "path": "../evil.jar", "downloads": ["https://x/evil.jar"], "hashes": { "sha1": "ddd" }, "env": {} },
            { "path": "config/settings.toml", "downloads": ["https://x/settings.toml"],
              "hashes": { "sha512": "eee" }, "env": { "client": "optional", "server": "optional" } }
          ]
        }
    """.trimIndent()

    @Test
    fun `parses loader, version and server-safe files`() {
        val plan = ModpackInstaller.parseIndex(index, File("/tmp/pack.mrpack"), "pack.mrpack")
        assertEquals("Fabulously Optimized", plan.name)
        assertEquals("1.21.4", plan.mcVersion)
        assertEquals(ServerFlavor.FABRIC, plan.flavor)
        assertEquals("0.16.9", plan.loaderVersion)
        assertEquals(listOf("mods/lithium.jar", "config/settings.toml"), plan.files.map { it.path })
    }

    @Test
    fun `keeps sha1 when present and falls back to sha512`() {
        val plan = ModpackInstaller.parseIndex(index, File("/tmp/pack.mrpack"), "pack.mrpack")
        val lithium = plan.files.first { it.path == "mods/lithium.jar" }
        assertEquals("aaa", lithium.hash)
        assertEquals("SHA-1", lithium.algorithm)
        val settings = plan.files.first { it.path == "config/settings.toml" }
        assertEquals("eee", settings.hash)
        assertEquals("SHA-512", settings.algorithm)
        assertEquals(123L, lithium.size)
        assertTrue(lithium.required)
        assertFalse(settings.required)
    }

    @Test
    fun `forge and neoforge packs resolve their loader`() {
        val forge = ModpackInstaller.parseIndex(
            """{"name":"F","dependencies":{"minecraft":"1.20.1","forge":"47.2.1"},"files":[]}""",
            File("/tmp/p.mrpack"),
            "p",
        )
        assertEquals(ServerFlavor.FORGE, forge.flavor)
        assertEquals("47.2.1", forge.loaderVersion)
        val neo = ModpackInstaller.parseIndex(
            """{"name":"N","dependencies":{"minecraft":"1.21.1","neoforge":"21.1.72"},"files":[]}""",
            File("/tmp/p.mrpack"),
            "p",
        )
        assertEquals(ServerFlavor.NEOFORGE, neo.flavor)
    }

    @Test
    fun `future minecraft versions parse without a hardcoded allowlist`() {
        val plan = ModpackInstaller.parseIndex(
            """{"name":"F","dependencies":{"minecraft":"99.1","fabric-loader":"9.9"},"files":[""" +
                """{"path":"mods/bar-99.1.jar","downloads":["https://x/bar.jar"],"hashes":{"sha1":"zzz"},"env":{}}]}""",
            File("/tmp/p.mrpack"),
            "p",
        )
        assertEquals("99.1", plan.mcVersion)
        assertEquals(ServerFlavor.FABRIC, plan.flavor)
        assertEquals(listOf("mods/bar-99.1.jar"), plan.files.map { it.path })
    }

    @Test(expected = IllegalStateException::class)
    fun `quilt packs are rejected with a clear message`() {
        ModpackInstaller.parseIndex(
            """{"name":"Q","dependencies":{"minecraft":"1.21.1","quilt-loader":"0.26.0"},"files":[]}""",
            File("/tmp/p.mrpack"),
            "p",
        )
    }

    @Test
    fun `zip-slip guard rejects dangerous paths`() {
        assertTrue(ModpackInstaller.isSafeRelative("mods/lithium.jar"))
        assertTrue(ModpackInstaller.isSafeRelative("config/deep/settings.toml"))
        assertFalse(ModpackInstaller.isSafeRelative("../evil.jar"))
        assertFalse(ModpackInstaller.isSafeRelative("mods/../../evil.jar"))
        assertFalse(ModpackInstaller.isSafeRelative("/etc/passwd"))
        assertFalse(ModpackInstaller.isSafeRelative("mods\\evil.jar"))
        assertFalse(ModpackInstaller.isSafeRelative("mods//evil.jar"))
    }
}
