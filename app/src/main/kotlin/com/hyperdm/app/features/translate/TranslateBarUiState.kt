package com.hyperdm.app.features.translate

import com.hyperdm.browser.translate.TranslationFailureKind
import com.hyperdm.browser.translate.TranslationLanguages

/** Visual phase of the compact in-page translate bar. */
enum class TranslateBarPhase {
    /** No bound tab, or the user closed the bar for this tab. */
    HIDDEN,

    /** The bound tab cannot be translated (non-http(s) page or missing host). */
    DISABLED,

    /** The page can be translated and is not currently translated. */
    READY,

    /** The site's stored preference asks the user before translating. */
    PROMPT,

    /** A translation request is in flight (loading). */
    TRANSLATING,

    /** Translated text is applied to the page; "Show original" is available. */
    TRANSLATED,

    /** The page contained no text blocks to translate (empty state). */
    EMPTY,

    /** A typed translation failure; retry/handoff/restore depend on the failure. */
    ERROR,
}

/** Transient, non-fatal notice mapped to a string resource in [TranslateBar]. */
enum class TranslateNotice {
    PREFERENCE_NOT_SAVED,
}

/**
 * Pure state rendered by the compact translate bar.
 *
 * The state carries only language codes, counters, typed failure metadata and the sanitized
 * handoff URL that the user may explicitly open. No page text is stored here, and nothing in
 * this model is ever logged.
 */
data class TranslateBarUiState(
    val tabId: String? = null,
    val host: String? = null,
    val phase: TranslateBarPhase = TranslateBarPhase.HIDDEN,
    val sourceLanguage: String = TranslationLanguages.AUTO,
    val targetLanguage: String = TranslationLanguages.DEFAULT_TARGET,
    val autoTranslate: Boolean = false,
    val translatedCount: Int = 0,
    val failureKind: TranslationFailureKind? = null,
    val retryable: Boolean = false,
    val handoffUrl: String? = null,
    val restoreOffered: Boolean = false,
    val showingOriginal: Boolean = false,
    val restorePending: Boolean = false,
    val notice: TranslateNotice? = null,
) {
    /** True when the bar has something to show for the bound tab. */
    val visible: Boolean get() = phase != TranslateBarPhase.HIDDEN

    /** True when the target language selector and auto-translate switch make sense. */
    val optionsVisible: Boolean
        get() = when (phase) {
            TranslateBarPhase.READY,
            TranslateBarPhase.PROMPT,
            TranslateBarPhase.TRANSLATING,
            TranslateBarPhase.TRANSLATED,
            TranslateBarPhase.ERROR,
            -> true
            TranslateBarPhase.HIDDEN,
            TranslateBarPhase.DISABLED,
            TranslateBarPhase.EMPTY,
            -> false
        }
}
