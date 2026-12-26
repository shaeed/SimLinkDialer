package com.shaeed.simlinkdialer.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Validation for the server URL and the auth token before either reaches OkHttp.
 *
 * `Request.Builder.url()` throws `IllegalArgumentException` on anything it cannot parse, and
 * `header()` throws on a value outside printable ASCII. The dashboard used to persist whatever was
 * typed and then start the service, so a typo crashed it — and because the service is
 * `START_STICKY`, the restart read the same bad value back out of prefs and crashed again.
 *
 * Pure on purpose: the same check runs in the UI (to refuse the input) and in
 * [GatewayClient.connect] (to survive a value an older build already persisted).
 */
object ServerUrl {

    sealed interface Result {
        data class Valid(val url: String) : Result
        data class Invalid(val reason: String) : Result
    }

    fun validate(raw: String): Result {
        val url = raw.trim()
        if (url.isEmpty()) return Result.Invalid("Enter a WebSocket URL")
        if (url.any { it.isWhitespace() }) return Result.Invalid("URL cannot contain spaces")

        val scheme = url.substringBefore("://", missingDelimiterValue = "")
        val httpScheme = when (scheme.lowercase()) {
            "ws" -> "http"
            "wss" -> "https"
            "" -> return Result.Invalid("Start with ws:// or wss://")
            else -> return Result.Invalid("Scheme must be ws:// or wss://, not $scheme://")
        }

        // OkHttp accepts a WebSocket URL by swapping in the matching HTTP scheme, so parsing it
        // that way here means this agrees with the parser that would otherwise have thrown.
        val rest = url.substring(scheme.length + SCHEME_SEPARATOR.length)
        // OkHttp is lenient about how many slashes follow the scheme, so it reads `ws:///ws` as the
        // host `ws` and would spend the backoff sequence failing to resolve it.
        if (rest.isEmpty() || rest.startsWith("/")) return Result.Invalid("Missing host")

        val parsed = (httpScheme + SCHEME_SEPARATOR + rest).toHttpUrlOrNull()
            ?: return Result.Invalid("Not a valid URL")
        if (parsed.host.isEmpty()) return Result.Invalid("Missing host")

        return Result.Valid(url)
    }

    fun isValid(raw: String): Boolean = validate(raw) is Result.Valid

    /** The reason, or null when [raw] is usable. */
    fun reason(raw: String): String? = (validate(raw) as? Result.Invalid)?.reason

    private const val SCHEME_SEPARATOR = "://"
}

/** The bearer token, checked against what OkHttp will accept as a header value. */
object AuthToken {

    /**
     * @return null when the token can be sent. A token is optional, so blank is fine; anything
     *   outside printable ASCII is not, and would throw inside the request builder.
     */
    fun reason(token: String): String? {
        val bad = token.indexOfFirst { it < ' ' || it > '~' }
        return if (bad < 0) null else "Token has a character the server cannot be sent (position ${bad + 1})"
    }

    fun isValid(token: String): Boolean = reason(token) == null
}
