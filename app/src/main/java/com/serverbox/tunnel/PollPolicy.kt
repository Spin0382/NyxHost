package com.serverbox.tunnel

/**
 * Cada cuánto se sondea `playit-cli status`. El daemon ya imprime sus transiciones, así que
 * el sondeo es una red de seguridad: rápido mientras algo se descubre y relajado cuando el
 * túnel ya tiene dirección, para no lanzar procesos extra.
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
