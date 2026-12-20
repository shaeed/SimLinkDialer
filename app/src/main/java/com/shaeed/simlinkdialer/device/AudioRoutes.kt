package com.shaeed.simlinkdialer.device

import android.telecom.CallAudioState

/**
 * Maps Telecom audio routes to the protocol's route names (PROTOCOL.md §8).
 *
 * This is the most load-bearing mapping in the app: call audio leaves the phone through a headset
 * and is captured externally, so a call routed to the earpiece is inaudible to Asterisk.
 *
 * Only `static final int` constants are referenced, so this is JVM-testable.
 */
object AudioRoutes {

    const val EARPIECE = "earpiece"
    const val SPEAKER = "speaker"
    const val WIRED_HEADSET = "wired_headset"
    const val BLUETOOTH = "bluetooth"

    /** @return the protocol name for a single `CallAudioState.ROUTE_*` value. */
    fun name(route: Int): String = when (route) {
        CallAudioState.ROUTE_EARPIECE -> EARPIECE
        CallAudioState.ROUTE_SPEAKER -> SPEAKER
        CallAudioState.ROUTE_WIRED_HEADSET -> WIRED_HEADSET
        CallAudioState.ROUTE_BLUETOOTH -> BLUETOOTH
        else -> "unknown"
    }

    /** @return the `CallAudioState.ROUTE_*` value for a protocol name, or null if unrecognised. */
    fun route(name: String): Int? = when (name.lowercase()) {
        EARPIECE -> CallAudioState.ROUTE_EARPIECE
        SPEAKER -> CallAudioState.ROUTE_SPEAKER
        WIRED_HEADSET -> CallAudioState.ROUTE_WIRED_HEADSET
        BLUETOOTH -> CallAudioState.ROUTE_BLUETOOTH
        else -> null
    }

    /**
     * Expands the `supportedRouteMask` bitmask into protocol names, so the server can choose a
     * route the handset actually has.
     */
    fun available(mask: Int): List<String> = buildList {
        if (mask and CallAudioState.ROUTE_EARPIECE != 0) add(EARPIECE)
        if (mask and CallAudioState.ROUTE_SPEAKER != 0) add(SPEAKER)
        if (mask and CallAudioState.ROUTE_WIRED_HEADSET != 0) add(WIRED_HEADSET)
        if (mask and CallAudioState.ROUTE_BLUETOOTH != 0) add(BLUETOOTH)
    }

    /** The spec's `speaker(enabled)` in terms of routes. */
    fun speakerRoute(enabled: Boolean): Int =
        if (enabled) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_EARPIECE
}
