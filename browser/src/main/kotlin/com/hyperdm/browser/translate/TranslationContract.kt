package com.hyperdm.browser.translate

/**
 * Language handling and value types shared by the in-page translation engine and its providers.
 *
 * Language tags are normalized lowercase codes. [TranslationLanguages.ON_DEVICE] matches the 59
 * languages in the on-device ML Kit translation model metadata bundled by
 * `com.google.mlkit:translate:17.0.3` (English-pivot pairs). `auto` is accepted as a source-only
 * tag; on-device translation requires an explicit source language.
 */
object TranslationLanguages {
    const val AUTO = "auto"
    const val DEFAULT_TARGET = "en"

    /** Languages that have an on-device model. Kept in sync with the provider allowlist. */
    val ON_DEVICE: Set<String> = linkedSetOf(
        "af", "ar", "be", "bg", "bn", "ca", "cs", "cy", "da", "de", "el", "en", "eo", "es",
        "et", "fa", "fi", "fr", "ga", "gl", "gu", "hi", "hr", "ht", "hu", "id", "is", "it",
        "iw", "ja", "ka", "kn", "ko", "lt", "lv", "mk", "mr", "ms", "mt", "nl", "no", "pl",
        "pt", "ro", "ru", "sk", "sl", "sq", "sv", "sw", "ta", "te", "th", "tl", "tr", "uk",
        "ur", "vi", "zh",
    )

    private val TAG_PATTERN = Regex("^[a-z]{2,3}(-[a-z0-9]{2,8}){0,2}$")

    /** Regional/legacy tags mapped onto the codes the on-device models understand. */
    private val ALIASES = mapOf(
        "he" to "iw",
        "in" to "id",
        "zh-cn" to "zh",
        "zh-sg" to "zh",
        "zh-hans" to "zh",
        "zh-hant" to "zh",
        "zh-tw" to "zh",
        "zh-hk" to "zh",
    )

    /** Returns the normalized supported tag, `auto`, or null when the value is invalid/unknown. */
    fun normalize(raw: String?): String? {
        val trimmed = raw?.trim()?.lowercase() ?: return null
        if (trimmed.isEmpty() || trimmed.length > 16) return null
        if (trimmed == AUTO) return AUTO
        val tag = ALIASES[trimmed] ?: run {
            if (!TAG_PATTERN.matches(trimmed)) return null
            val primary = trimmed.substringBefore('-')
            ALIASES[primary] ?: primary
        }
        return tag.takeIf { it in ON_DEVICE }
    }

    /** Normalizes a source tag; `auto` is allowed. */
    fun normalizeSource(raw: String?): String? = normalize(raw)?.takeIf { it == AUTO || it in ON_DEVICE }

    /** Normalizes a target tag; `auto` is not a valid target. */
    fun normalizeTarget(raw: String?): String? = normalize(raw)?.takeIf { it != AUTO && it in ON_DEVICE }

    fun isSupportedTag(tag: String): Boolean = tag in ON_DEVICE

    fun isAuto(tag: String?): Boolean = tag?.trim()?.equals(AUTO, ignoreCase = true) == true
}

/** Normalized source/target language pair remembered per tab. */
data class TranslationLanguagePair(
    val sourceLanguage: String,
    val targetLanguage: String,
)

/** One DOM text block identified by a page-local integer id. */
data class PageTextBlock(val id: Int, val text: String)

/** Request delivered only to providers that process page text on device. */
data class ProviderTranslationRequest(
    val sourceLanguage: String,
    val targetLanguage: String,
    val texts: List<String>,
)

/**
 * Request delivered only to handoff providers. Handoff providers receive the page URL and the
 * language pair, never page text.
 */
data class HandoffRequest(
    val pageUrl: String?,
    val sourceLanguage: String?,
    val targetLanguage: String?,
)

/** Sanitized external translation URL; the only page-derived value a handoff may expose. */
data class ExternalHandoff(
    val url: String,
    val serviceHost: String,
)

enum class ProviderCost { FREE, PAID }

enum class ProviderPrivacy { ON_DEVICE, EXTERNAL_HANDOFF }

sealed interface ProviderAvailability {
    object Ready : ProviderAvailability
    data class NeedsSetup(val reason: ProviderUnavailableReason) : ProviderAvailability
    data class Unavailable(val reason: ProviderUnavailableReason) : ProviderAvailability
}

enum class ProviderUnavailableReason {
    NOT_CONFIGURED,
    NOT_SUPPORTED,
    PERMISSION_DENIED,
    ENGINE_ERROR,
}

sealed interface ProviderPrepareResult {
    object Ready : ProviderPrepareResult
    data class NotReady(val failure: TranslationFailure) : ProviderPrepareResult
}

sealed interface ProviderOutcome {
    data class Translated(val texts: List<String>) : ProviderOutcome
    data class Handoff(val handoff: ExternalHandoff) : ProviderOutcome
    data class Failed(val failure: TranslationFailure) : ProviderOutcome
}

/** Typed translation failure. Never carries page text, URLs, or provider exception messages. */
data class TranslationFailure(
    val kind: TranslationFailureKind,
    val retryable: Boolean = false,
    val providerId: String? = null,
    val handoff: ExternalHandoff? = null,
)

enum class TranslationFailureKind {
    INVALID_REQUEST,
    UNSUPPORTED_LANGUAGE,
    SOURCE_LANGUAGE_REQUIRED,
    ENGINE_UNAVAILABLE,
    MODEL_DOWNLOAD_REQUIRED,
    MODEL_DOWNLOAD_FAILED,
    PROVIDER_TIMEOUT,
    PROVIDER_FAILED,
    NO_PROVIDER_AVAILABLE,
    PAGE_UNAVAILABLE,
    HANDOFF_NOT_SUPPORTED,
    HANDOFF_ONLY,
    EMPTY_PAGE,
    PAGE_SCRIPT_ERROR,
}

/** Outcome of the ordered provider chain. */
sealed interface TranslationResult {
    data class Translated(val texts: List<String>, val providerId: String) : TranslationResult

    data class HandoffRequired(
        val handoff: ExternalHandoff,
        val attemptedProviderIds: List<String>,
        val lastFailure: TranslationFailure?,
    ) : TranslationResult {
        /** Failure view surfaced by the per-tab state machine (handoff is offered, never auto-opened). */
        val failure: TranslationFailure
            get() = TranslationFailure(
                kind = lastFailure?.kind ?: TranslationFailureKind.HANDOFF_ONLY,
                retryable = lastFailure?.retryable ?: false,
                providerId = lastFailure?.providerId,
                handoff = handoff,
            )
    }

    data class Failed(
        val failure: TranslationFailure,
        val attemptedProviderIds: List<String>,
    ) : TranslationResult
}

/** Provider-level failure helper; keeps call sites free of message strings. */
internal fun translationFailure(
    kind: TranslationFailureKind,
    retryable: Boolean = false,
    handoff: ExternalHandoff? = null,
): TranslationFailure = TranslationFailure(kind = kind, retryable = retryable, handoff = handoff)
