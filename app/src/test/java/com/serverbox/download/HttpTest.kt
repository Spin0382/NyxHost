package com.serverbox.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class HttpTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `download skips network when the existing file matches its hash`() {
        val dest = tmp.newFile("server.jar").apply { writeText("contenido") }
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(dest.readBytes())
            .joinToString("") { "%02x".format(it) }
        var progress = 0f

        Http.downloadTo(dest, "http://127.0.0.1:1/no-existe", sha256, onProgress = { _, fraction ->
            progress = fraction
        })

        assertEquals("contenido", dest.readText())
        assertEquals(1f, progress)
    }

    @Test
    fun `download rejects a destination that no longer matches`() {
        val dest = tmp.newFile("server.jar").apply { writeText("otro") }
        val result = runCatching {
            Http.downloadTo(dest, "http://127.0.0.1:1/no-existe", "00", onProgress = { _, _ -> })
        }
        assertTrue(result.isFailure)
    }
}
