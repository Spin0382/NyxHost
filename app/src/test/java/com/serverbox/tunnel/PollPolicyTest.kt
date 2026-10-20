package com.serverbox.tunnel

import org.junit.Assert.assertEquals
import org.junit.Test

class PollPolicyTest {

    @Test
    fun `not configured polls fast`() {
        assertEquals(PollPolicy.FAST_MS, PollPolicy.intervalMs(configured = false, hasAddress = false, 0))
        assertEquals(PollPolicy.FAST_MS, PollPolicy.intervalMs(configured = false, hasAddress = false, 99))
    }

    @Test
    fun `configured without address polls normally`() {
        assertEquals(PollPolicy.NORMAL_MS, PollPolicy.intervalMs(configured = true, hasAddress = false, 0))
        assertEquals(PollPolicy.NORMAL_MS, PollPolicy.intervalMs(configured = true, hasAddress = false, 99))
    }

    @Test
    fun `stable tunnel relaxes only after the settle window`() {
        val stable = listOf(1, 2, 3)
        for (polls in stable) {
            assertEquals(
                "poll $polls must stay at the normal cadence",
                PollPolicy.NORMAL_MS,
                PollPolicy.intervalMs(configured = true, hasAddress = true, polls),
            )
        }
        assertEquals(
            PollPolicy.RELAXED_MS,
            PollPolicy.intervalMs(
                configured = true,
                hasAddress = true,
                PollPolicy.STABLE_POLLS_BEFORE_RELAXED,
            ),
        )
        assertEquals(PollPolicy.RELAXED_MS, PollPolicy.intervalMs(configured = true, hasAddress = true, 100))
    }

    @Test
    fun `background slows down but still discovers a pending claim`() {
        assertEquals(
            PollPolicy.NORMAL_MS,
            PollPolicy.intervalMs(configured = false, hasAddress = false, 0, appVisible = false),
        )
        assertEquals(
            PollPolicy.NORMAL_MS,
            PollPolicy.intervalMs(configured = true, hasAddress = false, 0, appVisible = false),
        )
        assertEquals(
            PollPolicy.BACKGROUND_MS,
            PollPolicy.intervalMs(configured = true, hasAddress = true, 99, appVisible = false),
        )
        assertEquals(
            PollPolicy.NORMAL_MS,
            PollPolicy.intervalMs(configured = true, hasAddress = true, 0, appVisible = false),
        )
    }
}
