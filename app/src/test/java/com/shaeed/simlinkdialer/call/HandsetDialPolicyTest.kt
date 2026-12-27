package com.shaeed.simlinkdialer.call

import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsetDialPolicyTest {

    private fun refusal(
        number: String = "+911234567890",
        emergency: Boolean = false,
        hasCallPhone: Boolean = true,
        handsetCallInProgress: Boolean = false,
        gatewayCalls: Int = 0,
        needsExplicitSim: Boolean = false,
    ) = HandsetDialPolicy.refusal(
        number, emergency, hasCallPhone, handsetCallInProgress, gatewayCalls, needsExplicitSim,
    )

    private fun out(id: Int) = CallSnapshot(id, "+911234567890", Protocol.State.DIALING, Protocol.DIRECTION_OUT)
    private fun incoming(id: Int) = CallSnapshot(id, "+911234567890", Protocol.State.CONNECTED, Protocol.DIRECTION_IN)

    @Test
    fun `an ordinary dial on an idle handset is allowed`() {
        assertNull(refusal())
    }

    @Test
    fun `a blank number is refused even as an emergency`() {
        // Nothing to dial is nothing to dial.
        assertEquals("No number to dial", refusal(number = "  ", emergency = true))
    }

    @Test
    fun `each guard refuses an ordinary dial`() {
        assertTrue(refusal(hasCallPhone = false)!!.contains("CALL_PHONE"))
        assertTrue(refusal(handsetCallInProgress = true)!!.contains("already in progress"))
        assertTrue(refusal(gatewayCalls = 1)!!.contains("already up"))
        assertTrue(refusal(needsExplicitSim = true)!!.contains("default SIM"))
    }

    @Test
    fun `an emergency number skips every guard`() {
        // The app holds the dialer role: its own hygiene must not block a call for help.
        assertNull(
            refusal(
                number = "112",
                emergency = true,
                hasCallPhone = false,
                handsetCallInProgress = true,
                gatewayCalls = 2,
                needsExplicitSim = true,
            ),
        )
    }

    @Test
    fun `the new outgoing call is the one not already present`() {
        // The emergency path places a call while Asterisk's is up; picking the first outgoing
        // call would point End call at the server's call.
        assertEquals(7, HandsetDialPolicy.newOutgoingCallId(listOf(out(3), out(7)), setOf(3)))
    }

    @Test
    fun `no new call yet means no id`() {
        assertNull(HandsetDialPolicy.newOutgoingCallId(listOf(out(3)), setOf(3)))
        assertNull(HandsetDialPolicy.newOutgoingCallId(emptyList(), emptySet()))
    }

    @Test
    fun `an incoming call is never mistaken for the dial`() {
        assertNull(HandsetDialPolicy.newOutgoingCallId(listOf(incoming(9)), emptySet()))
    }

    @Test
    fun `with an empty registry the first outgoing call wins`() {
        assertEquals(1, HandsetDialPolicy.newOutgoingCallId(listOf(out(1)), emptySet()))
    }
}
