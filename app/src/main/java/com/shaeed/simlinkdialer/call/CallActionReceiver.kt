package com.shaeed.simlinkdialer.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shaeed.simlinkdialer.CallActions

/**
 * Answer / Decline / Hang up from the call notification.
 *
 * A receiver rather than an activity so the buttons work with the screen locked and without
 * dragging a UI up first. Not exported: these act on live calls, and nothing outside the app has
 * any business pressing them.
 *
 * Every action names its call explicitly. The protocol's "no `call_id` means pick a target"
 * convention exists for a server that cannot see the handset; here the person is looking at the
 * call, and a notification left over from an earlier one must not reach into the current call.
 */
class CallActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val callId = intent.getIntExtra(EXTRA_CALL_ID, -1)
        if (callId < 0) return
        val action = runCatching {
            CallScreen.Action.valueOf(intent.getStringExtra(EXTRA_ACTION).orEmpty())
        }.getOrNull() ?: return

        // CallActions drops it if the call has already gone — a notification can outlive its
        // call by a moment.
        CallActions.perform(callId, action)
    }

    companion object {
        const val EXTRA_CALL_ID = "call_id"
        const val EXTRA_ACTION = "action"

        fun intent(context: Context, callId: Int, action: CallScreen.Action): Intent =
            Intent(context, CallActionReceiver::class.java)
                .setAction("$ACTION_PREFIX.${action.name}.$callId")
                .putExtra(EXTRA_CALL_ID, callId)
                .putExtra(EXTRA_ACTION, action.name)

        /**
         * Unique per call and action. Extras do **not** distinguish two PendingIntents, so a
         * shared request code would quietly hand an old notification's button the new call's
         * intent — or worse, leave it acting on a call that has ended.
         */
        fun requestCode(callId: Int, action: CallScreen.Action): Int =
            callId * CallScreen.Action.entries.size + action.ordinal

        private const val ACTION_PREFIX = "com.shaeed.simlinkdialer.CALL"
    }
}
