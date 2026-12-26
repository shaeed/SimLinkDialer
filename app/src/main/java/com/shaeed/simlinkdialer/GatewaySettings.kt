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
     * Whether the in-app log *displays* raw wire frames. Off by default: a frame carries caller
     * numbers, SMS bodies and contact names, and the dashboard is usually left open beside the
     * handset.
     *
     * Display only. Every frame line is stored both ways — summary and raw — so turning this off
     * hides the frames logged while it was on, instead of leaving them exposed, and **Copy**
     * exports the summaries whatever this says. See [com.shaeed.simlinkdialer.LogBuffer] and
     * [com.shaeed.simlinkdialer.protocol.FrameLog].
     */
    var logRawFrames: Boolean
        get() = prefs.getBoolean(KEY_RAW_FRAMES, false)
        set(value) = prefs.edit().putBoolean(KEY_RAW_FRAMES, value).apply()

    /**
     * Set once the dashboard has asked for runtime permissions unprompted. Without it the request
     * fired on every activity creation, which re-logged every permanent denial and gave the person
     * no way out; the dashboard now offers an explicit button instead.
     */
    var permissionsRequested: Boolean
        get() = prefs.getBoolean(KEY_PERMISSIONS_REQUESTED, false)
        set(value) = prefs.edit().putBoolean(KEY_PERMISSIONS_REQUESTED, value).apply()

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
        private const val KEY_RAW_FRAMES = "log_raw_frames"
        private const val KEY_PERMISSIONS_REQUESTED = "permissions_requested"
    }
}
