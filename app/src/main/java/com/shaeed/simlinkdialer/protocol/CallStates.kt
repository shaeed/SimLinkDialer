package com.shaeed.simlinkdialer.protocol

import android.telecom.Call
import android.telecom.DisconnectCause

/**
 * Translates Android Telecom call states to the protocol's state strings (PROTOCOL.md §6).
 *
 * Only references `static final int` constants from the framework, so this is unit-testable on the
 * JVM even though android.jar's methods are stubs.
 */
object CallStates {

    /**
     * @param state one of the `Call.STATE_*` values.
     * @param disconnectCauseCode the `DisconnectCause.getCode()` value, needed to tell
     *   DISCONNECTED from BUSY and FAILED. Ignored unless [state] is `STATE_DISCONNECTED`.
     */
    fun translate(state: Int, disconnectCauseCode: Int? = null): String = when (state) {
        Call.STATE_NEW, Call.STATE_CONNECTING -> Protocol.State.DIALING
        Call.STATE_DIALING -> Protocol.State.CALLING
        Call.STATE_RINGING -> Protocol.State.RINGING
        Call.STATE_ACTIVE -> Protocol.State.CONNECTED
        Call.STATE_HOLDING -> Protocol.State.HOLDING
        Call.STATE_SELECT_PHONE_ACCOUNT -> Protocol.State.DIALING
        Call.STATE_DISCONNECTED -> terminalState(disconnectCauseCode)
        else -> Protocol.State.IDLE
    }

    private fun terminalState(code: Int?): String = when (code) {
        DisconnectCause.BUSY -> Protocol.State.BUSY
        DisconnectCause.ERROR -> Protocol.State.FAILED
        else -> Protocol.State.DISCONNECTED
    }

    /**
     * True for states that produce no event at all. `STATE_DISCONNECTING` is transient — emitting
     * it would send a premature terminal-looking event before the real one.
     */
    fun isSilent(state: Int): Boolean = state == Call.STATE_DISCONNECTING

    fun needsPhoneAccount(state: Int): Boolean = state == Call.STATE_SELECT_PHONE_ACCOUNT

    /** Raw cause name for the `disconnect_cause` field. */
    fun causeName(code: Int?): String? = when (code) {
        null -> null
        DisconnectCause.LOCAL -> "LOCAL"
        DisconnectCause.REMOTE -> "REMOTE"
        DisconnectCause.BUSY -> "BUSY"
        DisconnectCause.ERROR -> "ERROR"
        DisconnectCause.REJECTED -> "REJECTED"
        DisconnectCause.MISSED -> "MISSED"
        DisconnectCause.CANCELED -> "CANCELED"
        DisconnectCause.ANSWERED_ELSEWHERE -> "ANSWERED_ELSEWHERE"
        DisconnectCause.CONNECTION_MANAGER_NOT_SUPPORTED -> "CONNECTION_MANAGER_NOT_SUPPORTED"
        DisconnectCause.RESTRICTED -> "RESTRICTED"
        DisconnectCause.OTHER -> "OTHER"
        else -> "UNKNOWN"
    }
}
