package com.shaeed.simlinkdialer.net

import android.os.Handler
import com.shaeed.simlinkdialer.GatewaySettings
import com.shaeed.simlinkdialer.protocol.Protocol
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * The outbound WebSocket link to the Asterisk server (PROTOCOL.md §1).
 *
 * Owns one [OkHttpClient] for the process and reconnects with exponential backoff. The previous
 * socket is always cancelled before a new one opens, so repeated reconnects cannot stack
 * listeners.
 *
 * @param handler a main-looper handler; [onCommand] and [onOpened] are delivered on it so all
 *   downstream Telecom access stays single-threaded.
 * @param helloFrame builds the `connected` event. Called on the OkHttp thread inside `onOpen` and
 *   sent before anything else, so it is guaranteed to be the first frame on the connection.
 */
class GatewayClient(
    private val settings: GatewaySettings,
    private val handler: Handler,
    private val log: (String) -> Unit,
    private val helloFrame: () -> JSONObject,
    private val onOpened: () -> Unit,
    private val onCommand: (Protocol.Inbound.Command) -> Unit,
) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    /**
     * True only between `onOpen` and the socket closing. A non-null [webSocket] is not enough:
     * OkHttp accepts and queues frames during the TCP/upgrade phase, which would let a heartbeat
     * jump ahead of the `connected` event and would silently swallow events on a failed connect.
     */
    @Volatile
    private var open = false

    @Volatile
    private var shuttingDown = false

    private var attempt = 0
    private val reconnectToken = Any()

    val isConnected: Boolean get() = open

    /** Opens a connection now, replacing any existing one. Safe to call repeatedly. */
    fun connect() {
        handler.removeCallbacksAndMessages(reconnectToken)
        closeCurrent("replaced by a new connect()")
        if (shuttingDown) return

        val url = settings.serverUrl
        val request = Request.Builder()
            .url(url)
            .header("X-Device-Id", settings.deviceId)
            .header("X-Protocol-Version", Protocol.VERSION.toString())
            .apply {
                val token = settings.authToken
                if (token.isNotEmpty()) header("Authorization", "Bearer $token")
            }
            .build()

        log("CONNECTING to $url")
        webSocket = client.newWebSocket(request, Listener())
    }

    /** @return false when the link is not open; the frame is then dropped, per PROTOCOL.md §5. */
    fun send(frame: JSONObject): Boolean =
        if (open) webSocket?.send(frame.toString()) ?: false else false

    fun shutdown() {
        shuttingDown = true
        handler.removeCallbacksAndMessages(reconnectToken)
        closeCurrent("service stopping")
        client.dispatcher.executorService.shutdown()
    }

    private fun closeCurrent(reason: String) {
        open = false
        webSocket?.let {
            it.cancel()
            log("CLOSING previous socket: $reason")
        }
        webSocket = null
    }

    /**
     * @param credentialsRejected jump straight to the maximum delay — retrying a bad token every
     *   second only generates load on both ends.
     */
    private fun scheduleReconnect(credentialsRejected: Boolean) {
        if (shuttingDown) return
        open = false
        webSocket = null
        attempt++
        val delayMs = if (credentialsRejected) {
            MAX_BACKOFF_MS
        } else {
            min(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl (attempt - 1).coerceAtMost(6))
        }
        log("RECONNECTING in ${delayMs / 1000}s (attempt $attempt)")
        handler.postAtTime({ connect() }, reconnectToken, android.os.SystemClock.uptimeMillis() + delayMs)
    }

    private inner class Listener : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            attempt = 0
            log("CONNECTED (HTTP ${response.code})")
            // Sent straight from this thread, ahead of the `open` gate, so no event can precede it.
            val hello = helloFrame()
            webSocket.send(hello.toString())
            log("SENT: $hello")
            open = true
            handler.post(onOpened)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            log("RECV: $text")
            when (val inbound = Protocol.parse(text)) {
                is Protocol.Inbound.Command -> handler.post { onCommand(inbound) }
                is Protocol.Inbound.Ignored -> log("IGNORED frame (${inbound.reason})")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (this@GatewayClient.webSocket !== webSocket) return // superseded
            val code = response?.code
            val rejected = code == 401 || code == 403
            log("WS ERROR${if (code != null) " (HTTP $code)" else ""}: ${t.message}")
            if (rejected) log("AUTH REJECTED — check the token")
            scheduleReconnect(rejected)
        }

        /**
         * A server-initiated close needs the client's own close frame before `onClosed` fires.
         * Without this, a graceful server restart could leave the link half-closed until a ping
         * write fails.
         */
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            open = false
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (this@GatewayClient.webSocket !== webSocket) return // superseded
            log("WS CLOSED ($code ${reason.ifEmpty { "no reason" }})")
            scheduleReconnect(credentialsRejected = false)
        }
    }

    private companion object {
        const val PING_INTERVAL_SECONDS = 10L
        const val BASE_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 60_000L
    }
}
