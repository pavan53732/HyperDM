package com.hyperdm.browser.translate

import kotlinx.coroutines.CancellationException

/** Delivers one bridge message to the tab's content script (`translate.js`). */
fun interface PageMessageSender {
    suspend fun send(tabId: String, message: PageTranslateBridge.PageTranslateMessage)
}

/** Outcome of evaluating a page load against per-site auto-translation preferences. */
data class AutoTranslateOutcome(
    val decision: AutoTranslateDecision,
    val state: PageTranslationState,
)

/**
 * In-page translation engine.
 *
 * Owns one [TabTranslationStateMachine] per tab, drives the strict-CSP content script through
 * [PageTranslateBridge] messages, and routes page text only through the on-device provider
 * chain from [TranslationProviderRegistry]. When no on-device provider is available or every
 * on-device attempt fails, the tab ends in a typed failure that offers the sanitized external
 * handoff; the engine never opens the handoff itself and never sends page text to it.
 *
 * Cancellation safety: every request has its own id. Results from a cancelled, superseded or
 * navigated-away request are dropped by the state machine, and cancellation of the calling
 * coroutine propagates after the machine forgets the in-flight request.
 */
class PageTranslationEngine(
    private val registry: TranslationProviderRegistry,
    private val sender: PageMessageSender,
    private val preferences: SiteTranslationPreferences = InMemorySiteTranslationPreferences(),
    private val providerTimeoutMs: Long = TranslationProviderRegistry.DEFAULT_PROVIDER_TIMEOUT_MS,
) {
    private val lock = Any()
    private val machines = HashMap<String, TabTranslationStateMachine>()
    private var sequence = 0L

    fun machine(tabId: String): TabTranslationStateMachine = synchronized(lock) {
        machines.getOrPut(tabId) { TabTranslationStateMachine(tabId) { nextRequestId(tabId) } }
    }

    fun state(tabId: String): PageTranslationState = machine(tabId).state

    fun snapshot(tabId: String): TabTranslationSnapshot = machine(tabId).snapshot()

    /** Drops a closed tab's state. */
    fun forgetTab(tabId: String) {
        synchronized(lock) { machines.remove(tabId) }
    }

    /** Pure auto-translation decision for a page, based on the site's stored preference. */
    fun decideAutoTranslate(pageUrl: String?, pageLanguage: String?): AutoTranslateDecision {
        val host = TranslationSites.hostFromUrl(pageUrl)
        val preference = if (host != null) preferences.get(host) else SiteTranslationPreference.DEFAULT
        return AutoTranslatePolicy.decide(pageLanguage, preference)
    }

    /** Evaluates the per-site auto-translate policy and starts translation when the policy says so. */
    suspend fun startAutoTranslate(
        tabId: String,
        pageUrl: String?,
        pageLanguage: String?,
    ): AutoTranslateOutcome {
        val decision = decideAutoTranslate(pageUrl, pageLanguage)
        val state = when (decision) {
            AutoTranslateDecision.DoNotTranslate -> machine(tabId).state
            is AutoTranslateDecision.Prompt -> machine(tabId).state
            is AutoTranslateDecision.Translate -> startTranslation(
                tabId = tabId,
                pageUrl = pageUrl,
                sourceLanguage = decision.sourceLanguage,
                targetLanguage = decision.targetLanguage,
            )
        }
        return AutoTranslateOutcome(decision, state)
    }

    /**
     * Starts translating the tab's page. Invalid language pairs fail with a typed error, and a
     * page that cannot be reached fails with [TranslationFailureKind.PAGE_UNAVAILABLE].
     */
    suspend fun startTranslation(
        tabId: String,
        pageUrl: String?,
        sourceLanguage: String,
        targetLanguage: String,
    ): PageTranslationState {
        val machine = machine(tabId)
        val step = machine.requestTranslate(pageUrl, sourceLanguage, targetLanguage)
        if (step is PageTranslateStep.SendToPage) {
            val requestId = step.message.requestId ?: ""
            deliver(tabId, machine, step.message, requestId, TranslationFailureKind.PAGE_UNAVAILABLE)
        }
        return machine.state
    }

    /**
     * Feeds one raw JSON message from the content script into the tab's state machine.
     * A `Blocks` reply triggers the provider chain; an `Apply` message is delivered back to
     * the page only when every extracted block has a validated translation.
     */
    suspend fun onPageMessage(tabId: String, raw: String): PageTranslationState {
        val machine = machine(tabId)
        val step = machine.onPageMessage(raw)
        if (step is PageTranslateStep.TranslateTexts) {
            translateBlocks(tabId, machine, step)
        }
        return machine.state
    }

    /** "Show original": restores cached original text in the page without a reload. */
    suspend fun showOriginal(tabId: String): PageTranslationState {
        val machine = machine(tabId)
        val step = machine.restore()
        if (step is PageTranslateStep.SendToPage) {
            val requestId = step.message.requestId ?: ""
            deliver(tabId, machine, step.message, requestId, TranslationFailureKind.PAGE_SCRIPT_ERROR)
        }
        return machine.state
    }

    /** Cancels an in-flight translation, restoring the page if translated text is showing. */
    suspend fun cancel(tabId: String): PageTranslationState {
        val machine = machine(tabId)
        val step = machine.cancel()
        if (step is PageTranslateStep.SendToPage) {
            val requestId = step.message.requestId ?: ""
            deliver(tabId, machine, step.message, requestId, TranslationFailureKind.PAGE_SCRIPT_ERROR)
        }
        return machine.state
    }

    /** Resets a tab when its document navigates; late replies from the old page are ignored. */
    fun onNavigation(tabId: String): PageTranslationState = machine(tabId).onNavigation()

    private suspend fun translateBlocks(
        tabId: String,
        machine: TabTranslationStateMachine,
        step: PageTranslateStep.TranslateTexts,
    ) {
        val plan = TranslationChunker.plan(step.blocks)
        if (plan.blocks.isEmpty() || plan.batches.isEmpty()) {
            machine.onProviderFailure(step.requestId, translationFailure(TranslationFailureKind.EMPTY_PAGE))
            return
        }
        val translatedParts = HashMap<Pair<Int, Int>, String>()
        var providerId: String? = null

        for (batch in plan.batches) {
            if (!machine.isActiveRequest(step.requestId)) return
            val result = try {
                registry.translate(
                    TranslationJob(
                        sourceLanguage = step.sourceLanguage,
                        targetLanguage = step.targetLanguage,
                        texts = batch.items.map { it.text },
                        pageUrl = step.pageUrl,
                    ),
                    providerTimeoutMs = providerTimeoutMs,
                )
            } catch (cancelled: CancellationException) {
                machine.onProviderCancelled(step.requestId)
                throw cancelled
            }
            when (result) {
                is TranslationResult.Translated -> {
                    if (result.texts.size != batch.items.size) {
                        machine.onProviderFailure(
                            step.requestId,
                            TranslationFailure(
                                kind = TranslationFailureKind.PROVIDER_FAILED,
                                retryable = true,
                                providerId = result.providerId,
                            ),
                        )
                        return
                    }
                    if (providerId == null) providerId = result.providerId
                    batch.items.forEachIndexed { index, item ->
                        translatedParts[item.blockId to item.partIndex] = result.texts[index]
                    }
                }
                is TranslationResult.HandoffRequired -> {
                    machine.onHandoffRequired(step.requestId, result.handoff, result.lastFailure)
                    return
                }
                is TranslationResult.Failed -> {
                    machine.onProviderFailure(step.requestId, result.failure)
                    return
                }
            }
        }

        val resolvedProvider = providerId
        if (resolvedProvider == null) {
            machine.onProviderFailure(
                step.requestId,
                translationFailure(TranslationFailureKind.PROVIDER_FAILED, retryable = true),
            )
            return
        }
        val assembled = TranslationChunker.reassemble(plan, translatedParts)
        if (assembled == null) {
            machine.onProviderFailure(
                step.requestId,
                TranslationFailure(
                    kind = TranslationFailureKind.PROVIDER_FAILED,
                    retryable = true,
                    providerId = resolvedProvider,
                ),
            )
            return
        }
        val translations = ArrayList<PageTextBlock>(step.blocks.size)
        for (block in step.blocks) {
            val text = assembled[block.id] ?: continue
            translations += PageTextBlock(block.id, text)
        }
        val applyStep = machine.onProviderTranslated(step.requestId, resolvedProvider, translations)
        if (applyStep is PageTranslateStep.SendToPage) {
            deliver(tabId, machine, applyStep.message, step.requestId, TranslationFailureKind.PAGE_SCRIPT_ERROR)
        }
    }

    private suspend fun deliver(
        tabId: String,
        machine: TabTranslationStateMachine,
        message: PageTranslateBridge.PageTranslateMessage,
        requestId: String,
        failureKind: TranslationFailureKind,
    ) {
        try {
            sender.send(tabId, message)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            machine.onSendFailed(requestId, failureKind)
        }
    }

    private fun nextRequestId(tabId: String): String {
        val counter = synchronized(lock) { ++sequence }
        val safeTab = tabId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(16)
            .ifEmpty { "tab" }
        return "tr-$safeTab-$counter"
    }
}
