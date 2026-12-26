package com.shaeed.simlinkdialer.ui

import com.shaeed.simlinkdialer.net.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Everything the dashboard decides. The composables themselves need a device. */
class GatewayPresentationTest {

    private fun card(
        state: LinkState,
        serviceRunning: Boolean = true,
        nowUptimeMs: Long = 0,
        dialerRole: Boolean = true,
    ) = GatewayPresentation.linkCard(state, serviceRunning, nowUptimeMs, dialerRole)

    // ---- the link card -----------------------------------------------------------------------

    @Test
    fun `a stopped service and one that never started both read as stopped`() {
        assertEquals("Stopped", card(LinkState.Idle, serviceRunning = false).title)
        assertEquals(Severity.NEUTRAL, card(LinkState.Idle, serviceRunning = false).severity)
    }

    @Test
    fun `a running service that has not connected is not called stopped`() {
        assertEquals("Idle", card(LinkState.Idle, serviceRunning = true).title)
    }

    @Test
    fun `connected names the server and reads as healthy`() {
        val connected = card(LinkState.Connected("ws://10.0.0.2/ws"))
        assertEquals("Connected", connected.title)
        assertEquals("ws://10.0.0.2/ws", connected.detail)
        assertEquals(Severity.OK, connected.severity)
    }

    /**
     * The failure this whole card exists for: without the dialer role Telecom never binds, so the
     * gateway looks perfectly healthy right up until the first call is lost.
     */
    @Test
    fun `connected without the dialer role does not look healthy`() {
        val connected = card(LinkState.Connected("ws://10.0.0.2/ws"), dialerRole = false)
        assertEquals(Severity.WARN, connected.severity)
        assertTrue(connected.title.contains("call control will not work"))
    }

    @Test
    fun `retrying counts down to the next attempt`() {
        val retrying = card(LinkState.Retrying(3, retryAtUptimeMs = 8_000), nowUptimeMs = 2_000)
        assertEquals(Severity.ERROR, retrying.severity)
        assertTrue(retrying.detail!!.contains("Attempt 3"))
        assertTrue(retrying.detail!!.contains("next try in 6s"))
    }

    @Test
    fun `auth rejection says so and still counts down`() {
        val rejected = card(LinkState.AuthRejected(retryAtUptimeMs = 60_000), nowUptimeMs = 0)
        assertEquals("Auth rejected", rejected.title)
        assertTrue(rejected.detail!!.contains("60s"))
    }

    @Test
    fun `bad config says nothing is being retried`() {
        val invalid = card(LinkState.InvalidConfig("Missing host"))
        assertEquals(Severity.ERROR, invalid.severity)
        assertTrue(invalid.detail!!.contains("Missing host"))
        assertTrue(invalid.detail!!.contains("nothing is being retried"))
    }

    // ---- the countdown -----------------------------------------------------------------------

    @Test
    fun `seconds round up, so the last one is not shown as zero`() {
        assertEquals(1L, GatewayPresentation.retrySeconds(nowUptimeMs = 0, retryAtUptimeMs = 1))
        assertEquals(1L, GatewayPresentation.retrySeconds(nowUptimeMs = 0, retryAtUptimeMs = 1_000))
        assertEquals(2L, GatewayPresentation.retrySeconds(nowUptimeMs = 0, retryAtUptimeMs = 1_001))
    }

    @Test
    fun `an overdue deadline clamps at zero rather than going negative`() {
        assertEquals(0L, GatewayPresentation.retrySeconds(nowUptimeMs = 5_000, retryAtUptimeMs = 1_000))
        val overdue = card(LinkState.Retrying(9, retryAtUptimeMs = 1_000), nowUptimeMs = 9_000)
        assertTrue(overdue.detail!!.contains("retrying now"))
        assertFalse(overdue.detail!!.contains("-"))
    }

    @Test
    fun `only the states with a deadline are worth ticking`() {
        assertTrue(GatewayPresentation.hasCountdown(LinkState.Retrying(1, 0)))
        assertTrue(GatewayPresentation.hasCountdown(LinkState.AuthRejected(0)))
        assertFalse(GatewayPresentation.hasCountdown(LinkState.Connected("ws://h/ws")))
        assertFalse(GatewayPresentation.hasCountdown(LinkState.Idle))
        assertFalse(GatewayPresentation.hasCountdown(LinkState.InvalidConfig("x")))
    }

    // ---- the checklist -----------------------------------------------------------------------

    private val allGood = Prerequisites(
        dialerRole = true,
        dozeExempt = true,
        missingPermissions = emptyList(),
    )

    @Test
    fun `everything granted leaves no fix to offer`() {
        val rows = GatewayPresentation.checklist(allGood)
        assertTrue(rows.all { it.ok })
        assertTrue(rows.all { it.fix == null })
        assertTrue(GatewayPresentation.setupComplete(rows))
        assertEquals("Setup complete", GatewayPresentation.setupSummary(rows))
    }

    @Test
    fun `each gap offers its own fix`() {
        val rows = GatewayPresentation.checklist(
            allGood.copy(
                dialerRole = false,
                dozeExempt = false,
                missingPermissions = listOf("SEND_SMS"),
            ),
        )
        assertEquals(
            listOf(FixAction.DIALER_ROLE, FixAction.DOZE, FixAction.PERMISSIONS),
            rows.map { it.fix },
        )
        assertFalse(GatewayPresentation.setupComplete(rows))
        assertEquals("Setup — 0 of 3 ready", GatewayPresentation.setupSummary(rows))
    }

    @Test
    fun `a blocked permission sends you to app settings instead`() {
        val rows = GatewayPresentation.checklist(
            allGood.copy(missingPermissions = listOf("READ_SMS"), permissionsBlocked = true),
        )
        assertEquals(FixAction.APP_SETTINGS, rows.last().fix)
        assertTrue(rows.last().status.contains("READ_SMS"))
    }

    @Test
    fun `the summary counts what is ready`() {
        val rows = GatewayPresentation.checklist(allGood.copy(dozeExempt = false))
        assertEquals("Setup — 2 of 3 ready", GatewayPresentation.setupSummary(rows))
    }

    @Test
    fun `a missing dialer role is described as what it costs`() {
        val row = GatewayPresentation.checklist(allGood.copy(dialerRole = false)).first()
        assertTrue(row.status.contains("call control"))
        assertNull(GatewayPresentation.checklist(allGood).first().fix)
    }

    // ---- the buttons -------------------------------------------------------------------------

    @Test
    fun `a stopped gateway offers Start and nothing to stop`() {
        val action = GatewayPresentation.primaryAction(LinkState.Idle, serviceRunning = false, settingsChanged = false)
        assertEquals("Start gateway", action.label)
        assertFalse(action.stopEnabled)
    }

    @Test
    fun `a live link offers Reconnect`() {
        val action = GatewayPresentation.primaryAction(
            LinkState.Connected("ws://h/ws"),
            serviceRunning = true,
            settingsChanged = false,
        )
        assertEquals("Reconnect", action.label)
        assertTrue(action.stopEnabled)
    }

    @Test
    fun `a backing-off link offers Retry now, rather than waiting out the backoff`() {
        assertEquals(
            "Retry now",
            GatewayPresentation.primaryAction(
                LinkState.Retrying(4, 60_000),
                serviceRunning = true,
                settingsChanged = false,
            ).label,
        )
        assertEquals(
            "Retry now",
            GatewayPresentation.primaryAction(
                LinkState.AuthRejected(60_000),
                serviceRunning = true,
                settingsChanged = false,
            ).label,
        )
    }

    @Test
    fun `edited fields say that pressing the button applies them`() {
        val action = GatewayPresentation.primaryAction(
            LinkState.Connected("ws://h/ws"),
            serviceRunning = true,
            settingsChanged = true,
        )
        assertEquals("Apply & reconnect", action.label)
        assertTrue(action.stopEnabled)
    }

    @Test
    fun `bad config can still be stopped`() {
        val action = GatewayPresentation.primaryAction(
            LinkState.InvalidConfig("Missing host"),
            serviceRunning = true,
            settingsChanged = false,
        )
        assertEquals("Start gateway", action.label)
        assertTrue(action.stopEnabled)
    }
}
