package com.shaeed.simlinkdialer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.shaeed.simlinkdialer.net.GatewayClient
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONObject

/**
 * Always-on half of the gateway: owns the WebSocket link, the heartbeat and command dispatch.
 *
 * Deliberately separate from [CallControlService]. Android binds an `InCallService` only while
 * calls exist, so the socket cannot live there — it would drop between calls. Do not merge the two
 * to "match" the single box in the project spec.
 */
class GatewayService : Service() {

    private lateinit var settings: GatewaySettings
    private lateinit var router: CommandRouter
    private lateinit var client: GatewayClient
    private val handler = Handler(Looper.getMainLooper())
    private var startedAtMillis = 0L

    private val heartbeatToken = Any()

    override fun onCreate() {
        super.onCreate()
        instance = this
        startedAtMillis = SystemClock.elapsedRealtime()
        settings = GatewaySettings(this)
        router = CommandRouter(
            context = this,
            appVersion = appVersion(),
            deviceId = settings.deviceId,
            log = ::log,
        )
        client = GatewayClient(
            settings = settings,
            handler = handler,
            log = ::log,
            helloFrame = ::helloFrame,
            onOpened = ::onLinkOpened,
            onCommand = ::onCommand,
        )
        startForegroundNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A START_STICKY restart delivers a null intent; configuration then comes from prefs.
        intent?.getStringExtra(EXTRA_SERVER_URL)?.takeIf { it.isNotBlank() }?.let {
            settings.serverUrl = it
        }
        intent?.getStringExtra(EXTRA_AUTH_TOKEN)?.let { settings.authToken = it }

        client.connect()
        scheduleHeartbeat()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(heartbeatToken)
        client.shutdown()
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---- link lifecycle --------------------------------------------------------------------

    /**
     * The first frame on a new connection, built on the OkHttp thread. The call snapshot lets the
     * server recover if the link dropped mid-call, since events are never queued while offline.
     */
    private fun helloFrame(): JSONObject = Protocol.event(
        Protocol.Event.CONNECTED,
        System.currentTimeMillis(),
        JSONObject()
            .put("protocol_version", Protocol.VERSION)
            .put("app_version", appVersion())
            .put("device_id", settings.deviceId)
            .put(Protocol.KEY_CALLS, Protocol.callsArray(CallManager.snapshot())),
    )

    /** Main-thread follow-up, ordered before any command because both are posted to the looper. */
    private fun onLinkOpened() {
        router.resetCache()
        updateNotification("Connected to ${settings.serverUrl}")
    }

    private fun onCommand(command: Protocol.Inbound.Command) {
        val reply = router.handle(command)
        if (reply != null && !client.send(reply)) {
            log("REPLY DROPPED (link down): $reply")
        }
    }

    private fun scheduleHeartbeat() {
        handler.removeCallbacksAndMessages(heartbeatToken)
        handler.postAtTime(
            object : Runnable {
                override fun run() {
                    if (client.isConnected) {
                        emitFrom(
                            this@GatewayService,
                            Protocol.Event.HEARTBEAT,
                            JSONObject()
                                .put("uptime_s", (SystemClock.elapsedRealtime() - startedAtMillis) / 1000)
                                .put("call_count", CallManager.snapshot().size),
                        )
                    }
                    handler.postAtTime(
                        this,
                        heartbeatToken,
                        SystemClock.uptimeMillis() + Protocol.HEARTBEAT_INTERVAL_MS,
                    )
                }
            },
            heartbeatToken,
            SystemClock.uptimeMillis() + Protocol.HEARTBEAT_INTERVAL_MS,
        )
    }

    // ---- notification ----------------------------------------------------------------------

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Gateway link",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = buildNotification("Starting…")
        // The typed overload exists from Q; on API 34+ the connectedDevice type also requires the
        // CHANGE_NETWORK_STATE prerequisite declared in the manifest, or this throws.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SimLink gateway")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown"
    } catch (e: Exception) {
        "unknown"
    }

    private fun log(message: String) = LogBuffer.append(message)

    companion object {
        const val EXTRA_SERVER_URL = "SERVER_URL"
        const val EXTRA_AUTH_TOKEN = "AUTH_TOKEN"

        private const val CHANNEL_ID = "simlink_gateway"
        private const val NOTIFICATION_ID = 101

        @Volatile
        private var instance: GatewayService? = null

        /**
         * Sends a fire-and-forget event. Events are dropped when the link is down — by design, see
         * PROTOCOL.md §5; the server re-syncs from the `connected` snapshot.
         */
        fun emit(event: String, fields: JSONObject) {
            val service = instance
            if (service == null) {
                LogBuffer.append("EVENT DROPPED (service not running): $event")
                return
            }
            emitFrom(service, event, fields)
        }

        private fun emitFrom(service: GatewayService, event: String, fields: JSONObject) {
            val frame = Protocol.event(event, System.currentTimeMillis(), fields)
            if (service.client.send(frame)) {
                service.log("SENT: $frame")
            } else {
                service.log("EVENT DROPPED (link down): $event")
            }
        }
    }
}
