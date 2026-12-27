package com.hyperdm.app.features.translate

import com.hyperdm.browser.translate.AutoTranslateOutcome
import com.hyperdm.browser.translate.PageTranslationEngine
import com.hyperdm.browser.translate.PageTranslationState
import com.hyperdm.browser.translate.TabTranslationSnapshot

/**
 * Small seam between the translate bar's ViewModel and the per-tab translation engine.
 *
 * Every method maps one-to-one onto [PageTranslationEngine]; the port exists so the ViewModel
 * can be exercised on the JVM against a fake engine without GeckoView, providers or a page.
 */
interface TranslateEnginePort {
    /** Current state of a tab; a tab the engine has not seen reports an idle snapshot. */
    fun snapshot(tabId: String): TabTranslationSnapshot

    suspend fun translate(
        tabId: String,
        pageUrl: String?,
        sourceLanguage: String,
        targetLanguage: String,
    ): PageTranslationState

    suspend fun autoTranslate(tabId: String, pageUrl: String?, pageLanguage: String?): AutoTranslateOutcome

    suspend fun showOriginal(tabId: String): PageTranslationState

    suspend fun cancel(tabId: String): PageTranslationState

    fun onNavigation(tabId: String)

    fun forgetTab(tabId: String)
}

/** Production adapter that forwards directly to the browser module's translation engine. */
class PageTranslationEnginePort(
    private val engine: PageTranslationEngine,
) : TranslateEnginePort {

    override fun snapshot(tabId: String): TabTranslationSnapshot = engine.snapshot(tabId)

    override suspend fun translate(
        tabId: String,
        pageUrl: String?,
        sourceLanguage: String,
        targetLanguage: String,
    ): PageTranslationState = engine.startTranslation(tabId, pageUrl, sourceLanguage, targetLanguage)

    override suspend fun autoTranslate(
        tabId: String,
        pageUrl: String?,
        pageLanguage: String?,
    ): AutoTranslateOutcome = engine.startAutoTranslate(tabId, pageUrl, pageLanguage)

    override suspend fun showOriginal(tabId: String): PageTranslationState = engine.showOriginal(tabId)

    override suspend fun cancel(tabId: String): PageTranslationState = engine.cancel(tabId)

    override fun onNavigation(tabId: String) {
        engine.onNavigation(tabId)
    }

    override fun forgetTab(tabId: String) {
        engine.forgetTab(tabId)
    }
}
