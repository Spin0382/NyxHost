package com.serverbox.engine

import com.serverbox.data.ConsoleLine
import com.serverbox.data.ConsoleStore
import com.serverbox.model.ServerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Supervises server child processes: start/stop, stdout/stderr pumping into the console
 * store and running-state exposed as a StateFlow for the UI.
 *
 * Commands typed by the user go through a per-process queue so a blocked stdin pipe can
 * never freeze the UI thread.
 */
class ProcessHost(
    private val console: ConsoleStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val pidDir: File = File(System.getProperty("java.io.tmpdir"), "serverbox-run"),
) {

    private val _running = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val running: StateFlow<Map<String, Boolean>> = _running

    private val processes = ConcurrentHashMap<String, Process>()
    private val pidFiles = ConcurrentHashMap<String, File>()
    private val commands = ConcurrentHashMap<String, Channel<String>>()
    private val lock = Any()

    fun isRunning(id: String): Boolean = processes.containsKey(id)

    fun runningIds(): Set<String> = processes.keys.toSet()

    /** Starts [spec] for [config]. Returns false if it is already running. */
    fun start(config: ServerConfig, spec: LaunchSpec): Boolean {
        synchronized(lock) {
            if (processes.containsKey(config.id)) return false
            runCatching { pidDir.mkdirs() }
            val pidFile = File(pidDir, "${config.id}-${UUID.randomUUID()}.pid")
            val process = try {
                ProcessBuilder(wrap(spec.command, pidFile))
                    .directory(spec.workDir)
                    .redirectErrorStream(false)
                    .apply { spec.env.forEach { (key, value) -> environment()[key] = value } }
                    .start()
            } catch (e: Exception) {
                pidFile.delete()
                console.append(
                    config.id,
                    ConsoleLine("> No se pudo arrancar: ${e.message ?: e.javaClass.simpleName}", isError = true),
                )
                return false
            }

            processes[config.id] = process
            pidFiles[config.id] = pidFile
            _running.value = _running.value + (config.id to true)
            val pid = ProcessTree.waitForPid(pidFile, 400)
            console.append(
                config.id,
                ConsoleLine("> Servidor \"${config.name}\" arrancado (pid ${pid ?: "?"})", isSystem = true),
            )

            val inbound = Channel<String>(COMMAND_QUEUE_CAPACITY)
            commands[config.id] = inbound
            scope.launch {
                pump(
                    config.id,
                    process.inputStream.reader(Charsets.UTF_8).buffered(64 * 1024),
                    isError = false,
                )
            }
            scope.launch {
                pump(
                    config.id,
                    process.errorStream.reader(Charsets.UTF_8).buffered(64 * 1024),
                    isError = true,
                )
            }
            scope.launch { pumpCommands(config.id, inbound) }
            scope.launch { awaitExit(config.id, process) }
            return true
        }
    }

    fun stop(id: String) {
        val process = processes[id] ?: return
        val pidFile = pidFiles[id]
        scope.launch { terminateTree(process, pidFile) }
    }

    fun stopAll() = runningIds().forEach { stop(it) }

    /** Waits until [id] leaves the running map, or the timeout elapses. */
    suspend fun awaitStopped(id: String, timeoutMs: Long = 6000) {
        withTimeoutOrNull(timeoutMs) { running.first { it[id] != true } }
    }

    /**
     * Queues a command for the process. Never blocks the caller: the pipe write happens on
     * the IO dispatcher, so a server that is not draining stdin cannot freeze the UI.
     */
    fun sendCommand(id: String, command: String) {
        val text = command.trim()
        if (text.isEmpty()) return
        val inbound = commands[id] ?: return
        if (inbound.trySend(text).isFailure) {
            console.append(id, ConsoleLine("> No se pudo enviar: la cola de comandos está llena", isError = true))
        }
    }

    private suspend fun pumpCommands(id: String, inbound: Channel<String>) {
        for (text in inbound) {
            val process = processes[id] ?: continue
            try {
                process.outputStream.write((text + "\n").toByteArray())
                process.outputStream.flush()
                console.append(id, ConsoleLine("> $text", isSystem = true))
            } catch (e: Exception) {
                console.append(id, ConsoleLine("> No se pudo enviar: ${e.message}", isError = true))
            }
        }
    }

    private suspend fun awaitExit(id: String, process: Process) {
        var code: Int? = null
        try {
            code = process.waitFor()
        } catch (_: InterruptedException) {
            // The IO scope was cancelled; the child may still be alive, but the handler
            // must not stay registered forever.
        } finally {
            synchronized(lock) {
                if (processes[id] === process) {
                    commands.remove(id)?.close()
                    processes.remove(id)
                    pidFiles.remove(id)?.delete()
                    _running.value = _running.value - id
                }
            }
        }
        console.append(id, ConsoleLine("> Servidor detenido (código ${code ?: "?"})", isSystem = true))
    }

    /**
     * Android's Process has no usable pid()/toHandle(), so the wrapper writes its PID
     * before exec. Descendants are read from /proc and killed explicitly; otherwise a
     * Forge/NeoForge run.sh shell exits but its Java child keeps running.
     */
    private fun terminateTree(process: Process, pidFile: File?) {
        val root = pidFile?.let { ProcessTree.waitForPid(it, 1500) }
        val rootStart = root?.let { ProcessTree.startTicks(it) }

        if (root == null || rootStart == null) {
            // No PID file (old install or a failed wrapper): best effort.
            runCatching { process.destroy() }
            if (!process.waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS)) {
                runCatching { process.destroyForcibly() }
            }
            pidFile?.delete()
            return
        }

        val known = LinkedHashSet<Int>()
        fun capture() {
            known.add(root)
            ProcessTree.descendants(root).forEach { known.add(it) }
        }

        capture()
        // Deepest first: children cannot respawn behind a parent that is already gone.
        known.toList().asReversed().forEach { ProcessTree.signal(it, SIGNAL_TERM) }

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(GRACEFUL_WAIT_SECONDS)
        while (System.nanoTime() < deadline) {
            if (sameRoot(root, rootStart)) capture()
            if (known.none { ProcessTree.exists(it) }) break
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                break
            }
        }

        // Only signal the root again if the PID still belongs to the same process.
        if (sameRoot(root, rootStart)) known.add(root)
        known.filter { ProcessTree.exists(it) }.forEach { ProcessTree.signal(it, SIGNAL_KILL) }
        runCatching { process.destroyForcibly() }
        runCatching { process.waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS) }
        pidFile?.delete()
    }

    private fun sameRoot(pid: Int, startTicks: Long): Boolean =
        ProcessTree.exists(pid) && ProcessTree.startTicks(pid) == startTicks

    /** Writes the shell PID before replacing itself with the real command. */
    private fun wrap(command: List<String>, pidFile: File): List<String> {
        val shell = if (File("/system/bin/sh").canExecute()) "/system/bin/sh" else "sh"
        return listOf(
            shell,
            "-c",
            "echo \$\$ > \"\$1\"; shift; exec \"\$@\"",
            shell,
            pidFile.absolutePath,
        ) + command
    }

    private fun pump(id: String, reader: BufferedReader, isError: Boolean) {
        val batch = ArrayList<ConsoleLine>(BATCH_SIZE)
        fun flush() {
            if (batch.isNotEmpty()) {
                // appendAll copies into its own ring synchronously, so the batch is reusable.
                console.appendAll(id, batch)
                batch.clear()
            }
        }
        try {
            reader.use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    batch += ConsoleLine(line, isError = isError)
                    // Collapse bursts but flush a lone line immediately.
                    if (batch.size >= BATCH_SIZE || !r.ready()) flush()
                }
            }
        } catch (_: Exception) {
            // Stream closed when the process dies; awaitExit reports the exit.
        } finally {
            flush()
        }
    }

    private companion object {
        const val BATCH_SIZE = 64
        const val COMMAND_QUEUE_CAPACITY = 64
        const val SIGNAL_TERM = 15
        const val SIGNAL_KILL = 9
        const val GRACEFUL_WAIT_SECONDS = 5L
        const val KILL_WAIT_SECONDS = 2L
    }
}
