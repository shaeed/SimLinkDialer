package com.shaeed.simlinkdialer.messaging

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.shaeed.simlinkdialer.device.Permissions
import com.shaeed.simlinkdialer.device.SimInfo
import com.shaeed.simlinkdialer.protocol.FrameLog
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Outbound SMS (PROTOCOL.md §7). `sms_send` replies `ok` once the radio accepts the message; the
 * real outcome arrives later as `sms_status` events tagged with `request_id`.
 */
class SmsGateway(
    private val context: Context,
    private val simInfo: SimInfo,
    private val emit: (String, JSONObject) -> Unit,
    private val log: (String) -> Unit,
) {

    enum class Result { OK, PERMISSION_DENIED, NOT_SUPPORTED, INVALID }

    private val tokens = AtomicInteger(1)
    private val trackers = mutableMapOf<Int, SmsOutcome.Tracker>()
    private val deliveryTrackers = mutableMapOf<Int, SmsOutcome.DeliveryTracker>()

    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val token = intent.getIntExtra(EXTRA_TOKEN, -1)
            val tracker = trackers[token] ?: return
            val outcome = tracker.record(resultCode) ?: return
            trackers.remove(token)
            emit(
                Protocol.Event.SMS_STATUS,
                JSONObject()
                    .put("to", tracker.to)
                    .put("status", outcome.status)
                    .put("parts", outcome.parts)
                    .put("parts_ok", outcome.partsOk)
                    .apply {
                        outcome.error?.let { put(Protocol.KEY_ERROR, it) }
                        tracker.requestId?.let { put(Protocol.KEY_REQUEST_ID, it) }
                    },
            )
        }
    }

    private val deliveredReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Fires once per PDU, so a multipart message is counted down to a single event.
            val token = intent.getIntExtra(EXTRA_TOKEN, -1)
            val tracker = deliveryTrackers[token] ?: return
            if (!tracker.record()) return
            deliveryTrackers.remove(token)
            emit(
                Protocol.Event.SMS_STATUS,
                JSONObject()
                    .put("to", tracker.to)
                    .put("status", SmsOutcome.STATUS_DELIVERED)
                    .put("parts", tracker.parts)
                    .apply { tracker.requestId?.let { put(Protocol.KEY_REQUEST_ID, it) } },
            )
        }
    }

    fun start() {
        // NOT_EXPORTED is mandatory from API 34 for a non-system broadcast, and correct anyway:
        // only this app's own PendingIntents should reach these receivers.
        ContextCompat.registerReceiver(
            context,
            sentReceiver,
            IntentFilter(ACTION_SENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            context,
            deliveredReceiver,
            IntentFilter(ACTION_DELIVERED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    fun stop() {
        runCatching { context.unregisterReceiver(sentReceiver) }
        runCatching { context.unregisterReceiver(deliveredReceiver) }
    }

    @SuppressLint("MissingPermission") // guarded below
    fun send(requestId: Int?, to: String, text: String, slot: Int?): Result {
        if (to.isBlank() || text.isEmpty()) return Result.INVALID
        if (!Permissions.has(context, Manifest.permission.SEND_SMS)) return Result.PERMISSION_DENIED

        val manager = smsManagerFor(slot) ?: return Result.NOT_SUPPORTED
        val parts = manager.divideMessage(text)
        val token = tokens.getAndIncrement()
        trackers[token] = SmsOutcome.Tracker(requestId, to, parts.size)
        deliveryTrackers[token] = SmsOutcome.DeliveryTracker(requestId, to, parts.size)

        val sentIntents = ArrayList<PendingIntent>(parts.size)
        val deliveredIntents = ArrayList<PendingIntent>(parts.size)
        parts.indices.forEach { index ->
            sentIntents += pendingIntent(ACTION_SENT, token, index, requestId, to)
            deliveredIntents += pendingIntent(ACTION_DELIVERED, token, index, requestId, to)
        }

        return try {
            manager.sendMultipartTextMessage(to, null, parts, sentIntents, deliveredIntents)
            log("SMS QUEUED to ${FrameLog.redactNumber(to)} (${parts.size} part(s), request id=$requestId)")
            Result.OK
        } catch (e: SecurityException) {
            trackers.remove(token)
            deliveryTrackers.remove(token)
            log("SMS REFUSED: ${e.message}")
            Result.PERMISSION_DENIED
        } catch (e: Exception) {
            trackers.remove(token)
            deliveryTrackers.remove(token)
            log("SMS FAILED: ${e.message}")
            Result.NOT_SUPPORTED
        }
    }

    /**
     * A distinct requestCode per part is essential: PendingIntent equality ignores extras, so
     * without it every part — and every concurrent send — would collapse onto one intent and the
     * per-part results would be lost.
     */
    private fun pendingIntent(
        action: String,
        token: Int,
        partIndex: Int,
        requestId: Int?,
        to: String,
    ): PendingIntent {
        val intent = Intent(action)
            .setPackage(context.packageName)
            .putExtra(EXTRA_TOKEN, token)
            .putExtra(EXTRA_TO, to)
            .apply { requestId?.let { putExtra(EXTRA_REQUEST_ID, it) } }
        return PendingIntent.getBroadcast(
            context,
            token * MAX_PARTS + partIndex,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @Suppress("DEPRECATION")
    private fun smsManagerFor(slot: Int?): SmsManager? {
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            SmsManager.getDefault()
        } ?: return null
        val subscriptionId = slot?.let { simInfo.subscriptionIdForSlot(it) } ?: return base
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            base.createForSubscriptionId(subscriptionId)
        } else {
            SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
        }
    }

    private companion object {
        const val ACTION_SENT = "com.shaeed.simlinkdialer.SMS_SENT"
        const val ACTION_DELIVERED = "com.shaeed.simlinkdialer.SMS_DELIVERED"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_TO = "to"
        const val EXTRA_REQUEST_ID = "request_id"

        /** Upper bound on parts, used to keep per-part requestCodes unique. */
        const val MAX_PARTS = 64
    }
}
