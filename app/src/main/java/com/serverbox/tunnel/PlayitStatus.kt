package com.serverbox.tunnel

/** Parsing rules for `playit-cli status` output; pure so they can be unit tested. */
internal object PlayitStatus {
    // playit moved new tunnels to *.tun.ply.gg; older accounts still use playit.gg/played.gg.
    private val ADDRESS_RE = Regex(
        """[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:playit\.gg|played\.gg|ply\.gg)(?::\d+)?""",
        RegexOption.IGNORE_CASE,
    )
    private val EXCLUDED_HOSTS = setOf("playit.gg", "played.gg", "ply.gg")
    private val EXCLUDED_PREFIXES = listOf("api.", "www.", "account.", "dashboard.", "claim.")

    fun address(raw: String): String? =
        ADDRESS_RE.findAll(raw)
            .map { it.value }
            .firstOrNull { it.isTunnelAddress() }

    private fun String.isTunnelAddress(): Boolean {
        val host = substringBefore(':').lowercase()
        return host !in EXCLUDED_HOSTS &&
            EXCLUDED_PREFIXES.none { host.startsWith(it) }
    }
}
