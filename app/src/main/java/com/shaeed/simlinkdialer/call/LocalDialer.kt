package com.shaeed.simlinkdialer.call

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import com.shaeed.simlinkdialer.CallManager
import com.shaeed.simlinkdialer.CallOpResult
import com.shaeed.simlinkdialer.device.Permissions
import com.shaeed.simlinkdialer.device.SimInfo
import com.shaeed.simlinkdialer.protocol.Protocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Places and ends a call a person started at the handset, for the `tel:` intent the dashboard
 * surfaces. Service-layer rather than UI code, so the composable holds no call logic — and
 * process-level, so the card survives a rotation: this app has no in-call UI, so if the only
 * hang-up control vanished with the activity's state the call could not be ended at all.
 *
 * Deliberately not `CommandRouter.dial`, which is the remote path and owns request-id bookkeeping.
 * The difference that matters: this clears any pending dial first, so a call placed by hand cannot
 * inherit the `request_id` of a remote `dial` issued in the last 15 s
 * (`CallManager.PENDING_DIAL_TTL_MS`) and report itself to Asterisk as the answer to that command.
 */
object LocalDialer {

    /** @param callId null until Telecom reports the call; see [resolveCallId]. */
    data class LocalCall(val number: String, val callId: Int? = null)

    private val _localCall = MutableStateFlow<LocalCall?>(null)

    /** The call this dashboard placed, while it is still up. */
    val localCall: StateFlow<LocalCall?> = _localCall.asStateFlow()

    sealed interface Result {
        data object Placed : Result
        data class Refused(val message: String) : Result
    }

    fun place(context: Context, number: String): Result {
        if (number.isBlank()) return Result.Refused("No number to dial")
        if (_localCall.value != null) return Result.Refused("A handset call is already in progress")
        if (!Permissions.has(context, Manifest.permission.CALL_PHONE)) {
            return Result.Refused("CALL_PHONE is not granted")
        }
        // A gateway call is Asterisk's; a second, locally placed one would also land in
        // CallManager and be reported as if the server had asked for it.
        if (CallManager.snapshot().isNotEmpty()) {
            return Result.Refused("A call is already up — end it before dialling from the handset")
        }
        if (SimInfo(context).needsExplicitSim()) {
            return Result.Refused("Choose a default SIM for calls first, or Telecom parks this in its account picker")
        }

        CallManager.expectDialedCall(null)
        return try {
            (context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager)
                .placeCall(Uri.fromParts("tel", number, null), Bundle())
            _localCall.value = LocalCall(number)
            Result.Placed
        } catch (e: SecurityException) {
            Result.Refused("Telecom refused the call: ${e.message}")
        } catch (e: Exception) {
            Result.Refused("Dial failed: ${e.message}")
        }
    }

    /**
     * Attaches the Telecom call id to the call just placed, which Telecom reports asynchronously.
     *
     * The *first* outgoing call in the registry, not the newest: [place] refuses unless the
     * registry is empty, so the earliest call to appear after it is the one it placed, and a call
     * the gateway dials moments later is not mistaken for it.
     *
     * @return true once an id is known.
     */
    fun resolveCallId(): Boolean {
        val current = _localCall.value ?: return false
        if (current.callId != null) return true
        val id = CallManager.snapshot()
            .firstOrNull { it.direction == Protocol.DIRECTION_OUT }?.callId ?: return false
        _localCall.value = current.copy(callId = id)
        return true
    }

    /** Gives up on a dial that never became a call, so the card offers Call again. */
    fun forgetUnresolved() {
        if (_localCall.value?.callId == null) _localCall.value = null
    }

    /** Drops the call once Telecom no longer has it. */
    fun forgetIfEnded() {
        val id = _localCall.value?.callId ?: return
        if (!isUp(id)) _localCall.value = null
    }

    fun isUp(callId: Int): Boolean = CallManager.snapshotOf(callId) != null

    /**
     * Ends the call this object placed. Never `hangup(null)`, which could pick a call Asterisk
     * owns, and the state is cleared only once Telecom accepts — otherwise the button would
     * disappear while the call was still up.
     */
    fun endCall(): Boolean {
        val id = _localCall.value?.callId ?: return false
        val ended = CallManager.hangup(id) == CallOpResult.OK
        if (ended) _localCall.value = null
        return ended
    }
}
