package com.serverbox.tunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayitStatusTest {

    @Test
    fun `new ply gg tunnels are detected`() {
        assertEquals(
            "practically-streamline.tun.ply.gg:6047",
            PlayitStatus.address("Address: practically-streamline.tun.ply.gg:6047"),
        )
        assertEquals("my-server.tun.ply.gg", PlayitStatus.address("my-server.tun.ply.gg"))
    }

    @Test
    fun `legacy playit hosts are still detected`() {
        assertEquals(
            "mc.example.auto.playit.gg:25565",
            PlayitStatus.address("Tunnels:\n  mc.example.auto.playit.gg:25565"),
        )
        assertEquals(
            "my-server.at.played.gg:19132",
            PlayitStatus.address("my-server.at.played.gg:19132"),
        )
    }

    @Test
    fun `website and api hosts are not tunnel addresses`() {
        assertNull(PlayitStatus.address("https://api.playit.gg/v1/agents"))
        assertNull(PlayitStatus.address("https://playit.gg/account"))
        assertNull(PlayitStatus.address("claim.playit.gg"))
    }

    @Test
    fun `status without an address returns null`() {
        assertNull(PlayitStatus.address("Phase: Running\nSecret configured: true"))
    }
}
