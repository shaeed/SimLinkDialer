package com.shaeed.simlinkdialer.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONObject
import kotlin.math.abs

/**
 * Emits throttled `battery` events (PROTOCOL.md §9). ACTION_BATTERY_CHANGED is a firehose, so a
 * frame only goes out when the level moves 5 points or the charging state flips.
 */
class BatteryMonitor(
    private val context: Context,
    private val emit: (JSONObject) -> Unit,
    /** Every reading, before the throttle and the 5-point gate — see [publish]'s use below. */
    private val publish: (BatteryStatus) -> Unit = {},
) {

    private var lastLevel = Int.MIN_VALUE
    private var lastCharging: Boolean? = null
    private val throttle = Throttle(BATTERY_MIN_INTERVAL_MS)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return
            val percent = level * 100 / scale
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            // Published before the 5-point gate below, which exists to spare the socket: the
            // screen should follow every point, and a reading stuck 4 points out reads as a bug.
            publish(BatteryStatus(percent, charging))

            val levelMoved = lastLevel == Int.MIN_VALUE || abs(percent - lastLevel) >= LEVEL_STEP
            val chargingFlipped = charging != lastCharging
            if (!levelMoved && !chargingFlipped) return

            if (!throttle.shouldEmit(percent to charging, System.currentTimeMillis())) return
            lastLevel = percent
            lastCharging = charging
            emit(JSONObject().put("battery_level", percent).put("charging", charging))
        }
    }

    fun start() {
        // ACTION_BATTERY_CHANGED is a protected system broadcast, so it needs no export flag.
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    fun stop() = runCatching { context.unregisterReceiver(receiver) }.let { }

    /**
     * Clears throttle history so the next reading is sent. The first reading usually arrives while
     * the link is still connecting and is dropped; without this the server would see no battery
     * event until the level moved 5 points.
     */
    fun resetThrottle() {
        throttle.reset()
        lastLevel = Int.MIN_VALUE
        lastCharging = null
    }

    /** Current reading for the `battery` command, read directly rather than from the last event. */
    fun snapshot(): JSONObject {
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return JSONObject()
            .put("battery_level", batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("charging", batteryManager.isCharging)
    }

    private companion object {
        const val BATTERY_MIN_INTERVAL_MS = 60_000L
        const val LEVEL_STEP = 5
    }
}
