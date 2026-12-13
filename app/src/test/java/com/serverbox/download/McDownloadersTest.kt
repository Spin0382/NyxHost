package com.serverbox.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McDownloadersTest {

    @Test
    fun `neoforge prefixes follow minecraft versions`() {
        assertEquals("47.", McDownloaders.neoforgeMcPrefix("1.20.1"))
        assertEquals("20.4.", McDownloaders.neoforgeMcPrefix("1.20.4"))
        assertEquals("21.1.", McDownloaders.neoforgeMcPrefix("1.21.1"))
        assertEquals("26.3.", McDownloaders.neoforgeMcPrefix("26.3"))
    }

    @Test
    fun `neoforge prefix derives from any future version shape`() {
        // No allowlist of known versions: a future scheme must map by rule, not by table.
        assertEquals("99.1.", McDownloaders.neoforgeMcPrefix("1.99.1"))
        assertEquals("27.0.", McDownloaders.neoforgeMcPrefix("27.0"))
    }

    @Test
    fun `version order is numeric, not lexicographic`() {
        // Lexicographic order would rank "1.9.4" above "1.21.1" and "26.4" above "26.10".
        assertTrue(McDownloaders.versionOrder.compare("26.10", "26.4") > 0)
        assertTrue(McDownloaders.versionOrder.compare("27.0", "26.10") > 0)
        assertTrue(McDownloaders.versionOrder.compare("1.21.1", "1.9.4") > 0)
        assertEquals(0, McDownloaders.versionOrder.compare("26.4", "26.4"))
    }
}
