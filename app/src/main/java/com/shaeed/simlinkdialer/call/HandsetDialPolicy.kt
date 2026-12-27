package com.shaeed.simlinkdialer.call

import com.shaeed.simlinkdialer.protocol.CallSnapshot
import com.shaeed.simlinkdialer.protocol.Protocol

/**
 * The two decisions behind a call placed by hand, kept pure so they can be tested: whether to
 * refuse it, and which Telecom call is the one just placed.
 *
 * [LocalDialer] holds the Android half; this holds the reasoning.
 */
object HandsetDialPolicy {

    /**
     * @param emergency the number is one the platform or [EmergencyNumbers] calls an emergency
     *   number. **Every guard below is skipped for it.** This app holds the dialer role, so it is
     *   what runs when someone picks the handset up and dials for help, and a gateway's hygiene
     *   must not be the reason that call does not go out. `CALL_PHONE` is skipped too: without it
     *   `placeCall` throws, which is reported, and refusing early only loses the attempt.
     * @return the reason to refuse, or null to place the call.
     */
    fun refusal(
        number: String,
        emergency: Boolean,
        hasCallPhone: Boolean,
        handsetCallInProgress: Boolean,
        gatewayCalls: Int,
        needsExplicitSim: Boolean,
    ): String? {
        if (number.isBlank()) return "No number to dial"
        if (emergency) return null
        if (!hasCallPhone) return "CALL_PHONE is not granted"
        if (handsetCallInProgress) return "A handset call is already in progress"
        // A gateway call is Asterisk's; a second, locally placed one would also land in
        // CallManager and be reported as if the server had asked for it.
        if (gatewayCalls > 0) {
            return "A call is already up — end it before dialling from the handset"
        }
        if (needsExplicitSim) {
            return "Choose a default SIM for calls first, or Telecom parks this in its account picker"
        }
        return null
    }

    /**
     * Which call Telecom has just added for a dial placed at the handset.
     *
     * Matched against the ids that existed **before** the dial, not simply the first outgoing
     * call: an emergency number is placed while Asterisk's own call is still up, and attaching
     * the card to that one would point **End call** at the server's call.
     *
     * @return the new call's id, or null while Telecom has not reported it yet.
     */
    fun newOutgoingCallId(calls: List<CallSnapshot>, priorIds: Set<Int>): Int? =
        calls.firstOrNull { it.direction == Protocol.DIRECTION_OUT && it.callId !in priorIds }
            ?.callId
}
