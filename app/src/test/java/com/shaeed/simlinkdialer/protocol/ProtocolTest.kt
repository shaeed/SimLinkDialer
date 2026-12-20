package com.shaeed.simlinkdialer.protocol

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {

    @Test
    fun `parses a spec-shaped command with top-level arguments`() {
        val inbound = Protocol.parse("""{"id":105,"cmd":"dial","number":"+919876543210"}""")
        inbound as Protocol.Inbound.Command
        assertEquals(105, inbound.id)
        assertEquals("dial", inbound.cmd)
        assertEquals("+919876543210", inbound.args.optString("number"))
    }

    @Test
    fun `a command without an id parses and owes no reply`() {
        val inbound = Protocol.parse("""{"cmd":"hangup"}""") as Protocol.Inbound.Command
        assertNull(inbound.id)
        assertNull(Protocol.okReply(inbound.id))
        assertNull(Protocol.errorReply(inbound.id, Protocol.Error.NO_CALL))
    }

    @Test
    fun `malformed and non-command frames are ignored`() {
        assertTrue(Protocol.parse("not json") is Protocol.Inbound.Ignored)
        assertTrue(Protocol.parse("""{"event":"heartbeat"}""") is Protocol.Inbound.Ignored)
    }

    @Test
    fun `ok reply carries result fields at the top level`() {
        val reply = Protocol.okReply(106, Protocol.callsField(listOf(snapshot(7, Protocol.State.CONNECTED))))!!
        assertEquals(106, reply.getInt("id"))
        assertEquals("ok", reply.getString("status"))
        assertEquals(7, reply.getJSONArray("calls").getJSONObject(0).getInt("call_id"))
        // No nested envelope.
        assertTrue(!reply.has("data") && !reply.has("params"))
    }

    @Test
    fun `error reply carries a stable code`() {
        val reply = Protocol.errorReply(107, Protocol.Error.NO_CALL)!!
        assertEquals("error", reply.getString("status"))
        assertEquals("no_call", reply.getString("error"))
    }

    @Test
    fun `event timestamp is in unix seconds`() {
        val event = Protocol.event(Protocol.Event.HEARTBEAT, 1_766_200_000_123L)
        assertEquals(1_766_200_000L, event.getLong("timestamp"))
        assertEquals("heartbeat", event.getString("event"))
    }

    @Test
    fun `call json omits optional fields unless set`() {
        val plain = Protocol.callJson(snapshot(1, Protocol.State.RINGING))
        assertTrue(!plain.has("request_id") && !plain.has("needs_phone_account"))

        val dialed = Protocol.callJson(snapshot(1, Protocol.State.DIALING).copy(requestId = 105))
        assertEquals(105, dialed.getInt("request_id"))
    }

    @Test
    fun `dtmf accepts digits and the digit alias and rejects junk`() {
        assertEquals("123", Protocol.dtmfDigits(JSONObject().put("digits", "123")))
        assertEquals("5", Protocol.dtmfDigits(JSONObject().put("digit", "5")))
        assertEquals("A#", Protocol.dtmfDigits(JSONObject().put("digits", "a#")))
        assertNull(Protocol.dtmfDigits(JSONObject()))
        assertNull(Protocol.dtmfDigits(JSONObject().put("digits", "12x")))
    }

    @Test
    fun `call_id is null when absent so the router can pick a default target`() {
        assertNull(Protocol.callId(JSONObject().put("cmd", "hangup")))
        assertEquals(3, Protocol.callId(JSONObject().put("call_id", 3)))
    }

    @Test
    fun `sim slot is optional and must be a real slot`() {
        assertNull(Protocol.simSlot(JSONObject()))
        assertEquals(0, Protocol.simSlot(JSONObject().put("sim", 0)))
        assertEquals(1, Protocol.simSlot(JSONObject().put("sim", 1)))
        // A negative slot is meaningless; treat it as "unspecified" rather than an error.
        assertNull(Protocol.simSlot(JSONObject().put("sim", -1)))
    }

    @Test
    fun `sim slot is reported on call json when known`() {
        val json = Protocol.callJson(snapshot(1, Protocol.State.CONNECTED).copy(simSlot = 1))
        assertEquals(1, json.getInt("sim"))
        assertTrue(!Protocol.callJson(snapshot(1, Protocol.State.CONNECTED)).has("sim"))
    }

    @Test
    fun `limit is clamped into a serveable range`() {
        assertEquals(Protocol.DEFAULT_LIMIT, Protocol.limit(JSONObject()))
        assertEquals(5, Protocol.limit(JSONObject().put("limit", 5)))
        assertEquals(Protocol.MAX_LIMIT, Protocol.limit(JSONObject().put("limit", 10_000)))
        assertEquals(1, Protocol.limit(JSONObject().put("limit", 0)))
        assertEquals(1, Protocol.limit(JSONObject().put("limit", -3)))
    }

    @Test
    fun `bool args accept json booleans and their string spellings`() {
        assertEquals(true, Protocol.boolArg(JSONObject().put("enabled", true), "enabled"))
        assertEquals(false, Protocol.boolArg(JSONObject().put("enabled", false), "enabled"))
        assertEquals(true, Protocol.boolArg(JSONObject().put("enabled", "TRUE"), "enabled"))
        // Absent or unreadable means "the server did not say", not "false".
        assertNull(Protocol.boolArg(JSONObject(), "enabled"))
        assertNull(Protocol.boolArg(JSONObject().put("enabled", "yes"), "enabled"))
    }

    private fun snapshot(id: Int, state: String) =
        CallSnapshot(callId = id, number = "+911", state = state, direction = Protocol.DIRECTION_IN)
}
