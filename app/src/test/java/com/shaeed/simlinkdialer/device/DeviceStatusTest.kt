package com.shaeed.simlinkdialer.device

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parsers read the very payloads the protocol sends, so these tests double as a check that
 * the dashboard and the wire cannot drift apart silently.
 */
class DeviceStatusTest {

    private fun networkPayload(): JSONObject = JSONObject()
        .put("operator", "Airtel")
        .put("network_type", "LTE")
        .put("signal_dbm", -91)
        .put("signal_level", 3)
        .put("roaming", false)
        .put("sim", 0)

    @Test
    fun `a network payload becomes a sim status`() {
        val status = SimStatus.from(networkPayload(), "SIM 1")!!
        assertEquals(0, status.slot)
        assertEquals("SIM 1", status.label)
        assertEquals("Airtel", status.operator)
        assertEquals("LTE", status.networkType)
        assertEquals(-91, status.signalDbm)
        assertEquals(3, status.signalLevel)
    }

    @Test
    fun `an unknown dBm is null, not a sentinel on screen`() {
        val payload = networkPayload().put("signal_dbm", JSONObject.NULL)
        assertNull(SimStatus.from(payload, "")!!.signalDbm)
    }

    @Test
    fun `a payload with no slot is dropped rather than shown under slot zero`() {
        // snapshot(null) answers the `network` command for the default subscription and can carry
        // a null sim. Filing that under slot 0 would invent a SIM that may not be there.
        assertNull(SimStatus.from(networkPayload().put("sim", JSONObject.NULL), ""))
    }

    @Test
    fun `an audio payload becomes an audio status`() {
        val payload = JSONObject()
            .put("route", AudioRoutes.WIRED_HEADSET)
            .put("muted", true)
            .put("available_routes", JSONArray(listOf(AudioRoutes.EARPIECE, AudioRoutes.WIRED_HEADSET)))
        val status = AudioStatus.from(payload)
        assertEquals(AudioRoutes.WIRED_HEADSET, status.route)
        assertTrue(status.muted)
        assertEquals(listOf(AudioRoutes.EARPIECE, AudioRoutes.WIRED_HEADSET), status.availableRoutes)
    }

    @Test
    fun `an audio payload with no routes parses to an empty list`() {
        val status = AudioStatus.from(JSONObject().put("route", "unknown").put("muted", false))
        assertEquals(emptyList<String>(), status.availableRoutes)
    }

    @Test
    fun `value equality is the point of these types`() {
        // A StateFlow of JSONObject would emit on every identical reading and recompose the
        // dashboard several times a second while the signal wobbles within one bar.
        assertEquals(SimStatus.from(networkPayload(), "a"), SimStatus.from(networkPayload(), "a"))
        assertEquals(BatteryStatus(80, false), BatteryStatus(80, false))
    }
}
