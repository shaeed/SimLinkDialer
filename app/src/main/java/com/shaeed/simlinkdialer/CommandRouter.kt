package com.shaeed.simlinkdialer

import android.content.Context
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.telecom.TelecomManager
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONObject

/**
 * Executes server commands and produces the reply frame (PROTOCOL.md §2-§3).
 *
 * Holds a small per-connection reply cache so a retried `id` replays its reply instead of
 * re-executing — without it a retried `dial` would place a second call.
 *
 * Must be driven from the main thread: it touches Telecom `Call` objects.
 */
class CommandRouter(
    private val context: Context,
    private val appVersion: String,
    private val deviceId: String,
    private val log: (String) -> Unit,
) {

    private val replyCache = object : LinkedHashMap<Int, JSONObject>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: Map.Entry<Int, JSONObject>) =
            size > Protocol.REPLY_CACHE_SIZE
    }

    /** Called on every reconnect — ids are only unique within a connection. */
    fun resetCache() = replyCache.clear()

    /** @return the frame to send back, or null when the command carried no `id`. */
    fun handle(command: Protocol.Inbound.Command): JSONObject? {
        command.id?.let { id ->
            replyCache[id]?.let {
                log("DUPLICATE id=$id, replaying cached reply")
                return it
            }
        }
        val reply = execute(command)
        if (command.id != null && reply != null) replyCache[command.id] = reply
        return reply
    }

    private fun execute(command: Protocol.Inbound.Command): JSONObject? {
        val id = command.id
        val args = command.args
        return when (command.cmd) {
            Protocol.Cmd.DIAL -> dial(id, args)
            Protocol.Cmd.ANSWER -> opReply(id, CallManager.answer(Protocol.callId(args)))
            Protocol.Cmd.REJECT -> opReply(id, CallManager.reject(Protocol.callId(args)))
            Protocol.Cmd.HANGUP -> opReply(id, CallManager.hangup(Protocol.callId(args)))
            Protocol.Cmd.DTMF -> dtmf(id, args)
            Protocol.Cmd.CURRENT_CALL ->
                Protocol.okReply(id, Protocol.callsField(CallManager.snapshot()))
            Protocol.Cmd.BATTERY -> Protocol.okReply(id, battery())
            Protocol.Cmd.VERSION_INFO -> Protocol.okReply(id, versionInfo())
            else -> {
                log("UNKNOWN COMMAND: ${command.cmd}")
                Protocol.errorReply(id, Protocol.Error.UNKNOWN_COMMAND)
            }
        }
    }

    private fun dial(id: Int?, args: JSONObject): JSONObject? {
        val number = args.optString("number").trim()
        if (number.isEmpty()) return Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)

        // Registered before placing the call: Telecom can call back synchronously.
        CallManager.expectDialedCall(id)
        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        return try {
            telecomManager.placeCall(Uri.fromParts("tel", number, null), null)
            log("DIAL $number (request id=$id)")
            Protocol.okReply(id)
        } catch (e: SecurityException) {
            CallManager.expectDialedCall(null)
            log("DIAL REFUSED: ${e.message}")
            Protocol.errorReply(id, Protocol.Error.PERMISSION_DENIED)
        } catch (e: Exception) {
            CallManager.expectDialedCall(null)
            log("DIAL FAILED: ${e.message}")
            Protocol.errorReply(id, Protocol.Error.INTERNAL_ERROR)
        }
    }

    private fun dtmf(id: Int?, args: JSONObject): JSONObject? {
        val digits = Protocol.dtmfDigits(args)
            ?: return Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)
        return opReply(id, CallManager.sendDtmf(digits, Protocol.callId(args)))
    }

    private fun opReply(id: Int?, result: CallOpResult): JSONObject? = when (result) {
        CallOpResult.OK -> Protocol.okReply(id)
        CallOpResult.NO_CALL -> Protocol.errorReply(id, Protocol.Error.NO_CALL)
        CallOpResult.NOT_ALLOWED -> Protocol.errorReply(id, Protocol.Error.NOT_ALLOWED)
    }

    private fun battery(): JSONObject {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return JSONObject()
            .put("battery_level", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("charging", bm.isCharging)
    }

    private fun versionInfo(): JSONObject = JSONObject()
        .put("protocol_version", Protocol.VERSION)
        .put("app_version", appVersion)
        .put("device_id", deviceId)
        .put("sdk_int", Build.VERSION.SDK_INT)
}
