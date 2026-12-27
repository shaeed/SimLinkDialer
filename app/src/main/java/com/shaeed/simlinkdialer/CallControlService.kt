package com.shaeed.simlinkdialer

import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.InCallService
import androidx.annotation.RequiresApi
import com.shaeed.simlinkdialer.call.CallNotifier
import com.shaeed.simlinkdialer.device.AudioRoutes
import com.shaeed.simlinkdialer.device.AudioStatus
import com.shaeed.simlinkdialer.protocol.CallStates
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONArray
import org.json.JSONObject

/**
 * The default-dialer hook: Android binds this while calls exist and it turns Telecom callbacks into
 * protocol events. Call control lives in [CallManager]; the socket lives in [GatewayService], which
 * outlives this binding.
 *
 * It also owns **mute and audio routing**, which are `InCallService` operations rather than `Call`
 * ones — and which matter more here than in an ordinary dialer, because the hardware audio bridge
 * depends on the call landing on the right output (PROTOCOL.md §8).
 */
class CallControlService : InCallService() {

    private val callbacks = mutableMapOf<Call, Call.Callback>()

    /** Populated only on API 34+, where routing goes through endpoints instead of route ints. */
    private var availableEndpoints: List<CallEndpoint> = emptyList()
    private var currentEndpoint: CallEndpoint? = null
    private var muted = false

    /** Built lazily: Telecom only binds this service when a call exists. */
    private val notifier by lazy { CallNotifier(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    /**
     * Brought up by Telecom when the person taps the ongoing-call chip in the status bar. The
     * call screen is the right answer, never the dashboard.
     */
    override fun onBringToForeground(showDialpad: Boolean) {
        super.onBringToForeground(showDialpad)
        startActivity(
            Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun onDestroy() {
        instance = null
        // Telecom unbinds this service when the last call goes, so an empty list and a null route
        // are the truth from here, not a guess. Without this the dashboard would keep the last
        // call on screen forever.
        GatewayState.onCalls(emptyList())
        GatewayState.onAudio(null)
        notifier.clear()
        super.onDestroy()
    }

    /**
     * The dashboard's copy of the call list. Separate from [emit] on purpose: that one suppresses
     * silent states, unchanged repeats and anything after the terminal event, all of which are
     * right for the wire and wrong for a screen.
     */
    private fun publishCalls() {
        val calls = CallManager.snapshot()
        GatewayState.onCalls(calls)
        // The handset's own notification, with Answer / Decline / Hang up. Posted from here and
        // not from GatewayService, which may not be running at all when a call arrives.
        notifier.update(calls)
    }

    private fun publishAudio() = GatewayState.onAudio(
        currentAudioStateJson()?.let(AudioStatus::from),
    )

    // ---- calls -----------------------------------------------------------------------------

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val id = CallManager.registerCall(call)
        val state = CallManager.stateOf(call)

        // Call waiting: a second inbound call arriving while one is connected. Worth logging
        // because answering the new one puts the first on hold rather than ending it.
        if (state == Call.STATE_RINGING) {
            CallManager.snapshot()
                .firstOrNull { it.callId != id && it.state == Protocol.State.CONNECTED }
                ?.let { LogBuffer.append("CALL WAITING: call ${it.callId} is still active") }
        }

        val event = if (state == Call.STATE_RINGING) {
            Protocol.Event.INCOMING_CALL
        } else {
            Protocol.Event.CALL_STATE
        }
        emit(id, state, event)
        publishCalls()

        val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                emit(id, state, Protocol.Event.CALL_STATE)
                publishCalls()
            }

            /**
             * Screen only — this sends no frame. Telecom often has no caller ID at the moment the
             * call appears and fills it in a beat later; the protocol accepts that an
             * `incoming_call` can carry an empty number, but a row reading "RINGING ·" does not
             * tell the person at the handset anything.
             */
            override fun onDetailsChanged(call: Call, details: Call.Details) {
                publishCalls()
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
        // After unregisterCall, so the removed call is gone from the snapshot.
        publishCalls()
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

        GatewayService.emit(event, Protocol.callJson(snapshot.copy(requestId = requestId)))
    }

    // ---- audio -------------------------------------------------------------------------------

    /** Pre-34 route reporting. Superseded by [onCallEndpointChanged] from API 34. */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        super.onCallAudioStateChanged(audioState)
        if (usesEndpoints()) return
        muted = audioState.isMuted
        publishAudio()
        GatewayService.emit(
            Protocol.Event.AUDIO_STATE,
            JSONObject()
                .put("route", AudioRoutes.name(audioState.route))
                .put("muted", audioState.isMuted)
                .put(
                    "available_routes",
                    JSONArray(AudioRoutes.available(audioState.supportedRouteMask)),
                ),
        )
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        super.onAvailableCallEndpointsChanged(availableEndpoints)
        this.availableEndpoints = availableEndpoints
        publishAudio()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        super.onCallEndpointChanged(callEndpoint)
        currentEndpoint = callEndpoint
        publishAudio()
        GatewayService.emit(Protocol.Event.AUDIO_STATE, endpointJson())
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onMuteStateChanged(isMuted: Boolean) {
        super.onMuteStateChanged(isMuted)
        muted = isMuted
        publishAudio()
        // Every audio_state frame carries the full picture, as PROTOCOL.md §8 promises: the server
        // reads `route` from it to confirm the hardware bridge is live.
        GatewayService.emit(Protocol.Event.AUDIO_STATE, endpointJson())
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun endpointJson(): JSONObject = JSONObject()
        .put(
            "route",
            currentEndpoint?.let { endpointRouteName(it.endpointType) } ?: "unknown",
        )
        .put("muted", muted)
        .put(
            "available_routes",
            JSONArray(availableEndpoints.map { endpointRouteName(it.endpointType) }),
        )

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun endpointRouteName(type: Int): String = when (type) {
        CallEndpoint.TYPE_EARPIECE -> AudioRoutes.EARPIECE
        CallEndpoint.TYPE_SPEAKER -> AudioRoutes.SPEAKER
        CallEndpoint.TYPE_WIRED_HEADSET -> AudioRoutes.WIRED_HEADSET
        CallEndpoint.TYPE_BLUETOOTH -> AudioRoutes.BLUETOOTH
        else -> "unknown"
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun requestEndpoint(route: Int): Boolean {
        val wanted = when (route) {
            CallAudioState.ROUTE_EARPIECE -> CallEndpoint.TYPE_EARPIECE
            CallAudioState.ROUTE_SPEAKER -> CallEndpoint.TYPE_SPEAKER
            CallAudioState.ROUTE_WIRED_HEADSET -> CallEndpoint.TYPE_WIRED_HEADSET
            CallAudioState.ROUTE_BLUETOOTH -> CallEndpoint.TYPE_BLUETOOTH
            else -> return false
        }
        val endpoint = availableEndpoints.firstOrNull { it.endpointType == wanted } ?: return false
        requestCallEndpointChange(endpoint, mainExecutor) { }
        return true
    }

    @Suppress("DEPRECATION")
    private fun currentAudioStateJson(): JSONObject? {
        if (usesEndpoints()) return endpointJson()
        val audioState = callAudioState ?: return null
        return JSONObject()
            .put("route", AudioRoutes.name(audioState.route))
            .put("muted", audioState.isMuted)
            .put(
                "available_routes",
                JSONArray(AudioRoutes.available(audioState.supportedRouteMask)),
            )
    }

    companion object {

        private fun usesEndpoints(): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        /**
         * Live only while Telecom has this service bound, i.e. while a call exists. Audio commands
         * answer `no_call` when it is null.
         */
        @Volatile
        var instance: CallControlService? = null
            private set

        fun translateState(state: Int): String = CallStates.translate(state)

        /** @return false when no call is up, so there is nothing to mute. */
        fun setMuted(isMuted: Boolean): Boolean {
            val service = instance ?: return false
            service.setMuted(isMuted)
            service.muted = isMuted
            return true
        }

        /**
         * @param route a `CallAudioState.ROUTE_*` value.
         * @return false when no call is up, or the handset has no such output.
         */
        @Suppress("DEPRECATION")
        fun setAudioRoute(route: Int): Boolean {
            val service = instance ?: return false
            return if (usesEndpoints()) {
                service.requestEndpoint(route)
            } else {
                service.setAudioRoute(route)
                true
            }
        }

        /** Current audio state, or null when no call is up. */
        fun audioStateJson(): JSONObject? = instance?.currentAudioStateJson()
    }
}
