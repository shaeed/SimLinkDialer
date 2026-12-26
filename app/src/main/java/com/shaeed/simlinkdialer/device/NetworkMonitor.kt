package com.shaeed.simlinkdialer.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.concurrent.Executor

/**
 * Watches signal strength and service state per SIM and emits throttled `network` events
 * (PROTOCOL.md §9).
 *
 * Signal callbacks fire several times a second, so [Throttle] only lets a change through when the
 * **level** (0-4) or an identity field moves — never on every dBm.
 *
 * Callbacks run on the main executor to preserve the app's single-threaded invariant.
 */
class NetworkMonitor(
    private val context: Context,
    private val simInfo: SimInfo,
    private val emit: (JSONObject) -> Unit,
    private val log: (String) -> Unit,
    /**
     * Every reading, before the throttle. The throttle protects the socket; the dashboard wants
     * the live value, and a minute-old bar count on screen looks like a hung app.
     */
    private val publish: (SimStatus) -> Unit = {},
    /** The slots that currently exist, so the dashboard can drop one that has been pulled. */
    private val publishSlots: (List<Int>) -> Unit = {},
) {

    private val executor: Executor = ContextCompat.getMainExecutor(context)
    private val throttles = mutableMapOf<Int, Throttle>()
    private val modernCallbacks = mutableMapOf<Int, TelephonyCallback>()
    private val legacyListeners = mutableMapOf<Int, PhoneStateListener>()
    private val lastDbm = mutableMapOf<Int, Int>()
    private val lastLevel = mutableMapOf<Int, Int>()
    private var subscriptionsListener: SubscriptionManager.OnSubscriptionsChangedListener? = null

    fun start() {
        if (!Permissions.has(context, Manifest.permission.READ_PHONE_STATE)) {
            log("NETWORK MONITOR: READ_PHONE_STATE not granted")
            return
        }
        registerAll()
        registerSubscriptionWatcher()
    }

    fun stop() {
        unregisterAll()
        subscriptionsListener?.let {
            context.getSystemService(SubscriptionManager::class.java)
                ?.removeOnSubscriptionsChangedListener(it)
        }
        subscriptionsListener = null
    }

    /** Clears throttle history so the next reading is always sent (used on reconnect). */
    fun resetThrottles() = throttles.values.forEach { it.reset() }

    // ---- registration ----------------------------------------------------------------------

    /** A SIM swap changes the subscription set, so listeners are rebuilt when it does. */
    @SuppressLint("MissingPermission")
    private fun registerSubscriptionWatcher() {
        val manager = context.getSystemService(SubscriptionManager::class.java) ?: return
        val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
            override fun onSubscriptionsChanged() {
                log("SUBSCRIPTIONS CHANGED — re-registering network listeners")
                unregisterAll()
                registerAll()
            }
        }
        subscriptionsListener = listener
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.addOnSubscriptionsChangedListener(executor, listener)
        } else {
            // The single-argument overload delivers on the registering thread's looper, which is
            // the main thread here — the same guarantee the executor gives above.
            @Suppress("DEPRECATION")
            manager.addOnSubscriptionsChangedListener(listener)
        }
    }

    private fun labelFor(slot: Int): String =
        simInfo.sims().firstOrNull { it.slot == slot }?.displayName.orEmpty()

    private fun registerAll() {
        publishSlots(simInfo.sims().map { it.slot })
        simInfo.sims().forEach { sim ->
            val telephony = telephonyFor(sim.subscriptionId) ?: return@forEach
            throttles.getOrPut(sim.slot) { Throttle(NETWORK_MIN_INTERVAL_MS) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerModern(telephony, sim.slot)
            } else {
                registerLegacy(telephony, sim.slot)
            }
        }
    }

    private fun unregisterAll() {
        modernCallbacks.forEach { (slot, callback) ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                telephonyForSlot(slot)?.unregisterTelephonyCallback(callback)
            }
        }
        modernCallbacks.clear()
        @Suppress("DEPRECATION")
        legacyListeners.forEach { (slot, listener) ->
            telephonyForSlot(slot)?.listen(listener, PhoneStateListener.LISTEN_NONE)
        }
        legacyListeners.clear()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerModern(telephony: TelephonyManager, slot: Int) {
        val callback = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
            override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                onReading(slot, dbmOf(signalStrength), signalStrength.level)
            }
        }
        modernCallbacks[slot] = callback
        telephony.registerTelephonyCallback(executor, callback)
    }

    @Suppress("DEPRECATION")
    private fun registerLegacy(telephony: TelephonyManager, slot: Int) {
        val listener = object : PhoneStateListener() {
            override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                onReading(slot, dbmOf(signalStrength), signalStrength.level)
            }
        }
        legacyListeners[slot] = listener
        telephony.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
    }

    // ---- readings --------------------------------------------------------------------------

    /**
     * @param level the platform's own 0-4 bars. Preferred over deriving bars from dBm, because on
     *   LTE and NR the reading is RSRP on a different scale, and the platform applies the
     *   carrier's configured thresholds.
     */
    private fun onReading(slot: Int, dbm: Int, level: Int) {
        lastDbm[slot] = dbm
        lastLevel[slot] = level
        val payload = snapshot(slot)
        SimStatus.from(payload, labelFor(slot))?.let(publish)
        // The throttle key omits the raw dBm: only a level or identity change is worth a frame.
        val key = listOf(
            slot,
            payload.optString("operator"),
            payload.optString("network_type"),
            payload.optBoolean("roaming"),
            payload.optInt("signal_level"),
        )
        if (throttles.getOrPut(slot) { Throttle(NETWORK_MIN_INTERVAL_MS) }
                .shouldEmit(key, System.currentTimeMillis())
        ) {
            emit(payload)
        }
    }

    @Suppress("DEPRECATION")
    private fun dbmOf(signalStrength: SignalStrength): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            signalStrength.cellSignalStrengths.firstOrNull()?.dbm ?: SignalLevels.UNKNOWN_DBM
        } else {
            // Pre-Q only exposes GSM ASU; 99 means "unknown".
            signalStrength.gsmSignalStrength
                .takeIf { it in 0..31 }
                ?.let { -113 + 2 * it }
                ?: SignalLevels.UNKNOWN_DBM
        }

    /**
     * Current network state for one SIM, used both by the `network` query and the event.
     *
     * @param slot the SIM slot, or null for the default voice subscription.
     */
    @SuppressLint("MissingPermission")
    fun snapshot(slot: Int?): JSONObject {
        val sim = if (slot == null) simInfo.sims().firstOrNull() else simInfo.sims().firstOrNull { it.slot == slot }
        val telephony = sim?.let { telephonyFor(it.subscriptionId) }
            ?: context.getSystemService(TelephonyManager::class.java)
        val slotKey = sim?.slot ?: -1
        val dbm = lastDbm[slotKey] ?: SignalLevels.UNKNOWN_DBM
        // Fall back to deriving bars only before the first callback has landed.
        val level = lastLevel[slotKey] ?: SignalLevels.level(dbm)
        val networkType = try {
            telephony?.dataNetworkType ?: TelephonyManager.NETWORK_TYPE_UNKNOWN
        } catch (e: SecurityException) {
            TelephonyManager.NETWORK_TYPE_UNKNOWN
        }
        return JSONObject()
            .put("operator", telephony?.networkOperatorName.orEmpty())
            .put("network_type", NetworkTypes.name(networkType))
            .put("signal_dbm", if (dbm == SignalLevels.UNKNOWN_DBM) JSONObject.NULL else dbm)
            .put("signal_level", level)
            .put("roaming", telephony?.isNetworkRoaming ?: false)
            .put("sim", sim?.slot ?: JSONObject.NULL)
    }

    private fun telephonyFor(subscriptionId: Int): TelephonyManager? =
        context.getSystemService(TelephonyManager::class.java)?.createForSubscriptionId(subscriptionId)

    private fun telephonyForSlot(slot: Int): TelephonyManager? =
        simInfo.subscriptionIdForSlot(slot)?.let { telephonyFor(it) }

    private companion object {
        const val NETWORK_MIN_INTERVAL_MS = 10_000L
    }
}
