package com.shaeed.simlinkdialer.ui

import com.shaeed.simlinkdialer.LogBuffer
import com.shaeed.simlinkdialer.device.AudioStatus
import com.shaeed.simlinkdialer.device.AudioRoutes
import com.shaeed.simlinkdialer.device.BatteryStatus
import com.shaeed.simlinkdialer.device.SimStatus
import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.FrameLog
import com.shaeed.simlinkdialer.protocol.Protocol

/**
 * Pure decisions behind the Status and Log tabs, kept out of the composables for the same reason
 * as [GatewayPresentation]: this is the layer JVM tests can reach.
 *
 * Phase 2 of the dashboard is deliberately **read-only**. Mute, routing and hangup for a gateway
 * call belong to Asterisk; a second controller racing it from the handset is how you end up with
 * a route the server believes it set. The one exception predates this: ending a call the user
 * placed by hand, which no one else can end.
 */
object StatusPresentation {

    // ---- the audio alert -----------------------------------------------------------------

    /**
     * The alert that matters most on this screen.
     *
     * Audio is bridged in hardware (PROTOCOL.md §8): it leaves the handset over a headset and
     * Linux captures it there. So a connected call on the **earpiece is silence** as far as
     * Asterisk is concerned, and nothing on the server can detect it — the socket is healthy, the
     * call is up, and the audio simply is not there. That is why it is an error here and not a
     * note, and why it is pinned above the tabs rather than living inside one.
     */
    fun audioAlert(calls: List<CallSnapshot>, audio: AudioStatus?): LinkCard? {
        if (audio == null) return null
        if (calls.none { it.state == Protocol.State.CONNECTED }) return null

        return when {
            audio.route == AudioRoutes.EARPIECE -> LinkCard(
                title = "Audio is on the earpiece",
                detail = "Asterisk cannot hear this call — the bridge only carries headset audio",
                severity = Severity.ERROR,
            )

            audio.muted -> LinkCard(
                title = "Call is muted",
                detail = "The other side cannot hear anything Asterisk sends",
                severity = Severity.WARN,
            )

            audio.route == AudioRoutes.SPEAKER -> LinkCard(
                title = "Audio is on the speaker",
                detail = "The bridge expects a headset; capture is only as good as the room",
                severity = Severity.WARN,
            )

            else -> null
        }
    }

    // ---- calls ---------------------------------------------------------------------------

    /** @param title a short line; @param detail the rest. Numbers are redacted, as in the log. */
    data class CallRow(
        val callId: Int,
        val title: String,
        val detail: String,
        val severity: Severity,
    )

    fun callRows(calls: List<CallSnapshot>): List<CallRow> = calls.map { call ->
        CallRow(
            callId = call.callId,
            title = "${call.state} · ${FrameLog.redactNumber(call.number)}",
            detail = buildString {
                append(call.direction)
                append(" · call ${call.callId}")
                call.simSlot?.let { append(" · SIM $it") }
                call.disconnectCause?.let { append(" · $it") }
            },
            severity = when (call.state) {
                Protocol.State.CONNECTED -> Severity.OK
                Protocol.State.BUSY, Protocol.State.FAILED -> Severity.WARN
                Protocol.State.DISCONNECTED -> Severity.NEUTRAL
                else -> Severity.NEUTRAL
            },
        )
    }

    fun callsSummary(calls: List<CallSnapshot>): String = when (calls.size) {
        0 -> "No calls"
        1 -> "1 call"
        else -> "${calls.size} calls"
    }

    // ---- SIM and battery -------------------------------------------------------------------

    data class DeviceRow(val label: String, val value: String, val severity: Severity)

    /**
     * @param hasPhoneState false means [com.shaeed.simlinkdialer.device.NetworkMonitor] never
     *   started, so an empty list is a missing permission rather than a handset with no SIM. The
     *   difference is worth a row of its own — an empty panel reads like a broken screen.
     */
    fun simRows(sims: List<SimStatus>, hasPhoneState: Boolean, serviceRunning: Boolean): List<DeviceRow> {
        if (!hasPhoneState) {
            return listOf(DeviceRow("SIM", "Needs the phone permission — see Setup", Severity.WARN))
        }
        if (!serviceRunning) {
            return listOf(DeviceRow("SIM", "Start the gateway to read the radio", Severity.NEUTRAL))
        }
        if (sims.isEmpty()) {
            // Not only "not yet": with no SIM in the phone, or when the permission was granted
            // after the monitor had already returned early, this is where it stays.
            return listOf(
                DeviceRow(
                    "SIM",
                    "No reading — check the SIM is in, or restart the gateway if the " +
                        "permission was granted after it started",
                    Severity.WARN,
                ),
            )
        }
        return sims.sortedBy { it.slot }.map { sim ->
            DeviceRow(
                label = "SIM ${sim.slot}" + if (sim.label.isNotBlank()) " · ${sim.label}" else "",
                value = buildString {
                    append(sim.operator.ifBlank { "no service" })
                    if (sim.networkType.isNotBlank()) append(" · ${sim.networkType}")
                    append(" · ${sim.signalLevel}/4")
                    sim.signalDbm?.let { append(" (${it} dBm)") }
                    if (sim.roaming) append(" · roaming")
                },
                severity = when {
                    sim.operator.isBlank() -> Severity.ERROR
                    sim.signalLevel <= 1 -> Severity.WARN
                    else -> Severity.OK
                },
            )
        }
    }

    fun batteryRow(battery: BatteryStatus?): DeviceRow = when {
        battery == null -> DeviceRow("Battery", "Unknown", Severity.NEUTRAL)
        else -> DeviceRow(
            label = "Battery",
            value = "${battery.percent}%" + if (battery.charging) " · charging" else "",
            // A gateway is expected to live on a charger; low and unplugged is the failure mode
            // that takes the trunk down overnight.
            severity = when {
                battery.charging -> Severity.OK
                battery.percent <= 15 -> Severity.ERROR
                battery.percent <= 30 -> Severity.WARN
                else -> Severity.NEUTRAL
            },
        )
    }

    fun audioRow(audio: AudioStatus?): DeviceRow = when (audio) {
        null -> DeviceRow("Audio", "No call", Severity.NEUTRAL)
        else -> DeviceRow(
            label = "Audio",
            value = audio.route + if (audio.muted) " · muted" else "",
            severity = when {
                audio.route == AudioRoutes.EARPIECE || audio.muted -> Severity.WARN
                else -> Severity.OK
            },
        )
    }

    // ---- the log -----------------------------------------------------------------------------

    enum class LogFilter { ALL, PROBLEMS, FRAMES }

    /**
     * Frames are classified by their **prefix**, before any word matching: an inbound SMS reading
     * "PAYMENT FAILED" is a frame, not a problem with the gateway. Dropped frames are frames for
     * the same reason — they are routine while the link is down, and under Problems they would
     * bury the one line that says why it went down.
     */
    fun isFrame(text: String): Boolean = FRAME_MARKERS.any { text.contains(it) }

    fun isProblem(text: String): Boolean {
        if (isFrame(text)) return false
        return PROBLEM_MARKERS.any { text.contains(it, ignoreCase = true) }
    }

    fun filter(lines: List<LogBuffer.Line>, filter: LogFilter): List<LogBuffer.Line> = when (filter) {
        LogFilter.ALL -> lines
        LogFilter.PROBLEMS -> lines.filter { isProblem(it.text) }
        LogFilter.FRAMES -> lines.filter { isFrame(it.text) }
    }

    fun filterLabel(filter: LogFilter): String = when (filter) {
        LogFilter.ALL -> "All"
        LogFilter.PROBLEMS -> "Problems"
        LogFilter.FRAMES -> "Frames"
    }

    /**
     * Always the **summary** text, never the raw frame, whatever the raw-frames switch is showing.
     * The switch is a display setting; a log shared into a chat or a bug report is not the place
     * for whole numbers and message bodies, and lines captured while the switch was on would
     * otherwise stay raw in the export long after it was turned off.
     */
    fun exportText(lines: List<LogBuffer.Line>): String = lines.joinToString("\n") { it.text }

    private val FRAME_MARKERS = listOf("SENT:", "RECV:", "FRAME DROPPED", "EVENT DROPPED", "REPLY DROPPED")

    /**
     * Matched case-insensitively, and taken from the strings the app actually logs — several
     * real failures ("Default dialer role NOT granted", "HANDSET DIAL produced no call") sailed
     * past an earlier all-caps list. Frames are excluded before any of this runs, so a word like
     * "failed" inside somebody's SMS cannot reach here.
     */
    private val PROBLEM_MARKERS = listOf(
        "ERROR",
        "FAILED",
        "REJECTED",
        "DENIED",
        "not granted",
        "REFUSED",
        "RECONNECTING",
        "NOT CONNECTING",
        "NOT STARTED",
        "UNKNOWN COMMAND",
        "IGNORED",
        "produced no call",
        "unavailable",
        "WS CLOSED",
    )
}
