package com.shaeed.simlinkdialer.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.provider.Telephony
import com.shaeed.simlinkdialer.device.Permissions
import org.json.JSONArray
import org.json.JSONObject

/**
 * `recent_sms`: the SMS inbox, newest first.
 *
 * This is the recovery path for inbound SMS (PROTOCOL.md §5). An `sms` event emitted while the link
 * was down is gone, and unlike call state it cannot be reconstructed from a snapshot — so the
 * server re-reads the inbox after every reconnect.
 */
class SmsInboxReader(private val context: Context) {

    fun canRead(): Boolean = Permissions.has(context, Manifest.permission.READ_SMS)

    @SuppressLint("MissingPermission") // guarded by canRead()
    fun recent(limit: Int): JSONObject {
        val messages = JSONArray()
        val projection = arrayOf(
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.SUBSCRIPTION_ID,
        )
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            projection,
            null,
            null,
            // No SQL LIMIT: see CallLogReader. The loop below bounds the result.
            "${Telephony.Sms.DATE} DESC",
        )?.use { cursor ->
            val addressIndex = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
            val bodyIndex = cursor.getColumnIndex(Telephony.Sms.BODY)
            val dateIndex = cursor.getColumnIndex(Telephony.Sms.DATE)
            while (cursor.moveToNext() && messages.length() < limit) {
                messages.put(
                    JSONObject()
                        .put("from", cursor.getStringOrEmpty(addressIndex))
                        .put("text", cursor.getStringOrEmpty(bodyIndex))
                        .put("received_at", cursor.getLongOrZero(dateIndex) / 1000),
                )
            }
        }
        return JSONObject().put("messages", messages)
    }
}
