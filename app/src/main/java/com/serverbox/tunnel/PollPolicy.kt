package com.serverbox.tunnel

/**
 * How often `playit-cli status` is polled. The daemon prints its own transitions, so this
 * probe is a safety net: fast while something is still being discovered, relaxed once the
 * tunnel has an address, to keep forked CLI processes down.
 */
internal object PollPolicy {
    const val FAST_MS = 5_000L
    const val NORMAL_MS = 15_000L
    const val RELAXED_MS = 30_000L
    /** The daemon prints its own transitions; a stable tunnel needs no fast probe when hidden. */
    const val BACKGROUND_MS = 120_000L
    const val STABLE_POLLS_BEFORE_RELAXED = 4

    fun intervalMs(
        configured: Boolean,
        hasAddress: Boolean,
        stablePolls: Int,
        appVisible: Boolean = true,
    ): Long = when {
        !configured -> if (appVisible) FAST_MS else NORMAL_MS
        !hasAddress -> NORMAL_MS
        stablePolls < STABLE_POLLS_BEFORE_RELAXED -> NORMAL_MS
        appVisible -> RELAXED_MS
        else -> BACKGROUND_MS
    }
}
