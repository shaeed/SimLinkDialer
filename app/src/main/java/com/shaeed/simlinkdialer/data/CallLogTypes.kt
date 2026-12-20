package com.shaeed.simlinkdialer.data

import android.provider.CallLog

/** Maps `CallLog.Calls.*_TYPE` to the protocol's `type` string for `recent_calls`. */
object CallLogTypes {

    fun name(type: Int): String = when (type) {
        CallLog.Calls.INCOMING_TYPE -> "incoming"
        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
        CallLog.Calls.MISSED_TYPE -> "missed"
        CallLog.Calls.VOICEMAIL_TYPE -> "voicemail"
        CallLog.Calls.REJECTED_TYPE -> "rejected"
        CallLog.Calls.BLOCKED_TYPE -> "blocked"
        else -> "unknown"
    }
}
