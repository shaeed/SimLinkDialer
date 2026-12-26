package com.shaeed.simlinkdialer

import com.shaeed.simlinkdialer.device.AudioStatus
import com.shaeed.simlinkdialer.device.BatteryStatus
import com.shaeed.simlinkdialer.device.SimStatus
import com.shaeed.simlinkdialer.net.LinkState
import com.shaeed.simlinkdialer.protocol.CallSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the service is doing, for the dashboard to read. The same shape as [LogBuffer]: the service
 * layer writes, Compose only observes, and nothing in the UI reaches into `GatewayService`.
 *
 * Process-level because the dashboard is an ordinary activity that comes and goes while the
 * service stays up; neither `GatewayService.instance` nor `GatewayClient.isConnected` is
 * observable, and exposing them would have handed the UI a live reference to the service.
 *
 * Written by the service layer only: [GatewayService] for the link and the device readings,
 * [CallControlService] for calls and audio. Calls are **not** [GatewayService]'s to publish —
 * Telecom binds the InCallService whether or not the gateway is running, so a call placed at the
 * handset with the gateway stopped still belongs on the screen.
 */
object GatewayState {

    private val _link = MutableStateFlow<LinkState>(LinkState.Idle)
    val link: StateFlow<LinkState> = _link.asStateFlow()

    /**
     * Whether the foreground service is up at all, which [LinkState] alone cannot say: a stopped
     * service and a service that has never been started both read as [LinkState.Idle].
     */
    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    fun onServiceStarted() {
        _serviceRunning.value = true
    }

    /**
     * Also resets the link and the device readings: a stopped service has no link, whatever the
     * last state said, and its monitors are unregistered, so every reading it published is now
     * frozen in time.
     *
     * Calls and audio are deliberately left alone. They come from Telecom, which does not care
     * that the gateway stopped, and a call still up is exactly what the screen must keep showing.
     */
    fun onServiceStopped() {
        _serviceRunning.value = false
        _link.value = LinkState.Idle
        _sims.value = emptyMap()
        _battery.value = null
    }

    fun onLinkState(state: LinkState) {
        _link.value = state
    }

    // ---- calls and audio, from CallControlService --------------------------------------------

    private val _calls = MutableStateFlow<List<CallSnapshot>>(emptyList())
    val calls: StateFlow<List<CallSnapshot>> = _calls.asStateFlow()

    /** Null whenever no call is up: Telecom unbinds the InCallService and the route is nobody's. */
    private val _audio = MutableStateFlow<AudioStatus?>(null)
    val audio: StateFlow<AudioStatus?> = _audio.asStateFlow()

    fun onCalls(calls: List<CallSnapshot>) {
        _calls.value = calls
    }

    fun onAudio(audio: AudioStatus?) {
        _audio.value = audio
    }

    // ---- device readings, from the monitors --------------------------------------------------

    private val _sims = MutableStateFlow<Map<Int, SimStatus>>(emptyMap())
    val sims: StateFlow<Map<Int, SimStatus>> = _sims.asStateFlow()

    private val _battery = MutableStateFlow<BatteryStatus?>(null)
    val battery: StateFlow<BatteryStatus?> = _battery.asStateFlow()

    /**
     * Fed by every reading, not by the throttled `network` event: the throttle exists to spare the
     * socket, and a screen that only moved when a frame went out would sit on a stale bar count
     * for a minute at a time.
     */
    fun onSimStatus(status: SimStatus) {
        _sims.update { it + (status.slot to status) }
    }

    /** Drops slots that are gone, so a pulled SIM does not leave its last reading on screen. */
    fun onSimSlots(slots: Collection<Int>) {
        _sims.update { current -> current.filterKeys { it in slots } }
    }

    fun onBattery(battery: BatteryStatus) {
        _battery.value = battery
    }
}
