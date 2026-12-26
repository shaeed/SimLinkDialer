package com.shaeed.simlinkdialer.net

import android.os.Handler
import android.os.SystemClock
import com.shaeed.simlinkdialer.GatewaySettings
import com.shaeed.simlinkdialer.protocol.FrameLog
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
 * Owns one [OkHttpClient] for the process and reconnects with exponential backoff. Every socket is
 * opened with a generation stamped onto its listener, so callbacks from a socket that has since
 * been replaced are ignored outright — identity checks alone could not cover `onOpen`, which can in
 * principle run before `newWebSocket` has even returned.
 *
 * @param handler a main-looper handler; [onCommand], [onOpened] and [onStateChanged] are delivered
 *   on it so all downstream Telecom access stays single-threaded.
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
    private val onStateChanged: (LinkState) -> Unit = {},
) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    /**
     * Bumped every time a socket is abandoned. A listener only acts while its own generation is
     * current, which is what keeps a cancelled socket's late `onFailure` from scheduling a
     * reconnect on top of the connection that replaced it.
     */
    @Volatile
    private var generation = 0L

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
        val token = settings.authToken

        // Checked rather than caught, because a bad value is configuration and not a transient
        // failure: retrying it every minute would never fix it. The UI refuses to save one, so
        // reaching here means it was persisted by an older build.
        val invalid = ServerUrl.reason(url) ?: AuthToken.reason(token)
        if (invalid != null) {
            log("NOT CONNECTING — $invalid")
            publish(LinkState.InvalidConfig(invalid))
            return
        }

        val request = try {
            Request.Builder()
                .url(url)
                .header("X-Device-Id", settings.deviceId)
                .header("X-Protocol-Version", Protocol.VERSION.toString())
                .apply { if (token.isNotEmpty()) header("Authorization", "Bearer $token") }
                .build()
        } catch (e: IllegalArgumentException) {
            // Belt and braces: whatever OkHttp rejects that the checks above did not anticipate
            // must not take the service down with it. Never log the token itself.
            log("NOT CONNECTING — the server URL or token was rejected by the HTTP client")
            publish(LinkState.InvalidConfig("URL or token rejected"))
            return
        }

        log("CONNECTING to $url")
        publish(LinkState.Connecting(url))
        webSocket = client.newWebSocket(request, Listener(generation, url))
    }

    /** @return false when the link is not open; the frame is then dropped, per PROTOCOL.md §5. */
    fun send(frame: JSONObject): Boolean =
        if (open) webSocket?.send(frame.toString()) ?: false else false

    fun shutdown() {
        shuttingDown = true
        handler.removeCallbacksAndMessages(reconnectToken)
        closeCurrent("service stopping")
        publish(LinkState.Idle)
        client.dispatcher.executorService.shutdown()
    }

    /** How a frame appears in the in-app log: structure always, contents only when asked for. */
    fun frameLogText(frame: String): String =
        if (settings.logRawFrames) frame else FrameLog.summarize(frame)

    private fun closeCurrent(reason: String) {
        open = false
        val previous = webSocket
        // Dropped and retired before cancel(), so the callbacks cancel() triggers are already out
        // of date by the time they arrive.
        webSocket = null
        generation++
        previous?.let {
            it.cancel()
            log("CLOSING previous socket: $reason")
        }
    }

    private fun publish(state: LinkState) = handler.post { onStateChanged(state) }

    /**
     * @param credentialsRejected jump straight to the maximum delay — retrying a bad token every
     *   second only generates load on both ends.
     */
    private fun scheduleReconnect(credentialsRejected: Boolean) {
        if (shuttingDown) return
        open = false
        webSocket = null
        generation++
        attempt++
        val delayMs = if (credentialsRejected) {
            MAX_BACKOFF_MS
        } else {
            min(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl (attempt - 1).coerceAtMost(6))
        }
        // One deadline for both the state and the handler, so the dashboard's countdown cannot
        // drift against the retry it is counting down to.
        val retryAt = SystemClock.uptimeMillis() + delayMs
        log("RECONNECTING in ${delayMs / 1000}s (attempt $attempt)")
        publish(
            if (credentialsRejected) {
                LinkState.AuthRejected(retryAt)
            } else {
                LinkState.Retrying(attempt, retryAt)
            },
        )
        handler.postAtTime({ connect() }, reconnectToken, retryAt)
    }

    private inner class Listener(
        private val generation: Long,
        /** Captured, so the notification names the server this socket actually reached. */
        private val url: String,
    ) : WebSocketListener() {

        /** False once this socket has been replaced; its callbacks are then history. */
        private val current: Boolean get() = generation == this@GatewayClient.generation

        override fun onOpen(webSocket: WebSocket, response: Response) {
            // Generations are bumped from both the main and OkHttp threads, so a failure racing a
            // manual reconnect can open a socket nobody is going to use. Leaving it would hold a
            // second connection open on the server, which the harness reports as a violation.
            if (!current) {
                webSocket.cancel()
                return
            }
            attempt = 0
            log("CONNECTED (HTTP ${response.code})")
            // Sent straight from this thread, ahead of the `open` gate, so no event can precede it.
            val hello = helloFrame()
            webSocket.send(hello.toString())
            log("SENT: ${frameLogText(hello.toString())}")
            open = true
            publish(LinkState.Connected(url))
            handler.post(onOpened)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!current) return
            log("RECV: ${frameLogText(text)}")
            when (val inbound = Protocol.parse(text)) {
                is Protocol.Inbound.Command -> handler.post { onCommand(inbound) }
                is Protocol.Inbound.Ignored -> log("IGNORED frame (${inbound.reason})")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (!current) return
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
            if (!current) return
            open = false
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (!current) return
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
