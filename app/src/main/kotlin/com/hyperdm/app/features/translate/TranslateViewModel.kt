package com.hyperdm.app.features.translate

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyperdm.browser.translate.AutoTranslateDecision
import com.hyperdm.browser.translate.AutoTranslateMode
import com.hyperdm.browser.translate.AutoTranslateOutcome
import com.hyperdm.browser.translate.PageTranslationState
import com.hyperdm.browser.translate.SiteTranslationPreference
import com.hyperdm.browser.translate.SiteTranslationPreferences
import com.hyperdm.browser.translate.TranslationFailureKind
import com.hyperdm.browser.translate.TranslationLanguages
import com.hyperdm.browser.translate.TranslationSites
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder for the compact in-page translate bar.
 *
 * It consumes the browser translation engine through [TranslateEnginePort] and persists the
 * per-site auto-translate/language preference through the engine's [SiteTranslationPreferences]
 * port. Only language codes, counters and typed failures are kept in memory; page text never
 * enters this ViewModel and nothing is logged.
 */
class TranslateViewModel(
    private val engine: TranslateEnginePort,
    private val preferences: SiteTranslationPreferences,
) : ViewModel() {

    companion object {
        /**
         * Explicit factory so the bar stays outside Hilt's ViewModel map: the Captain wires the
         * engine port and the site-preference store where the browser module already builds them.
         */
        fun factory(
            engine: TranslateEnginePort,
            preferences: SiteTranslationPreferences,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { TranslateViewModel(engine, preferences) }
        }
    }

    private val _ui = MutableStateFlow(TranslateBarUiState())
    val ui: StateFlow<TranslateBarUiState> = _ui.asStateFlow()

    private data class TabMemory(
        val pageUrl: String?,
        val pageLanguage: String?,
        val host: String?,
        /** Per-tab target language chosen by the user; null falls back to the site preference. */
        val targetLanguage: String? = null,
    )

    private val tabs = HashMap<String, TabMemory>()
    private val dismissedTabs = HashSet<String>()
    private val loadTokens = HashMap<String, Long>()
    private var loadSequence = 0L
    private var currentTabId: String? = null

    /**
     * Shows the bar for [tabId] and reflects the engine's current per-tab state. Call on tab
     * switches and when the bar is reopened; the target language chosen for a tab is remembered
     * per tab, while the stored per-site preference seeds a tab that has no choice yet.
     */
    fun bindTab(tabId: String, pageUrl: String?, pageLanguage: String? = null) {
        val host = TranslationSites.hostFromUrl(pageUrl)
        val previousTarget = tabs[tabId]?.targetLanguage
        tabs[tabId] = TabMemory(
            pageUrl = pageUrl,
            pageLanguage = pageLanguage,
            host = host,
            targetLanguage = previousTarget,
        )
        dismissedTabs.remove(tabId)
        currentTabId = tabId
        refreshFromTab(tabId)
    }

    /**
     * Call when a tab finishes loading a document: resets the tab's translation state, then lets
     * the engine evaluate the site's auto-translate policy for the page.
     */
    fun onPageLoaded(tabId: String, pageUrl: String?, pageLanguage: String? = null) {
        val host = TranslationSites.hostFromUrl(pageUrl)
        val previousTarget = tabs[tabId]?.targetLanguage
        tabs[tabId] = TabMemory(
            pageUrl = pageUrl,
            pageLanguage = pageLanguage,
            host = host,
            targetLanguage = previousTarget,
        )
        dismissedTabs.remove(tabId)
        currentTabId = tabId
        val token = ++loadSequence
        loadTokens[tabId] = token
        engine.onNavigation(tabId)
        refreshFromTab(tabId)
        if (host == null) return
        viewModelScope.launch {
            val outcome = engine.autoTranslate(tabId, pageUrl, pageLanguage)
            if (currentTabId == tabId && loadTokens[tabId] == token) {
                applyAutoOutcome(outcome)
            }
        }
    }

    /**
     * Call when a tab starts navigating; late replies and auto-translate results from the
     * previous document are ignored and the bar returns to its idle state.
     */
    fun onNavigation(tabId: String) {
        loadTokens[tabId] = ++loadSequence
        engine.onNavigation(tabId)
        if (tabs.containsKey(tabId) && currentTabId == tabId) refreshFromTab(tabId)
    }

    /** Call when a tab is closed so neither the engine nor the bar keeps its state. */
    fun onTabClosed(tabId: String) {
        loadTokens.remove(tabId)
        tabs.remove(tabId)
        dismissedTabs.remove(tabId)
        engine.forgetTab(tabId)
        if (currentTabId == tabId) {
            currentTabId = null
            _ui.value = TranslateBarUiState()
        }
    }

    /** Closes the bar for the current tab until the next bind/page load. */
    fun dismiss() {
        val tabId = currentTabId ?: return
        dismissedTabs += tabId
        _ui.value = TranslateBarUiState()
    }

    /** Declines an engine-requested auto-translate prompt without changing the site policy. */
    fun dismissPrompt() {
        if (_ui.value.phase != TranslateBarPhase.PROMPT) return
        _ui.value = _ui.value.copy(phase = TranslateBarPhase.READY)
    }

    fun consumeNotice() {
        if (_ui.value.notice != null) _ui.value = _ui.value.copy(notice = null)
    }

    /**
     * Selects the target language for the current tab. When the page is already translated (or
     * translating), the page is re-translated into the new target without a reload.
     */
    fun selectTargetLanguage(language: String) {
        val tabId = currentTabId ?: return
        if (tabId in dismissedTabs) return
        val memory = tabs[tabId] ?: return
        val host = memory.host ?: return
        val target = TranslationLanguages.normalizeTarget(language) ?: return
        var notice: TranslateNotice? = null
        val stored = preferences.get(host)
        if (!preferences.set(host, stored.copy(targetLanguage = target))) {
            notice = TranslateNotice.PREFERENCE_NOT_SAVED
        }
        tabs[tabId] = memory.copy(targetLanguage = target)
        val ui = _ui.value
        _ui.value = ui.copy(targetLanguage = target, notice = notice)
        if (ui.phase == TranslateBarPhase.TRANSLATED || ui.phase == TranslateBarPhase.TRANSLATING) {
            startTranslation(tabId)
        }
    }

    /**
     * Turns automatic translation for the current site on ("always") or off. Turning it on for a
     * page that is not translated yet starts translating it now.
     */
    fun setAutoTranslate(enabled: Boolean) {
        val tabId = currentTabId ?: return
        if (tabId in dismissedTabs) return
        val memory = tabs[tabId] ?: return
        val host = memory.host ?: return
        val ui = _ui.value
        var notice: TranslateNotice? = null
        val mode = if (enabled) AutoTranslateMode.ALWAYS else AutoTranslateMode.OFF
        val stored = preferences.get(host)
        if (!preferences.set(host, stored.copy(mode = mode))) {
            notice = TranslateNotice.PREFERENCE_NOT_SAVED
        }
        _ui.value = ui.copy(autoTranslate = enabled, notice = notice)
        if (enabled && (ui.phase == TranslateBarPhase.READY || ui.phase == TranslateBarPhase.PROMPT)) {
            startTranslation(tabId)
        }
    }

    /** Starts translating the current page (the primary "Translate" action). */
    fun translate() {
        _ui.value = _ui.value.copy(notice = null)
        val tabId = currentTabId ?: return
        startTranslation(tabId)
    }

    /** Retries the current language pair after a failure. */
    fun retry() {
        _ui.value = _ui.value.copy(notice = null)
        val tabId = currentTabId ?: return
        startTranslation(tabId)
    }

    /** "Show original": restores the page's cached original text without reloading. */
    fun showOriginal() {
        val tabId = currentTabId ?: return
        if (tabId in dismissedTabs) return
        if (tabs[tabId]?.host == null) return
        viewModelScope.launch {
            val state = engine.showOriginal(tabId)
            if (currentTabId == tabId) {
                applyState(state)
                if (engine.snapshot(tabId).restorePending) {
                    _ui.value = _ui.value.copy(restorePending = true)
                }
            }
        }
    }

    /** Cancels an in-flight translation (restoring translated text if any is applied). */
    fun cancel() {
        val tabId = currentTabId ?: return
        if (tabId in dismissedTabs) return
        if (tabs[tabId]?.host == null) return
        viewModelScope.launch {
            val state = engine.cancel(tabId)
            if (currentTabId == tabId) applyState(state)
        }
    }

    /**
     * Re-reads the engine snapshot for the current tab. The bar polls this only while a
     * translation or restore is in flight, because the engine reports page replies via its
     * snapshot rather than a Flow.
     */
    fun refresh() {
        val tabId = currentTabId ?: return
        if (tabId in dismissedTabs) return
        val memory = tabs[tabId] ?: return
        if (memory.host == null) return
        val phase = _ui.value.phase
        if (phase == TranslateBarPhase.HIDDEN ||
            phase == TranslateBarPhase.DISABLED ||
            phase == TranslateBarPhase.PROMPT
        ) {
            return
        }
        val snapshot = engine.snapshot(tabId)
        applyState(snapshot.state)
        if (snapshot.restorePending) _ui.value = _ui.value.copy(restorePending = true)
    }

    private fun startTranslation(tabId: String) {
        if (tabId in dismissedTabs) return
        val memory = tabs[tabId] ?: return
        val host = memory.host
        if (host == null) {
            if (currentTabId == tabId) {
                _ui.value = _ui.value.copy(phase = TranslateBarPhase.DISABLED)
            }
            return
        }
        val pref = preferences.get(host)
        val target = TranslationLanguages.normalizeTarget(memory.targetLanguage ?: pref.targetLanguage)
            ?: TranslationLanguages.DEFAULT_TARGET
        val source = resolveSource(pref, memory.pageLanguage)
        if (source != TranslationLanguages.AUTO && source == target) {
            val applied = engine.snapshot(tabId).applied
            _ui.value = _ui.value.copy(
                phase = TranslateBarPhase.ERROR,
                sourceLanguage = source,
                targetLanguage = target,
                translatedCount = 0,
                failureKind = TranslationFailureKind.INVALID_REQUEST,
                retryable = false,
                handoffUrl = null,
                restoreOffered = applied,
                showingOriginal = false,
                restorePending = false,
            )
            return
        }
        _ui.value = _ui.value.copy(
            phase = TranslateBarPhase.TRANSLATING,
            sourceLanguage = source,
            targetLanguage = target,
            translatedCount = 0,
            failureKind = null,
            retryable = false,
            handoffUrl = null,
            restoreOffered = false,
            showingOriginal = false,
            restorePending = false,
        )
        viewModelScope.launch {
            val state = engine.translate(tabId, memory.pageUrl, source, target)
            if (currentTabId == tabId) applyState(state)
        }
    }

    private fun refreshFromTab(tabId: String) {
        val memory = tabs[tabId] ?: return
        if (tabId in dismissedTabs) {
            _ui.value = TranslateBarUiState()
            return
        }
        val pref = memory.host?.let { preferences.get(it) } ?: SiteTranslationPreference.DEFAULT
        val base = TranslateBarUiState(
            tabId = tabId,
            host = memory.host,
            phase = if (memory.host == null) TranslateBarPhase.DISABLED else TranslateBarPhase.READY,
            sourceLanguage = resolveSource(pref, memory.pageLanguage),
            targetLanguage = memory.targetLanguage ?: pref.targetLanguage,
            autoTranslate = pref.mode != AutoTranslateMode.OFF,
        )
        _ui.value = base
        if (memory.host != null) applyState(engine.snapshot(tabId).state)
    }

    private fun applyAutoOutcome(outcome: AutoTranslateOutcome) {
        when (val decision = outcome.decision) {
            AutoTranslateDecision.DoNotTranslate -> applyState(outcome.state)
            is AutoTranslateDecision.Prompt -> {
                _ui.value = _ui.value.copy(
                    phase = TranslateBarPhase.PROMPT,
                    targetLanguage = TranslationLanguages.normalizeTarget(decision.targetLanguage)
                        ?: _ui.value.targetLanguage,
                    translatedCount = 0,
                    failureKind = null,
                    retryable = false,
                    handoffUrl = null,
                    restoreOffered = false,
                    showingOriginal = false,
                    restorePending = false,
                )
            }
            is AutoTranslateDecision.Translate -> applyState(outcome.state)
        }
    }

    private fun applyState(state: PageTranslationState) {
        val tabId = currentTabId ?: return
        if (tabId in dismissedTabs) return
        val memory = tabs[tabId]
        if (memory?.host == null) return
        val ui = _ui.value
        _ui.value = when (state) {
            PageTranslationState.Idle -> ui.copy(
                phase = TranslateBarPhase.READY,
                translatedCount = 0,
                failureKind = null,
                retryable = false,
                handoffUrl = null,
                restoreOffered = false,
                showingOriginal = false,
                restorePending = false,
            )
            is PageTranslationState.Translating -> ui.copy(
                phase = TranslateBarPhase.TRANSLATING,
                sourceLanguage = state.sourceLanguage,
                targetLanguage = state.targetLanguage,
                translatedCount = 0,
                failureKind = null,
                retryable = false,
                handoffUrl = null,
                restoreOffered = false,
                showingOriginal = false,
                restorePending = false,
            )
            is PageTranslationState.Translated -> ui.copy(
                phase = TranslateBarPhase.TRANSLATED,
                sourceLanguage = state.sourceLanguage,
                targetLanguage = state.targetLanguage,
                translatedCount = state.translatedCount,
                failureKind = null,
                retryable = false,
                handoffUrl = null,
                restoreOffered = false,
                showingOriginal = false,
                restorePending = false,
            )
            is PageTranslationState.Restored -> ui.copy(
                phase = TranslateBarPhase.READY,
                translatedCount = 0,
                failureKind = null,
                retryable = false,
                handoffUrl = null,
                restoreOffered = false,
                showingOriginal = true,
                restorePending = false,
            )
            is PageTranslationState.Failed -> {
                if (state.failure.kind == TranslationFailureKind.EMPTY_PAGE) {
                    ui.copy(
                        phase = TranslateBarPhase.EMPTY,
                        translatedCount = 0,
                        failureKind = state.failure.kind,
                        retryable = false,
                        handoffUrl = null,
                        restoreOffered = state.restoreOffered,
                        showingOriginal = false,
                        restorePending = false,
                    )
                } else {
                    ui.copy(
                        phase = TranslateBarPhase.ERROR,
                        translatedCount = 0,
                        failureKind = state.failure.kind,
                        retryable = state.failure.retryable,
                        handoffUrl = state.failure.handoff?.url,
                        restoreOffered = state.restoreOffered,
                        showingOriginal = false,
                        restorePending = false,
                    )
                }
            }
        }
    }

    private fun resolveSource(pref: SiteTranslationPreference, pageLanguage: String?): String {
        val explicit = TranslationLanguages.normalizeSource(pref.sourceLanguage)
            ?: TranslationLanguages.AUTO
        if (explicit != TranslationLanguages.AUTO) return explicit
        val detected = TranslationLanguages.normalizeSource(pageLanguage)
        return if (detected != null && detected != TranslationLanguages.AUTO) {
            detected
        } else {
            TranslationLanguages.AUTO
        }
    }
}
