package com.shaeed.simlinkdialer.call

import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.Protocol

/**
 * Picks which call a command applies to when the server omits `call_id` (PROTOCOL.md §2).
 *
 * The spec's `answer()` / `hangup()` take no arguments, so this fallback is load-bearing, not a
 * convenience.
 */
object CallTargets {

    /**
     * Which call a hang-up means when several are up. Shared with [CallScreen], so the handset's
     * Hang up button and a server `hangup` with no `call_id` cannot come to disagree.
     */
    val HANGUP_PRIORITY: List<String> = listOf(
        Protocol.State.CONNECTED,
        Protocol.State.CALLING,
        Protocol.State.DIALING,
        Protocol.State.HOLDING,
        Protocol.State.RINGING,
    )

    /** Target priority per command; first state present in the registry wins. */
    private val PRIORITY: Map<String, List<String>> = mapOf(
        Protocol.Cmd.ANSWER to listOf(Protocol.State.RINGING),
        Protocol.Cmd.REJECT to listOf(Protocol.State.RINGING),
        Protocol.Cmd.HANGUP to HANGUP_PRIORITY,
        Protocol.Cmd.DTMF to listOf(Protocol.State.CONNECTED),
        Protocol.Cmd.HOLD to listOf(Protocol.State.CONNECTED),
        Protocol.Cmd.RESUME to listOf(Protocol.State.HOLDING),
    )

    /**
     * @return the id of the call [cmd] should act on, or null when nothing qualifies (the caller
     *   then replies `no_call`). Terminal calls are never targeted.
     */
    fun select(cmd: String, calls: List<CallSnapshot>): Int? {
        val wanted = PRIORITY[cmd] ?: return null
        val live = calls.filterNot { it.state in Protocol.State.TERMINAL }
        for (state in wanted) {
            live.firstOrNull { it.state == state }?.let { return it.callId }
        }
        return null
    }
}
