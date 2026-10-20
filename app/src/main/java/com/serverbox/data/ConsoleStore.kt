package com.serverbox.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.ArrayDeque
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
 * Ring-buffered console output per server.
 *
 * The buffer is a deque mutated in place (O(1) per line, no list rebuild per append); each
 * append only bumps a version counter. The UI collects [version] and reads [snapshot] once
 * per frame, so nothing is copied while nobody is looking. The counter keeps advancing in
 * the background, which is what makes the console refresh as soon as it is visible again.
 */
class ConsoleStore(private val maxLines: Int = MAX_LINES) {

    private class Entry {
        val buffer = ArrayDeque<ConsoleLine>(INITIAL_CAPACITY)
        val version = MutableStateFlow(0L)
        var chars = 0L
    }

    private val entries = HashMap<String, Entry>()
    private val removed = HashSet<String>()
    private val lock = Any()

    /** Changes on every append/clear; collect it to know when to re-read [snapshot]. */
    fun version(id: String): StateFlow<Long> = synchronized(lock) {
        removed.remove(id)
        entries.getOrPut(id) { Entry() }.version
    }

    /** Immutable copy of the current buffer, oldest first. */
    fun snapshot(id: String): List<ConsoleLine> = synchronized(lock) {
        val entry = entries[id] ?: return emptyList()
        if (entry.buffer.isEmpty()) return emptyList()
        ArrayList(entry.buffer)
    }

    fun append(id: String, line: ConsoleLine) = appendAll(id, listOf(line))

    fun appendAll(id: String, lines: List<ConsoleLine>) {
        if (lines.isEmpty()) return
        synchronized(lock) {
            // A pump still draining a deleted server must not resurrect its console.
            if (removed.contains(id)) return
            val entry = entries.getOrPut(id) { Entry() }
            val start = if (lines.size > maxLines) lines.size - maxLines else 0
            for (index in start until lines.size) {
                val clipped = clip(lines[index])
                entry.buffer.addLast(clipped)
                entry.chars += clipped.text.length
            }
            while (entry.buffer.size > maxLines || entry.chars > MAX_TOTAL_CHARS) {
                entry.chars -= entry.buffer.removeFirst().text.length
            }
            entry.version.value += 1
        }
    }

    fun clear(id: String) {
        synchronized(lock) {
            val entry = entries.getOrPut(id) { Entry() }
            entry.buffer.clear()
            entry.chars = 0L
            entry.version.value += 1
        }
    }

    /** Drops the buffer when a server is deleted. */
    fun remove(id: String) {
        synchronized(lock) {
            entries.remove(id)
            removed.add(id)
        }
    }

    /** A pathological line (crash dump, base64 blob) must not be retained whole. */
    private fun clip(line: ConsoleLine): ConsoleLine =
        if (line.text.length <= MAX_LINE_CHARS) line
        else line.copy(text = line.text.take(MAX_LINE_CHARS) + TRUNCATED_MARK)

    companion object {
        const val MAX_LINES = 2000
        const val MAX_LINE_CHARS = 16 * 1024
        /** Hard cap for the whole per-server buffer; a crash dump cannot pin tens of MB. */
        const val MAX_TOTAL_CHARS = 1_500_000
        private const val TRUNCATED_MARK = " … [truncado]"
        private const val INITIAL_CAPACITY = 256
    }
}
