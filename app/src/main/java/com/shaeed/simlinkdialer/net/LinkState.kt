package com.shaeed.simlinkdialer.net

/**
 * What the link is doing, as one value.
 *
 * Exists because the ongoing notification used to be written only when a connection opened, so it
 * kept claiming "Connected to …" through every drop and reconnect afterwards. [GatewayClient] is
 * the only producer; the notification and the dashboard both read it, by way of
 * [com.shaeed.simlinkdialer.GatewayState], which is what keeps the two in step.
 */
sealed interface LinkState {

    /** Configured but not started, or stopped. */
    data object Idle : LinkState

    data class Connecting(val url: String) : LinkState

    data class Connected(val url: String) : LinkState

    /**
     * @param retryAtUptimeMs when the next attempt is due, on `SystemClock.uptimeMillis()` — the
     *   clock the handler itself fires on, so a countdown built from it cannot drift against the
     *   retry it is counting down to.
     */
    data class Retrying(val attempt: Int, val retryAtUptimeMs: Long) : LinkState

    /**
     * The server rejected the token; retrying fast would only load both ends. It still retries,
     * just at the maximum backoff, hence the deadline.
     */
    data class AuthRejected(val retryAtUptimeMs: Long) : LinkState

    /** The URL or token cannot be sent at all, so no retry is scheduled. */
    data class InvalidConfig(val reason: String) : LinkState

    companion object {
        /**
         * Text for the foreground notification.
         *
         * "Connected to <url>" is asserted by DEVICE_TEST_PLAN P1-UI-06, so that wording is
         * load-bearing. [Retrying] deliberately carries no countdown: the notification is not
         * redrawn every second, so a visible countdown would be wrong almost all the time.
         */
        fun notificationText(state: LinkState): String = when (state) {
            is Idle -> "Starting…"
            is Connecting -> "Connecting to ${state.url}"
            is Connected -> "Connected to ${state.url}"
            is Retrying -> "Disconnected, retrying (attempt ${state.attempt})"
            is AuthRejected -> "Auth rejected — check the token"
            is InvalidConfig -> "Not configured: ${state.reason}"
        }
    }
}
