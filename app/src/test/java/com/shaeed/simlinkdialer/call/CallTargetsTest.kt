package com.shaeed.simlinkdialer.call

import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The spec's `answer()` / `hangup()` carry no call_id, so this fallback is what makes a
 * spec-conformant server able to drive a call at all.
 */
class CallTargetsTest {

    @Test
    fun `answer targets the ringing call even when another is connected`() {
        val calls = listOf(
            call(1, Protocol.State.CONNECTED),
            call(2, Protocol.State.RINGING),
        )
        assertEquals(2, CallTargets.select(Protocol.Cmd.ANSWER, calls))
        assertEquals(2, CallTargets.select(Protocol.Cmd.REJECT, calls))
    }

    @Test
    fun `hangup prefers the connected call`() {
        val calls = listOf(
            call(1, Protocol.State.RINGING),
            call(2, Protocol.State.CONNECTED),
        )
        assertEquals(2, CallTargets.select(Protocol.Cmd.HANGUP, calls))
    }

    @Test
    fun `hangup falls through the priority list`() {
        assertEquals(
            1,
            CallTargets.select(Protocol.Cmd.HANGUP, listOf(call(1, Protocol.State.HOLDING))),
        )
        assertEquals(
            4,
            CallTargets.select(Protocol.Cmd.HANGUP, listOf(call(4, Protocol.State.CALLING))),
        )
    }

    @Test
    fun `dtmf only targets a connected call`() {
        assertNull(CallTargets.select(Protocol.Cmd.DTMF, listOf(call(1, Protocol.State.RINGING))))
        assertEquals(
            1,
            CallTargets.select(Protocol.Cmd.DTMF, listOf(call(1, Protocol.State.CONNECTED))),
        )
    }

    @Test
    fun `terminal calls are never targeted`() {
        val calls = listOf(
            call(1, Protocol.State.DISCONNECTED),
            call(2, Protocol.State.BUSY),
            call(3, Protocol.State.FAILED),
        )
        assertNull(CallTargets.select(Protocol.Cmd.HANGUP, calls))
    }

    @Test
    fun `hold targets the connected call and resume the held one`() {
        val calls = listOf(
            call(1, Protocol.State.HOLDING),
            call(2, Protocol.State.CONNECTED),
        )
        assertEquals(2, CallTargets.select(Protocol.Cmd.HOLD, calls))
        assertEquals(1, CallTargets.select(Protocol.Cmd.RESUME, calls))
    }

    @Test
    fun `hold and resume do not fall back to each other`() {
        assertNull(CallTargets.select(Protocol.Cmd.HOLD, listOf(call(1, Protocol.State.HOLDING))))
        assertNull(CallTargets.select(Protocol.Cmd.RESUME, listOf(call(1, Protocol.State.CONNECTED))))
    }

    @Test
    fun `no calls and unknown commands select nothing`() {
        assertNull(CallTargets.select(Protocol.Cmd.ANSWER, emptyList()))
        assertNull(CallTargets.select(Protocol.Cmd.SIM_INFO, listOf(call(1, Protocol.State.CONNECTED))))
    }

    private fun call(id: Int, state: String) = CallSnapshot(
        callId = id,
        number = "+911",
        state = state,
        direction = Protocol.DIRECTION_IN,
    )
}
