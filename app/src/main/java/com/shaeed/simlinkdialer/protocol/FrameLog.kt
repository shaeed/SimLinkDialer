package com.shaeed.simlinkdialer.protocol

import org.json.JSONObject

/**
 * How a wire frame is written to the in-app log.
 *
 * The log used to print whole frames, which put caller numbers, SMS bodies and contact names on a
 * screen that is typically left open next to the handset while the gateway runs. Only structural
 * fields come through [summarize]; the raw frame is still available behind the dashboard's
 * "Show raw frames" toggle, which is off by default.
 */
object FrameLog {

    /**
     * Fields that cannot identify anyone. Iteration order is insertion order, so the summary reads
     * the same way every time.
     */
    private val ALLOWED = linkedSetOf(
        "cmd",
        "event",
        "id",
        "request_id",
        "status",
        "error",
        "call_id",
        "state",
        "direction",
        "sim",
        "route",
        "muted",
    )

    /** @param raw a frame as it went on or came off the wire. */
    fun summarize(raw: String): String = try {
        summarize(JSONObject(raw))
    } catch (e: Exception) {
        "unparsed frame (${raw.length} chars)"
    }

    fun summarize(frame: JSONObject): String {
        val shown = ALLOWED.filter { frame.has(it) }.joinToString(" ") { "$it=${frame.opt(it)}" }
        val hidden = frame.keys().asSequence().count { it !in ALLOWED }
        return when {
            shown.isEmpty() && hidden == 0 -> "empty frame"
            shown.isEmpty() -> "frame ($hidden field(s) hidden)"
            hidden == 0 -> shown
            else -> "$shown (+$hidden hidden)"
        }
    }

    /**
     * A phone number for the log. Enough to tell two calls apart, not enough to be a phone number:
     * the same screen is shown in screenshots and over someone's shoulder.
     */
    fun redactNumber(number: String): String {
        val trimmed = number.trim()
        return if (trimmed.count { it.isDigit() } <= 4) "***" else "***${trimmed.takeLast(3)}"
    }
}
