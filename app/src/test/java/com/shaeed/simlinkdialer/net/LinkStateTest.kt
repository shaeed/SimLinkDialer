package com.shaeed.simlinkdialer.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkStateTest {

    /** The countdown stays out of the notification: it is not redrawn every second. */
    @Test
    fun `retry text carries no countdown`() {
        val text = LinkState.notificationText(LinkState.Retrying(2, retryAtUptimeMs = 60_000))
        assertTrue(!text.contains("60"))
        assertTrue(!text.contains("s "))
    }

    /** DEVICE_TEST_PLAN P1-UI-06 asserts this exact wording. */
    @Test
    fun `connected text names the server`() {
        assertEquals(
            "Connected to ws://192.168.1.50:8080/ws",
            LinkState.notificationText(LinkState.Connected("ws://192.168.1.50:8080/ws")),
        )
    }

    @Test
    fun `a drop no longer reads as connected`() {
        val text = LinkState.notificationText(LinkState.Retrying(attempt = 3, retryAtUptimeMs = 8_000))
        assertTrue(text.contains("retrying"))
        assertTrue(text.contains("3"))
        assertTrue(!text.contains("Connected"))
    }

    @Test
    fun `auth rejection and bad config are distinguishable`() {
        assertTrue(LinkState.notificationText(LinkState.AuthRejected(retryAtUptimeMs = 0)).contains("token"))
        assertEquals(
            "Not configured: Missing host",
            LinkState.notificationText(LinkState.InvalidConfig("Missing host")),
        )
    }

    @Test
    fun `every state has text`() {
        val states = listOf(
            LinkState.Idle,
            LinkState.Connecting("ws://h/ws"),
            LinkState.Connected("ws://h/ws"),
            LinkState.Retrying(1, 1_000),
            LinkState.AuthRejected(1_000),
            LinkState.InvalidConfig("x"),
        )
        states.forEach { assertTrue(LinkState.notificationText(it).isNotBlank()) }
    }
}
