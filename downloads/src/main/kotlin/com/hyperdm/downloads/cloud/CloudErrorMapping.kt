package com.hyperdm.downloads.cloud

/**
 * Input for [CloudErrorMapping.map]. [body] is the provider error payload (JSON, or an error page
 * for HTML responses); it is scanned for well-known error codes only and is never copied into an
 * error, log or diagnostics record.
 */
data class CloudErrorInput(
    val provider: CloudProvider?,
    val statusCode: Int,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
    val authState: CloudAuthState? = null,
)

/**
 * Structured error tokens extracted from a provider error body without a third-party JSON library.
 * [errorCodes] holds priority fields (`error`, `error_summary`, `reason`, `.tag`, `errorCode`,
 * `error_code`, string `code`); [messages] holds human text fields (`message`, `error_description`,
 * `errorMessage`); [megaErrorCode] holds MEGA's numeric `e` field (or a bare negative integer body).
 */
data class CloudErrorPayload(
    val errorCodes: List<String> = emptyList(),
    val messages: List<String> = emptyList(),
    val megaErrorCode: Int? = null,
) {
    val isEmpty: Boolean get() = errorCodes.isEmpty() && messages.isEmpty() && megaErrorCode == null
}

/**
 * Maps HTTP status codes and provider error payloads to typed [CloudError]s (2.11.2, 2.11.3, 2.11.4,
 * 2.11.7). Pure Kotlin, no network and no third-party JSON/HTTP types.
 *
 * Mapping priority:
 * 1. Known provider payload codes and distinctive error-page phrases. Payload wins over status:
 *    Google reports `fileOwnerDisabled`, `userRateLimitExceeded` and `downloadQuotaExceeded` on HTTP
 *    403, and MEGA reports API errors inside HTTP 200 bodies.
 * 2. MEGA numeric API error codes (`{"e": -16}`).
 * 3. HTTP status fallback: 401 sign-in/session, 403 access denied, 404 not found, 410 link expired,
 *    429 rate limited, 408/425/5xx transient, 400 malformed, other 4xx unknown.
 *
 * Honesty guarantees:
 * - `fileOwnerDisabled` (or the matching error page) maps to [CloudError.OwnerDisabledDownloads]
 *   whose user action is [CloudUserAction.CONTACT_OWNER] and whose [CloudError.promptsSignIn] is
 *   false. It never maps to [CloudError.SignInRequired].
 * - Expired/rejected tokens map to [CloudError.SessionExpired] (refresh required) whenever a stored
 *   token may be refreshed; invalid refresh credentials (`invalid_grant`) and signed-out states map
 *   to [CloudError.SignInRequired].
 * - `userRateLimitExceeded`/429 and `downloadQuotaExceeded` are distinct ([CloudError.RateLimited]
 *   vs [CloudError.QuotaExceeded]); 5xx/backend errors are [CloudError.TransientFailure].
 */
object CloudErrorMapping {

    private const val MAX_BODY_SCAN = 65_536
    private const val MAX_PROVIDER_CODE_LENGTH = 64

    fun map(input: CloudErrorInput): CloudError {
        val provider = input.provider
        val status = input.statusCode
        val auth = input.authState
        val retryAfter = retryAfterSeconds(input.headers)
        val payload = parsePayload(input.body)
        val errorTokens = payload.errorCodes
        val messageTokens = payload.messages
        val allTokens = errorTokens + messageTokens
        val bodyPhrases = normalizeToken(input.body.take(MAX_BODY_SCAN))

        // 1. Owner-disabled downloads: must be checked before every auth/sign-in branch.
        matchOwnerDisabled(errorTokens)?.let { raw ->
            return CloudError.OwnerDisabledDownloads(provider, status, sanitizeProviderCode(raw))
        }
        matchKeys(messageTokens, OWNER_DISABLED_KEYS)?.let { raw ->
            return CloudError.OwnerDisabledDownloads(provider, status, sanitizeProviderCode(raw))
        }
        if (containsAny(bodyPhrases, OWNER_DISABLED_PHRASES)) {
            return CloudError.OwnerDisabledDownloads(provider, status, null)
        }

        // 2. Provider account blocked/suspended.
        matchKeys(allTokens, ACCOUNT_BLOCKED_KEYS)?.let { raw ->
            return CloudError.AccountBlocked(provider, status, sanitizeProviderCode(raw))
        }

        // 3. Locked video (browser-detected or provider-reported).
        matchKeys(allTokens, LOCKED_VIDEO_KEYS)?.let { raw ->
            return CloudError.LockedVideo(provider, status, sanitizeProviderCode(raw))
        }
        if (containsAny(bodyPhrases, LOCKED_VIDEO_PHRASES)) {
            return CloudError.LockedVideo(provider, status, null)
        }

        // 4. OAuth refresh credential rejected: the user must sign in again.
        matchKeys(allTokens, SIGN_IN_AGAIN_KEYS)?.let { raw ->
            return CloudError.SignInRequired(provider, status, sanitizeProviderCode(raw))
        }

        // 5. Expired/rejected token or session: refresh when a refresh is possible.
        matchKeys(allTokens, SESSION_EXPIRED_KEYS)?.let { raw ->
            return tokenRejected(provider, status, sanitizeProviderCode(raw), auth)
        }

        // 6. Restricted files (provider-restricted content, abusive-file warning, not downloadable).
        val restrictedRaw = matchKeys(allTokens, RESTRICTED_KEYS)
        if (restrictedRaw != null) {
            return CloudError.RestrictedFile(provider, status, sanitizeProviderCode(restrictedRaw))
        }
        if (containsAny(bodyPhrases, RESTRICTED_PHRASES)) {
            return CloudError.RestrictedFile(provider, status, null)
        }

        // 7. Explicit provider error codes.
        matchKeys(allTokens, ACCESS_DENIED_KEYS)?.let { raw ->
            return CloudError.AccessDenied(provider, status, sanitizeProviderCode(raw))
        }
        val notFoundRaw = matchKeys(allTokens, NOT_FOUND_KEYS)
        if (notFoundRaw != null) {
            return CloudError.NotFound(provider, status, sanitizeProviderCode(notFoundRaw))
        }
        matchKeys(allTokens, LINK_EXPIRED_KEYS)?.let { raw ->
            return CloudError.LinkExpired(provider, status, sanitizeProviderCode(raw))
        }
        matchKeys(allTokens, RATE_LIMIT_KEYS)?.let { raw ->
            return CloudError.RateLimited(provider, status, retryAfter, sanitizeProviderCode(raw))
        }
        matchKeys(allTokens, QUOTA_KEYS)?.let { raw ->
            return CloudError.QuotaExceeded(provider, status, retryAfter, sanitizeProviderCode(raw))
        }
        matchKeys(allTokens, TRANSIENT_KEYS)?.let { raw ->
            return CloudError.TransientFailure(provider, status, retryAfter, sanitizeProviderCode(raw))
        }

        // 8. MEGA numeric API errors (MEGA commonly returns HTTP 200 with {"e": -N}).
        payload.megaErrorCode?.let { megaCode ->
            mapMegaErrorCode(megaCode, provider, status, retryAfter, auth)?.let { return it }
        }

        // 9. Status fallbacks. Payload tokens above take precedence over the HTTP status.
        if (status == 408 || status == 425) {
            return CloudError.TransientFailure(provider, status, retryAfter, null)
        }
        if (status in 500..599) {
            return CloudError.TransientFailure(provider, status, retryAfter, null)
        }
        when (status) {
            401 -> return tokenRejected(provider, status, null, auth)
            403 -> return mapForbidden(provider, status, auth)
            404 -> return CloudError.NotFound(provider, status, null)
            410 -> return CloudError.LinkExpired(provider, status, null)
            429 -> return CloudError.RateLimited(provider, status, retryAfter, null)
        }
        // 10. Unknown payload code / unmapped body (including MEGA HTTP 200 errors).
        val unknownCode = sanitizeProviderCode(errorTokens.firstOrNull())
        if (unknownCode != null) {
            return CloudError.Unknown(provider, status, retryAfter, unknownCode)
        }
        if (payload.megaErrorCode != null) {
            return CloudError.Unknown(provider, status, retryAfter, "mega:${payload.megaErrorCode}")
        }
        if (status == 400) {
            return CloudError.MalformedResponse(provider, status, null)
        }
        if (status in 400..499) {
            return CloudError.Unknown(provider, status, retryAfter, null)
        }
        return CloudError.MalformedResponse(provider, status, null)
    }

    /** Convenience overload for callers that hold provider/status/body separately. */
    fun map(
        provider: CloudProvider?,
        statusCode: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
        authState: CloudAuthState? = null,
    ): CloudError = map(
        CloudErrorInput(
            provider = provider,
            statusCode = statusCode,
            body = body,
            headers = headers,
            authState = authState,
        ),
    )

    /** Extracts provider error tokens from [body]. Pure string scanning; never throws. */
    fun parsePayload(body: String): CloudErrorPayload {
        if (body.isBlank()) return CloudErrorPayload()
        val bounded = body.take(MAX_BODY_SCAN)
        val codes = ArrayList<String>()
        for (regex in CODE_FIELD_REGEXES) {
            for (match in regex.findAll(bounded)) {
                val value = unescapeJson(match.groupValues[1]).trim()
                if (value.isNotEmpty() && value.length <= MAX_PROVIDER_CODE_LENGTH * 8) {
                    codes.add(value)
                }
            }
        }
        val messages = ArrayList<String>()
        for (regex in MESSAGE_FIELD_REGEXES) {
            for (match in regex.findAll(bounded)) {
                val value = unescapeJson(match.groupValues[1]).trim()
                if (value.isNotEmpty() && value.length <= MAX_PROVIDER_CODE_LENGTH * 8) {
                    messages.add(value)
                }
            }
        }
        val mega = parseMegaErrorCode(bounded)
        return CloudErrorPayload(errorCodes = codes, messages = messages, megaErrorCode = mega)
    }

    /** Seconds from a `Retry-After` header when it carries a delta-seconds value. */
    fun retryAfterSeconds(headers: Map<String, String>): Long? {
        val value = headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
            ?.value?.trim() ?: return null
        return value.toLongOrNull()?.takeIf { it >= 0 }
    }

    // region mapping helpers

    private fun mapForbidden(
        provider: CloudProvider?,
        status: Int,
        auth: CloudAuthState?,
    ): CloudError = when (auth) {
        is CloudAuthState.Expired ->
            if (auth.canRefresh) {
                CloudError.SessionExpired(provider, status, refreshAvailable = true)
            } else {
                CloudError.SignInRequired(provider, status)
            }
        is CloudAuthState.Blocked -> CloudError.AccountBlocked(provider, status)
        else -> CloudError.AccessDenied(provider, status)
    }

    private fun tokenRejected(
        provider: CloudProvider?,
        status: Int,
        providerCode: String?,
        auth: CloudAuthState?,
    ): CloudError = when (auth) {
        is CloudAuthState.Blocked -> CloudError.AccountBlocked(provider, status, providerCode)
        is CloudAuthState.SignedOut -> CloudError.SignInRequired(provider, status, providerCode)
        is CloudAuthState.Expired ->
            if (auth.canRefresh) {
                CloudError.SessionExpired(provider, status, refreshAvailable = true, providerCode = providerCode)
            } else {
                CloudError.SignInRequired(provider, status, providerCode)
            }
        is CloudAuthState.TokenPresent ->
            CloudError.SessionExpired(provider, status, refreshAvailable = true, providerCode = providerCode)
        null ->
            // A 401/expired-token payload with no auth snapshot means a token was presented and rejected.
            CloudError.SessionExpired(provider, status, refreshAvailable = true, providerCode = providerCode)
    }

    /**
     * MEGA API error codes (MEGA SDK `ErrorCodes`). MEGA API responses carry `{"e": -N}`.
     * Unknown negative codes fall through to [CloudError.Unknown].
     */
    private fun mapMegaErrorCode(
        code: Int,
        provider: CloudProvider?,
        status: Int,
        retryAfter: Long?,
        auth: CloudAuthState?,
    ): CloudError? {
        if (code >= 0) return null
        val providerCode = "mega:$code"
        return when (code) {
            // ERATELIMIT (-4), ETOOMANY (-6), ETOOMANYCONNECTIONS (-19)
            -4, -6, -19 -> CloudError.RateLimited(provider, status, retryAfter, providerCode)
            // EEXPIRED (-8): the shared resource/link expired
            -8 -> CloudError.LinkExpired(provider, status, providerCode)
            // ENOENT (-9): resource does not exist
            -9 -> CloudError.NotFound(provider, status, providerCode)
            // EACCESS (-11), EMASTERONLY (-27): access denied
            -11, -27 -> CloudError.AccessDenied(provider, status, providerCode)
            // EBLOCKED (-16), EBUSINESSPASTDUE (-28): account blocked
            -16, -28 -> CloudError.AccountBlocked(provider, status, providerCode)
            // EKEY (-14): wrong decryption key
            -14 -> CloudError.InvalidShareKey(provider, providerCode)
            // ESID (-15): invalid/expired session id -> refresh required
            -15 -> tokenRejected(provider, status, providerCode, auth)
            // EOVERQUOTA (-17), EGOINGOVERQUOTA (-24), EPAYWALL (-29): transfer/storage quota exceeded
            -17, -24, -29 -> CloudError.QuotaExceeded(provider, status, retryAfter, providerCode)
            // EMFAREQUIRED (-26): additional verification required
            -26 -> CloudError.SignInRequired(provider, status, providerCode)
            // EAGAIN (-3), EFAILED (-5), ETEMPUNAVAIL (-18), ESSL (-23): transient
            -3, -5, -18, -23 -> CloudError.TransientFailure(provider, status, retryAfter, providerCode)
            // EINTERNAL (-1), EARGS (-2), ERANGE (-7), ECIRCULAR (-10), EEXIST (-12),
            // EINCOMPLETE (-13), EWRITE (-20), EREAD (-21), EAPPKEY (-22), EROLLEDBACK (-25),
            // ESUBUSERKEYMISSING (-30): unexpected failure
            else -> CloudError.Unknown(provider, status, retryAfter, providerCode)
        }
    }

    // endregion

    // region payload parsing

    private fun jsonStringFieldRegex(field: String): Regex =
        Regex("\"${Regex.escape(field)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")

    private val CODE_FIELD_REGEXES: List<Regex> = listOf(
        "reason",
        "error",
        "error_summary",
        "errorCode",
        "error_code",
        "code",
        ".tag",
    ).map(::jsonStringFieldRegex)

    private val MESSAGE_FIELD_REGEXES: List<Regex> = listOf(
        "message",
        "error_description",
        "errorMessage",
    ).map(::jsonStringFieldRegex)

    private val MEGA_NUMBER_REGEX = Regex("\"e\"\\s*:\\s*(-?\\d{1,6})")

    private fun parseMegaErrorCode(body: String): Int? {
        val fromField = MEGA_NUMBER_REGEX.find(body)?.groupValues?.get(1)?.toIntOrNull()
        val code = fromField ?: body.trim().toIntOrNull()
        return code?.takeIf { it < 0 }
    }

    private fun unescapeJson(raw: String): String {
        if ('\\' !in raw) return raw
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val current = raw[index]
            if (current == '\\' && index + 1 < raw.length) {
                when (val next = raw[index + 1]) {
                    '"' -> { out.append('"'); index += 2 }
                    '\\' -> { out.append('\\'); index += 2 }
                    '/' -> { out.append('/'); index += 2 }
                    'n', 'r', 't', 'b', 'f' -> { out.append(' '); index += 2 }
                    'u' -> {
                        if (index + 5 < raw.length) {
                            val codePoint = raw.substring(index + 2, index + 6).toIntOrNull(16)
                            if (codePoint != null && codePoint in 0x20..0xD7FF) {
                                out.append(codePoint.toChar())
                            } else {
                                out.append(' ')
                            }
                            index += 6
                        } else {
                            index += 2
                        }
                    }
                    else -> { out.append(next); index += 2 }
                }
            } else {
                out.append(current)
                index += 1
            }
        }
        return out.toString()
    }

    private fun sanitizeProviderCode(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val bounded = raw.trim().take(MAX_PROVIDER_CODE_LENGTH)
        val cleaned = buildString {
            for (character in bounded) {
                val allowed = character in 'a'..'z' || character in 'A'..'Z' ||
                    character in '0'..'9' || character == '_' || character == '-' ||
                    character == ':' || character == '.' || character == '/'
                if (allowed) append(character)
            }
        }
        val trimmed = cleaned.trim('/', '.', ':')
        return trimmed.ifEmpty { null }
    }

    /** Lowercases and keeps ASCII letters/digits only, so `fileOwnerDisabled` == `file_owner_disabled`. */
    private fun normalizeToken(value: String): String {
        val lower = value.lowercase()
        val builder = StringBuilder(lower.length)
        for (character in lower) {
            if (character in 'a'..'z' || character in '0'..'9') builder.append(character)
        }
        return builder.toString()
    }

    private fun matchOwnerDisabled(tokens: List<String>): String? = matchKeys(tokens, OWNER_DISABLED_KEYS)

    private fun matchKeys(tokens: List<String>, keys: Set<String>): String? {
        for (token in tokens) {
            val normalized = normalizeToken(token)
            if (normalized.isEmpty()) continue
            for (key in keys) {
                if (normalized == key || normalized.contains(key)) return token
            }
        }
        return null
    }

    private fun containsAny(normalizedBody: String, phrases: List<String>): Boolean {
        if (normalizedBody.isEmpty()) return false
        for (phrase in phrases) {
            if (normalizedBody.contains(phrase)) return true
        }
        return false
    }

    // endregion

    // region token tables (all keys are [normalizeToken]-normalized)

    private val OWNER_DISABLED_KEYS = setOf(
        "fileownerdisabled",
        "fileownerdisabledtouser",
        "ownerdisabled",
        "ownerdisableddownloads",
        "downloadsdisabledbyowner",
        "downloadsdisabledbytheowner",
        "ownerhasdisabled",
        "disableddownloadsbyowner",
        "ownerofthisfilehasdisabled",
        "hasdisableddownloading",
    )

    private val OWNER_DISABLED_PHRASES = listOf(
        "ownerhasdisabled",
        "ownerofthisfilehasdisabled",
        "downloadsdisabledby",
        "disableddownloadsbyowner",
        "fileownerdisabled",
    )

    private val ACCOUNT_BLOCKED_KEYS = setOf(
        "eblocked",
        "accountblocked",
        "accountdisabled",
        "accountsuspended",
        "blockedaccount",
        "userblocked",
        "accountclosed",
    )

    private val LOCKED_VIDEO_KEYS = setOf(
        "lockedvideo",
        "videolocked",
        "lockedvideolink",
        "videoislocked",
    )

    private val LOCKED_VIDEO_PHRASES = listOf(
        "lockedvideo",
        "videoislocked",
    )

    private val SIGN_IN_AGAIN_KEYS = setOf(
        "invalidgrant",
        "invalidclient",
        "unauthorizedclient",
        "accesstokenrevoked",
        "revokedtoken",
        "invalidcredentials",
        "refreshrevoked",
    )

    private val SESSION_EXPIRED_KEYS = setOf(
        "invalidtoken",
        "invalidaccesstoken",
        "tokenrevoked",
        "expiredaccesstoken",
        "expiredtoken",
        "tokenexpired",
        "sessionexpired",
        "expiredsession",
        "authexpired",
        "autherror",
        "unauthorized",
        "notauthenticated",
        "needsignin",
        "needauth",
        "expiredrefresh",
        "invalidrefresh",
        "esid",
    )

    private val RESTRICTED_KEYS = setOf(
        "restrictedfile",
        "restrictedcontent",
        "fileisrestricted",
        "thisfileisrestricted",
        "restricteddownload",
        "downloadrestricted",
        "filedownloadrestricted",
        "cannotdownloadabusivefile",
        "abusivefile",
        "filenotdownloadable",
        "malware",
        "dangerouscontent",
        "suspiciouscontent",
        "contentrestricted",
        "filedownloadnotallowed",
    )

    private val RESTRICTED_PHRASES = listOf(
        "restrictedcontent",
        "thisfileisrestricted",
        "fileisrestricted",
        "restrictedfile",
        "cannotdownloadabusivefile",
    )

    private val ACCESS_DENIED_KEYS = setOf(
        "insufficientfilepermissions",
        "insufficientpermissions",
        "appnotauthorizedtofile",
        "accessdenied",
        "forbidden",
        "permissiondenied",
        "nopermission",
        "pathaccessdenied",
        "linkaccessdenied",
        "sharedlinkaccessdenied",
        "notauthorized",
    )

    private val NOT_FOUND_KEYS = setOf(
        "notfound",
        "filenotfound",
        "pathnotfound",
        "sharedlinknotfound",
        "itemnotfound",
        "doesnotexist",
        "enoent",
        "filedeleted",
        "wasdeleted",
    )

    private val LINK_EXPIRED_KEYS = setOf(
        "linkexpired",
        "sharedlinkexpired",
        "expiredlink",
        "expiredsharedlink",
        "sharedexpired",
        "resourceexpired",
        "eexpired",
        "expiredsharelink",
    )

    private val RATE_LIMIT_KEYS = setOf(
        "userratelimitexceeded",
        "ratelimitexceeded",
        "ratelimit",
        "toomanyrequests",
        "toomany",
        "eratelimit",
        "etoomany",
        "etoomanyconnections",
        "throttled",
    )

    private val QUOTA_KEYS = setOf(
        "downloadquotaexceeded",
        "dailylimitexceeded",
        "quotaexceeded",
        "eoverquota",
        "storagequotaexceeded",
        "transferquotaexceeded",
        "bandwidthexceeded",
        "insufficientquota",
    )

    private val TRANSIENT_KEYS = setOf(
        "backenderror",
        "internalerror",
        "serviceunavailable",
        "temporarilyunavailable",
        "tryagain",
        "eagain",
        "etempunavail",
        "servererror",
        "gatewaytimeout",
        "deadlineexceeded",
        "timeout",
    )

    // endregion
}
