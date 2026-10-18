package com.serverbox.engine

import com.serverbox.data.ConsoleLine
import com.serverbox.data.ConsoleStore
import com.serverbox.model.ServerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Supervises server child processes: start/stop, stdout/stderr pumping into the console
 * store and running-state exposed as a StateFlow for the UI.
 */
class ProcessHost(
    private val console: ConsoleStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    private val _running = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val running: StateFlow<Map<String, Boolean>> = _running

    private val processes = ConcurrentHashMap<String, Process>()
    private val lock = Any()

    fun isRunning(id: String): Boolean = processes.containsKey(id)

    fun runningIds(): Set<String> = processes.keys.toSet()

    /** Starts [spec] for [config]. Returns false if it is already running. */
    fun start(config: ServerConfig, spec: LaunchSpec): Boolean {
        synchronized(lock) {
            if (processes.containsKey(config.id)) return false
            val process = try {
                ProcessBuilder(spec.command)
                    .directory(spec.workDir)
                    .redirectErrorStream(false)
                    .apply { spec.env.forEach { (key, value) -> environment()[key] = value } }
                    .start()
            } catch (e: Exception) {
                console.append(
                    config.id,
                    ConsoleLine("> No se pudo arrancar: ${e.message ?: e.javaClass.simpleName}", isError = true),
                )
                return false
            }

            processes[config.id] = process
            _running.value = _running.value + (config.id to true)
            console.append(
                config.id,
                ConsoleLine("> Servidor \"${config.name}\" arrancado (pid ${pidOf(process)})", isSystem = true),
            )

            scope.launch { pump(config.id, process.inputStream.bufferedReader(), isError = false) }
            scope.launch { pump(config.id, process.errorStream.bufferedReader(), isError = true) }
            scope.launch { awaitExit(config.id, process) }
            return true
        }
    }

    /** Polite stop: SIGTERM, then SIGKILL after 5s. */
    fun stop(id: String) {
        val process = processes[id] ?: return
        scope.launch {
            process.destroy()
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
            }
        }
    }

    fun stopAll() = runningIds().forEach { stop(it) }

    /** Waits until [id] leaves the running map, or the timeout elapses. */
    suspend fun awaitStopped(id: String, timeoutMs: Long = 6000) {
        withTimeoutOrNull(timeoutMs) { running.first { it[id] != true } }
    }

    fun sendCommand(id: String, command: String) {
        val process = processes[id] ?: return
        val text = command.trim()
        if (text.isEmpty()) return
        try {
            process.outputStream.write((text + "\n").toByteArray())
            process.outputStream.flush()
            console.append(id, ConsoleLine("> $text", isSystem = true))
        } catch (e: Exception) {
            console.append(id, ConsoleLine("> No se pudo enviar: ${e.message}", isError = true))
        }
    }

    private suspend fun awaitExit(id: String, process: Process) {
        val code = process.waitFor()
        synchronized(lock) {
            processes.remove(id)
            _running.value = _running.value - id
        }
        console.append(id, ConsoleLine("> Servidor detenido (código $code)", isSystem = true))
    }

    private fun pump(id: String, reader: BufferedReader, isError: Boolean) {
        val batch = ArrayList<ConsoleLine>(64)
        fun flush() {
            if (batch.isNotEmpty()) {
                console.appendAll(id, batch.toList())
                batch.clear()
            }
        }
        try {
            reader.use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    batch += ConsoleLine(line, isError = isError)
                    // Collapse bursts but flush a lone line immediately.
                    if (batch.size >= 64 || !r.ready()) flush()
                }
            }
        } catch (_: Exception) {
            // Stream closed when the process dies; awaitExit reports the exit.
        } finally {
            flush()
        }
    }

    private fun pidOf(process: Process): String =
        runCatching {
            val pid = Process::class.java.getMethod("pid").invoke(process)
            pid?.toString() ?: "?"
        }.getOrElse { "?" }
}
