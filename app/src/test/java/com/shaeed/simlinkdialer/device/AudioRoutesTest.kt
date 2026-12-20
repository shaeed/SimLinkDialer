package com.shaeed.simlinkdialer.device

import android.telecom.CallAudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The audio route decides whether Asterisk hears anything at all (PROTOCOL.md §8), so the mapping
 * is worth pinning down.
 */
class AudioRoutesTest {

    @Test
    fun `route names round-trip`() {
        listOf(
            AudioRoutes.EARPIECE to CallAudioState.ROUTE_EARPIECE,
            AudioRoutes.SPEAKER to CallAudioState.ROUTE_SPEAKER,
            AudioRoutes.WIRED_HEADSET to CallAudioState.ROUTE_WIRED_HEADSET,
            AudioRoutes.BLUETOOTH to CallAudioState.ROUTE_BLUETOOTH,
        ).forEach { (name, route) ->
            assertEquals(route, AudioRoutes.route(name))
            assertEquals(name, AudioRoutes.name(route))
        }
    }

    @Test
    fun `route names are case-insensitive and unknown names are rejected`() {
        assertEquals(CallAudioState.ROUTE_SPEAKER, AudioRoutes.route("SPEAKER"))
        assertNull(AudioRoutes.route("headphones"))
        assertEquals("unknown", AudioRoutes.name(-1))
    }

    @Test
    fun `available expands the supported route mask`() {
        val mask = CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_BLUETOOTH
        assertEquals(listOf(AudioRoutes.EARPIECE, AudioRoutes.BLUETOOTH), AudioRoutes.available(mask))
        assertEquals(emptyList<String>(), AudioRoutes.available(0))
    }

    @Test
    fun `speaker alias maps to speaker and earpiece`() {
        assertEquals(CallAudioState.ROUTE_SPEAKER, AudioRoutes.speakerRoute(true))
        assertEquals(CallAudioState.ROUTE_EARPIECE, AudioRoutes.speakerRoute(false))
    }
}
