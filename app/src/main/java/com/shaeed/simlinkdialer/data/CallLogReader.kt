package com.shaeed.simlinkdialer.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.provider.CallLog
import com.shaeed.simlinkdialer.device.Permissions
import com.shaeed.simlinkdialer.device.SimInfo
import org.json.JSONArray
import org.json.JSONObject

/** `recent_calls`: the device call log, newest first. */
class CallLogReader(private val context: Context, private val simInfo: SimInfo) {

    fun canRead(): Boolean = Permissions.has(context, Manifest.permission.READ_CALL_LOG)

    @SuppressLint("MissingPermission") // guarded by canRead()
    fun recent(limit: Int): JSONObject {
        val calls = JSONArray()
        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.PHONE_ACCOUNT_ID,
        )
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            null,
            null,
            // No SQL LIMIT: the call-log provider rejects it on newer Android. The row
            // guard in the loop below is what bounds the result.
            "${CallLog.Calls.DATE} DESC",
        )?.use { cursor ->
            val numberIndex = cursor.getColumnIndex(CallLog.Calls.NUMBER)
            val typeIndex = cursor.getColumnIndex(CallLog.Calls.TYPE)
            val dateIndex = cursor.getColumnIndex(CallLog.Calls.DATE)
            val durationIndex = cursor.getColumnIndex(CallLog.Calls.DURATION)
            // Guard the row count too: not every provider honours LIMIT in the sort order.
            while (cursor.moveToNext() && calls.length() < limit) {
                calls.put(
                    JSONObject()
                        .put("number", cursor.getStringOrEmpty(numberIndex))
                        .put("type", CallLogTypes.name(cursor.getIntOrZero(typeIndex)))
                        .put("date", cursor.getLongOrZero(dateIndex) / 1000)
                        .put("duration", cursor.getLongOrZero(durationIndex)),
                )
            }
        }
        return JSONObject().put("calls", calls)
    }
}

internal fun android.database.Cursor.getStringOrEmpty(index: Int): String =
    if (index >= 0 && !isNull(index)) getString(index).orEmpty() else ""

internal fun android.database.Cursor.getIntOrZero(index: Int): Int =
    if (index >= 0 && !isNull(index)) getInt(index) else 0

internal fun android.database.Cursor.getLongOrZero(index: Int): Long =
    if (index >= 0 && !isNull(index)) getLong(index) else 0L
