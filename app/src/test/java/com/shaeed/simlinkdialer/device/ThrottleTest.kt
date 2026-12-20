package com.shaeed.simlinkdialer.device

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Signal callbacks fire constantly; this is what stops them flooding the link. */
class ThrottleTest {

    @Test
    fun `first reading always passes`() {
        assertTrue(Throttle(10_000).shouldEmit("a", 0))
    }

    @Test
    fun `an unchanged payload is never re-emitted however long it has been`() {
        val throttle = Throttle(1_000)
        assertTrue(throttle.shouldEmit("a", 0))
        assertFalse(throttle.shouldEmit("a", 1_000_000))
    }

    @Test
    fun `a change inside the window is suppressed, then passes after it`() {
        val throttle = Throttle(10_000)
        assertTrue(throttle.shouldEmit("a", 0))
        assertFalse(throttle.shouldEmit("b", 9_999))
        assertTrue(throttle.shouldEmit("b", 10_000))
    }

    @Test
    fun `reset re-opens the gate for the same payload`() {
        val throttle = Throttle(10_000)
        assertTrue(throttle.shouldEmit("a", 0))
        assertFalse(throttle.shouldEmit("a", 50_000))
        throttle.reset()
        assertTrue(throttle.shouldEmit("a", 50_000))
    }

    @Test
    fun `composite keys ignore fields left out of them`() {
        // The network monitor keys on level, not dBm, so a dBm-only change must not emit.
        val throttle = Throttle(0)
        assertTrue(throttle.shouldEmit(listOf(0, "Airtel", "4G", false, 3), 0))
        assertFalse(throttle.shouldEmit(listOf(0, "Airtel", "4G", false, 3), 60_000))
        assertTrue(throttle.shouldEmit(listOf(0, "Airtel", "4G", false, 2), 120_000))
    }
}
