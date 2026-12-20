package com.shaeed.simlinkdialer.device

/**
 * Converts a raw dBm reading into the familiar 0-4 bar level.
 *
 * `SignalStrength.getLevel()` exists from API 23 but is only reliable per-subscription from API 29,
 * so the gateway derives the level itself and reports both numbers.
 */
object SignalLevels {

    /** GSM/LTE RSSI thresholds, matching the ranges AOSP uses for its own bars. */
    fun level(dbm: Int?): Int = when {
        dbm == null || dbm == UNKNOWN_DBM || dbm >= 0 -> 0
        dbm >= -85 -> 4
        dbm >= -95 -> 3
        dbm >= -105 -> 2
        dbm >= -115 -> 1
        else -> 0
    }

    const val UNKNOWN_DBM = Int.MAX_VALUE
}
