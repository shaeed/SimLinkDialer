package com.shaeed.simlinkdialer.messaging

import android.app.Activity
import android.telephony.SmsManager

/**
 * Aggregates the per-part results of a multipart SMS into one `sms_status` payload
 * (PROTOCOL.md §7). A long message is several PDUs, any of which can fail on its own.
 *
 * Pure and JVM-testable; the result codes are compile-time ints.
 */
object SmsOutcome {

    const val STATUS_SENT = "sent"
    const val STATUS_DELIVERED = "delivered"
    const val STATUS_FAILED = "failed"

    /** Platform result code → the protocol's `error` string. */
    fun errorName(resultCode: Int): String = when (resultCode) {
        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "generic_failure"
        SmsManager.RESULT_ERROR_NO_SERVICE -> "no_service"
        SmsManager.RESULT_ERROR_NULL_PDU -> "null_pdu"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "radio_off"
        else -> "unknown"
    }

    /** Tracks one outbound message until every part has reported. */
    class Tracker(val requestId: Int?, val to: String, val parts: Int) {
        private val results = mutableListOf<Int>()

        /** @return the finished outcome once all parts have reported, else null. */
        fun record(resultCode: Int): Outcome? {
            results += resultCode
            if (results.size < parts) return null
            val ok = results.count { it == Activity.RESULT_OK }
            val firstFailure = results.firstOrNull { it != Activity.RESULT_OK }
            return Outcome(
                status = if (ok == parts) STATUS_SENT else STATUS_FAILED,
                partsOk = ok,
                parts = parts,
                error = firstFailure?.let { errorName(it) },
            )
        }
    }

    /**
     * Counts delivery reports so one multipart message produces one `delivered` event rather than
     * one per PDU.
     *
     * Delivery reports say a report arrived, not that it succeeded: the real status lives in the
     * delivery PDU, which the app deliberately does not parse (PROTOCOL.md §7).
     */
    class DeliveryTracker(val requestId: Int?, val to: String, val parts: Int) {
        private var reported = 0

        /** @return true exactly once, when the last part has reported. */
        fun record(): Boolean {
            reported++
            return reported == parts
        }
    }

    data class Outcome(
        val status: String,
        val partsOk: Int,
        val parts: Int,
        val error: String?,
    )
}
