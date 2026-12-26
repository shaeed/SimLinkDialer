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
import com.shaeed.simlinkdialer.device.BatteryMonitor
import com.shaeed.simlinkdialer.device.DeviceInfo
import com.shaeed.simlinkdialer.device.NetworkMonitor
import com.shaeed.simlinkdialer.device.Permissions
import com.shaeed.simlinkdialer.device.SimInfo
import com.shaeed.simlinkdialer.device.Throttle
import com.shaeed.simlinkdialer.messaging.SmsGateway
import com.shaeed.simlinkdialer.messaging.UssdRunner
import com.shaeed.simlinkdialer.net.GatewayClient
import com.shaeed.simlinkdialer.net.LinkState
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONArray
import org.json.JSONObject

/**
 * Always-on half of the gateway: owns the WebSocket link, the heartbeat, the device monitors and
 * command dispatch.
 *
 * Deliberately separate from [CallControlService]. Android binds an `InCallService` only while
 * calls exist, so the socket cannot live there — it would drop between calls. Do not merge the two
 * to "match" the single box in the project spec.
 */
class GatewayService : Service() {

    private lateinit var settings: GatewaySettings
    private lateinit var simInfo: SimInfo
    private lateinit var networkMonitor: NetworkMonitor
    private lateinit var batteryMonitor: BatteryMonitor
    private lateinit var smsGateway: SmsGateway
    private lateinit var ussdRunner: UssdRunner
    private lateinit var router: CommandRouter
    private lateinit var client: GatewayClient

    private val handler = Handler(Looper.getMainLooper())
    private var startedAtMillis = 0L

    /** Guards the notification: a state change posted to the looper can outlive the service. */
    private var destroyed = false
    private val healthThrottle = Throttle(HEALTH_MIN_INTERVAL_MS)

    private val heartbeatToken = Any()

    override fun onCreate() {
        super.onCreate()
        instance = this
        GatewayState.onServiceStarted()
        startedAtMillis = SystemClock.elapsedRealtime()
        settings = GatewaySettings(this)
        simInfo = SimInfo(this)

        // Lets CallManager stamp `sim` onto call events without needing a Context of its own.
        CallManager.simSlotResolver = { handle -> simInfo.slotForPhoneAccount(handle) }

        networkMonitor = NetworkMonitor(
            context = this,
            simInfo = simInfo,
            emit = { emit(Protocol.Event.NETWORK, it) },
            log = ::log,
            publish = GatewayState::onSimStatus,
            publishSlots = GatewayState::onSimSlots,
        )
        batteryMonitor = BatteryMonitor(
            context = this,
            emit = { emit(Protocol.Event.BATTERY, it) },
            publish = GatewayState::onBattery,
        )
        smsGateway = SmsGateway(this, simInfo, ::emitEvent, ::log)
        ussdRunner = UssdRunner(this, simInfo, handler, ::emitEvent, ::log)

        router = CommandRouter(
            context = this,
            appVersion = appVersion(),
            deviceId = settings.deviceId,
            simInfo = simInfo,
            networkMonitor = networkMonitor,
            batteryMonitor = batteryMonitor,
            smsGateway = smsGateway,
            ussdRunner = ussdRunner,
            health = ::healthJson,
            config = ::configJson,
            log = ::log,
        )
        client = GatewayClient(
            settings = settings,
            handler = handler,
            log = ::log,
            logFrame = LogBuffer::appendFrame,
            helloFrame = ::helloFrame,
            onOpened = ::onLinkOpened,
            onCommand = ::onCommand,
            onStateChanged = ::onLinkStateChanged,
        )

        startForegroundNotification()
        networkMonitor.start()
        batteryMonitor.start()
        smsGateway.start()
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
        destroyed = true
        // Set here rather than left to the Idle that shutdown() publishes: that one is posted to
        // the looper and arrives after `destroyed`, so the dashboard would stay on "Connected".
        GatewayState.onServiceStopped()
        handler.removeCallbacksAndMessages(heartbeatToken)
        networkMonitor.stop()
        batteryMonitor.stop()
        smsGateway.stop()
        client.shutdown()
        CallManager.simSlotResolver = null
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---- link lifecycle --------------------------------------------------------------------

    /**
     * The first frame on a new connection, built on the OkHttp thread. The call snapshot lets the
     * server recover if the link dropped mid-call, since events are never queued while offline;
     * the SIM list saves it a follow-up query for its own trunks.
     */
    private fun helloFrame(): JSONObject = Protocol.event(
        Protocol.Event.CONNECTED,
        System.currentTimeMillis(),
        DeviceInfo.json(this, appVersion(), settings.deviceId)
            .put(Protocol.KEY_CALLS, Protocol.callsArray(CallManager.snapshot()))
            .put("sims", simInfo.json().optJSONArray("sims") ?: JSONArray()),
    )

    /** Main-thread follow-up, ordered before any command because both are posted to the looper. */
    private fun onLinkOpened() {
        router.resetCache()
        // A fresh connection should see current readings, not whatever the throttles remember.
        networkMonitor.resetThrottles()
        batteryMonitor.resetThrottle()
        healthThrottle.reset()
        emitHealth()
    }

    /**
     * The only writer of the notification text. It used to be set from [onLinkOpened] alone, so it
     * went on claiming "Connected to …" through every drop and every reconnect after the first.
     */
    private fun onLinkStateChanged(state: LinkState) {
        // A state posted before onDestroy can arrive after it; letting it through would undo the
        // Idle that onDestroy just set.
        if (destroyed) return
        GatewayState.onLinkState(state)
        updateNotification(LinkState.notificationText(state))
    }

    private fun onCommand(command: Protocol.Inbound.Command) {
        val reply = router.handle(command)
        if (reply != null && !client.send(reply)) {
            LogBuffer.appendFrame("REPLY DROPPED (link down): ", reply.toString())
        }
    }

    private fun scheduleHeartbeat() {
        handler.removeCallbacksAndMessages(heartbeatToken)
        handler.postAtTime(
            object : Runnable {
                override fun run() {
                    if (client.isConnected) {
                        emit(
                            Protocol.Event.HEARTBEAT,
                            JSONObject()
                                .put("uptime_s", uptimeSeconds())
                                .put("call_count", CallManager.snapshot().size),
                        )
                        emitHealth()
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

    // ---- health and config -------------------------------------------------------------------

    private fun uptimeSeconds(): Long = (SystemClock.elapsedRealtime() - startedAtMillis) / 1000

    /**
     * Everything the server needs to tell "the gateway is idle" from "the gateway is broken":
     * a revoked permission or a lost dialer role silently disables call control.
     */
    private fun healthJson(): JSONObject = JSONObject()
        .put("link", if (client.isConnected) "up" else "down")
        .put("uptime_s", uptimeSeconds())
        .put("call_count", CallManager.snapshot().size)
        .put("dialer_role", Permissions.hasDialerRole(this))
        .put("doze_exempt", Permissions.isDozeExempt(this))
        .put("missing_permissions", JSONArray(Permissions.missing(this)))

    /** Rides along with the heartbeat, but only when something changed and at most once a minute. */
    private fun emitHealth() {
        val health = healthJson()
        val key = listOf(
            health.optString("link"),
            health.optBoolean("dialer_role"),
            health.optBoolean("doze_exempt"),
            health.optJSONArray("missing_permissions").toString(),
        )
        if (healthThrottle.shouldEmit(key, System.currentTimeMillis())) {
            emit(Protocol.Event.HEALTH, health)
        }
    }

    /** Read-only, and never the auth token. */
    private fun configJson(): JSONObject = JSONObject()
        .put("server_url", settings.serverUrl)
        .put("protocol_version", Protocol.VERSION)
        .put("heartbeat_interval_s", Protocol.HEARTBEAT_INTERVAL_MS / 1000)
        .put("device_id", settings.deviceId)
        .put("auth_token_set", settings.authToken.isNotEmpty())

    // ---- notification ----------------------------------------------------------------------

    private fun startForegroundNotification() {
        // minSdk is 26, so a channel is always required.
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Gateway link",
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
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
        if (destroyed) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown"
    } catch (e: Exception) {
        "unknown"
    }

    private fun log(message: String) = LogBuffer.append(message)

    /** Instance-scoped emit, for the monitors wired up in [onCreate]. */
    private fun emitEvent(event: String, fields: JSONObject) = emitFrom(this, event, fields)

    private fun emit(event: String, fields: JSONObject) = emitFrom(this, event, fields)

    companion object {
        const val EXTRA_SERVER_URL = "SERVER_URL"
        const val EXTRA_AUTH_TOKEN = "AUTH_TOKEN"

        private const val CHANNEL_ID = "simlink_gateway"
        private const val NOTIFICATION_ID = 101
        private const val HEALTH_MIN_INTERVAL_MS = 60_000L

        @Volatile
        private var instance: GatewayService? = null

        /**
         * Sends a fire-and-forget event. Events are dropped when the link is down — by design, see
         * PROTOCOL.md §5; the server re-syncs from the `connected` snapshot, and for inbound SMS
         * from `recent_sms`.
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
                // Heartbeats are never logged. There is one every 15 s and the buffer holds 200
                // lines, so logging them would quietly evict everything worth reading; filtering
                // them at display time would not, because they would already have done the damage.
                if (event != Protocol.Event.HEARTBEAT) {
                    LogBuffer.appendFrame("SENT: ", frame.toString())
                }
            } else {
                service.log("EVENT DROPPED (link down): $event")
            }
        }
    }
}
