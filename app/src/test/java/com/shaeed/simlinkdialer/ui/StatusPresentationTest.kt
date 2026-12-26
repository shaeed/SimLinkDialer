package com.shaeed.simlinkdialer.ui

import com.shaeed.simlinkdialer.LogBuffer
import com.shaeed.simlinkdialer.device.AudioRoutes
import com.shaeed.simlinkdialer.device.AudioStatus
import com.shaeed.simlinkdialer.device.BatteryStatus
import com.shaeed.simlinkdialer.device.SimStatus
import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusPresentationTest {

    private fun call(
        id: Int = 1,
        state: String = Protocol.State.CONNECTED,
        number: String = "+919812345210",
        direction: String = "incoming",
        sim: Int? = null,
        cause: String? = null,
    ) = CallSnapshot(
        callId = id,
        number = number,
        state = state,
        direction = direction,
        simSlot = sim,
        disconnectCause = cause,
    )

    private fun audio(route: String, muted: Boolean = false) =
        AudioStatus(route, muted, listOf(AudioRoutes.EARPIECE, AudioRoutes.SPEAKER))

    // ---- the audio alert -------------------------------------------------------------------

    @Test
    fun `earpiece on a connected call is an error`() {
        val alert = StatusPresentation.audioAlert(listOf(call()), audio(AudioRoutes.EARPIECE))
        assertEquals(Severity.ERROR, alert?.severity)
        assertTrue(alert!!.detail!!.contains("Asterisk cannot hear"))
    }

    @Test
    fun `a headset route raises nothing`() {
        assertNull(
            StatusPresentation.audioAlert(listOf(call()), audio(AudioRoutes.WIRED_HEADSET)),
        )
        assertNull(StatusPresentation.audioAlert(listOf(call()), audio(AudioRoutes.BLUETOOTH)))
    }

    @Test
    fun `speaker is a warning, not an error`() {
        val alert = StatusPresentation.audioAlert(listOf(call()), audio(AudioRoutes.SPEAKER))
        assertEquals(Severity.WARN, alert?.severity)
    }

    @Test
    fun `mute outranks the speaker warning`() {
        val alert =
            StatusPresentation.audioAlert(listOf(call()), audio(AudioRoutes.SPEAKER, muted = true))
        assertEquals("Call is muted", alert?.title)
    }

    @Test
    fun `earpiece outranks mute, because it is the worse failure`() {
        val alert =
            StatusPresentation.audioAlert(listOf(call()), audio(AudioRoutes.EARPIECE, muted = true))
        assertEquals("Audio is on the earpiece", alert?.title)
    }

    @Test
    fun `a ringing call is not alerted on`() {
        // The route only matters once there is audio to carry; Telecom moves it at connect time
        // anyway, which is why PROTOCOL.md tells the server to set it after CONNECTED.
        val ringing = call(state = Protocol.State.RINGING)
        assertNull(StatusPresentation.audioAlert(listOf(ringing), audio(AudioRoutes.EARPIECE)))
    }

    @Test
    fun `no call or no audio state means no alert`() {
        assertNull(StatusPresentation.audioAlert(emptyList(), audio(AudioRoutes.EARPIECE)))
        assertNull(StatusPresentation.audioAlert(listOf(call()), null))
    }

    @Test
    fun `one connected call among several is enough`() {
        val calls = listOf(
            call(id = 1, state = Protocol.State.DISCONNECTED),
            call(id = 2, state = Protocol.State.CONNECTED),
        )
        assertEquals(
            Severity.ERROR,
            StatusPresentation.audioAlert(calls, audio(AudioRoutes.EARPIECE))?.severity,
        )
    }

    // ---- call rows -------------------------------------------------------------------------

    @Test
    fun `a call row redacts the number`() {
        val row = StatusPresentation.callRows(listOf(call(sim = 1))).single()
        assertEquals("CONNECTED · ***210", row.title)
        assertTrue(row.detail.contains("SIM 1"))
        assertTrue(row.detail.contains("call 1"))
        assertFalse(row.title.contains("9812345"))
    }

    @Test
    fun `a failed call reads as a warning and keeps its cause`() {
        val row = StatusPresentation.callRows(
            listOf(call(state = Protocol.State.BUSY, cause = "BUSY")),
        ).single()
        assertEquals(Severity.WARN, row.severity)
        assertTrue(row.detail.contains("BUSY"))
    }

    @Test
    fun `calls summary counts`() {
        assertEquals("No calls", StatusPresentation.callsSummary(emptyList()))
        assertEquals("1 call", StatusPresentation.callsSummary(listOf(call())))
        assertEquals(
            "2 calls",
            StatusPresentation.callsSummary(listOf(call(id = 1), call(id = 2))),
        )
    }

    // ---- device rows -----------------------------------------------------------------------

    private fun sim(slot: Int = 0, operator: String = "Airtel", level: Int = 4, roaming: Boolean = false) =
        SimStatus(slot, "SIM ${slot + 1}", operator, "LTE", level, -85, roaming)

    @Test
    fun `a missing phone permission is said out loud, not shown as an empty panel`() {
        val rows = StatusPresentation.simRows(emptyList(), hasPhoneState = false, serviceRunning = true)
        assertTrue(rows.single().value.contains("permission"))
        assertEquals(Severity.WARN, rows.single().severity)
    }

    @Test
    fun `a stopped service explains itself rather than claiming no SIM`() {
        val rows = StatusPresentation.simRows(emptyList(), hasPhoneState = true, serviceRunning = false)
        assertTrue(rows.single().value.contains("Start the gateway"))
    }

    @Test
    fun `sim rows are ordered by slot and carry signal`() {
        val rows = StatusPresentation.simRows(
            listOf(sim(slot = 1), sim(slot = 0)),
            hasPhoneState = true,
            serviceRunning = true,
        )
        assertEquals(listOf(0, 1), rows.map { it.label.substringAfter("SIM ").first().digitToInt() })
        assertTrue(rows[0].value.contains("Airtel"))
        assertTrue(rows[0].value.contains("4/4"))
        assertTrue(rows[0].value.contains("-85 dBm"))
    }

    @Test
    fun `no service is an error and a weak signal a warning`() {
        assertEquals(
            Severity.ERROR,
            StatusPresentation.simRows(listOf(sim(operator = "")), true, true).single().severity,
        )
        assertEquals(
            Severity.WARN,
            StatusPresentation.simRows(listOf(sim(level = 1)), true, true).single().severity,
        )
    }

    @Test
    fun `roaming is called out`() {
        val row = StatusPresentation.simRows(listOf(sim(roaming = true)), true, true).single()
        assertTrue(row.value.contains("roaming"))
    }

    @Test
    fun `a flat unplugged battery is an error, charging never is`() {
        assertEquals(Severity.ERROR, StatusPresentation.batteryRow(BatteryStatus(9, false)).severity)
        assertEquals(Severity.WARN, StatusPresentation.batteryRow(BatteryStatus(25, false)).severity)
        assertEquals(Severity.OK, StatusPresentation.batteryRow(BatteryStatus(9, true)).severity)
        assertEquals("9% · charging", StatusPresentation.batteryRow(BatteryStatus(9, true)).value)
    }

    @Test
    fun `audio row says no call when nothing is bound`() {
        assertEquals("No call", StatusPresentation.audioRow(null).value)
        assertEquals("speaker · muted", StatusPresentation.audioRow(audio(AudioRoutes.SPEAKER, true)).value)
    }

    // ---- the log ---------------------------------------------------------------------------

    private var nextId = 1L
    private fun line(text: String, raw: String? = null) = LogBuffer.Line(nextId++, text, raw)

    @Test
    fun `a frame is classified by its prefix, not by its contents`() {
        // The whole point: an inbound SMS reading "PAYMENT FAILED" is somebody's message, not a
        // gateway problem, and under Problems it would be noise that hides the real errors.
        val sms = line("[00:00:01] RECV: event=sms PAYMENT FAILED")
        assertTrue(StatusPresentation.isFrame(sms.text))
        assertFalse(StatusPresentation.isProblem(sms.text))
    }

    @Test
    fun `real failures are problems`() {
        // The exact strings the app logs, not invented ones: an earlier all-caps marker list let
        // "Default dialer role NOT granted" and "HANDSET DIAL produced no call" through, which
        // are two of the failures someone opens this filter to find.
        listOf(
            "[00:00:01] WS ERROR (HTTP 401): Expected HTTP 101",
            "[00:00:01] AUTH REJECTED — check the token",
            "[00:00:01] PERMISSION DENIED: SEND_SMS",
            "[00:00:01] RECONNECTING in 60s (attempt 4)",
            "[00:00:01] Default dialer role NOT granted — call control will not work",
            "[00:00:01] HANDSET DIAL produced no call",
            "[00:00:01] NOT STARTED — fix the highlighted field first",
            "[00:00:01] NOT CONNECTING — Missing host",
            "[00:00:01] UNKNOWN COMMAND: teleport",
            "[00:00:01] IGNORED frame (not an object)",
            "[00:00:01] NETWORK MONITOR: READ_PHONE_STATE not granted",
            "[00:00:01] DIAL REJECTED: multi-SIM with no default voice SIM",
            "[00:00:01] SMS FAILED: no service",
            "[00:00:01] Dialer role unavailable on this device",
            "[00:00:01] WS CLOSED (1006 )",
            "[00:00:01] HANDSET CALL could not be ended — Telecom refused",
        ).forEach { assertTrue(it, StatusPresentation.isProblem(it)) }
    }

    @Test
    fun `routine lines are not problems`() {
        listOf(
            "[00:00:01] Starting gateway service → ws://host:8080/ws",
            "[00:00:01] CONNECTING to ws://host:8080/ws",
            "[00:00:01] CONNECTED (HTTP 101)",
            "[00:00:01] Default dialer role granted",
            "[00:00:01] Raw frames OFF",
            "[00:00:01] Stop requested — the gateway will not come back on its own",
            "[00:00:01] Permission request dismissed — nothing changed",
            "[00:00:01] HANDSET CALL ENDED (call_id=1)",
            "[00:00:01] Log copied (12 lines, redacted)",
        ).forEach { assertFalse(it, StatusPresentation.isProblem(it)) }
    }

    @Test
    fun `dropped frames stay under Frames`() {
        val dropped = line("[00:00:01] EVENT DROPPED (link down): network")
        assertTrue(StatusPresentation.isFrame(dropped.text))
        assertFalse(StatusPresentation.isProblem(dropped.text))
    }

    @Test
    fun `filtering keeps only the matching lines`() {
        val lines = listOf(
            line("[00:00:01] SENT: event=connected"),
            line("[00:00:02] AUTH REJECTED — check the token"),
            line("[00:00:03] Starting gateway service"),
        )
        assertEquals(3, StatusPresentation.filter(lines, StatusPresentation.LogFilter.ALL).size)
        assertEquals(1, StatusPresentation.filter(lines, StatusPresentation.LogFilter.FRAMES).size)
        assertEquals(
            listOf("[00:00:02] AUTH REJECTED — check the token"),
            StatusPresentation.filter(lines, StatusPresentation.LogFilter.PROBLEMS).map { it.text },
        )
    }

    @Test
    fun `export is always the summary, never the raw frame`() {
        // Lines captured while the raw switch was on must not leak into a log pasted elsewhere.
        val lines = listOf(
            line("[00:00:01] SENT: event=sms (+3 hidden)", raw = """[00:00:01] SENT: {"number":"+919812345210"}"""),
        )
        val exported = StatusPresentation.exportText(lines)
        assertEquals("[00:00:01] SENT: event=sms (+3 hidden)", exported)
        assertFalse(exported.contains("9812345210"))
    }
}
