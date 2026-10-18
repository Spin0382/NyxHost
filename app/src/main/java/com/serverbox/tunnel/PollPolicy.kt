package com.serverbox.tunnel

/**
 * Poll cadence for `playit-cli status`.
 *
 * The daemon prints its own state transitions to the console (claims, secret errors,
 * phase changes), so the periodic probe is a safety net: it runs fast while something is
 * still being discovered and relaxes once the tunnel is configured and has a public
 * address, cutting the number of forked CLI processes while the tunnel stays up.
 *
 * The transition handling itself is unchanged; only the interval between probes is.
 */
internal object PollPolicy {
    const val FAST_MS = 5_000L
    const val NORMAL_MS = 15_000L
    const val RELAXED_MS = 30_000L
    const val STABLE_POLLS_BEFORE_RELAXED = 4

    fun intervalMs(configured: Boolean, hasAddress: Boolean, stablePolls: Int): Long = when {
        !configured -> FAST_MS
        !hasAddress -> NORMAL_MS
        stablePolls >= STABLE_POLLS_BEFORE_RELAXED -> RELAXED_MS
        else -> NORMAL_MS
    }
}
