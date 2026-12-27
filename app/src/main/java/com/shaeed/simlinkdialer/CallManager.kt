package com.shaeed.simlinkdialer

import android.os.Build
import android.os.SystemClock
import android.telecom.Call
import android.telecom.PhoneAccountHandle
import android.telecom.VideoProfile
import com.shaeed.simlinkdialer.call.CallTargets
import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.CallStates
import com.shaeed.simlinkdialer.protocol.Protocol

/** Outcome of a call-control command, mapped to a protocol error code by the router. */
enum class CallOpResult { OK, NO_CALL, NOT_ALLOWED }

/**
 * Registry of live Telecom calls and the single place that acts on them.
 *
 * Call ids are a monotonic counter assigned here — never `Call.hashCode()`, which is neither
 * stable across a call's lifetime nor guaranteed unique once calls are garbage collected.
 *
 * Every method is synchronized: Telecom callbacks arrive on the main thread while the WebSocket
 * `connected` snapshot is built on an OkHttp thread.
 */
object CallManager {

    private class Entry(
        val call: Call,
        val direction: String,
        var requestId: Int?,
        var lastState: String? = null,
        var terminalSent: Boolean = false,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<Int, Entry>()
    private var nextId = 1

    /**
     * Resolves a call's `PhoneAccountHandle` to a SIM slot. Injected by [GatewayService] because
     * the mapping needs a Context, and left null until then so snapshots simply omit `sim`.
     */
    @Volatile
    var simSlotResolver: ((PhoneAccountHandle?) -> Int?)? = null

    /** Request id of a `dial` that has not yet been matched to a Telecom call. */
    private var pendingDialRequestId: Int? = null
    private var pendingDialAtMillis = 0L

    /** Remembers which `dial` is in flight so its call's first event can carry `request_id`. */
    fun expectDialedCall(requestId: Int?) {
        synchronized(lock) {
            pendingDialRequestId = requestId
            pendingDialAtMillis = SystemClock.elapsedRealtime()
        }
    }

    /**
     * Claims the pending dial, if one is still fresh. A `dial` that never produces a call must not
     * leave its id behind for an unrelated outgoing call — one placed from the contacts app, say —
     * to inherit.
     */
    private fun takePendingDial(): Int? {
        val requestId = pendingDialRequestId ?: return null
        pendingDialRequestId = null
        val age = SystemClock.elapsedRealtime() - pendingDialAtMillis
        return if (age <= PENDING_DIAL_TTL_MS) requestId else null
    }

    /**
     * Assigns an id to a new call. Direction comes from the state at insertion: Telecom only
     * reports RINGING for inbound calls.
     *
     * @return the new call id.
     */
    fun registerCall(call: Call): Int = synchronized(lock) {
        existingId(call)?.let { return it }
        val incoming = stateOf(call) == Call.STATE_RINGING
        val id = nextId++
        entries[id] = Entry(
            call = call,
            direction = if (incoming) Protocol.DIRECTION_IN else Protocol.DIRECTION_OUT,
            // Only an outbound call can belong to a pending dial.
            requestId = if (incoming) null else takePendingDial(),
        )
        id
    }

    fun unregisterCall(call: Call) = synchronized(lock) {
        existingId(call)?.let { entries.remove(it) }
        Unit
    }

    fun idOf(call: Call): Int? = synchronized(lock) { existingId(call) }

    /** Marks the terminal event as sent; returns false if it already was (dedupe). */
    fun markTerminalSent(id: Int): Boolean = synchronized(lock) {
        val entry = entries[id] ?: return false
        if (entry.terminalSent) return false
        entry.terminalSent = true
        true
    }

    /** Consumes the one-shot `request_id` and suppresses repeats of an unchanged state. */
    fun consumeEventFields(id: Int, state: String): Pair<Int?, Boolean> = synchronized(lock) {
        val entry = entries[id] ?: return null to true
        val changed = entry.lastState != state
        entry.lastState = state
        val requestId = entry.requestId
        entry.requestId = null
        requestId to changed
    }

    fun snapshot(): List<CallSnapshot> = synchronized(lock) {
        entries.map { (id, entry) -> snapshotOf(id, entry) }
    }

    fun snapshotOf(id: Int): CallSnapshot? = synchronized(lock) {
        entries[id]?.let { snapshotOf(id, it) }
    }

    private fun snapshotOf(id: Int, entry: Entry): CallSnapshot {
        val state = stateOf(entry.call)
        val causeCode = entry.call.details?.disconnectCause?.code
        return CallSnapshot(
            callId = id,
            number = numberOf(entry.call),
            state = CallStates.translate(state, causeCode),
            direction = entry.direction,
            needsPhoneAccount = CallStates.needsPhoneAccount(state),
            disconnectCause = if (state == Call.STATE_DISCONNECTED) {
                CallStates.causeName(causeCode)
            } else {
                null
            },
            simSlot = simSlotResolver?.invoke(entry.call.details?.accountHandle),
        )
    }

    // ---- commands --------------------------------------------------------------------------

    fun answer(id: Int?): CallOpResult = withTarget(Protocol.Cmd.ANSWER, id) { call ->
        call.answer(VideoProfile.STATE_AUDIO_ONLY)
        CallOpResult.OK
    }

    fun reject(id: Int?): CallOpResult = withTarget(Protocol.Cmd.REJECT, id) { call ->
        if (stateOf(call) == Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
        CallOpResult.OK
    }

    fun hangup(id: Int?): CallOpResult = withTarget(Protocol.Cmd.HANGUP, id) { call ->
        // Same split as reject(): Telecom ignores disconnect() on a call still in STATE_RINGING,
        // so a hangup that lands on one - which CallTargets allows, and which a racing
        // answer-then-hangup produces - would reply ok and leave the call ringing.
        if (stateOf(call) == Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
        CallOpResult.OK
    }

    fun hold(id: Int?): CallOpResult = withTarget(Protocol.Cmd.HOLD, id) { call ->
        // Holding is a network feature; a call that lacks the capability cannot be held at all.
        if (call.details?.can(Call.Details.CAPABILITY_HOLD) != true) {
            return@withTarget CallOpResult.NOT_ALLOWED
        }
        call.hold()
        CallOpResult.OK
    }

    fun resume(id: Int?): CallOpResult = withTarget(Protocol.Cmd.RESUME, id) { call ->
        if (stateOf(call) != Call.STATE_HOLDING) return@withTarget CallOpResult.NOT_ALLOWED
        call.unhold()
        CallOpResult.OK
    }

    fun sendDtmf(digits: String, id: Int?): CallOpResult = withTarget(Protocol.Cmd.DTMF, id) { call ->
        if (stateOf(call) != Call.STATE_ACTIVE) return@withTarget CallOpResult.NOT_ALLOWED
        digits.forEach { digit ->
            call.playDtmfTone(digit)
            call.stopDtmfTone()
        }
        CallOpResult.OK
    }

    /**
     * Resolves [explicitId], or falls back to [CallTargets] when the server omitted `call_id`,
     * then runs [block] on the resulting call.
     */
    private inline fun withTarget(
        cmd: String,
        explicitId: Int?,
        block: (Call) -> CallOpResult,
    ): CallOpResult {
        val call = synchronized(lock) {
            val id = explicitId ?: CallTargets.select(cmd, entries.map { snapshotOf(it.key, it.value) })
            entries[id]?.call
        } ?: return CallOpResult.NO_CALL
        return block(call)
    }

    private fun existingId(call: Call): Int? = entries.entries.firstOrNull { it.value.call === call }?.key

    private fun numberOf(call: Call): String =
        call.details?.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "unknown"

    /** `Call.getState()` is deprecated from API 31 in favour of `Details.getState()`. */
    @Suppress("DEPRECATION")
    fun stateOf(call: Call): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) call.details.state else call.state

    /** How long a `dial` request id stays claimable by a new outgoing call. */
    private const val PENDING_DIAL_TTL_MS = 15_000L
}
