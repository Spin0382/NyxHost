package com.serverbox.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OrphanTrackerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val killed = mutableListOf<Int>()
    private lateinit var proc: File
    private lateinit var file: File

    private fun setUp() {
        proc = tmp.newFolder("proc")
        file = File(tmp.root, "run.pids")
    }

    private fun tracker() = OrphanTracker(file, proc) { killed += it }

    private fun alive(pid: Int, start: Long) {
        File(proc, "$pid").mkdirs()
        // Same layout as /proc/<pid>/stat: state first, start time is field 22 (index 19).
        File(proc, "$pid/stat").writeText(
            "$pid (java) S " + "0 ".repeat(18) + "$start " + "0 ".repeat(30),
        )
    }

    @Test
    fun `kills only a pid whose start time still matches`() {
        setUp()
        alive(111, 500)
        alive(222, 900)
        file.writeText("111 500\n222 700\n")

        tracker().reap()

        assertEquals(listOf(111), killed)
        assertFalse(file.exists())
    }

    @Test
    fun `recycled pid is left alone`() {
        setUp()
        alive(333, 42)
        file.writeText("333 41\n444 42\n")

        tracker().reap()

        assertTrue(killed.isEmpty())
    }

    @Test
    fun `record and forget keep the other servers`() {
        setUp()
        alive(10, 7)
        alive(20, 8)
        val tracker = tracker()

        tracker.record(10)
        tracker.record(20)
        tracker.forget(10)

        assertEquals(listOf("20 8"), file.readLines())
    }

    @Test
    fun `record skips a process that is already gone`() {
        setUp()

        tracker().record(999)

        assertFalse(file.exists())
        assertTrue(killed.isEmpty())
    }
}
