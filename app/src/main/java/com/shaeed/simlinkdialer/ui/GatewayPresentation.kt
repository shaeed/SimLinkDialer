package com.shaeed.simlinkdialer.ui

import com.shaeed.simlinkdialer.net.LinkState

/** How a row or card reads, without naming a colour: the theme decides that. */
enum class Severity { OK, WARN, ERROR, NEUTRAL }

data class LinkCard(val title: String, val detail: String?, val severity: Severity)

/** The one fix a checklist row offers. */
enum class FixAction { DIALER_ROLE, DOZE, PERMISSIONS, APP_SETTINGS }

data class ChecklistRow(
    val label: String,
    val status: String,
    val ok: Boolean,
    val fix: FixAction?,
)

/**
 * Everything the gateway needs from the device, read fresh whenever the dashboard resumes — none
 * of it is observable, so there is nothing to subscribe to.
 *
 * @param permissionsBlocked the system has stopped offering a rationale, so only the app's
 *   settings screen can grant what is left.
 */
data class Prerequisites(
    val dialerRole: Boolean,
    val dozeExempt: Boolean,
    val missingPermissions: List<String>,
    val permissionsBlocked: Boolean = false,
)

data class PrimaryAction(val label: String, val stopEnabled: Boolean)

/**
 * Everything the dashboard decides, as pure functions over [LinkState] and [Prerequisites].
 *
 * Here rather than in the composables because this is the part worth testing: `MainActivity` needs
 * Robolectric or a device, while these are ordinary JVM tests (CLAUDE.md, "put new decision logic
 * in the pure layer").
 */
object GatewayPresentation {

    /**
     * @param nowUptimeMs `SystemClock.uptimeMillis()`, matching the deadline the client published.
     * @param dialerRole load-bearing: a connected link with no dialer role is the one failure that
     *   looks entirely healthy from Asterisk's side until the first call is lost.
     */
    fun linkCard(
        state: LinkState,
        serviceRunning: Boolean,
        nowUptimeMs: Long,
        dialerRole: Boolean,
    ): LinkCard = when (state) {
        is LinkState.Idle -> if (serviceRunning) {
            LinkCard("Idle", "The service is up but has not connected yet", Severity.NEUTRAL)
        } else {
            LinkCard("Stopped", "The gateway is not running", Severity.NEUTRAL)
        }

        is LinkState.Connecting -> LinkCard("Connecting…", state.url, Severity.NEUTRAL)

        is LinkState.Connected -> if (dialerRole) {
            LinkCard("Connected", state.url, Severity.OK)
        } else {
            LinkCard(
                "Connected, but call control will not work",
                "Telecom will not bind without the default dialer role — see Setup below",
                Severity.WARN,
            )
        }

        is LinkState.Retrying -> LinkCard(
            "Disconnected — retrying",
            "Attempt ${state.attempt}, ${countdownPhrase(nowUptimeMs, state.retryAtUptimeMs)}",
            Severity.ERROR,
        )

        is LinkState.AuthRejected -> LinkCard(
            "Auth rejected",
            "The server refused the token, ${countdownPhrase(nowUptimeMs, state.retryAtUptimeMs)}",
            Severity.ERROR,
        )

        is LinkState.InvalidConfig -> LinkCard(
            "Not configured",
            "${state.reason} — nothing is being retried",
            Severity.ERROR,
        )
    }

    /** Whole seconds until the next attempt, rounded up so the last one is not shown as zero. */
    fun retrySeconds(nowUptimeMs: Long, retryAtUptimeMs: Long): Long {
        val remaining = retryAtUptimeMs - nowUptimeMs
        return if (remaining <= 0L) 0L else (remaining + 999L) / 1000L
    }

    private fun countdownPhrase(nowUptimeMs: Long, retryAtUptimeMs: Long): String {
        val seconds = retrySeconds(nowUptimeMs, retryAtUptimeMs)
        return if (seconds == 0L) "retrying now…" else "next try in ${seconds}s"
    }

    /** True while the link state carries a deadline worth ticking a countdown for. */
    fun hasCountdown(state: LinkState): Boolean =
        state is LinkState.Retrying || state is LinkState.AuthRejected

    fun checklist(prerequisites: Prerequisites): List<ChecklistRow> = listOf(
        ChecklistRow(
            label = "Default dialer role",
            status = if (prerequisites.dialerRole) {
                "Held"
            } else {
                "Not held — no call events and no call control"
            },
            ok = prerequisites.dialerRole,
            fix = FixAction.DIALER_ROLE.takeIf { !prerequisites.dialerRole },
        ),
        ChecklistRow(
            label = "Battery optimisation",
            status = if (prerequisites.dozeExempt) {
                "Exempt"
            } else {
                "Not exempt — doze will eventually drop the link"
            },
            ok = prerequisites.dozeExempt,
            fix = FixAction.DOZE.takeIf { !prerequisites.dozeExempt },
        ),
        ChecklistRow(
            label = "Runtime permissions",
            status = if (prerequisites.missingPermissions.isEmpty()) {
                "All granted"
            } else {
                "Missing ${prerequisites.missingPermissions.joinToString(", ")}"
            },
            ok = prerequisites.missingPermissions.isEmpty(),
            fix = when {
                prerequisites.missingPermissions.isEmpty() -> null
                prerequisites.permissionsBlocked -> FixAction.APP_SETTINGS
                else -> FixAction.PERMISSIONS
            },
        ),
    )

    fun setupSummary(rows: List<ChecklistRow>): String {
        val ready = rows.count { it.ok }
        return if (ready == rows.size) "Setup complete" else "Setup — $ready of ${rows.size} ready"
    }

    fun setupComplete(rows: List<ChecklistRow>): Boolean = rows.all { it.ok }

    /**
     * @param settingsChanged the fields no longer match what the running service was started with,
     *   so the button has to say that pressing it applies them.
     */
    fun primaryAction(
        state: LinkState,
        serviceRunning: Boolean,
        settingsChanged: Boolean,
    ): PrimaryAction {
        if (!serviceRunning) return PrimaryAction("Start gateway", stopEnabled = false)
        if (settingsChanged) return PrimaryAction("Apply & reconnect", stopEnabled = true)
        val label = when (state) {
            is LinkState.Connecting, is LinkState.Connected -> "Reconnect"
            is LinkState.Retrying, is LinkState.AuthRejected -> "Retry now"
            is LinkState.Idle, is LinkState.InvalidConfig -> "Start gateway"
        }
        return PrimaryAction(label, stopEnabled = true)
    }
}
