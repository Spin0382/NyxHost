package com.serverbox.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProcessTreeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun proc(root: File, pid: Int, ppid: Int, comm: String = "java") {
        val dir = File(root, pid.toString()).apply { mkdirs() }
        // Fields after "(comm)": state, ppid, pgrp, ... (starttime is field 22).
        File(dir, "stat").writeText("$pid ($comm) S $ppid 1 1 0 -1 4194560")
    }

    @Test
    fun `finds all descendants without crossing into unrelated processes`() {
        val root = tmp.newFolder("proc")
        proc(root, 100, 1)
        proc(root, 101, 100)
        proc(root, 102, 101)
        proc(root, 103, 100)
        proc(root, 200, 1)

        assertEquals(setOf(101, 102, 103), ProcessTree.descendants(100, root).toSet())
        assertEquals(emptyList<Int>(), ProcessTree.descendants(200, root))
    }

    @Test
    fun `parses ppid when the command name contains spaces and parentheses`() {
        assertEquals(42, ProcessTree.ppidOf("123 (my ) server) S 42 1 1 0 -1"))
    }

    @Test
    fun `reads the pid written by the shell wrapper`() {
        val file = tmp.newFile("run.pid").apply { writeText("4242\n") }
        assertEquals(4242, ProcessTree.readPid(file))
        file.writeText("not-a-pid")
        assertNull(ProcessTree.readPid(file))
    }
}
