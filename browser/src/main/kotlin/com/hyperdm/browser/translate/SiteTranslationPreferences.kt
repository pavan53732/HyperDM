package com.hyperdm.browser.translate

import java.net.URI

/** How a site should treat automatic translation when its pages finish loading. */
enum class AutoTranslateMode { OFF, ASK, ALWAYS }

/** Per-site preference: automatic translation policy and the preferred language pair. */
data class SiteTranslationPreference(
    val mode: AutoTranslateMode = AutoTranslateMode.OFF,
    val sourceLanguage: String = TranslationLanguages.AUTO,
    val targetLanguage: String = TranslationLanguages.DEFAULT_TARGET,
) {
    companion object {
        val DEFAULT = SiteTranslationPreference()
    }
}

/** Persistence seam for per-site translation preferences (DataStore/Room wiring lives in the app). */
interface SiteTranslationPreferences {
    fun get(host: String): SiteTranslationPreference
    fun set(host: String, preference: SiteTranslationPreference): Boolean
    fun remove(host: String): Boolean
}

/** In-memory implementation used by the browser session and by unit tests. */
class InMemorySiteTranslationPreferences(
    initial: Map<String, SiteTranslationPreference> = emptyMap(),
) : SiteTranslationPreferences {
    private val lock = Any()
    private val entries = HashMap<String, SiteTranslationPreference>()

    init {
        initial.forEach { (host, preference) ->
            val key = TranslationSites.normalizeHost(host)
            if (key != null) entries[key] = sanitizePreference(preference)
        }
    }

    override fun get(host: String): SiteTranslationPreference {
        val key = TranslationSites.normalizeHost(host) ?: return SiteTranslationPreference.DEFAULT
        return synchronized(lock) { entries[key] ?: SiteTranslationPreference.DEFAULT }
    }

    override fun set(host: String, preference: SiteTranslationPreference): Boolean {
        val key = TranslationSites.normalizeHost(host) ?: return false
        synchronized(lock) { entries[key] = sanitizePreference(preference) }
        return true
    }

    override fun remove(host: String): Boolean {
        val key = TranslationSites.normalizeHost(host) ?: return false
        return synchronized(lock) { entries.remove(key) != null }
    }

    fun snapshot(): Map<String, SiteTranslationPreference> =
        synchronized(lock) { entries.toMap() }

    internal fun sanitizePreference(preference: SiteTranslationPreference): SiteTranslationPreference =
        SiteTranslationPreference(
            mode = preference.mode,
            sourceLanguage = TranslationLanguages.normalizeSource(preference.sourceLanguage)
                ?: TranslationLanguages.AUTO,
            targetLanguage = TranslationLanguages.normalizeTarget(preference.targetLanguage)
                ?: TranslationLanguages.DEFAULT_TARGET,
        )
}

/** URL/host helpers shared by translation preferences and automatic-translation decisions. */
object TranslationSites {
    private const val MAX_URL_CHARS = 8192

    /** Lowercase host without trailing dot, or null for non-http(s) input. */
    fun hostFromUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_CHARS) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        return normalizeHost(uri.host)
    }

    /** Normalizes an already extracted host; rejects paths, ports, whitespace and userinfo. */
    fun normalizeHost(rawHost: String?): String? {
        val host = rawHost?.trim()?.lowercase()?.trimEnd('.') ?: return null
        if (host.isEmpty() || host.length > 253) return null
        if (host.any { it.isWhitespace() || it == '/' || it == '@' || it == ':' || it == '\\' }) return null
        if (host.startsWith('.') || host.contains("..")) return null
        return host
    }
}

/** Result of evaluating a site's preference against a page's declared language. */
sealed interface AutoTranslateDecision {
    object DoNotTranslate : AutoTranslateDecision
    data class Prompt(val targetLanguage: String) : AutoTranslateDecision
    data class Translate(val sourceLanguage: String, val targetLanguage: String) : AutoTranslateDecision
}

/**
 * Pure automatic-translation policy.
 *
 * - OFF never translates automatically.
 * - ASK prompts the user when the page language differs from the preferred target.
 * - ALWAYS starts translation when the source is known and differs from the target.
 * A page language that is missing or unsupported cannot be auto-translated on device (ML Kit
 * does not identify languages), so the decision is [AutoTranslateDecision.DoNotTranslate]
 * unless the site preference names an explicit source language.
 */
object AutoTranslatePolicy {
    fun decide(
        pageLanguage: String?,
        preference: SiteTranslationPreference,
    ): AutoTranslateDecision {
        if (preference.mode == AutoTranslateMode.OFF) return AutoTranslateDecision.DoNotTranslate
        val target = TranslationLanguages.normalizeTarget(preference.targetLanguage)
            ?: TranslationLanguages.DEFAULT_TARGET
        val explicitSource = TranslationLanguages.normalizeSource(preference.sourceLanguage)
            ?: TranslationLanguages.AUTO
        val detected = TranslationLanguages.normalize(pageLanguage)
            ?.takeIf { it != TranslationLanguages.AUTO }
        val source = when {
            explicitSource != TranslationLanguages.AUTO -> explicitSource
            detected != null -> detected
            else -> return AutoTranslateDecision.DoNotTranslate
        }
        if (source == target) return AutoTranslateDecision.DoNotTranslate
        return when (preference.mode) {
            AutoTranslateMode.OFF -> AutoTranslateDecision.DoNotTranslate
            AutoTranslateMode.ASK -> AutoTranslateDecision.Prompt(target)
            AutoTranslateMode.ALWAYS -> AutoTranslateDecision.Translate(source, target)
        }
    }
}
