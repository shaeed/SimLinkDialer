package com.shaeed.simlinkdialer.call

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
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
 * process-level, so the card survives a rotation, and so the card and
 * [com.shaeed.simlinkdialer.CallActivity] agree about the same call.
 *
 * Deliberately not `CommandRouter.dial`, which is the remote path and owns request-id bookkeeping.
 * The difference that matters: this clears any pending dial first, so a call placed by hand cannot
 * inherit the `request_id` of a remote `dial` issued in the last 15 s
 * (`CallManager.PENDING_DIAL_TTL_MS`) and report itself to Asterisk as the answer to that command.
 */
object LocalDialer {

    /**
     * @param callId null until Telecom reports the call; see [resolveCallId].
     * @param priorIds the calls already in the registry when this one was placed, so
     *   [resolveCallId] can tell the new call from one the gateway already had.
     */
    data class LocalCall(
        val number: String,
        val callId: Int? = null,
        val priorIds: Set<Int> = emptySet(),
    )

    private val _localCall = MutableStateFlow<LocalCall?>(null)

    /** The call this dashboard placed, while it is still up. */
    val localCall: StateFlow<LocalCall?> = _localCall.asStateFlow()

    sealed interface Result {
        data object Placed : Result
        data class Refused(val message: String) : Result
    }

    fun place(context: Context, number: String): Result {
        val emergency = isEmergency(context, number)
        val before = CallManager.snapshot()
        HandsetDialPolicy.refusal(
            number = number,
            emergency = emergency,
            hasCallPhone = Permissions.has(context, Manifest.permission.CALL_PHONE),
            handsetCallInProgress = _localCall.value != null,
            gatewayCalls = before.size,
            needsExplicitSim = SimInfo(context).needsExplicitSim(),
        )?.let { return Result.Refused(it) }

        CallManager.expectDialedCall(null)
        return try {
            (context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager)
                .placeCall(Uri.fromParts("tel", number, null), Bundle())
            _localCall.value = LocalCall(number, priorIds = before.map { it.callId }.toSet())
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
     * The first outgoing call that was **not** already there when the dial went out; see
     * [HandsetDialPolicy.newOutgoingCallId]. An emergency number is placed while Asterisk's own
     * call is still up, so "the first outgoing call" is not good enough.
     *
     * @return true once an id is known.
     */
    fun resolveCallId(): Boolean {
        val current = _localCall.value ?: return false
        if (current.callId != null) return true
        val id = HandsetDialPolicy.newOutgoingCallId(CallManager.snapshot(), current.priorIds)
            ?: return false
        _localCall.value = current.copy(callId = id)
        return true
    }

    /**
     * The platform's check first — it knows the current network's numbers — with
     * [EmergencyNumbers] behind it for API < 29 and for a missing `READ_PHONE_STATE`.
     */
    private fun isEmergency(context: Context, number: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            Permissions.has(context, Manifest.permission.READ_PHONE_STATE)
        ) {
            val platform = runCatching {
                (context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
                    .isEmergencyNumber(number)
            }.getOrNull()
            if (platform == true) return true
        }
        return EmergencyNumbers.isKnownShortCode(number)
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
