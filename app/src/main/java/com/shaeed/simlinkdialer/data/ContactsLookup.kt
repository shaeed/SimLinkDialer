package com.shaeed.simlinkdialer.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import com.shaeed.simlinkdialer.device.Permissions
import org.json.JSONObject

/** `lookup_contact`: resolves a phone number to a contact name. */
class ContactsLookup(private val context: Context) {

    fun canRead(): Boolean = Permissions.has(context, Manifest.permission.READ_CONTACTS)

    @SuppressLint("MissingPermission") // guarded by canRead()
    fun lookup(number: String): JSONObject {
        // PhoneLookup does the carrier-correct number matching; a LIKE query on the raw string
        // would miss +91… vs 0… vs local formatting.
        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(number),
        )
        val projection = arrayOf(
            ContactsContract.PhoneLookup.DISPLAY_NAME,
            ContactsContract.PhoneLookup._ID,
        )
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                val idIndex = cursor.getColumnIndex(ContactsContract.PhoneLookup._ID)
                return JSONObject()
                    .put("found", true)
                    .put("number", number)
                    .put("name", cursor.getStringOrEmpty(nameIndex))
                    .put("contact_id", cursor.getLongOrZero(idIndex))
            }
        }
        return JSONObject().put("found", false).put("number", number)
    }
}
