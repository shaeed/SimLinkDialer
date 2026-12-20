package com.shaeed.simlinkdialer.protocol

import org.json.JSONArray
import org.json.JSONObject

/**
 * Wire format for the SimLink gateway protocol. See PROTOCOL.md — that document is the contract
 * the Asterisk server is built against, so keep the two in step.
 *
 * Pure Kotlin + org.json on purpose: everything here is unit-testable on the JVM.
 */
object Protocol {

    const val VERSION = 2
    const val HEARTBEAT_INTERVAL_MS = 15_000L
    const val REPLY_CACHE_SIZE = 32

    /** Protocol call states (§6 of PROTOCOL.md). */
    object State {
        const val IDLE = "IDLE"
        const val DIALING = "DIALING"
        const val RINGING = "RINGING"
        const val CALLING = "CALLING"
        const val CONNECTED = "CONNECTED"
        const val DISCONNECTED = "DISCONNECTED"
        const val BUSY = "BUSY"
        const val FAILED = "FAILED"
        const val HOLDING = "HOLDING"

        /** States a call cannot leave. */
        val TERMINAL = setOf(DISCONNECTED, BUSY, FAILED)
    }

    /** Stable error codes returned in `error`. */
    object Error {
        const val NO_CALL = "no_call"
        const val INVALID_PARAMS = "invalid_params"
        const val UNKNOWN_COMMAND = "unknown_command"
        const val NOT_ALLOWED = "not_allowed"
        const val PERMISSION_DENIED = "permission_denied"
        const val INTERNAL_ERROR = "internal_error"

        /** The device or this Android version cannot do it — see PROTOCOL.md §10. */
        const val NOT_SUPPORTED = "not_supported"

        /** Multi-SIM handset with no default voice SIM: the server must resend with `sim`. */
        const val SIM_REQUIRED = "sim_required"
    }

    object Cmd {
        const val DIAL = "dial"
        const val ANSWER = "answer"
        const val REJECT = "reject"
        const val HANGUP = "hangup"
        const val DTMF = "dtmf"
        const val CURRENT_CALL = "current_call"
        const val BATTERY = "battery"
        const val VERSION_INFO = "version"

        // Phase 2 — call control and audio routing.
        const val HOLD = "hold"
        const val RESUME = "resume"
        const val MUTE = "mute"
        const val AUDIO_ROUTE = "audio_route"
        const val SPEAKER = "speaker"

        // Phase 2 — device and network queries.
        const val SIM_INFO = "sim_info"
        const val NETWORK = "network"
        const val HEALTH = "health"
        const val CONFIG = "config"

        // Phase 3 — messaging and device data.
        const val SMS_SEND = "sms_send"
        const val USSD = "ussd"
        const val RECENT_CALLS = "recent_calls"
        const val RECENT_SMS = "recent_sms"
        const val LOOKUP_CONTACT = "lookup_contact"
    }

    object Event {
        const val CONNECTED = "connected"
        const val HEARTBEAT = "heartbeat"
        const val INCOMING_CALL = "incoming_call"
        const val CALL_STATE = "call_state"
        const val AUDIO_STATE = "audio_state"
        const val NETWORK = "network"
        const val BATTERY = "battery"
        const val HEALTH = "health"
        const val SMS = "sms"
        const val SMS_STATUS = "sms_status"
        const val USSD_RESULT = "ussd_result"
    }

    const val DIRECTION_IN = "incoming"
    const val DIRECTION_OUT = "outgoing"

    /** Digits Telecom will accept in a DTMF command. */
    private val DTMF_DIGITS = "0123456789*#ABCD".toSet()

    /** A frame received from the server. */
    sealed interface Inbound {
        /**
         * A well-formed command. [id] is null when the server omitted it, which means
         * "execute but do not reply".
         */
        data class Command(val id: Int?, val cmd: String, val args: JSONObject) : Inbound

        /** Unparseable or not a command; [reason] is for the log only. */
        data class Ignored(val reason: String) : Inbound
    }

    fun parse(text: String): Inbound = try {
        val obj = JSONObject(text)
        val cmd = obj.optString(KEY_CMD)
        when {
            cmd.isEmpty() -> Inbound.Ignored("no 'cmd' field")
            else -> Inbound.Command(
                id = if (obj.has(KEY_ID)) obj.optInt(KEY_ID) else null,
                cmd = cmd,
                args = obj,
            )
        }
    } catch (e: Exception) {
        Inbound.Ignored("malformed JSON: ${e.message}")
    }

    // ---- outbound frames -------------------------------------------------------------------

    /** `{"id":.., "status":"ok", ...fields}`. Returns null when no reply is owed. */
    fun okReply(id: Int?, fields: JSONObject? = null): JSONObject? =
        replyShell(id, "ok")?.also { shell -> fields?.let { copyInto(it, shell) } }

    /** `{"id":.., "status":"error", "error":".."}`. Returns null when no reply is owed. */
    fun errorReply(id: Int?, code: String): JSONObject? =
        replyShell(id, "error")?.put(KEY_ERROR, code)

    private fun replyShell(id: Int?, status: String): JSONObject? =
        if (id == null) null else JSONObject().put(KEY_ID, id).put(KEY_STATUS, status)

    /** `{"event":.., "timestamp":.., ...fields}` with the timestamp in Unix seconds. */
    fun event(name: String, nowMillis: Long, fields: JSONObject? = null): JSONObject =
        JSONObject()
            .put(KEY_EVENT, name)
            .put(KEY_TIMESTAMP, nowMillis / 1000)
            .also { shell -> fields?.let { copyInto(it, shell) } }

    fun callJson(call: CallSnapshot): JSONObject = JSONObject()
        .put(KEY_CALL_ID, call.callId)
        .put("number", call.number)
        .put(KEY_STATE, call.state)
        .put("direction", call.direction)
        .apply {
            if (call.needsPhoneAccount) put("needs_phone_account", true)
            call.disconnectCause?.let { put("disconnect_cause", it) }
            call.requestId?.let { put(KEY_REQUEST_ID, it) }
            call.simSlot?.let { put(KEY_SIM, it) }
        }

    fun callsArray(calls: List<CallSnapshot>): JSONArray {
        val array = JSONArray()
        calls.forEach { array.put(callJson(it)) }
        return array
    }

    fun callsField(calls: List<CallSnapshot>): JSONObject =
        JSONObject().put(KEY_CALLS, callsArray(calls))

    /**
     * Pulls the DTMF digits out of a command, accepting the `digits` field or the `digit` alias.
     * Returns null when absent or containing anything Telecom would refuse.
     */
    fun dtmfDigits(args: JSONObject): String? {
        val raw = args.optString("digits").ifEmpty { args.optString("digit") }
        if (raw.isEmpty()) return null
        return if (raw.all { it.uppercaseChar() in DTMF_DIGITS }) raw.uppercase() else null
    }

    /** `call_id` if the server sent one, else null — the caller then picks a default target. */
    fun callId(args: JSONObject): Int? = if (args.has(KEY_CALL_ID)) args.optInt(KEY_CALL_ID) else null

    /** SIM slot index if the server pinned one, else null meaning "the default SIM". */
    fun simSlot(args: JSONObject): Int? =
        if (args.has(KEY_SIM)) args.optInt(KEY_SIM, -1).takeIf { it >= 0 } else null

    /** Clamps a caller-supplied row limit into something a cursor query can serve. */
    fun limit(args: JSONObject, default: Int = DEFAULT_LIMIT, max: Int = MAX_LIMIT): Int =
        args.optInt("limit", default).coerceIn(1, max)

    /**
     * Reads a required boolean flag. Accepts a real JSON boolean or the strings "true"/"false",
     * since server-side JSON encoders differ; returns null when absent or unreadable.
     */
    fun boolArg(args: JSONObject, key: String): Boolean? = when (val value = args.opt(key)) {
        is Boolean -> value
        is String -> value.lowercase().toBooleanStrictOrNull()
        else -> null
    }

    private fun copyInto(from: JSONObject, to: JSONObject) {
        from.keys().forEach { to.put(it, from.get(it)) }
    }

    const val KEY_ID = "id"
    const val KEY_CMD = "cmd"
    const val KEY_STATUS = "status"
    const val KEY_ERROR = "error"
    const val KEY_EVENT = "event"
    const val KEY_TIMESTAMP = "timestamp"
    const val KEY_CALL_ID = "call_id"
    const val KEY_CALLS = "calls"
    const val KEY_STATE = "state"
    const val KEY_REQUEST_ID = "request_id"
    const val KEY_SIM = "sim"

    const val DEFAULT_LIMIT = 20
    const val MAX_LIMIT = 100
}

/** Immutable view of one call, as reported on the wire. */
data class CallSnapshot(
    val callId: Int,
    val number: String,
    val state: String,
    val direction: String,
    val needsPhoneAccount: Boolean = false,
    val disconnectCause: String? = null,
    val requestId: Int? = null,
    /** Slot index of the SIM carrying the call, or null when it cannot be determined. */
    val simSlot: Int? = null,
)
