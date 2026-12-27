package com.shaeed.simlinkdialer

import com.shaeed.simlinkdialer.call.CallScreen

/**
 * The one path from a handset tap to Telecom, shared by the call screen and the notification's
 * buttons so both log identically and neither grows call logic of its own.
 *
 * Always an explicit `callId`: see [CallScreen].
 */
object CallActions {

    fun perform(callId: Int, action: CallScreen.Action): Boolean {
        if (CallManager.snapshotOf(callId) == null) {
            LogBuffer.append(
                "HANDSET ${CallScreen.label(action).uppercase()} ignored — call $callId has gone",
            )
            return false
        }
        val result = when (action) {
            CallScreen.Action.ANSWER -> CallManager.answer(callId)
            CallScreen.Action.DECLINE -> CallManager.reject(callId)
            CallScreen.Action.HANG_UP -> CallManager.hangup(callId)
        }
        val ok = result == CallOpResult.OK
        LogBuffer.append(
            if (ok) {
                "HANDSET ${CallScreen.label(action).uppercase()} (call_id=$callId)"
            } else {
                "HANDSET ${CallScreen.label(action).uppercase()} REFUSED by Telecom (call_id=$callId)"
            },
        )
        return ok
    }
}
