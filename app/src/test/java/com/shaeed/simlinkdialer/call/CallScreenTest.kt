package com.shaeed.simlinkdialer.call

import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallScreenTest {

    private fun call(
        id: Int,
        state: String,
        number: String = "+911234567890",
        direction: String = Protocol.DIRECTION_IN,
    ) = CallSnapshot(callId = id, number = number, state = state, direction = direction)

    @Test
    fun `no calls means no screen`() {
        assertNull(CallScreen.screen(emptyList()))
        assertNull(CallScreen.primary(emptyList()))
    }

    @Test
    fun `a ringing call offers answer and decline`() {
        val screen = CallScreen.screen(listOf(call(1, Protocol.State.RINGING)))!!
        assertEquals(1, screen.callId)
        assertEquals("Incoming call", screen.status)
        assertEquals(listOf(CallScreen.Action.ANSWER, CallScreen.Action.DECLINE), screen.actions)
        assertTrue(screen.ringing)
    }

    @Test
    fun `a connected call offers only hang up`() {
        val screen = CallScreen.screen(listOf(call(1, Protocol.State.CONNECTED)))!!
        assertEquals(listOf(CallScreen.Action.HANG_UP), screen.actions)
        assertEquals("In call", screen.status)
        assertFalse(screen.ringing)
    }

    @Test
    fun `a ringing call outranks one already connected`() {
        val calls = listOf(call(1, Protocol.State.CONNECTED), call(2, Protocol.State.RINGING))
        val screen = CallScreen.screen(calls)!!
        assertEquals(2, screen.callId)
        assertEquals("and 1 other call", screen.alsoLine)
    }

    @Test
    fun `an answered second call outranks the one it put on hold`() {
        // The held call keeps its place in the registry, so taking the first live call would put
        // Hang up on the call nobody is speaking on.
        val calls = listOf(call(1, Protocol.State.HOLDING), call(2, Protocol.State.CONNECTED))
        val screen = CallScreen.screen(calls)!!
        assertEquals(2, screen.callId)
        assertEquals(listOf(CallScreen.Action.HANG_UP), screen.actions)
        assertEquals("and 1 other call", screen.alsoLine)
    }

    @Test
    fun `the screen and a server hangup pick the same call`() {
        val calls = listOf(
            call(1, Protocol.State.HOLDING),
            call(2, Protocol.State.CALLING),
            call(3, Protocol.State.CONNECTED),
        )
        assertEquals(
            CallTargets.select(Protocol.Cmd.HANGUP, calls),
            CallScreen.screen(calls)!!.callId,
        )
    }

    @Test
    fun `terminal calls never reach the screen`() {
        // Telecom can leave a disconnected call in the list for a moment; resurrecting it would
        // put an Answer button on a call that has gone.
        Protocol.State.TERMINAL.forEach { terminal ->
            assertNull("$terminal", CallScreen.screen(listOf(call(1, terminal))))
        }
    }

    @Test
    fun `a terminal call is not counted as another call`() {
        val calls = listOf(call(1, Protocol.State.CONNECTED), call(2, Protocol.State.DISCONNECTED))
        assertNull(CallScreen.screen(calls)!!.alsoLine)
    }

    @Test
    fun `a blank caller is named rather than left empty`() {
        assertEquals(
            "Unknown caller",
            CallScreen.screen(listOf(call(1, Protocol.State.RINGING, number = "")))!!.number,
        )
    }

    @Test
    fun `the number is shown whole, unlike the log`() {
        // The log redacts because it is copied into bug reports. This is the screen of the phone
        // being called, held by the person it is ringing for.
        assertEquals(
            "+911234567890",
            CallScreen.screen(listOf(call(1, Protocol.State.RINGING)))!!.number,
        )
    }

    @Test
    fun `an unchanged screen is not reposted`() {
        val calls = listOf(call(1, Protocol.State.CONNECTED))
        assertTrue(CallScreen.sameNotification(CallScreen.screen(calls), CallScreen.screen(calls)))
        assertFalse(
            CallScreen.sameNotification(
                CallScreen.screen(calls),
                CallScreen.screen(listOf(call(1, Protocol.State.HOLDING))),
            ),
        )
    }

    @Test
    fun `several other calls are pluralised`() {
        val calls = listOf(
            call(1, Protocol.State.RINGING),
            call(2, Protocol.State.CONNECTED),
            call(3, Protocol.State.HOLDING),
        )
        assertEquals("and 2 other calls", CallScreen.screen(calls)!!.alsoLine)
    }

    @Test
    fun `an outgoing call that has not connected can still be hung up`() {
        val screen = CallScreen.screen(
            listOf(call(1, Protocol.State.DIALING, direction = Protocol.DIRECTION_OUT)),
        )!!
        assertEquals("Dialling", screen.status)
        assertEquals(listOf(CallScreen.Action.HANG_UP), screen.actions)
    }

    @Test
    fun `every action has a label and a distinct request code`() {
        val codes = CallScreen.Action.entries.map { CallActionReceiver.requestCode(7, it) }
        assertEquals(codes.size, codes.toSet().size)
        // A different call must never collide with this one, or an old notification's button
        // would act on the current call.
        val other = CallScreen.Action.entries.map { CallActionReceiver.requestCode(8, it) }
        assertTrue(codes.intersect(other.toSet()).isEmpty())
        CallScreen.Action.entries.forEach { assertTrue(CallScreen.label(it).isNotBlank()) }
    }
}
