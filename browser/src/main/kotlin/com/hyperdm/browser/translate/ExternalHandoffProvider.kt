package com.hyperdm.browser.translate

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Builds the sanitized external translation handoff URL.
 *
 * Only the public page address and the language pair leave the app, and only after removing
 * fragments, credentials and query parameters that carry tokens, auth state, signatures,
 * session ids, API keys or one-time codes. Page text is never part of a handoff. The raw page
 * URL is never logged.
 */
object ExternalHandoffBuilder {
    const val DEFAULT_ENDPOINT = "https://translate.google.com/translate"
    const val ALLOWED_HOST = "translate.google.com"
    private const val MAX_PAGE_URL_CHARS = 8192

    private val SENSITIVE_EXACT = setOf(
        "key", "sig", "code", "state", "pwd", "pass", "sid", "expires",
        "expires_in", "policy", "ticket",
    )

    private val SENSITIVE_SUBSTRINGS = listOf(
        "token", "auth", "secret", "session", "password", "passwd", "credential",
        "signature", "apikey", "api_key", "api-key", "jwt", "ticket", "x-amz-", "x-goog-",
    )

    /**
     * Returns [rawUrl] stripped of userinfo, fragment and sensitive query parameters, or null
     * when it is not an http(s) URL with a host.
     */
    fun sanitizePageUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.length > MAX_PAGE_URL_CHARS) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host
        if (host.isNullOrBlank()) return null
        val hostPart = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        val port = uri.port
        if (port != -1 && (port < 1 || port > 65535)) return null
        val authority = hostPart + if (port != -1) ":$port" else ""
        val path = when {
            uri.rawPath == null -> ""
            uri.rawPath.isEmpty() -> ""
            uri.rawPath.startsWith("/") -> uri.rawPath
            else -> "/" + uri.rawPath
        }
        val query = safeQuery(uri.rawQuery)
        return buildString {
            append(scheme)
            append("://")
            append(authority)
            append(path)
            if (query != null) {
                append('?')
                append(query)
            }
        }
    }

    /**
     * Builds the translation-service URL for a sanitized page URL. The source and target
     * languages are restricted to supported codes; an invalid source falls back to `auto`.
     */
    fun handoffUrl(pageUrl: String?, sourceLanguage: String?, targetLanguage: String?): ExternalHandoff? {
        val safePageUrl = sanitizePageUrl(pageUrl) ?: return null
        val source = TranslationLanguages.normalizeSource(sourceLanguage) ?: TranslationLanguages.AUTO
        val target = TranslationLanguages.normalizeTarget(targetLanguage)
            ?: TranslationLanguages.DEFAULT_TARGET
        val query = listOf(
            "sl" to source,
            "tl" to target,
            "u" to safePageUrl,
        ).joinToString("&") { (name, value) -> "$name=${encodeQuery(value)}" }
        return ExternalHandoff(
            url = "$DEFAULT_ENDPOINT?$query",
            serviceHost = ALLOWED_HOST,
        )
    }

    private fun safeQuery(rawQuery: String?): String? {
        if (rawQuery.isNullOrEmpty()) return null
        val kept = ArrayList<String>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) continue
            val separator = part.indexOf('=')
            val rawName = if (separator >= 0) part.substring(0, separator) else part
            val name = runCatching {
                URLDecoder.decode(rawName, StandardCharsets.UTF_8.name())
            }.getOrDefault(rawName)
            if (isSensitiveParam(name)) continue
            kept += part
        }
        return kept.takeIf { it.isNotEmpty() }?.joinToString("&")
    }

    private fun isSensitiveParam(name: String): Boolean {
        val lower = name.trim().lowercase()
        if (lower in SENSITIVE_EXACT) return true
        return SENSITIVE_SUBSTRINGS.any { lower.contains(it) }
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
}

/**
 * External handoff provider. It does not accept page text; it only produces a sanitized URL
 * asking the translation service to open the page's translation view in an external browser.
 */
class ExternalHandoffProvider(
    private val endpoint: String = ExternalHandoffBuilder.DEFAULT_ENDPOINT,
) : TranslationProvider {

    init {
        val uri = runCatching { URI(endpoint) }.getOrNull()
        require(uri != null && uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(ExternalHandoffBuilder.ALLOWED_HOST, ignoreCase = true)) {
            "External handoff endpoint must be HTTPS on ${ExternalHandoffBuilder.ALLOWED_HOST}"
        }
    }

    override val id: String = ID

    override val displayName: String = "External translation page"

    override val cost: ProviderCost = ProviderCost.FREE

    override val privacy: ProviderPrivacy = ProviderPrivacy.EXTERNAL_HANDOFF

    override val handlesPageText: Boolean = false

    override val supportsAutoDetectSource: Boolean = false

    override suspend fun availability(): ProviderAvailability = ProviderAvailability.Ready

    override suspend fun handoff(request: HandoffRequest): ProviderOutcome {
        val handoff = ExternalHandoffBuilder.handoffUrl(
            pageUrl = request.pageUrl,
            sourceLanguage = request.sourceLanguage,
            targetLanguage = request.targetLanguage,
        ) ?: return ProviderOutcome.Failed(
            translationFailure(TranslationFailureKind.PAGE_UNAVAILABLE, retryable = false),
        )
        return ProviderOutcome.Handoff(handoff)
    }

    companion object {
        const val ID = "external-handoff"
    }
}
