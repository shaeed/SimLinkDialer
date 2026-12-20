package com.shaeed.simlinkdialer.messaging

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.shaeed.simlinkdialer.GatewayService
import com.shaeed.simlinkdialer.device.SimInfo
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONObject

/**
 * Inbound SMS → the `sms` event.
 *
 * Declared in the manifest with `android:permission="android.permission.BROADCAST_SMS"` so only the
 * system can trigger it; without that any app could inject a fake message that the gateway would
 * forward to Asterisk as genuine.
 *
 * An event emitted while the link is down is **lost** — the server recovers with `recent_sms`
 * (PROTOCOL.md §5).
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        // A long SMS arrives as several PDUs that belong to one message.
        val from = messages.first().displayOriginatingAddress.orEmpty()
        val text = messages.joinToString(separator = "") { it.displayMessageBody.orEmpty() }
        val receivedAt = messages.first().timestampMillis / 1000

        val slot = slotOf(context, intent)

        GatewayService.emit(
            Protocol.Event.SMS,
            JSONObject()
                .put("from", from)
                .put("text", text)
                .put("received_at", receivedAt)
                .put(Protocol.KEY_SIM, slot ?: JSONObject.NULL),
        )
    }

    private fun slotOf(context: Context, intent: Intent): Int? {
        val subscriptionId = intent.getIntExtra(
            "subscription",
            SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        )
        if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return null
        return SimInfo(context).sims().firstOrNull { it.subscriptionId == subscriptionId }?.slot
    }
}
