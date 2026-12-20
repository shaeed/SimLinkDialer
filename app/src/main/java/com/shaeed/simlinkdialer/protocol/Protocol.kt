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

    const val VERSION = 1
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
    }

    object Event {
        const val CONNECTED = "connected"
        const val HEARTBEAT = "heartbeat"
        const val INCOMING_CALL = "incoming_call"
        const val CALL_STATE = "call_state"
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
)
