package com.shaeed.simlinkdialer.call

/**
 * The number carried by the `tel:` intents MainActivity answers.
 *
 * The activity declares ACTION_DIAL, ACTION_VIEW and ACTION_CALL_BUTTON only to qualify for the
 * dialer role (see the manifest), and used to read neither the action nor the data — so tapping a
 * number anywhere on the phone opened a dashboard and dropped the number silently.
 *
 * Pure, and takes the URI as a string: `android.net.Uri` is an android.jar stub in JVM tests, and
 * its `decode` does not treat `+` as a space the way `URLDecoder` would — which matters for every
 * number in E.164 form.
 */
object DialRequest {

    /** Characters Telecom accepts in a dial string: digits, E.164 `+`, GSM codes, and DTMF pauses. */
    private const val DIALABLE = "+*#,;"

    /** @return the number, or null when [uri] is not a usable `tel:` URI. */
    fun fromUri(uri: String?): String? {
        if (uri == null) return null
        val scheme = uri.substringBefore(':', missingDelimiterValue = "")
        if (!scheme.equals("tel", ignoreCase = true)) return null

        val body = uri.substring(scheme.length + 1).substringBefore('?')
        val cleaned = percentDecode(body).filter { it.isDigit() || it in DIALABLE }
        return cleaned.ifEmpty { null }
    }

    /** `tel:%2B919...` is the encoded form of a leading `+`, and is what most apps emit. */
    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val char = value[i]
            val hex = if (char == '%' && i + 2 < value.length) {
                value.substring(i + 1, i + 3).toIntOrNull(16)
            } else {
                null
            }
            if (hex != null) {
                out.append(hex.toChar())
                i += 3
            } else {
                out.append(char)
                i++
            }
        }
        return out.toString()
    }
}
