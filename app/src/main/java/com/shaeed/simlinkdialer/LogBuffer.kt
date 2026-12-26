package com.shaeed.simlinkdialer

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
     */
    data class Line(val id: Long, val text: String)

    private val nextId = AtomicLong(1)

    private val _logs = MutableStateFlow<List<Line>>(emptyList())
    val logs: StateFlow<List<Line>> = _logs.asStateFlow()

    fun append(message: String) {
        val line = Line(
            id = nextId.getAndIncrement(),
            text = "[${timeFormat.get()!!.format(Date())}] $message",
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
