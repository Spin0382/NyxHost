package com.serverbox.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

data class ConsoleLine(
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isError: Boolean = false,
    val isSystem: Boolean = false,
    /** Stable identity for LazyColumn keys; never reused across sessions. */
    val id: Long = nextId(),
) {
    companion object {
        private val counter = AtomicLong(0)
        private fun nextId(): Long = counter.incrementAndGet()
    }
}

/**
 * Ring-buffered console output per server. Lists are immutable snapshots updated with
 * atomic batches, so stdout/stderr pumps never lose lines to a read-modify-write race.
 */
class ConsoleStore(private val maxLines: Int = MAX_LINES) {

    private val flows = HashMap<String, MutableStateFlow<List<ConsoleLine>>>()
    private val lock = Any()

    fun flow(id: String): StateFlow<List<ConsoleLine>> = synchronized(lock) {
        flows.getOrPut(id) { MutableStateFlow(emptyList()) }
    }

    fun append(id: String, line: ConsoleLine) = appendAll(id, listOf(line))

    fun appendAll(id: String, lines: List<ConsoleLine>) {
        if (lines.isEmpty()) return
        val flow = synchronized(lock) { flows.getOrPut(id) { MutableStateFlow(emptyList()) } }
        flow.update { current ->
            val incoming = if (lines.size > maxLines) lines.takeLast(maxLines) else lines
            val overflow = (current.size + incoming.size - maxLines).coerceAtLeast(0)
            val kept = if (overflow >= current.size) emptyList() else current.subList(overflow, current.size)
            kept + incoming
        }
    }

    fun clear(id: String) {
        synchronized(lock) { flows.getOrPut(id) { MutableStateFlow(emptyList()) } }.value = emptyList()
    }

    /** Drops the buffer when a server is deleted. */
    fun remove(id: String) {
        synchronized(lock) { flows.remove(id) }
    }

    companion object {
        const val MAX_LINES = 2000
    }
}
