package com.shaeed.simlinkdialer

import com.shaeed.simlinkdialer.protocol.FrameLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory log shown in the dashboard. Written from OkHttp threads, the main thread and Telecom
 * callbacks, so updates go through [update] rather than a read-modify-write of `value`.
 */
object LogBuffer {

    private const val MAX_LINES = 200

    /**
     * @param id monotonic, and the reason this is not a plain string: the dashboard keys both its
     *   list items and its auto-scroll on the newest line, and timestamped text repeats — two
     *   identical heartbeat-related lines in the same second are ordinary.
     * @param raw the whole frame, for lines that are one. Kept **beside** [text] rather than
     *   instead of it, so the raw-frames switch is a display setting the person can turn on and
     *   off over the same lines — and so a copied or shared log is always the redacted summary,
     *   whatever the switch happened to be showing when each line landed.
     */
    data class Line(val id: Long, val text: String, val raw: String? = null)

    private val nextId = AtomicLong(1)

    private val _logs = MutableStateFlow<List<Line>>(emptyList())
    val logs: StateFlow<List<Line>> = _logs.asStateFlow()

    fun append(message: String) = add(message, raw = null)

    /**
     * One frame, stored twice: the allowlisted summary and the frame itself.
     *
     * @param prefix "SENT: ", "RECV: " or a reason the frame never went out.
     */
    fun appendFrame(prefix: String, frame: String) =
        add(prefix + FrameLog.summarize(frame), raw = prefix + frame)

    private fun add(message: String, raw: String?) {
        val stamp = "[${timeFormat.get()!!.format(Date())}] "
        val line = Line(
            id = nextId.getAndIncrement(),
            text = stamp + message,
            raw = raw?.let { stamp + it },
        )
        _logs.update { current ->
            val next = current + line
            if (next.size > MAX_LINES) next.takeLast(MAX_LINES) else next
        }
    }

    fun clear() = _logs.update { emptyList() }

    /** SimpleDateFormat is not thread-safe. */
    private val timeFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm:ss", Locale.US)
    }
}
