package com.serverbox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleStoreTest {

    private fun store(max: Int = 10) = ConsoleStore(max)

    @Test
    fun `snapshot returns lines in order and bumps version`() {
        val store = store()
        val start = store.version("a").value
        store.append("a", ConsoleLine("uno"))
        store.appendAll("a", listOf(ConsoleLine("dos"), ConsoleLine("tres")))

        assertEquals(start + 2, store.version("a").value)
        assertEquals(listOf("uno", "dos", "tres"), store.snapshot("a").map { it.text })
    }

    @Test
    fun `ring drops the oldest lines beyond the cap`() {
        val store = store(max = 3)
        store.appendAll("a", (1..5).map { ConsoleLine("l$it") })
        assertEquals(listOf("l3", "l4", "l5"), store.snapshot("a").map { it.text })
    }

    @Test
    fun `batch larger than the cap keeps its last lines`() {
        val store = store(max = 2)
        store.appendAll("a", (1..6).map { ConsoleLine("l$it") })
        assertEquals(listOf("l5", "l6"), store.snapshot("a").map { it.text })
    }

    @Test
    fun `pathological lines are truncated`() {
        val store = store()
        val huge = "x".repeat(ConsoleStore.MAX_LINE_CHARS + 5000)
        store.append("a", ConsoleLine(huge))
        val line = store.snapshot("a").single()
        assertTrue(line.text.startsWith("x".repeat(ConsoleStore.MAX_LINE_CHARS)))
        assertTrue(line.text.endsWith("[truncado]"))
        assertTrue(line.text.length < huge.length)
    }

    @Test
    fun `total character budget keeps the newest lines`() {
        val store = store(max = 500)
        val chunk = "x".repeat(ConsoleStore.MAX_LINE_CHARS)
        store.appendAll("a", (1..300).map { ConsoleLine("$it:$chunk") })

        val snapshot = store.snapshot("a")
        assertTrue(snapshot.isNotEmpty())
        assertTrue(snapshot.size < 300)
        assertTrue(snapshot.sumOf { it.text.length } <= ConsoleStore.MAX_TOTAL_CHARS)
        assertTrue(snapshot.last().text.startsWith("300:"))
    }

    @Test
    fun `clear resets the character budget`() {
        val store = store(max = 10)
        val chunk = "x".repeat(ConsoleStore.MAX_LINE_CHARS)
        store.appendAll("a", (1..5).map { ConsoleLine(chunk) })
        store.clear("a")
        store.append("a", ConsoleLine("nuevo"))
        assertEquals(listOf("nuevo"), store.snapshot("a").map { it.text })
    }

    @Test
    fun `clear empties the buffer and bumps the version`() {
        val store = store()
        store.append("a", ConsoleLine("uno"))
        val before = store.version("a").value
        store.clear("a")
        assertEquals(emptyList<String>(), store.snapshot("a").map { it.text })
        assertEquals(before + 1, store.version("a").value)
    }

    @Test
    fun `remove ignores trailing appends until a new version is requested`() {
        val store = store()
        store.append("a", ConsoleLine("uno"))
        store.remove("a")
        assertTrue(store.snapshot("a").isEmpty())

        // A pump still flushing must not resurrect the deleted console.
        store.append("a", ConsoleLine("fantasma"))
        assertTrue(store.snapshot("a").isEmpty())

        // Re-creating it (a new server reusing the id) starts from a clean buffer.
        store.version("a")
        store.append("a", ConsoleLine("nuevo"))
        assertEquals(listOf("nuevo"), store.snapshot("a").map { it.text })
    }

    @Test
    fun `unknown ids read as empty`() {
        val store = store()
        assertTrue(store.snapshot("nope").isEmpty())
        assertFalse(store.version("nope").value != 0L)
    }
}
