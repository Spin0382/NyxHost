package com.serverbox.engine

import com.serverbox.data.ConsoleStore
import com.serverbox.model.GameType
import com.serverbox.model.ServerConfig
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProcessHostTest {

    /** A zombie counts as alive until it is reaped. */
    private fun pidExists(pid: Int): Boolean = File("/proc/$pid").isDirectory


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

    @Test
    fun `stop kills children left behind by the launch shell`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = ConsoleStore()
            val host = ProcessHost(store, scope)
            // The shell stays alive waiting for sleep, just like a run.sh wrapper.
            assertTrue(host.start(config("tree"), command("sleep 30 & echo \$!; wait")))

            var child: Long? = null
            withTimeout(10_000) {
                while (child == null) {
                    child = store.snapshot("tree")
                        .mapNotNull { it.text.trim().toLongOrNull() }
                        .firstOrNull()
                    if (child == null) delay(20)
                }
            }
            assertTrue(pidExists(child!!.toInt()))

            host.stop("tree")
            withTimeout(12_000) { host.awaitStopped("tree", 12_000) }

            // The child can stay a zombie for an instant until init reaps it.
            val deadline = System.currentTimeMillis() + 5_000
            while (pidExists(child!!.toInt()) && System.currentTimeMillis() < deadline) {
                delay(50)
            }
            assertFalse(pidExists(child.toInt()))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `markStopped clears a server whose exit was never heard`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = ConsoleStore()
            val host = ProcessHost(store, scope)
            assertTrue(host.start(config("ghost"), command("sleep 30")))
            val pid = store.snapshot("ghost").firstNotNullOf { it.text.substringAfter("pid ", "").trimEnd(')').toIntOrNull() }
            assertTrue(host.isRunning("ghost"))

            // What pumpCommands does when the pipe rejects a write.
            host.markStopped("ghost", pid)

            assertFalse(host.isRunning("ghost"))
            assertTrue(host.runningIds().isEmpty())
            // No channel: the command is dropped silently, with no false error line.
            host.sendCommand("ghost", "stop")
            assertTrue(store.snapshot("ghost").none { it.text.contains("No se pudo enviar") })
        } finally {
            scope.cancel()
        }
    }
}
