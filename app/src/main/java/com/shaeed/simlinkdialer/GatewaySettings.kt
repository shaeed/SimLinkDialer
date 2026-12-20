package com.shaeed.simlinkdialer

import android.content.Context
import java.util.UUID

/**
 * Persisted gateway configuration. The service is START_STICKY, so a restart arrives with a null
 * intent — without persistence it would reconnect to the compiled-in default instead of the
 * configured server.
 */
class GatewaySettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("simlink_gateway", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
        set(value) = prefs.edit().putString(KEY_URL, value.trim()).apply()

    var authToken: String
        get() = prefs.getString(KEY_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TOKEN, value.trim()).apply()

    /**
     * Random, install-scoped identifier. Deliberately not an IMEI or any hardware id: those need
     * privileged permissions and identify the handset rather than this install.
     */
    val deviceId: String
        get() = prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(KEY_DEVICE_ID, it).apply()
        }

    companion object {
        /** Single source of truth for the default — the UI and the service both read it. */
        const val DEFAULT_SERVER_URL = "ws://192.168.1.50:8080/ws"

        private const val KEY_URL = "server_url"
        private const val KEY_TOKEN = "auth_token"
        private const val KEY_DEVICE_ID = "device_id"
    }
}
