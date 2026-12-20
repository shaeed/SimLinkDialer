package com.shaeed.simlinkdialer

import android.telecom.Call
import android.telecom.InCallService
import com.shaeed.simlinkdialer.protocol.CallStates
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONObject

/**
 * The default-dialer hook: Android binds this while calls exist and it turns Telecom callbacks
 * into protocol events. All call control itself lives in [CallManager]; the socket lives in
 * [GatewayService], which outlives this binding.
 */
class CallControlService : InCallService() {

    private val callbacks = mutableMapOf<Call, Call.Callback>()

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val id = CallManager.registerCall(call)
        val state = CallManager.stateOf(call)

        val event = if (state == Call.STATE_RINGING) {
            Protocol.Event.INCOMING_CALL
        } else {
            Protocol.Event.CALL_STATE
        }
        emit(id, state, event)

        val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                emit(id, state, Protocol.Event.CALL_STATE)
            }
        }
        callbacks[call] = callback
        call.registerCallback(callback)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        callbacks.remove(call)?.let { call.unregisterCallback(it) }

        // Telecom does not always deliver a STATE_DISCONNECTED callback before removal, so send a
        // terminal event here if one has not gone out yet. markTerminalSent() keeps it to one.
        CallManager.idOf(call)?.let { id ->
            emit(id, Call.STATE_DISCONNECTED, Protocol.Event.CALL_STATE)
            CallManager.unregisterCall(call)
        }
    }

    /**
     * Sends one `call_state` / `incoming_call` frame, suppressing transient states, unchanged
     * repeats, and any event after the terminal one.
     */
    private fun emit(id: Int, rawState: Int, event: String) {
        if (CallStates.isSilent(rawState)) return
        val snapshot = CallManager.snapshotOf(id) ?: return

        if (snapshot.state in Protocol.State.TERMINAL && !CallManager.markTerminalSent(id)) return

        val (requestId, changed) = CallManager.consumeEventFields(id, snapshot.state)
        if (!changed) return

        val fields = Protocol.callJson(snapshot.copy(requestId = requestId))
        GatewayService.emit(event, fields)
    }

    companion object {
        /** Kept for callers that only need the state mapping. */
        fun translateState(state: Int): String = CallStates.translate(state)
    }
}
