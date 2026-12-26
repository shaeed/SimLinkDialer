package com.shaeed.simlinkdialer.device

import org.json.JSONObject

/**
 * Value types for what the dashboard shows about the handset.
 *
 * They exist because `JSONObject` has no value equality, so a `StateFlow` of one would emit on
 * every reading and recompose the screen several times a second while the signal wobbles. These
 * are data classes, so an unchanged reading is dropped by the flow.
 *
 * Each is parsed from the same payload the protocol sends, rather than read from the platform a
 * second time: one source of truth for the field shapes, and the parsing is testable.
 */

/** One SIM's network reading, from a `network` payload plus the SIM's own label. */
data class SimStatus(
    val slot: Int,
    /** The SIM's display name ("SIM 1", a carrier name the user set), or empty. */
    val label: String,
    val operator: String,
    val networkType: String,
    /** 0-4 bars. */
    val signalLevel: Int,
    /** Null when the radio has not reported one yet. */
    val signalDbm: Int?,
    val roaming: Boolean,
) {
    companion object {
        /** @param label from [SimInfo.Sim.displayName]; the payload carries no SIM label. */
        fun from(payload: JSONObject, label: String): SimStatus? {
            val slot = payload.opt("sim") as? Int ?: return null
            return SimStatus(
                slot = slot,
                label = label,
                operator = payload.optString("operator"),
                networkType = payload.optString("network_type"),
                signalLevel = payload.optInt("signal_level"),
                signalDbm = (payload.opt("signal_dbm") as? Int),
                roaming = payload.optBoolean("roaming"),
            )
        }
    }
}

data class BatteryStatus(val percent: Int, val charging: Boolean)

/** Route and mute, live only while a call exists — [CallControlService] is bound only then. */
data class AudioStatus(
    val route: String,
    val muted: Boolean,
    val availableRoutes: List<String>,
) {
    companion object {
        fun from(payload: JSONObject): AudioStatus {
            val available = payload.optJSONArray("available_routes")
            return AudioStatus(
                route = payload.optString("route"),
                muted = payload.optBoolean("muted"),
                availableRoutes = (0 until (available?.length() ?: 0))
                    .mapNotNull { available?.optString(it) }
                    .filter { it.isNotEmpty() },
            )
        }
    }
}
