package com.serverbox

import com.serverbox.engine.Engines
import com.serverbox.engine.LaunchException
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import com.serverbox.model.ServerFlavor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EnginesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun mcConfig(port: Int = 25565, memoryMb: Int = 2048) = ServerConfig.create(
        name = "Mi mundo",
        type = GameType.MINECRAFT,
        port = port,
        memoryMb = memoryMb,
        maxPlayers = 8,
    )

    @Test
    fun `minecraft without jar throws actionable error`() {
        try {
            Engines.build(mcConfig(), tmp.root, javaPath = "/bin/java")
            fail("expected LaunchException")
        } catch (e: LaunchException) {
            assertTrue(e.message!!.contains(Engines.MINECRAFT_JAR))
        }
    }

    @Test
    fun `minecraft passes a writable java io tmpdir from the prefix`() {
        val bin = File(tmp.root, "usr/bin").apply { mkdirs() }
        val java = File(bin, "java").apply { writeText("#!/bin/sh") }
        File(tmp.root, Engines.MINECRAFT_JAR).writeText("stub")

        val spec = Engines.build(mcConfig(), tmp.root, javaPath = java.absolutePath)

        // El JDK de Termux apunta java.io.tmpdir a su propio prefix, que aquí no existe.
        val expected = "-Djava.io.tmpdir=${File(tmp.root, "usr/tmp").absolutePath}"
        assertTrue(spec.command.contains(expected))
        assertTrue(File(tmp.root, "usr/tmp").isDirectory)
    }

    @Test
    fun `minecraft without jvm throws actionable error`() {
        File(tmp.root, Engines.MINECRAFT_JAR).writeText("stub")
        try {
            Engines.build(mcConfig(), tmp.root, javaPath = null)
            fail("expected LaunchException")
        } catch (e: LaunchException) {
            assertTrue(e.message!!.contains("JVM"))
        }
    }

    @Test
    fun `minecraft command uses memory port and jar`() {
        val java = File(tmp.root, "bin/java").apply { parentFile.mkdirs(); writeText("#!/bin/sh") }
        File(tmp.root, Engines.MINECRAFT_JAR).writeText("stub")
        val config = mcConfig(port = 25599, memoryMb = 3072)

        Engines.prepare(config, tmp.root)
        val spec = Engines.build(config, tmp.root, javaPath = java.absolutePath)

        val cmd = spec.command
        assertEquals(java.absolutePath, cmd[0])
        assertTrue(cmd.contains("-Xmx3072M"))
        assertTrue(cmd.contains("-Xms3072M"))
        assertEquals("-jar", cmd[cmd.indexOf("-jar")])
        assertEquals(Engines.MINECRAFT_JAR, cmd[cmd.indexOf("-jar") + 1])
        assertEquals("nogui", cmd.last())
        // Los JVM de 32 bits abortan con -XX:+UseG1GC; no se fuerza ningún recolector.
        assertFalse(cmd.any { it.startsWith("-XX:") })
        assertEquals(tmp.root, spec.workDir)
    }

    @Test
    fun `prepare writes eula and server properties idempotently`() {
        val config = mcConfig(port = 25600, memoryMb = 1024)
        Engines.prepare(config, tmp.root)
        Engines.prepare(config, tmp.root)

        val eula = File(tmp.root, "eula.txt").readText()
        assertTrue(eula.contains("eula=true"))

        val props = File(tmp.root, "server.properties").readLines()
        assertTrue(props.contains("server-port=25600"))
        assertTrue(props.contains("max-players=8"))
        assertEquals(1, props.count { it.startsWith("server-port=") })
    }

    @Test
    fun `prepare updates existing server properties`() {
        File(tmp.root, "server.properties").writeText("server-port=1\nmotd=hello\n")
        val config = mcConfig(port = 25577)
        Engines.prepare(config, tmp.root)

        val lines = File(tmp.root, "server.properties").readLines()
        assertTrue(lines.contains("server-port=25577"))
        assertTrue(lines.contains("motd=hello"))
    }

    @Test
    fun `terraria command picks candidate executable with port args`() {
        val exe = File(tmp.root, "terraria-server").apply { writeText("stub") }
        assertTrue(exe.setExecutable(true))

        val config = ServerConfig.create(name = "Terraria", type = GameType.TERRARIA, port = 7778, maxPlayers = 6)
        val spec = Engines.build(config, tmp.root, javaPath = null)

        assertEquals(exe.absolutePath, spec.command[0])
        assertEquals(listOf("-port", "7778", "-maxplayers", "6"), spec.command.drop(1))
    }

    @Test
    fun `terraria without executable throws actionable error`() {
        val config = ServerConfig.create(name = "Terraria", type = GameType.TERRARIA)
        try {
            Engines.build(config, tmp.root, javaPath = null)
            fail("expected LaunchException")
        } catch (e: LaunchException) {
            assertTrue(e.message!!.contains("Terraria"))
        }
    }

    @Test
    fun `terraria bundled exe runs through mono with env`() {
        val exe = File(tmp.root, "Linux/TerrariaServer.exe").apply { parentFile.mkdirs(); writeText("stub") }
        val mono = File(tmp.root, "usr/bin/mono").apply { parentFile.mkdirs(); writeText("stub") }

        val config = ServerConfig.create(name = "Terraria", type = GameType.TERRARIA, port = 7790, maxPlayers = 4)
        val spec = Engines.build(config, tmp.root, javaPath = null, monoPath = mono.absolutePath)

        assertEquals(
            listOf(mono.absolutePath, "--server", "--gc=sgen", "-O=all", exe.absolutePath, "-port", "7790", "-maxplayers", "4"),
            spec.command,
        )
        val usr = mono.parentFile.parentFile.absolutePath
        assertTrue(spec.env.containsKey("LD_LIBRARY_PATH"))
        assertEquals("$usr/etc", spec.env["MONO_CFG_DIR"])
        assertNull(spec.env["JAVA_HOME"])
    }

    @Test
    fun `bundled exe without mono throws actionable error`() {
        File(tmp.root, "Linux/TerrariaServer.exe").apply { parentFile.mkdirs(); writeText("stub") }
        val config = ServerConfig.create(name = "Terraria", type = GameType.TERRARIA)
        try {
            Engines.build(config, tmp.root, javaPath = null, monoPath = null)
            fail("expected LaunchException")
        } catch (e: LaunchException) {
            assertTrue(e.message!!.contains("Mono"))
        }
    }

    @Test
    fun `pumpkin launches its binary without jvm or unsupported flags`() {
        val pumpkin = File(tmp.root, "pumpkin").apply { writeText("stub") }
        assertTrue(pumpkin.setExecutable(true))
        val config = ServerConfig.create(name = "P", type = GameType.MINECRAFT, port = 25590)
            .copy(flavor = ServerFlavor.PUMPKIN)

        val spec = Engines.build(config, tmp.root, javaPath = null)

        assertEquals(listOf(pumpkin.absolutePath), spec.command)
    }

    @Test
    fun `prepare writes pumpkin toml instead of eula and properties`() {
        val config = ServerConfig.create(
            name = "Pumpkin",
            type = GameType.MINECRAFT,
            port = 25599,
            maxPlayers = 8,
            flavor = ServerFlavor.PUMPKIN,
            motd = "Hola mundo",
            seed = "abc123",
            gameMode = "creative",
            difficulty = "hard",
            pvp = false,
            onlineMode = true,
        )

        Engines.prepare(config, tmp.root)

        val text = File(tmp.root, Engines.PUMPKIN_CONFIG).readText()
        assertTrue(text.contains("default_gamemode = \"Creative\""))
        assertTrue(text.contains("default_difficulty = \"Hard\""))
        assertTrue(text.contains("seed = \"abc123\""))
        assertTrue(text.contains("[networking.java]"))
        assertTrue(text.contains("address = \"0.0.0.0:25599\""))
        assertTrue(text.contains("max_players = 8"))
        assertTrue(text.contains("motd = \"Hola mundo\""))
        assertTrue(text.contains("online_mode = true"))
        assertTrue(text.contains("[pvp]"))
        assertTrue(text.contains("enabled = false"))
        assertTrue(!File(tmp.root, "eula.txt").exists())
        assertTrue(!File(tmp.root, "server.properties").exists())
    }

    @Test
    fun `applySettings updates pumpkin toml and preserves unknown keys`() {
        File(tmp.root, Engines.PUMPKIN_CONFIG).writeText(
            """
            [networking.java]
            address = "0.0.0.0:1"
            custom = "keep-me"

            [plugins]
            enabled = true
            """.trimIndent() + "\n",
        )
        val config = ServerConfig.create(
            name = "Pumpkin",
            type = GameType.MINECRAFT,
            port = 25577,
            maxPlayers = 12,
            flavor = ServerFlavor.PUMPKIN,
            motd = "Nuevo",
            gameMode = "adventure",
            difficulty = "normal",
            pvp = true,
            onlineMode = false,
        )

        Engines.applySettings(config, tmp.root)

        val text = File(tmp.root, Engines.PUMPKIN_CONFIG).readText()
        assertTrue(text.contains("address = \"0.0.0.0:25577\""))
        assertTrue(text.contains("max_players = 12"))
        assertTrue(text.contains("motd = \"Nuevo\""))
        assertTrue(text.contains("online_mode = false"))
        assertTrue(text.contains("seed = \"\""))
        assertTrue(text.contains("default_gamemode = \"Adventure\""))
        assertTrue(text.contains("default_difficulty = \"Normal\""))
        assertTrue(text.contains("custom = \"keep-me\""))
        assertTrue(text.contains("[plugins]"))
        assertTrue(text.contains("enabled = true"))
        assertEquals(1, Regex("^address\\s*=", RegexOption.MULTILINE).findAll(text).count())
    }

    @Test
    fun `forge run script launches through sh with JAVA_TOOL_OPTIONS`() {
        File(tmp.root, "run.sh").writeText("#!/bin/sh\n")
        val java = File(tmp.root, "bin/java").apply { parentFile.mkdirs(); writeText("stub") }
        val config = ServerConfig.create(name = "Forge", type = GameType.MINECRAFT, memoryMb = 2048)
            .copy(flavor = ServerFlavor.FORGE)

        val spec = Engines.build(config, tmp.root, javaPath = java.absolutePath)

        assertEquals(listOf("/system/bin/sh", "run.sh"), spec.command)
        assertEquals("-Xms2048M -Xmx2048M", spec.env["JAVA_TOOL_OPTIONS"])
    }

    @Test
    fun `custom jar name is reported when missing`() {
        val config = ServerConfig.create(name = "MC", type = GameType.MINECRAFT)
            .copy(jarName = "custom.jar")
        try {
            Engines.build(config, tmp.root, javaPath = "/bin/java")
            fail("expected LaunchException")
        } catch (e: LaunchException) {
            assertTrue(e.message!!.contains("custom.jar"))
        }
    }

    @Test
    fun `explicit executable path wins`() {
        val custom = File(tmp.root, "bin/tshock").apply { parentFile.mkdirs(); writeText("stub") }
        val config = ServerConfig.create(name = "T", type = GameType.TERRARIA).copy(executable = "bin/tshock")
        val spec = Engines.build(config, tmp.root, javaPath = null)
        assertNotNull(spec)
        assertEquals(custom.absolutePath, spec.command[0])
    }

    @Test
    fun `applySettings clears minecraft motd and seed when emptied`() {
        File(tmp.root, "server.properties").writeText(
            "server-port=25565\nmotd=hola\nlevel-seed=abc\nview-distance=8\n",
        )
        val config = mcConfig().copy(motd = "", seed = "")

        Engines.applySettings(config, tmp.root)

        val lines = File(tmp.root, "server.properties").readLines()
        assertTrue(lines.contains("motd="))
        assertTrue(lines.contains("level-seed="))
        assertTrue(lines.contains("view-distance=8"))
    }

    @Test
    fun `applySettings updates terraria config and keeps manual keys`() {
        File(tmp.root, "serverconfig.txt").writeText(
            "world=/old/world.wld\nport=7000\nnpcstream=90\ncustom=keep-me\n",
        )
        val config = ServerConfig.create(name = "Mundo", type = GameType.TERRARIA, port = 7799, maxPlayers = 9)
            .copy(motd = "Hola", password = "secreto", terrariaDifficulty = 2)

        Engines.applySettings(config, tmp.root)

        val lines = File(tmp.root, "serverconfig.txt").readLines()
        assertTrue(lines.contains("port=7799"))
        assertTrue(lines.contains("maxplayers=9"))
        assertTrue(lines.contains("motd=Hola"))
        assertTrue(lines.contains("password=secreto"))
        assertTrue(lines.contains("difficulty=2"))
        assertTrue(lines.contains("world=/old/world.wld"))
        assertTrue(lines.contains("npcstream=90"))
        assertTrue(lines.contains("custom=keep-me"))
        assertEquals(1, lines.count { it.startsWith("port=") })
    }

    @Test
    fun `prepare writes terraria serverconfig and build launches with it`() {
        val exe = File(tmp.root, "Linux/TerrariaServer.exe").apply { parentFile.mkdirs(); writeText("stub") }
        val mono = File(tmp.root, "usr/bin/mono").apply { parentFile.mkdirs(); writeText("stub") }
        val config = ServerConfig.create(name = "Mundo", type = GameType.TERRARIA, port = 7788, maxPlayers = 12)

        Engines.prepare(config, tmp.root)

        val serverConfig = File(tmp.root, "serverconfig.txt")
        assertTrue("serverconfig.txt generado", serverConfig.isFile)
        val text = serverConfig.readText()
        assertTrue(text.contains("port=7788"))
        assertTrue(text.contains("maxplayers=12"))
        assertTrue(text.contains("autocreate=2"))
        assertTrue(text.contains("world="))

        val spec = Engines.build(config, tmp.root, javaPath = null, monoPath = mono.absolutePath)
        assertEquals(
            listOf(
                mono.absolutePath, "--server", "--gc=sgen", "-O=all", exe.absolutePath,
                "-config", "serverconfig.txt",
            ),
            spec.command,
        )
    }
}
