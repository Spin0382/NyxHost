package com.serverbox

import com.serverbox.data.ConsoleLine
import com.serverbox.data.ConsoleStore
import com.serverbox.data.ServerRepository
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ServerRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun repo() = ServerRepository(tmp.root)

    @Test
    fun `save list get round trip`() {
        val repository = repo()
        val config = ServerConfig.create(name = "Uno", type = GameType.MINECRAFT)

        repository.save(config)
        val reloaded = ServerRepository(tmp.root).list() // fresh read from disk

        assertEquals(1, reloaded.size)
        assertEquals("Uno", reloaded[0].name)
        assertEquals(config.id, repository.get(config.id)?.id)
    }

    @Test
    fun `save updates in place`() {
        val repository = repo()
        val config = ServerConfig.create(name = "Uno", type = GameType.TERRARIA)
        repository.save(config)
        repository.save(config.copy(name = "Renombrado"))

        val all = repository.list()
        assertEquals(1, all.size)
        assertEquals("Renombrado", all[0].name)
    }

    @Test
    fun `delete removes index entry and directory`() {
        val repository = repo()
        val config = ServerConfig.create(name = "Borrar", type = GameType.MINECRAFT)
        repository.save(config)
        val dir = repository.rootDirFor(config.id)
        val world = java.io.File(dir, "level.dat").apply { writeText("data") }
        assertTrue(world.isFile)

        repository.delete(config.id)

        assertTrue(repository.list().isEmpty())
        assertNull(repository.get(config.id))
        assertFalse(dir.exists())
    }

    @Test
    fun `rootDirFor creates directory`() {
        val repository = repo()
        val dir = repository.rootDirFor("abc123")
        assertTrue(dir.isDirectory)
        assertEquals("abc123", dir.name)
    }

    @Test
    fun `corrupt index degrades to empty list`() {
        java.io.File(tmp.root, "servers.json").writeText("{ not json")
        assertTrue(repo().list().isEmpty())
    }
}


