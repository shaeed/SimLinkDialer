package com.shaeed.simlinkdialer.call

import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.Protocol

/**
 * What the handset's own call surfaces show, and what the person at the handset may do.
 *
 * **This is the one place in the app where control leaves Asterisk**, and it is deliberately
 * narrow. The dashboard's call list stays read-only — a second controller muting or re-routing
 * is how the server ends up believing a route it no longer holds — but a phone that cannot
 * answer a ringing call or hang one up is not a dialer, and Android will not grant the role to
 * one. So: **answer, decline and hang up, and nothing else.** Mute and audio route
 * in particular stay with the server, because the route *is* the audio bridge (PROTOCOL.md §8).
 *
 * Every action carries an explicit `callId`. Never the protocol's "pick a target by priority"
 * path, which exists for a server that cannot see the handset — here the person is looking at
 * the call they mean.
 *
 * Numbers are **not** redacted here, unlike the log. The log is a buffer that gets copied into
 * bug reports; this is the screen of the phone the call is ringing on, held by the person it is
 * ringing for.
 */
object CallScreen {

    /**
     * The call the notification and the call screen are about.
     *
     * A ringing call outranks one already up: it is the one with a decision to make, and on a
     * gateway taking a second call it is also the one Asterisk is waiting on. After that the
     * order is [CallTargets.HANGUP_PRIORITY], **not** registry order: answer a second call and
     * the first goes to `HOLDING` while keeping its place in the list, so taking the first live
     * call would put Hang up on the held call rather than the one being spoken on.
     *
     * Terminal calls are ignored — Telecom can leave a disconnected call in the list for a moment, and resurrecting
     * it would put an Answer button on a call that has gone.
     */
    fun primary(calls: List<CallSnapshot>): CallSnapshot? {
        val live = calls.filterNot { it.state in Protocol.State.TERMINAL }
        live.firstOrNull { it.state == Protocol.State.RINGING }?.let { return it }
        for (state in CallTargets.HANGUP_PRIORITY) {
            live.firstOrNull { it.state == state }?.let { return it }
        }
        // A live call in a state no list names stays better than nothing.
        return live.firstOrNull()
    }

    /** Calls other than [primary], for the "and one more" line. Terminal ones are dropped. */
    fun others(calls: List<CallSnapshot>): List<CallSnapshot> {
        val primary = primary(calls) ?: return emptyList()
        return calls.filterNot { it.state in Protocol.State.TERMINAL }
            .filterNot { it.callId == primary.callId }
    }

    enum class Action { ANSWER, DECLINE, HANG_UP }

    /**
     * @param callId the call every button on the screen acts on.
     * @param actions in display order; empty while a call is dialing out and there is nothing
     *   useful to press but hang up.
     */
    data class Screen(
        val callId: Int,
        val number: String,
        val status: String,
        val actions: List<Action>,
        val ringing: Boolean,
        /** "and 1 other call", or null. */
        val alsoLine: String?,
    )

    fun screen(calls: List<CallSnapshot>): Screen? {
        val call = primary(calls) ?: return null
        val ringing = call.state == Protocol.State.RINGING
        val otherCount = others(calls).size
        return Screen(
            callId = call.callId,
            number = call.number.ifBlank { "Unknown caller" },
            status = status(call),
            actions = if (ringing) {
                listOf(Action.ANSWER, Action.DECLINE)
            } else {
                listOf(Action.HANG_UP)
            },
            ringing = ringing,
            alsoLine = when (otherCount) {
                0 -> null
                1 -> "and 1 other call"
                else -> "and $otherCount other calls"
            },
        )
    }

    private fun status(call: CallSnapshot): String = when (call.state) {
        Protocol.State.RINGING -> "Incoming call"
        Protocol.State.DIALING, Protocol.State.CALLING -> "Dialling"
        Protocol.State.CONNECTED -> "In call"
        Protocol.State.HOLDING -> "On hold"
        else -> call.state
    }

    fun label(action: Action): String = when (action) {
        Action.ANSWER -> "Answer"
        Action.DECLINE -> "Decline"
        Action.HANG_UP -> "Hang up"
    }

    /**
     * Whether the notification needs reposting. [com.shaeed.simlinkdialer.CallControlService]
     * publishes on `onDetailsChanged` too, which fires repeatedly while a call connects; without
     * this the notification would be rebuilt several times a second and flicker.
     */
    fun sameNotification(a: Screen?, b: Screen?): Boolean = a == b
}
