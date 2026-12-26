package com.shaeed.simlinkdialer

import android.content.Context
import android.net.Uri
import android.telecom.TelecomManager
import com.shaeed.simlinkdialer.data.CallLogReader
import com.shaeed.simlinkdialer.data.ContactsLookup
import com.shaeed.simlinkdialer.data.SmsInboxReader
import com.shaeed.simlinkdialer.device.AudioRoutes
import com.shaeed.simlinkdialer.device.BatteryMonitor
import com.shaeed.simlinkdialer.device.DeviceInfo
import com.shaeed.simlinkdialer.device.NetworkMonitor
import com.shaeed.simlinkdialer.device.Permissions
import com.shaeed.simlinkdialer.device.SimInfo
import com.shaeed.simlinkdialer.messaging.SmsGateway
import com.shaeed.simlinkdialer.messaging.UssdRunner
import com.shaeed.simlinkdialer.protocol.FrameLog
import com.shaeed.simlinkdialer.protocol.Protocol
import org.json.JSONObject

/**
 * Executes server commands and produces the reply frame (PROTOCOL.md §2-§3).
 *
 * Holds a small per-connection reply cache so a retried `id` replays its reply instead of
 * re-executing — without it a retried `dial` would place a second call, or a retried `sms_send`
 * would send a second message.
 *
 * Must be driven from the main thread: it touches Telecom `Call` objects.
 */
class CommandRouter(
    private val context: Context,
    private val appVersion: String,
    private val deviceId: String,
    private val simInfo: SimInfo,
    private val networkMonitor: NetworkMonitor,
    private val batteryMonitor: BatteryMonitor,
    private val smsGateway: SmsGateway,
    private val ussdRunner: UssdRunner,
    private val health: () -> JSONObject,
    private val config: () -> JSONObject,
    private val log: (String) -> Unit,
) {

    private val callLogReader = CallLogReader(context, simInfo)
    private val smsInboxReader = SmsInboxReader(context)
    private val contactsLookup = ContactsLookup(context)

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
        val reply = try {
            execute(command)
        } catch (e: Exception) {
            // Commands run on the main looper: an uncaught provider or telephony exception would
            // kill the gateway process, possibly mid-call. The server gets an error instead.
            log("COMMAND FAILED (${command.cmd}): ${e.javaClass.simpleName} ${e.message}")
            return Protocol.errorReply(command.id, Protocol.Error.INTERNAL_ERROR)
        }
        // internal_error is deliberately not cached, so a retry is free to try again.
        if (command.id != null && reply != null) replyCache[command.id] = reply
        return reply
    }

    private fun execute(command: Protocol.Inbound.Command): JSONObject? {
        val id = command.id
        val args = command.args
        return when (command.cmd) {
            // ---- call control
            Protocol.Cmd.DIAL -> dial(id, args)
            Protocol.Cmd.ANSWER -> opReply(id, CallManager.answer(Protocol.callId(args)))
            Protocol.Cmd.REJECT -> opReply(id, CallManager.reject(Protocol.callId(args)))
            Protocol.Cmd.HANGUP -> opReply(id, CallManager.hangup(Protocol.callId(args)))
            Protocol.Cmd.HOLD -> opReply(id, CallManager.hold(Protocol.callId(args)))
            Protocol.Cmd.RESUME -> opReply(id, CallManager.resume(Protocol.callId(args)))
            Protocol.Cmd.DTMF -> dtmf(id, args)

            // ---- audio routing (PROTOCOL.md §8)
            Protocol.Cmd.MUTE -> mute(id, args)
            Protocol.Cmd.AUDIO_ROUTE -> audioRoute(id, args)
            Protocol.Cmd.SPEAKER -> speaker(id, args)

            // ---- queries
            Protocol.Cmd.CURRENT_CALL ->
                Protocol.okReply(id, Protocol.callsField(CallManager.snapshot()))
            Protocol.Cmd.BATTERY -> Protocol.okReply(id, batteryMonitor.snapshot())
            Protocol.Cmd.VERSION_INFO ->
                Protocol.okReply(id, DeviceInfo.json(context, appVersion, deviceId))
            Protocol.Cmd.SIM_INFO -> simInfoReply(id)
            Protocol.Cmd.NETWORK -> networkReply(id, args)
            Protocol.Cmd.HEALTH -> Protocol.okReply(id, health())
            Protocol.Cmd.CONFIG -> Protocol.okReply(id, config())

            // ---- device data
            Protocol.Cmd.RECENT_CALLS -> recentCalls(id, args)
            Protocol.Cmd.RECENT_SMS -> recentSms(id, args)
            Protocol.Cmd.LOOKUP_CONTACT -> lookupContact(id, args)

            // ---- messaging
            Protocol.Cmd.SMS_SEND -> smsSend(id, args)
            Protocol.Cmd.USSD -> ussd(id, args)

            else -> {
                log("UNKNOWN COMMAND: ${command.cmd}")
                Protocol.errorReply(id, Protocol.Error.UNKNOWN_COMMAND)
            }
        }
    }

    // ---- call control ------------------------------------------------------------------------

    private fun dial(id: Int?, args: JSONObject): JSONObject? {
        val number = args.optString("number").trim()
        if (number.isEmpty()) return Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)

        val slot = Protocol.simSlot(args)
        val extras = android.os.Bundle()
        if (slot != null) {
            if (!simInfo.supportsSimSelection()) {
                return Protocol.errorReply(id, Protocol.Error.NOT_SUPPORTED)
            }
            val handle = simInfo.phoneAccountForSlot(slot)
                ?: return Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)
            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
        } else if (simInfo.needsExplicitSim()) {
            // Otherwise Telecom parks the call in its account picker and nothing ever happens.
            log("DIAL REJECTED: multi-SIM with no default voice SIM")
            return Protocol.errorReply(id, Protocol.Error.SIM_REQUIRED)
        }

        // Registered before placing the call: Telecom can call back synchronously.
        CallManager.expectDialedCall(id)
        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        return try {
            telecomManager.placeCall(Uri.fromParts("tel", number, null), extras)
            log("DIAL ${FrameLog.redactNumber(number)} (sim=$slot, request id=$id)")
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

    // ---- audio -------------------------------------------------------------------------------

    private fun mute(id: Int?, args: JSONObject): JSONObject? {
        val enabled = Protocol.boolArg(args, "enabled")
            ?: return Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)
        return if (CallControlService.setMuted(enabled)) {
            Protocol.okReply(id)
        } else {
            Protocol.errorReply(id, Protocol.Error.NO_CALL)
        }
    }

    private fun audioRoute(id: Int?, args: JSONObject): JSONObject? {
        val route = AudioRoutes.route(args.optString("route"))
            ?: return Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)
        return applyRoute(id, route)
    }

    /** The spec's `speaker(enabled)`, expressed as a route change. */
    private fun speaker(id: Int?, args: JSONObject): JSONObject? {
        val enabled = Protocol.boolArg(args, "enabled")
            ?: return Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)
        return applyRoute(id, AudioRoutes.speakerRoute(enabled))
    }

    private fun applyRoute(id: Int?, route: Int): JSONObject? = when {
        CallControlService.instance == null -> Protocol.errorReply(id, Protocol.Error.NO_CALL)
        CallControlService.setAudioRoute(route) -> Protocol.okReply(id)
        // The service is bound but the handset has no such output.
        else -> Protocol.errorReply(id, Protocol.Error.NOT_SUPPORTED)
    }

    // ---- queries -----------------------------------------------------------------------------

    private fun simInfoReply(id: Int?): JSONObject? =
        if (simInfo.canRead()) {
            Protocol.okReply(id, simInfo.json())
        } else {
            Protocol.errorReply(id, Protocol.Error.PERMISSION_DENIED)
        }

    private fun networkReply(id: Int?, args: JSONObject): JSONObject? =
        if (Permissions.has(context, android.Manifest.permission.READ_PHONE_STATE)) {
            Protocol.okReply(id, networkMonitor.snapshot(Protocol.simSlot(args)))
        } else {
            Protocol.errorReply(id, Protocol.Error.PERMISSION_DENIED)
        }

    // ---- device data -------------------------------------------------------------------------

    private fun recentCalls(id: Int?, args: JSONObject): JSONObject? =
        if (callLogReader.canRead()) {
            Protocol.okReply(id, callLogReader.recent(Protocol.limit(args)))
        } else {
            Protocol.errorReply(id, Protocol.Error.PERMISSION_DENIED)
        }

    private fun recentSms(id: Int?, args: JSONObject): JSONObject? =
        if (smsInboxReader.canRead()) {
            Protocol.okReply(id, smsInboxReader.recent(Protocol.limit(args)))
        } else {
            Protocol.errorReply(id, Protocol.Error.PERMISSION_DENIED)
        }

    private fun lookupContact(id: Int?, args: JSONObject): JSONObject? {
        val number = args.optString("number").trim()
        if (number.isEmpty()) return Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)
        if (!contactsLookup.canRead()) {
            return Protocol.errorReply(id, Protocol.Error.PERMISSION_DENIED)
        }
        return Protocol.okReply(id, contactsLookup.lookup(number))
    }

    // ---- messaging ---------------------------------------------------------------------------

    private fun smsSend(id: Int?, args: JSONObject): JSONObject? {
        val to = args.optString("to").trim()
        val text = args.optString("text")
        return when (smsGateway.send(id, to, text, Protocol.simSlot(args))) {
            SmsGateway.Result.OK -> Protocol.okReply(id)
            SmsGateway.Result.INVALID -> Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)
            SmsGateway.Result.PERMISSION_DENIED ->
                Protocol.errorReply(id, Protocol.Error.PERMISSION_DENIED)
            SmsGateway.Result.NOT_SUPPORTED -> Protocol.errorReply(id, Protocol.Error.NOT_SUPPORTED)
        }
    }

    private fun ussd(id: Int?, args: JSONObject): JSONObject? {
        val code = args.optString("code").trim()
        return when (ussdRunner.send(id, code, Protocol.simSlot(args))) {
            UssdRunner.Result.OK -> Protocol.okReply(id)
            UssdRunner.Result.INVALID -> Protocol.errorReply(id, Protocol.Error.INVALID_PARAMS)
            UssdRunner.Result.PERMISSION_DENIED ->
                Protocol.errorReply(id, Protocol.Error.PERMISSION_DENIED)
            UssdRunner.Result.NOT_SUPPORTED -> Protocol.errorReply(id, Protocol.Error.NOT_SUPPORTED)
        }
    }

    private fun opReply(id: Int?, result: CallOpResult): JSONObject? = when (result) {
        CallOpResult.OK -> Protocol.okReply(id)
        CallOpResult.NO_CALL -> Protocol.errorReply(id, Protocol.Error.NO_CALL)
        CallOpResult.NOT_ALLOWED -> Protocol.errorReply(id, Protocol.Error.NOT_ALLOWED)
    }
}
