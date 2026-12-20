package com.shaeed.simlinkdialer.device

/**
 * Rate limit for change-driven events (PROTOCOL.md §9). Signal-strength callbacks fire many times
 * a second, which would otherwise flood the link.
 *
 * Pure: the caller supplies the clock, so this is JVM-testable.
 *
 * @param minIntervalMs the shortest gap between two emissions.
 */
class Throttle(private val minIntervalMs: Long) {

    /** Null until the first emission. A sentinel long would overflow the subtraction below. */
    private var lastEmitMillis: Long? = null
    private var lastPayload: Any? = null
    private var hasEmitted = false

    /**
     * @param payload a value that compares equal when nothing meaningful changed; an unchanged
     *   payload is never re-emitted, however much time has passed.
     * @return true when the caller should emit.
     */
    fun shouldEmit(payload: Any, nowMillis: Long): Boolean {
        if (hasEmitted && payload == lastPayload) return false
        val last = lastEmitMillis
        if (last != null && nowMillis - last < minIntervalMs) return false
        lastEmitMillis = nowMillis
        lastPayload = payload
        hasEmitted = true
        return true
    }

    /** Forces the next [shouldEmit] to pass — used when a connection opens. */
    fun reset() {
        lastEmitMillis = null
        lastPayload = null
        hasEmitted = false
    }
}
