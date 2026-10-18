package com.serverbox.engine

import com.serverbox.data.ConsoleStore
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProcessHostTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun config(id: String) =
        ServerConfig(id = id, name = "test", type = GameType.TERRARIA, port = 7777)

    private fun command(script: String) = LaunchSpec(listOf("sh", "-c", script), tmp.root)

    @Test
    fun `pumps stdout and stderr and clears the running state on exit`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = ConsoleStore()
            val host = ProcessHost(store, scope)
            val script = "printf 'uno\\ndos\\n'; printf 'boom\\n' >&2"
            assertTrue(host.start(config("t"), command(script)))

            withTimeout(10_000) { host.awaitStopped("t") }

            val lines = store.snapshot("t")
            assertTrue(lines.any { it.text == "uno" })
            assertTrue(lines.any { it.text == "dos" })
            assertTrue(lines.any { it.text == "boom" && it.isError })
            assertFalse(host.isRunning("t"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `sendCommand reaches stdin and echoes on the console`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = ConsoleStore()
            val host = ProcessHost(store, scope)
            assertTrue(host.start(config("t"), command("read line; printf 'eco:%s\\n' \"\$line\"")))

            host.sendCommand("t", "  hola mundo  ")
            withTimeout(10_000) { host.awaitStopped("t") }

            val text = store.snapshot("t").map { it.text }
            assertTrue(text.contains("eco:hola mundo"))
            assertTrue(text.contains("> hola mundo"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `sendCommand is ignored when nothing is running`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = ConsoleStore()
            val host = ProcessHost(store, scope)
            host.sendCommand("nope", "hola")
            assertEquals(emptyList<String>(), store.snapshot("nope").map { it.text })
        } finally {
            scope.cancel()
        }
    }
}
