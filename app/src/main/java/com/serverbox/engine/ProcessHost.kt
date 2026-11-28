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
import java.util.concurrent.ConcurrentHashMap

/**
 * Supervises server child processes: start/stop, console pumping (done by the Rust core,
 * which batches stdout/stderr) and running-state exposed as a StateFlow for the UI.
 *
 * Commands typed by the user go through a per-process queue so a blocked stdin pipe can
 * never freeze the UI thread.
 */
class ProcessHost(
    private val console: ConsoleStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    private val _running = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val running: StateFlow<Map<String, Boolean>> = _running

    private val processes = ConcurrentHashMap<String, Int>()
    private val commands = ConcurrentHashMap<String, Channel<String>>()
    private val lock = Any()

    fun isRunning(id: String): Boolean = processes.containsKey(id)

    fun runningIds(): Set<String> = processes.keys.toSet()

    /** Starts [spec] for [config]. Returns false if it is already running. */
    fun start(config: ServerConfig, spec: LaunchSpec): Boolean {
        synchronized(lock) {
            if (processes.containsKey(config.id)) return false
            var failure: String? = null
            val pid = try {
                Core.nativeStart(
                    spec.command.toTypedArray(),
                    spec.workDir.absolutePath,
                    spec.env.keys.toTypedArray(),
                    spec.env.values.toTypedArray(),
                    listener(config.id),
                )
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
                -1
            }
            if (pid <= 0) {
                console.append(
                    config.id,
                    ConsoleLine("> No se pudo arrancar${failure?.let { ": $it" } ?: ""}", isError = true),
                )
                return false
            }

            processes[config.id] = pid
            _running.value = _running.value + (config.id to true)
            console.append(
                config.id,
                ConsoleLine("> Servidor \"${config.name}\" arrancado (pid $pid)", isSystem = true),
            )

            val inbound = Channel<String>(COMMAND_QUEUE_CAPACITY)
            commands[config.id] = inbound
            scope.launch { pumpCommands(config.id, inbound, pid) }
            return true
        }
    }

    fun stop(id: String) {
        val pid = processes[id] ?: return
        // nativeStop blocks up to 5 s waiting for the group to die; keep it off the caller.
        scope.launch { Core.nativeStop(pid) }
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

    /** Drops a server that is gone, whichever way we found out. */
    internal fun markStopped(id: String, pid: Int) {
        synchronized(lock) {
            if (processes[id] == pid) {
                commands.remove(id)?.close()
                processes.remove(id)
                _running.value = _running.value - id
            }
        }
    }

    private suspend fun pumpCommands(id: String, inbound: Channel<String>, pid: Int) {
        for (text in inbound) {
            try {
                if (!Core.nativeWriteStdin(pid, text)) {
                    // El pipe ya no está: el servidor murió sin que oyéramos su exit.
                    markStopped(id, pid)
                    console.append(id, ConsoleLine("> No se pudo enviar: el servidor ya no escucha", isError = true))
                } else {
                    console.append(id, ConsoleLine("> $text", isSystem = true))
                }
            } catch (e: Exception) {
                console.append(id, ConsoleLine("> No se pudo enviar: ${e.message}", isError = true))
            }
        }
    }

    /** Rust pumps the output and reports the exit; here we only mirror it into the maps. */
    private fun listener(id: String) = object : Core.Listener {
        override fun onLines(isError: Boolean, lines: Array<String>) {
            console.appendAll(id, lines.map { ConsoleLine(it, isError = isError) })
        }

        override fun onExit(pid: Int, code: Int) {
            markStopped(id, pid)
            console.append(id, ConsoleLine("> Servidor detenido (código $code)", isSystem = true))
        }
    }

    private companion object {
        const val COMMAND_QUEUE_CAPACITY = 64
    }
}
