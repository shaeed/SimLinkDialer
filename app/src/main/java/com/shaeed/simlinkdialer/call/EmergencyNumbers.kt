package com.shaeed.simlinkdialer.call

/**
 * The fallback list behind the platform's own emergency-number check.
 *
 * Why this exists at all: this app holds the dialer role, so it is what runs when someone picks
 * the handset up and dials for help. [LocalDialer] refuses an ordinary call while the gateway has
 * one up, or when no default SIM is chosen — sensible guards that must not be the reason an
 * emergency call does not go out.
 *
 * `TelephonyManager.isEmergencyNumber` is the authority and is consulted first; it is API 29+ and
 * needs `READ_PHONE_STATE`, so this covers the gap. It is deliberately **over-inclusive**: the
 * cost of treating an ordinary number as an emergency one is skipping a few guards on a call the
 * person explicitly asked for, and the cost of the reverse is far worse.
 */
object EmergencyNumbers {

    /**
     * @param number as typed. Separators are ignored; a number with a `+` country code or more
     *   than four digits is not a short code and is never matched here.
     */
    fun isKnownShortCode(number: String): Boolean {
        val digits = number.filter(Char::isDigit)
        if (digits.isEmpty() || digits.length != number.filterNot { it in SEPARATORS }.length) {
            // A `+`, `*` or `#` means it is not a bare short code.
            return false
        }
        return digits in SHORT_CODES
    }

    private const val SEPARATORS = " -()."

    /**
     * GSM's own 112 and 911, the common national numbers, and India's 100/101/102/108 — this
     * project's own SIMs are Indian, and those still reach a PSAP on many networks there.
     */
    private val SHORT_CODES = setOf(
        "112", "911", "999", "000", "110", "118", "119", "911",
        "100", "101", "102", "108",
    )
}
