package com.shaeed.simlinkdialer.device

import android.content.Context
import android.os.Build
import org.json.JSONObject

/**
 * Handset identity for the `version` reply and the `connected` event.
 *
 * Deliberately no IMEI or serial: both have been privileged since API 29, and the no-root
 * constraint rules out any way round that. `device_id` is the app's own random install UUID.
 */
object DeviceInfo {

    fun json(context: Context, appVersion: String, deviceId: String): JSONObject = JSONObject()
        .put("protocol_version", com.shaeed.simlinkdialer.protocol.Protocol.VERSION)
        .put("app_version", appVersion)
        .put("device_id", deviceId)
        .put("sdk_int", Build.VERSION.SDK_INT)
        .put("manufacturer", Build.MANUFACTURER)
        .put("model", Build.MODEL)
        .put("android_release", Build.VERSION.RELEASE)
}
