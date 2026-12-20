package com.shaeed.simlinkdialer.protocol

import android.telecom.Call
import android.telecom.DisconnectCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Framework state constants are compile-time ints, so this runs on the JVM without Robolectric. */
class CallStatesTest {

    @Test
    fun `outgoing call progresses from DIALING to CALLING to CONNECTED`() {
        assertEquals(Protocol.State.DIALING, CallStates.translate(Call.STATE_CONNECTING))
        assertEquals(Protocol.State.CALLING, CallStates.translate(Call.STATE_DIALING))
        assertEquals(Protocol.State.CONNECTED, CallStates.translate(Call.STATE_ACTIVE))
    }

    @Test
    fun `incoming call is RINGING`() {
        assertEquals(Protocol.State.RINGING, CallStates.translate(Call.STATE_RINGING))
    }

    @Test
    fun `terminal state is resolved from the disconnect cause`() {
        assertEquals(
            Protocol.State.BUSY,
            CallStates.translate(Call.STATE_DISCONNECTED, DisconnectCause.BUSY),
        )
        assertEquals(
            Protocol.State.FAILED,
            CallStates.translate(Call.STATE_DISCONNECTED, DisconnectCause.ERROR),
        )
        assertEquals(
            Protocol.State.DISCONNECTED,
            CallStates.translate(Call.STATE_DISCONNECTED, DisconnectCause.REMOTE),
        )
        assertEquals(
            Protocol.State.DISCONNECTED,
            CallStates.translate(Call.STATE_DISCONNECTED, null),
        )
    }

    @Test
    fun `disconnecting emits nothing`() {
        assertTrue(CallStates.isSilent(Call.STATE_DISCONNECTING))
        assertFalse(CallStates.isSilent(Call.STATE_ACTIVE))
    }

    @Test
    fun `phone account selection is flagged while reported as DIALING`() {
        assertEquals(
            Protocol.State.DIALING,
            CallStates.translate(Call.STATE_SELECT_PHONE_ACCOUNT),
        )
        assertTrue(CallStates.needsPhoneAccount(Call.STATE_SELECT_PHONE_ACCOUNT))
        assertFalse(CallStates.needsPhoneAccount(Call.STATE_DIALING))
    }

    @Test
    fun `cause names are exposed for the wire`() {
        assertEquals("REMOTE", CallStates.causeName(DisconnectCause.REMOTE))
        assertEquals("BUSY", CallStates.causeName(DisconnectCause.BUSY))
        assertEquals(null, CallStates.causeName(null))
    }
}
