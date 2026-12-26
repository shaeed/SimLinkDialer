package com.shaeed.simlinkdialer

import com.shaeed.simlinkdialer.net.LinkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the service is doing, for the dashboard to read. The same shape as [LogBuffer]: the service
 * layer writes, Compose only observes, and nothing in the UI reaches into `GatewayService`.
 *
 * Process-level because the dashboard is an ordinary activity that comes and goes while the
 * service stays up; neither `GatewayService.instance` nor `GatewayClient.isConnected` is
 * observable, and exposing them would have handed the UI a live reference to the service.
 *
 * [GatewayService] is the only writer.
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

    /** Also resets the link: a stopped service has no link, whatever the last state said. */
    fun onServiceStopped() {
        _serviceRunning.value = false
        _link.value = LinkState.Idle
    }

    fun onLinkState(state: LinkState) {
        _link.value = state
    }
}
