package com.serverbox.download

import org.junit.Assert.assertEquals
import org.junit.Test

class McDownloadersTest {

    @Test
    fun `neoforge prefixes follow minecraft versions`() {
        assertEquals("47.", McDownloaders.neoforgeMcPrefix("1.20.1"))
        assertEquals("20.4.", McDownloaders.neoforgeMcPrefix("1.20.4"))
        assertEquals("21.1.", McDownloaders.neoforgeMcPrefix("1.21.1"))
        assertEquals("26.3.", McDownloaders.neoforgeMcPrefix("26.3"))
    }
}
