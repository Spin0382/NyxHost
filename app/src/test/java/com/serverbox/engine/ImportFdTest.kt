package com.serverbox.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream

/**
 * Covers the SAF bridge: Kotlin hands a detached descriptor to the core and the copy
 * happens in Rust (`native/serverbox-core/src/import.rs`).
 */
class ImportFdTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** HotSpot keeps the raw descriptor in FileDescriptor.fd; Android has no test runner here. */
    private fun rawFd(descriptor: FileDescriptor): Int {
        val field = FileDescriptor::class.java.getDeclaredField("fd")
        field.isAccessible = true
        return field.getInt(descriptor)
    }

    @Test
    fun `copies through a detached descriptor`() {
        val body = "contenido de prueba".toByteArray()
        val source = File(tmp.root, "elegido.jar").apply { writeBytes(body) }
        val dest = File(tmp.root, "mods/copiado.jar")
        dest.parentFile!!.mkdirs()

        // The stream is left open on purpose: the core closes the descriptor when it finishes.
        val stream = FileInputStream(source)
        val bytes = Core.nativeImportFd(rawFd(stream.fd), dest.absolutePath)

        assertEquals(body.size.toLong(), bytes)
        assertEquals("contenido de prueba", dest.readText())
        assertTrue(dest.isFile)
    }

    @Test
    fun `a bad descriptor surfaces as an exception, not a crash`() {
        val result = runCatching { Core.nativeImportFd(-1, File(tmp.root, "x.jar").absolutePath) }
        assertTrue(result.isFailure)
    }
}
