package com.shaeed.simlinkdialer.messaging

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.telephony.TelephonyManager
import com.shaeed.simlinkdialer.device.Permissions
import com.shaeed.simlinkdialer.device.SimInfo
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONObject

/**
 * One-shot USSD (PROTOCOL.md §7).
 *
 * `sendUssdRequest` is request/response only — the public API cannot answer a USSD menu, so
 * interactive multi-step codes are out of reach without the privileged APIs this project rules out.
 * Balance and plan codes work.
 */
class UssdRunner(
    private val context: Context,
    private val simInfo: SimInfo,
    private val handler: Handler,
    private val emit: (String, JSONObject) -> Unit,
    private val log: (String) -> Unit,
) {

    enum class Result { OK, PERMISSION_DENIED, NOT_SUPPORTED, INVALID }

    @SuppressLint("MissingPermission") // guarded below
    fun send(requestId: Int?, code: String, slot: Int?): Result {
        if (code.isBlank()) return Result.INVALID
        if (!Permissions.has(context, Manifest.permission.CALL_PHONE)) return Result.PERMISSION_DENIED

        val telephony = telephonyFor(slot) ?: return Result.NOT_SUPPORTED
        val callback = object : TelephonyManager.UssdResponseCallback() {
            override fun onReceiveUssdResponse(
                telephonyManager: TelephonyManager,
                request: String,
                response: CharSequence,
            ) = publish(requestId, request, "ok", response.toString())

            override fun onReceiveUssdResponseFailed(
                telephonyManager: TelephonyManager,
                request: String,
                failureCode: Int,
            ) = publish(requestId, request, "failed", failureName(failureCode))
        }

        return try {
            telephony.sendUssdRequest(code, callback, handler)
            // The code itself is not logged: a recharge or balance-transfer string carries a PIN.
            log("USSD SENT (${code.length} chars, request id=$requestId)")
            Result.OK
        } catch (e: SecurityException) {
            log("USSD REFUSED: ${e.message}")
            Result.PERMISSION_DENIED
        } catch (e: Exception) {
            log("USSD FAILED: ${e.message}")
            Result.NOT_SUPPORTED
        }
    }

    private fun publish(requestId: Int?, code: String, status: String, response: String) {
        emit(
            Protocol.Event.USSD_RESULT,
            JSONObject()
                .put("code", code)
                .put("status", status)
                .put("response", response)
                .apply { requestId?.let { put(Protocol.KEY_REQUEST_ID, it) } },
        )
    }

    private fun failureName(failureCode: Int): String = when (failureCode) {
        TelephonyManager.USSD_RETURN_FAILURE -> "returned_failure"
        TelephonyManager.USSD_ERROR_SERVICE_UNAVAIL -> "service_unavailable"
        else -> "unknown"
    }

    private fun telephonyFor(slot: Int?): TelephonyManager? {
        val base = context.getSystemService(TelephonyManager::class.java) ?: return null
        val subscriptionId = slot?.let { simInfo.subscriptionIdForSlot(it) } ?: return base
        return base.createForSubscriptionId(subscriptionId)
    }
}
