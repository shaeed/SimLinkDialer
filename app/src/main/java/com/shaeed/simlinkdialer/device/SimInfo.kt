package com.shaeed.simlinkdialer.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Active SIMs, and the slot ↔ phone-account mapping the gateway needs for multi-SIM dialing.
 *
 * **Slot index is the wire identity** (PROTOCOL.md §9), never the subscription id: subIds are
 * reassigned when a SIM is swapped, so a server that cached one would address the wrong trunk.
 */
class SimInfo(private val context: Context) {

    data class Sim(
        val slot: Int,
        val subscriptionId: Int,
        val carrier: String,
        val displayName: String,
        val countryIso: String,
        val mcc: String,
        val mnc: String,
        val number: String,
    )

    private val subscriptionManager: SubscriptionManager?
        get() = context.getSystemService(SubscriptionManager::class.java)

    private fun telephony(): TelephonyManager? = context.getSystemService(TelephonyManager::class.java)

    fun canRead(): Boolean = Permissions.has(context, Manifest.permission.READ_PHONE_STATE)

    @SuppressLint("MissingPermission") // guarded by canRead()
    fun sims(): List<Sim> {
        if (!canRead()) return emptyList()
        val subscriptions = subscriptionManager?.activeSubscriptionInfoList ?: return emptyList()
        return subscriptions.map { it.toSim() }.sortedBy { it.slot }
    }

    private fun SubscriptionInfo.toSim(): Sim = Sim(
        slot = simSlotIndex,
        subscriptionId = subscriptionId,
        carrier = carrierName?.toString().orEmpty(),
        displayName = displayName?.toString().orEmpty(),
        countryIso = countryIso.orEmpty(),
        mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mccString.orEmpty()
        } else {
            @Suppress("DEPRECATION") mcc.takeIf { it != 0 }?.toString().orEmpty()
        },
        mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mncString.orEmpty()
        } else {
            @Suppress("DEPRECATION") mnc.takeIf { it != 0 }?.toString().orEmpty()
        },
        number = phoneNumber(subscriptionId),
    )

    /**
     * Best-effort: most SIMs simply do not store their own number, so an empty string is the
     * normal result rather than an error.
     */
    @SuppressLint("MissingPermission")
    private fun phoneNumber(subscriptionId: Int): String = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (Permissions.has(context, Manifest.permission.READ_PHONE_NUMBERS)) {
                subscriptionManager?.getPhoneNumber(subscriptionId).orEmpty()
            } else {
                ""
            }
        } else {
            @Suppress("DEPRECATION")
            subscriptionManager?.getActiveSubscriptionInfo(subscriptionId)?.number.orEmpty()
        }
    } catch (e: Exception) {
        ""
    }

    fun json(): JSONObject {
        val array = JSONArray()
        val defaultVoice = defaultVoiceSubscriptionId()
        val defaultSms = SubscriptionManager.getDefaultSmsSubscriptionId()
        val defaultData = SubscriptionManager.getDefaultDataSubscriptionId()
        sims().forEach { sim ->
            array.put(
                JSONObject()
                    .put("sim", sim.slot)
                    .put("carrier", sim.carrier)
                    .put("display_name", sim.displayName)
                    .put("country_iso", sim.countryIso)
                    .put("mcc", sim.mcc)
                    .put("mnc", sim.mnc)
                    .put("number", sim.number)
                    .put("default_voice", sim.subscriptionId == defaultVoice)
                    .put("default_sms", sim.subscriptionId == defaultSms)
                    .put("default_data", sim.subscriptionId == defaultData),
            )
        }
        return JSONObject().put("sims", array)
    }

    fun subscriptionIdForSlot(slot: Int): Int? =
        sims().firstOrNull { it.slot == slot }?.subscriptionId

    private fun defaultVoiceSubscriptionId(): Int = SubscriptionManager.getDefaultVoiceSubscriptionId()

    /**
     * True when Telecom would stall in its account picker: more than one SIM and no default voice
     * subscription. `dial` fails fast with `sim_required` instead of hanging invisibly.
     */
    fun needsExplicitSim(): Boolean {
        val sims = sims()
        if (sims.size <= 1) return false
        return defaultVoiceSubscriptionId() == SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }

    /**
     * Slot → `PhoneAccountHandle`, for pinning an outgoing call to a SIM.
     *
     * Needs `TelephonyManager.getSubscriptionId(handle)`, which is API 30+. The handle's `id`
     * string is deliberately not parsed: its format is vendor-specific.
     *
     * @return null when unavailable — the caller then answers `not_supported`.
     */
    @SuppressLint("MissingPermission")
    fun phoneAccountForSlot(slot: Int): PhoneAccountHandle? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val wanted = subscriptionIdForSlot(slot) ?: return null
        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        return try {
            telecomManager.callCapablePhoneAccounts.firstOrNull { handle ->
                telephony()?.getSubscriptionId(handle) == wanted
            }
        } catch (e: SecurityException) {
            null
        }
    }

    /** Reverse mapping, for stamping `sim` onto call events. */
    fun slotForPhoneAccount(handle: PhoneAccountHandle?): Int? {
        if (handle == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val subscriptionId = try {
            telephony()?.getSubscriptionId(handle)
        } catch (e: SecurityException) {
            null
        } ?: return null
        return sims().firstOrNull { it.subscriptionId == subscriptionId }?.slot
    }

    /** True when slot-to-account mapping is possible at all on this Android version. */
    fun supportsSimSelection(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
}
