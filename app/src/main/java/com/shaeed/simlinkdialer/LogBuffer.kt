package com.shaeed.simlinkdialer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-memory log shown in the dashboard. Written from OkHttp threads, the main thread and Telecom
 * callbacks, so updates go through [update] rather than a read-modify-write of `value`.
 */
object LogBuffer {

    private const val MAX_LINES = 200

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    fun append(message: String) {
        val stamped = "[${timeFormat.get()!!.format(Date())}] $message"
        _logs.update { current ->
            val next = current + stamped
            if (next.size > MAX_LINES) next.takeLast(MAX_LINES) else next
        }
    }

    fun clear() = _logs.update { emptyList() }

    /** SimpleDateFormat is not thread-safe. */
    private val timeFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm:ss", Locale.US)
    }
}
