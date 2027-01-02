package com.hyperdm.browser.translate

/** Per-tab translation phase exposed to the browser UI. */
enum class PageTranslationPhase { IDLE, TRANSLATING, TRANSLATED, RESTORED, FAILED }

/**
 * State of one tab's in-page translation. Page text is never stored here: the state only keeps
 * language codes, counters and typed failures.
 */
sealed interface PageTranslationState {
    val phase: PageTranslationPhase

    data object Idle : PageTranslationState {
        override val phase: PageTranslationPhase = PageTranslationPhase.IDLE
    }

    data class Translating(
        val requestId: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val pageUrl: String? = null,
    ) : PageTranslationState {
        override val phase: PageTranslationPhase = PageTranslationPhase.TRANSLATING
    }

    data class Translated(
        val requestId: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val providerId: String,
        val translatedCount: Int,
    ) : PageTranslationState {
        override val phase: PageTranslationPhase = PageTranslationPhase.TRANSLATED
    }

    data class Restored(
        val restoredCount: Int,
    ) : PageTranslationState {
        override val phase: PageTranslationPhase = PageTranslationPhase.RESTORED
    }

    data class Failed(
        val requestId: String?,
        val failure: TranslationFailure,
        /** True when the page currently shows translated text that "Show original" can restore. */
        val restoreOffered: Boolean,
    ) : PageTranslationState {
        override val phase: PageTranslationPhase = PageTranslationPhase.FAILED
    }
}

/** Read-only view of a tab's translation state for the translate bar (W14-07). */
data class TabTranslationSnapshot(
    val tabId: String,
    val state: PageTranslationState,
    val sourceLanguage: String,
    val targetLanguage: String,
    val applied: Boolean,
    val restorePending: Boolean,
)

/** Result of feeding one event into [TabTranslationStateMachine]. */
sealed interface PageTranslateStep {
    /** Message is stale, malformed, out of order, or has nothing to do. */
    data object Ignored : PageTranslateStep

    /** In-flight translation was cancelled before the page applied any text. */
    data object Cancelled : PageTranslateStep

    /** Native must deliver [message] to the page content script. */
    data class SendToPage(val message: PageTranslateBridge.PageTranslateMessage) : PageTranslateStep

    /** The page returned text blocks; the engine may translate them via the provider chain. */
    data class TranslateTexts(
        val requestId: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val blocks: List<PageTextBlock>,
        val pageLanguage: String?,
        val pageUrl: String?,
    ) : PageTranslateStep

    data class Failed(val failure: TranslationFailure) : PageTranslateStep

    data class Applied(val translatedCount: Int) : PageTranslateStep

    data class Restored(val restoredCount: Int) : PageTranslateStep
}

/**
 * Per-tab translation state machine.
 *
 * Every translate or restore request gets a fresh bounded request id. Replies that carry a
 * different id are ignored, so a late page response or a late provider result after
 * cancellation, a newer request, or a navigation can never move the tab into a wrong state.
 * The state machine is synchronous and free of Android types so it can be verified on the JVM.
 */
class TabTranslationStateMachine(
    val tabId: String,
    private val newRequestId: () -> String = { "tr-${tabId.filter { it.isLetterOrDigit() }.take(12).ifEmpty { "tab" }}" },
) {
    private var stateValue: PageTranslationState = PageTranslationState.Idle
    private var activeRequestId: String? = null
    private var pendingRestoreId: String? = null
    private var appliedOnPage: Boolean = false
    private var pendingProviderId: String? = null
    private var previousTranslated: PageTranslationState.Translated? = null
    private var activeBlocks: List<PageTextBlock> = emptyList()
    private var activePageUrl: String? = null
    private var lastSourceLanguage: String = TranslationLanguages.AUTO
    private var lastTargetLanguage: String = TranslationLanguages.DEFAULT_TARGET

    val state: PageTranslationState get() = stateValue

    /** True when the page DOM currently shows translated text. */
    val isApplied: Boolean get() = appliedOnPage

    /** True when a restore request is waiting for the page to confirm. */
    val hasPendingRestore: Boolean get() = pendingRestoreId != null

    /** Request id of the in-flight translate request, or null. */
    val activeRequestIdOrNull: String? get() = activeRequestId

    fun isActiveRequest(requestId: String): Boolean = requestId == activeRequestId

    fun snapshot(): TabTranslationSnapshot = TabTranslationSnapshot(
        tabId = tabId,
        state = stateValue,
        sourceLanguage = lastSourceLanguage,
        targetLanguage = lastTargetLanguage,
        applied = appliedOnPage,
        restorePending = pendingRestoreId != null,
    )

    /**
     * Starts (or supersedes) an in-page translation. Returns [PageTranslateStep.SendToPage] with
     * the message to deliver to the content script, or [PageTranslateStep.Failed] when the
     * language pair is invalid.
     */
    fun requestTranslate(
        pageUrl: String?,
        sourceLanguage: String,
        targetLanguage: String,
    ): PageTranslateStep {
        val source = TranslationLanguages.normalizeSource(sourceLanguage)
        val target = TranslationLanguages.normalizeTarget(targetLanguage)
        if (source == null || target == null) {
            val failure = translationFailure(TranslationFailureKind.UNSUPPORTED_LANGUAGE)
            stateValue = PageTranslationState.Failed(activeRequestId, failure, appliedOnPage)
            return PageTranslateStep.Failed(failure)
        }
        if (stateValue is PageTranslationState.Translating) {
            // Superseded: the old request id is dropped and its late replies will be ignored.
            activeRequestId = null
            pendingProviderId = null
            activeBlocks = emptyList()
        }
        val current = stateValue
        previousTranslated = if (appliedOnPage && current is PageTranslationState.Translated) current else null
        val requestId = newRequestId()
        activeRequestId = requestId
        pendingRestoreId = null
        pendingProviderId = null
        activeBlocks = emptyList()
        activePageUrl = pageUrl
        lastSourceLanguage = source
        lastTargetLanguage = target
        stateValue = PageTranslationState.Translating(requestId, source, target, pageUrl)
        return PageTranslateStep.SendToPage(PageTranslateBridge.Translate(requestId, source, target))
    }

    /** Handles one raw JSON message coming from the page content script. */
    fun onPageMessage(raw: String): PageTranslateStep {
        val message = PageTranslateBridge.decode(raw) ?: return PageTranslateStep.Ignored
        return when (message) {
            is PageTranslateBridge.Blocks -> onBlocks(message)
            is PageTranslateBridge.Applied -> onApplied(message)
            is PageTranslateBridge.Restored -> onRestored(message)
            is PageTranslateBridge.Error -> onPageError(message)
            else -> PageTranslateStep.Ignored
        }
    }

    private fun onBlocks(message: PageTranslateBridge.Blocks): PageTranslateStep {
        if (message.requestId != activeRequestId) return PageTranslateStep.Ignored
        val current = stateValue as? PageTranslationState.Translating ?: return PageTranslateStep.Ignored
        if (message.blocks.isEmpty()) {
            val failure = translationFailure(TranslationFailureKind.EMPTY_PAGE)
            stateValue = PageTranslationState.Failed(message.requestId, failure, appliedOnPage)
            activeRequestId = null
            return PageTranslateStep.Failed(failure)
        }
        activeBlocks = message.blocks
        return PageTranslateStep.TranslateTexts(
            requestId = message.requestId,
            sourceLanguage = current.sourceLanguage,
            targetLanguage = current.targetLanguage,
            blocks = message.blocks,
            pageLanguage = message.pageLanguage,
            pageUrl = activePageUrl,
        )
    }

    private fun onApplied(message: PageTranslateBridge.Applied): PageTranslateStep {
        if (message.requestId != activeRequestId) return PageTranslateStep.Ignored
        val current = stateValue as? PageTranslationState.Translating ?: return PageTranslateStep.Ignored
        val providerId = pendingProviderId ?: return PageTranslateStep.Ignored
        val appliedCount = message.translatedCount.coerceIn(0, activeBlocks.size)
        appliedOnPage = appliedCount > 0
        previousTranslated = null
        pendingProviderId = null
        stateValue = PageTranslationState.Translated(
            requestId = message.requestId,
            sourceLanguage = current.sourceLanguage,
            targetLanguage = current.targetLanguage,
            providerId = providerId,
            translatedCount = appliedCount,
        )
        return PageTranslateStep.Applied(appliedCount)
    }

    private fun onRestored(message: PageTranslateBridge.Restored): PageTranslateStep {
        if (message.requestId != pendingRestoreId) return PageTranslateStep.Ignored
        val count = message.restoredCount.coerceIn(0, PageTranslateBridge.MAX_BLOCKS)
        pendingRestoreId = null
        activeRequestId = null
        pendingProviderId = null
        appliedOnPage = false
        previousTranslated = null
        activeBlocks = emptyList()
        stateValue = PageTranslationState.Restored(count)
        return PageTranslateStep.Restored(count)
    }

    private fun onPageError(message: PageTranslateBridge.Error): PageTranslateStep {
        val id = message.requestId ?: return PageTranslateStep.Ignored
        if (id == pendingRestoreId) {
            val failure = translationFailure(TranslationFailureKind.PAGE_SCRIPT_ERROR)
            pendingRestoreId = null
            stateValue = PageTranslationState.Failed(activeRequestId, failure, appliedOnPage)
            return PageTranslateStep.Failed(failure)
        }
        if (id != activeRequestId) return PageTranslateStep.Ignored
        val failure = translationFailure(message.code.toFailureKind())
        activeRequestId = null
        pendingProviderId = null
        activeBlocks = emptyList()
        stateValue = PageTranslationState.Failed(id, failure, appliedOnPage)
        return PageTranslateStep.Failed(failure)
    }

    /**
     * Applies the provider result to the in-flight request. Returns [PageTranslateStep.SendToPage]
     * with the sanitized [PageTranslateBridge.Apply] message, or a failed step when the output
     * does not cover every requested block.
     */
    fun onProviderTranslated(
        requestId: String,
        providerId: String,
        translations: List<PageTextBlock>,
    ): PageTranslateStep {
        if (requestId != activeRequestId) return PageTranslateStep.Ignored
        if (stateValue !is PageTranslationState.Translating) return PageTranslateStep.Ignored
        if (providerId.isBlank() || translations.isEmpty() ||
            translations.size > PageTranslateBridge.MAX_BLOCKS
        ) {
            return providerFailed(requestId, retryable = true, providerId = providerId)
        }
        val translatedById = HashMap<Int, String>(translations.size)
        for (block in translations) {
            if (translatedById.put(block.id, block.text) != null) {
                return providerFailed(requestId, retryable = true, providerId = providerId)
            }
        }
        val ordered = ArrayList<PageTextBlock>(activeBlocks.size)
        for (block in activeBlocks) {
            val translated = translatedById[block.id]
                ?: return providerFailed(requestId, retryable = true, providerId = providerId)
            if (translated.isBlank()) {
                return providerFailed(requestId, retryable = true, providerId = providerId)
            }
            ordered += PageTextBlock(block.id, translated)
        }
        val applyMessage = try {
            PageTranslateBridge.encode(PageTranslateBridge.Apply(requestId, ordered))
        } catch (_: IllegalArgumentException) {
            return providerFailed(requestId, retryable = true, providerId = providerId)
        }
        // Round-trip validation guarantees the message the page receives is exactly what the
        // sanitizing codec produced; an invalid block never reaches the page.
        val sanitized = PageTranslateBridge.decode(applyMessage) as? PageTranslateBridge.Apply
            ?: return providerFailed(requestId, retryable = true, providerId = providerId)
        pendingProviderId = providerId
        return PageTranslateStep.SendToPage(sanitized)
    }

    /** Records a typed provider failure for the in-flight request (stale failures are ignored). */
    fun onProviderFailure(requestId: String, failure: TranslationFailure): PageTranslateStep {
        if (requestId != activeRequestId) return PageTranslateStep.Ignored
        val typed = failure.copy(providerId = failure.providerId ?: pendingProviderId ?: failure.providerId)
        activeRequestId = null
        pendingProviderId = null
        activeBlocks = emptyList()
        stateValue = PageTranslationState.Failed(requestId, typed, appliedOnPage)
        return PageTranslateStep.Failed(typed)
    }

    /** Records the external handoff fallback; the handoff is offered, never opened automatically. */
    fun onHandoffRequired(
        requestId: String,
        handoff: ExternalHandoff,
        lastFailure: TranslationFailure?,
    ): PageTranslateStep {
        if (requestId != activeRequestId) return PageTranslateStep.Ignored
        val failure = TranslationFailure(
            kind = lastFailure?.kind ?: TranslationFailureKind.HANDOFF_ONLY,
            retryable = lastFailure?.retryable ?: false,
            providerId = lastFailure?.providerId,
            handoff = handoff,
        )
        activeRequestId = null
        pendingProviderId = null
        activeBlocks = emptyList()
        stateValue = PageTranslationState.Failed(requestId, failure, appliedOnPage)
        return PageTranslateStep.Failed(failure)
    }

    /**
     * Cancels a provider call that was cancelled by its caller. A stale request id is ignored.
     * When the page already shows a previous translation, the tab returns to that translation.
     */
    fun onProviderCancelled(requestId: String): PageTranslateStep {
        if (requestId != activeRequestId) return PageTranslateStep.Ignored
        activeRequestId = null
        pendingProviderId = null
        activeBlocks = emptyList()
        val previous = previousTranslated
        stateValue = when {
            appliedOnPage && previous != null -> previous
            appliedOnPage -> PageTranslationState.Failed(
                requestId = null,
                failure = translationFailure(TranslationFailureKind.PROVIDER_FAILED),
                restoreOffered = true,
            )
            else -> PageTranslationState.Idle
        }
        previousTranslated = null
        return PageTranslateStep.Cancelled
    }

    /** Records that native could not deliver [requestId] (or the pending restore) to the page. */
    fun onSendFailed(requestId: String, kind: TranslationFailureKind): PageTranslateStep {
        if (requestId == pendingRestoreId) {
            pendingRestoreId = null
            val failure = translationFailure(kind)
            stateValue = PageTranslationState.Failed(activeRequestId, failure, appliedOnPage)
            return PageTranslateStep.Failed(failure)
        }
        if (requestId != activeRequestId) return PageTranslateStep.Ignored
        val failure = translationFailure(kind)
        activeRequestId = null
        pendingProviderId = null
        activeBlocks = emptyList()
        stateValue = PageTranslationState.Failed(requestId, failure, appliedOnPage)
        return PageTranslateStep.Failed(failure)
    }

    /**
     * "Show original": restores the cached original text in the page without reloading.
     * When nothing has been applied yet, an in-flight translation is cancelled instead.
     */
    fun restore(): PageTranslateStep {
        if (!appliedOnPage) {
            if (stateValue is PageTranslationState.Translating) {
                activeRequestId = null
                pendingProviderId = null
                activeBlocks = emptyList()
                previousTranslated = null
                stateValue = PageTranslationState.Idle
                return PageTranslateStep.Cancelled
            }
            return PageTranslateStep.Ignored
        }
        val restoreId = newRequestId()
        pendingRestoreId = restoreId
        // Any in-flight translate is superseded by the restore confirmation.
        activeRequestId = null
        pendingProviderId = null
        activeBlocks = emptyList()
        return PageTranslateStep.SendToPage(PageTranslateBridge.Restore(restoreId))
    }

    /** Cancels an in-flight translation; if the page already shows translated text, restores it. */
    fun cancel(): PageTranslateStep {
        if (appliedOnPage) return restore()
        if (stateValue is PageTranslationState.Translating) {
            activeRequestId = null
            pendingProviderId = null
            activeBlocks = emptyList()
            previousTranslated = null
            stateValue = PageTranslationState.Idle
            return PageTranslateStep.Cancelled
        }
        return PageTranslateStep.Ignored
    }

    /** Resets the tab on navigation; late replies from the previous document are ignored. */
    fun onNavigation(): PageTranslationState {
        activeRequestId = null
        pendingRestoreId = null
        pendingProviderId = null
        appliedOnPage = false
        previousTranslated = null
        activeBlocks = emptyList()
        activePageUrl = null
        stateValue = PageTranslationState.Idle
        return stateValue
    }

    private fun providerFailed(
        requestId: String,
        retryable: Boolean,
        providerId: String?,
    ): PageTranslateStep {
        val failure = TranslationFailure(
            kind = TranslationFailureKind.PROVIDER_FAILED,
            retryable = retryable,
            providerId = providerId,
        )
        activeRequestId = null
        pendingProviderId = null
        activeBlocks = emptyList()
        stateValue = PageTranslationState.Failed(requestId, failure, appliedOnPage)
        return PageTranslateStep.Failed(failure)
    }
}

private fun PageTranslateErrorCode.toFailureKind(): TranslationFailureKind = when (this) {
    PageTranslateErrorCode.NO_TEXT -> TranslationFailureKind.EMPTY_PAGE
    PageTranslateErrorCode.UNSUPPORTED_LANGUAGE -> TranslationFailureKind.UNSUPPORTED_LANGUAGE
    PageTranslateErrorCode.PAGE_UNAVAILABLE -> TranslationFailureKind.PAGE_UNAVAILABLE
    PageTranslateErrorCode.INVALID_MESSAGE,
    PageTranslateErrorCode.SCRIPT_ERROR,
    PageTranslateErrorCode.APPLY_FAILED,
    PageTranslateErrorCode.RESTORE_FAILED,
    PageTranslateErrorCode.UNKNOWN,
    -> TranslationFailureKind.PAGE_SCRIPT_ERROR
}
