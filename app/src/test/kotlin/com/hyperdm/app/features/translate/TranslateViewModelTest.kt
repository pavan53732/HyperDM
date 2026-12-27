package com.hyperdm.app.features.translate

import com.hyperdm.browser.translate.AutoTranslateDecision
import com.hyperdm.browser.translate.AutoTranslateMode
import com.hyperdm.browser.translate.AutoTranslateOutcome
import com.hyperdm.browser.translate.ExternalHandoff
import com.hyperdm.browser.translate.InMemorySiteTranslationPreferences
import com.hyperdm.browser.translate.PageTranslationState
import com.hyperdm.browser.translate.SiteTranslationPreference
import com.hyperdm.browser.translate.SiteTranslationPreferences
import com.hyperdm.browser.translate.TabTranslationSnapshot
import com.hyperdm.browser.translate.TranslationFailure
import com.hyperdm.browser.translate.TranslationFailureKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Fake engine behind [TranslateEnginePort]. It records every call, keeps a per-tab snapshot and
 * lets each test script the state the engine returns plus optional gates to hold a call open.
 */
private class FakeEngine : TranslateEnginePort {
    data class TranslateCall(
        val tabId: String,
        val pageUrl: String?,
        val source: String,
        val target: String,
    )

    data class AutoCall(val tabId: String, val pageUrl: String?, val pageLanguage: String?)

    val translateCalls = ArrayList<TranslateCall>()
    val autoCalls = ArrayList<AutoCall>()
    val showOriginalCalls = ArrayList<String>()
    val cancelCalls = ArrayList<String>()
    val navigations = ArrayList<String>()
    val forgotten = ArrayList<String>()

    var translateResult: PageTranslationState =
        PageTranslationState.Translating("tr-default", "auto", "en")
    var translateGate: CompletableDeferred<Unit>? = null
    var autoDecision: AutoTranslateDecision = AutoTranslateDecision.DoNotTranslate
    var autoState: PageTranslationState = PageTranslationState.Idle
    var autoGate: CompletableDeferred<Unit>? = null
    var showOriginalResult: PageTranslationState = PageTranslationState.Restored(3)
    var restorePendingAfterShowOriginal: Boolean = false
    var cancelResult: PageTranslationState = PageTranslationState.Restored(2)

    private val states = HashMap<String, PageTranslationState>()
    private val pendingRestores = HashMap<String, Boolean>()

    fun put(tabId: String, state: PageTranslationState, restorePending: Boolean = false) {
        states[tabId] = state
        pendingRestores[tabId] = restorePending
    }

    override fun snapshot(tabId: String): TabTranslationSnapshot {
        val state = states[tabId] ?: PageTranslationState.Idle
        val translating = state as? PageTranslationState.Translating
        return TabTranslationSnapshot(
            tabId = tabId,
            state = state,
            sourceLanguage = translating?.sourceLanguage ?: "auto",
            targetLanguage = translating?.targetLanguage ?: "en",
            applied = state is PageTranslationState.Translated,
            restorePending = pendingRestores[tabId] ?: false,
        )
    }

    override suspend fun translate(
        tabId: String,
        pageUrl: String?,
        sourceLanguage: String,
        targetLanguage: String,
    ): PageTranslationState {
        translateCalls += TranslateCall(tabId, pageUrl, sourceLanguage, targetLanguage)
        translateGate?.await()
        val result = translateResult
        put(tabId, result)
        return result
    }

    override suspend fun autoTranslate(
        tabId: String,
        pageUrl: String?,
        pageLanguage: String?,
    ): AutoTranslateOutcome {
        autoCalls += AutoCall(tabId, pageUrl, pageLanguage)
        autoGate?.await()
        val state = autoState
        put(tabId, state)
        return AutoTranslateOutcome(autoDecision, state)
    }

    override suspend fun showOriginal(tabId: String): PageTranslationState {
        showOriginalCalls += tabId
        val result = showOriginalResult
        put(tabId, result, restorePendingAfterShowOriginal)
        return result
    }

    override suspend fun cancel(tabId: String): PageTranslationState {
        cancelCalls += tabId
        val result = cancelResult
        put(tabId, result)
        return result
    }

    override fun onNavigation(tabId: String) {
        navigations += tabId
        states.remove(tabId)
        pendingRestores.remove(tabId)
    }

    override fun forgetTab(tabId: String) {
        forgotten += tabId
        states.remove(tabId)
        pendingRestores.remove(tabId)
    }
}

/** Preference store whose writes always fail, to exercise the not-saved notice. */
private class FailingPreferences : SiteTranslationPreferences {
    override fun get(host: String): SiteTranslationPreference = SiteTranslationPreference.DEFAULT
    override fun set(host: String, preference: SiteTranslationPreference): Boolean = false
    override fun remove(host: String): Boolean = false
}

@OptIn(ExperimentalCoroutinesApi::class)
class TranslateViewModelTest {
    private val page = "https://example.com/fr/article"

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun translated(
        tabId: String = "tr-1",
        source: String = "fr",
        target: String = "en",
        count: Int = 3,
    ) = PageTranslationState.Translated(tabId, source, target, "on-device", count)

    private fun failed(
        kind: TranslationFailureKind,
        retryable: Boolean = false,
        handoff: ExternalHandoff? = null,
        restoreOffered: Boolean = false,
    ) = PageTranslationState.Failed(
        requestId = "tr-1",
        failure = TranslationFailure(kind = kind, retryable = retryable, handoff = handoff),
        restoreOffered = restoreOffered,
    )

    // --- binding and visibility -----------------------------------------------------------------

    @Test
    fun `bind shows ready bar with default target for an http page`() {
        val vm = TranslateViewModel(FakeEngine(), InMemorySiteTranslationPreferences())

        vm.bindTab("tab-1", page, "fr")

        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.READY, ui.phase)
        assertEquals("tab-1", ui.tabId)
        assertEquals("example.com", ui.host)
        assertEquals("en", ui.targetLanguage)
        assertEquals("fr", ui.sourceLanguage)
        assertFalse(ui.autoTranslate)
        assertTrue(ui.visible)
        assertTrue(ui.optionsVisible)
    }

    @Test
    fun `non http page disables the bar and ignores actions`() {
        val engine = FakeEngine()
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())

        vm.bindTab("tab-1", "about:blank")
        assertEquals(TranslateBarPhase.DISABLED, vm.ui.value.phase)
        assertFalse(vm.ui.value.optionsVisible)
        assertNull(vm.ui.value.host)

        vm.translate()
        vm.setAutoTranslate(true)

        assertTrue(engine.translateCalls.isEmpty())
        assertEquals(TranslateBarPhase.DISABLED, vm.ui.value.phase)
        assertFalse(vm.ui.value.autoTranslate)
    }

    @Test
    fun `starting state is hidden`() {
        val vm = TranslateViewModel(FakeEngine(), InMemorySiteTranslationPreferences())
        assertEquals(TranslateBarPhase.HIDDEN, vm.ui.value.phase)
        assertFalse(vm.ui.value.visible)
    }

    // --- translation lifecycle ----------------------------------------------------------------

    @Test
    fun `translate shows loading then translated count`() {
        val engine = FakeEngine()
        val gate = CompletableDeferred<Unit>()
        engine.translateGate = gate
        engine.translateResult = translated(tabId = "tr-1", source = "fr", target = "en", count = 4)
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")

        vm.translate()

        assertEquals(TranslateBarPhase.TRANSLATING, vm.ui.value.phase)
        assertEquals(1, engine.translateCalls.size)
        val call = engine.translateCalls[0]
        assertEquals("tab-1", call.tabId)
        assertEquals(page, call.pageUrl)
        assertEquals("fr", call.source)
        assertEquals("en", call.target)

        gate.complete(Unit)

        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.TRANSLATED, ui.phase)
        assertEquals(4, ui.translatedCount)
        assertEquals("en", ui.targetLanguage)
        assertNull(ui.failureKind)
    }

    @Test
    fun `explicit stored source language overrides the detected page language`() {
        val engine = FakeEngine()
        engine.translateResult = translated(source = "de", target = "en")
        val prefs = InMemorySiteTranslationPreferences(
            mapOf("example.com" to SiteTranslationPreference(sourceLanguage = "de")),
        )
        val vm = TranslateViewModel(engine, prefs)
        vm.bindTab("tab-1", page, "fr")

        vm.translate()

        assertEquals("de", vm.ui.value.sourceLanguage)
        assertEquals("de", engine.translateCalls[0].source)
    }

    @Test
    fun `cancel restores the page during translation`() {
        val engine = FakeEngine()
        engine.translateGate = CompletableDeferred()
        engine.cancelResult = PageTranslationState.Restored(2)
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")
        vm.translate()
        assertEquals(TranslateBarPhase.TRANSLATING, vm.ui.value.phase)

        vm.cancel()

        assertEquals(listOf("tab-1"), engine.cancelCalls)
        assertEquals(TranslateBarPhase.READY, vm.ui.value.phase)
        assertTrue(vm.ui.value.showingOriginal)
        assertEquals(0, vm.ui.value.translatedCount)
    }

    @Test
    fun `navigation resets the bar and engine state`() {
        val engine = FakeEngine()
        engine.translateResult = translated(count = 3)
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")
        vm.translate()
        assertEquals(TranslateBarPhase.TRANSLATED, vm.ui.value.phase)

        vm.onNavigation("tab-1")

        assertEquals(listOf("tab-1"), engine.navigations)
        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.READY, ui.phase)
        assertEquals(0, ui.translatedCount)
        assertFalse(ui.showingOriginal)
    }

    // --- target language ----------------------------------------------------------------------

    @Test
    fun `selecting a target language before translating only persists the choice`() {
        val engine = FakeEngine()
        val prefs = InMemorySiteTranslationPreferences()
        val vm = TranslateViewModel(engine, prefs)
        vm.bindTab("tab-1", page, "fr")

        vm.selectTargetLanguage("ja")

        assertEquals("ja", vm.ui.value.targetLanguage)
        assertEquals("ja", prefs.get("example.com").targetLanguage)
        assertEquals(TranslateBarPhase.READY, vm.ui.value.phase)
        assertTrue(engine.translateCalls.isEmpty())
    }

    @Test
    fun `selecting a target language persists it and retargets a translated page`() {
        val engine = FakeEngine()
        engine.translateResult = translated(tabId = "tr-1", source = "fr", target = "en", count = 2)
        val prefs = InMemorySiteTranslationPreferences()
        val vm = TranslateViewModel(engine, prefs)
        vm.bindTab("tab-1", page, "fr")
        vm.translate()
        assertEquals(TranslateBarPhase.TRANSLATED, vm.ui.value.phase)

        engine.translateResult = translated(tabId = "tr-2", source = "fr", target = "de", count = 2)
        vm.selectTargetLanguage("de")

        val ui = vm.ui.value
        assertEquals("de", ui.targetLanguage)
        assertEquals("de", prefs.get("example.com").targetLanguage)
        assertEquals(TranslateBarPhase.TRANSLATED, ui.phase)
        assertEquals(2, engine.translateCalls.size)
        assertEquals("de", engine.translateCalls[1].target)
    }

    @Test
    fun `unsupported target language is ignored`() {
        val engine = FakeEngine()
        val prefs = InMemorySiteTranslationPreferences()
        val vm = TranslateViewModel(engine, prefs)
        vm.bindTab("tab-1", page, "fr")

        vm.selectTargetLanguage("xx")
        vm.selectTargetLanguage("auto")
        vm.selectTargetLanguage("")

        assertEquals("en", vm.ui.value.targetLanguage)
        assertEquals("en", prefs.get("example.com").targetLanguage)
        assertTrue(engine.translateCalls.isEmpty())
    }

    @Test
    fun `per tab target language is remembered across tab switches`() {
        val vm = TranslateViewModel(FakeEngine(), InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")
        vm.selectTargetLanguage("de")

        vm.bindTab("tab-2", "https://other.example/page", "en")
        assertEquals("tab-2", vm.ui.value.tabId)
        assertEquals("en", vm.ui.value.targetLanguage)

        vm.bindTab("tab-1", page, "fr")
        assertEquals("tab-1", vm.ui.value.tabId)
        assertEquals("de", vm.ui.value.targetLanguage)
    }

    // --- auto translate -----------------------------------------------------------------------

    @Test
    fun `enabling auto translate persists always mode and starts translating`() {
        val engine = FakeEngine()
        engine.translateResult = translated(count = 5)
        val prefs = InMemorySiteTranslationPreferences()
        val vm = TranslateViewModel(engine, prefs)
        vm.bindTab("tab-1", page, "fr")

        vm.setAutoTranslate(true)

        assertTrue(vm.ui.value.autoTranslate)
        assertEquals(AutoTranslateMode.ALWAYS, prefs.get("example.com").mode)
        assertEquals(1, engine.translateCalls.size)
        assertEquals(TranslateBarPhase.TRANSLATED, vm.ui.value.phase)
    }

    @Test
    fun `disabling auto translate persists off and keeps the translated page`() {
        val engine = FakeEngine()
        engine.translateResult = translated(count = 5)
        val prefs = InMemorySiteTranslationPreferences()
        val vm = TranslateViewModel(engine, prefs)
        vm.bindTab("tab-1", page, "fr")
        vm.translate()

        vm.setAutoTranslate(false)

        assertFalse(vm.ui.value.autoTranslate)
        assertEquals(AutoTranslateMode.OFF, prefs.get("example.com").mode)
        assertEquals(TranslateBarPhase.TRANSLATED, vm.ui.value.phase)
        assertEquals(1, engine.translateCalls.size)
    }

    @Test
    fun `stored per site preference restores target and auto toggle`() {
        val prefs = InMemorySiteTranslationPreferences(
            mapOf(
                "example.com" to SiteTranslationPreference(
                    mode = AutoTranslateMode.ALWAYS,
                    sourceLanguage = "auto",
                    targetLanguage = "de",
                ),
            ),
        )
        val vm = TranslateViewModel(FakeEngine(), prefs)

        vm.bindTab("tab-1", page, "fr")

        val ui = vm.ui.value
        assertEquals("de", ui.targetLanguage)
        assertEquals("fr", ui.sourceLanguage)
        assertTrue(ui.autoTranslate)
        assertEquals(TranslateBarPhase.READY, ui.phase)
    }

    @Test
    fun `always mode translates the page once it loads`() {
        val engine = FakeEngine()
        engine.autoDecision = AutoTranslateDecision.Translate("fr", "de")
        engine.autoState = translated(tabId = "tr-auto", source = "fr", target = "de", count = 6)
        val prefs = InMemorySiteTranslationPreferences(
            mapOf(
                "example.com" to SiteTranslationPreference(
                    mode = AutoTranslateMode.ALWAYS,
                    targetLanguage = "de",
                ),
            ),
        )
        val vm = TranslateViewModel(engine, prefs)

        vm.onPageLoaded("tab-1", page, "fr")

        assertEquals(1, engine.autoCalls.size)
        assertEquals(page, engine.autoCalls[0].pageUrl)
        assertEquals("fr", engine.autoCalls[0].pageLanguage)
        assertTrue(engine.translateCalls.isEmpty())
        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.TRANSLATED, ui.phase)
        assertEquals(6, ui.translatedCount)
        assertEquals("de", ui.targetLanguage)
    }

    @Test
    fun `ask mode prompts and not now returns to ready`() {
        val engine = FakeEngine()
        engine.autoDecision = AutoTranslateDecision.Prompt("de")
        engine.autoState = PageTranslationState.Idle
        val prefs = InMemorySiteTranslationPreferences(
            mapOf("example.com" to SiteTranslationPreference(mode = AutoTranslateMode.ASK, targetLanguage = "de")),
        )
        val vm = TranslateViewModel(engine, prefs)

        vm.onPageLoaded("tab-1", page, "fr")

        assertEquals(TranslateBarPhase.PROMPT, vm.ui.value.phase)
        assertEquals("de", vm.ui.value.targetLanguage)
        assertTrue(engine.translateCalls.isEmpty())

        vm.dismissPrompt()

        assertEquals(TranslateBarPhase.READY, vm.ui.value.phase)
    }

    @Test
    fun `off policy leaves the loaded page ready`() {
        val engine = FakeEngine()
        engine.autoDecision = AutoTranslateDecision.DoNotTranslate
        engine.autoState = PageTranslationState.Idle
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())

        vm.onPageLoaded("tab-1", page, "fr")

        assertEquals(1, engine.autoCalls.size)
        assertEquals(TranslateBarPhase.READY, vm.ui.value.phase)
        assertTrue(engine.translateCalls.isEmpty())
    }

    @Test
    fun `late auto translate result from the previous document is ignored`() {
        val engine = FakeEngine()
        val gate = CompletableDeferred<Unit>()
        engine.autoGate = gate
        engine.autoDecision = AutoTranslateDecision.Translate("fr", "de")
        engine.autoState = translated(tabId = "tr-auto", source = "fr", target = "de", count = 6)
        val prefs = InMemorySiteTranslationPreferences(
            mapOf("example.com" to SiteTranslationPreference(mode = AutoTranslateMode.ALWAYS, targetLanguage = "de")),
        )
        val vm = TranslateViewModel(engine, prefs)

        vm.onPageLoaded("tab-1", page, "fr")
        assertEquals(TranslateBarPhase.READY, vm.ui.value.phase)
        vm.onNavigation("tab-1")
        gate.complete(Unit)

        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.READY, ui.phase)
        assertEquals(0, ui.translatedCount)
    }

    // --- show original ------------------------------------------------------------------------

    @Test
    fun `show original restores the cached page text without reloading`() {
        val engine = FakeEngine()
        engine.translateResult = translated(count = 4)
        engine.showOriginalResult = PageTranslationState.Restored(4)
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")
        vm.translate()
        assertEquals(TranslateBarPhase.TRANSLATED, vm.ui.value.phase)

        vm.showOriginal()

        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.READY, ui.phase)
        assertTrue(ui.showingOriginal)
        assertFalse(ui.restorePending)
        assertEquals(0, ui.translatedCount)
        assertEquals(listOf("tab-1"), engine.showOriginalCalls)
        assertEquals(1, engine.translateCalls.size)
    }

    @Test
    fun `restore pending stays set until the page confirms`() {
        val engine = FakeEngine()
        engine.translateResult = translated(count = 4)
        engine.showOriginalResult = PageTranslationState.Restored(0)
        engine.restorePendingAfterShowOriginal = true
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")
        vm.translate()

        vm.showOriginal()
        assertEquals(TranslateBarPhase.READY, vm.ui.value.phase)
        assertTrue(vm.ui.value.showingOriginal)
        assertTrue(vm.ui.value.restorePending)

        // The page confirms the restore; the next refresh clears the pending flag.
        engine.put("tab-1", PageTranslationState.Restored(4), restorePending = false)
        vm.refresh()

        assertEquals(TranslateBarPhase.READY, vm.ui.value.phase)
        assertTrue(vm.ui.value.showingOriginal)
        assertFalse(vm.ui.value.restorePending)
    }

    // --- failures -----------------------------------------------------------------------------

    @Test
    fun `provider timeout failure is retryable and retry asks the engine again`() {
        val engine = FakeEngine()
        engine.translateResult = failed(TranslationFailureKind.PROVIDER_TIMEOUT, retryable = true)
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")

        vm.translate()

        var ui = vm.ui.value
        assertEquals(TranslateBarPhase.ERROR, ui.phase)
        assertEquals(TranslationFailureKind.PROVIDER_TIMEOUT, ui.failureKind)
        assertTrue(ui.retryable)
        assertNull(ui.handoffUrl)
        assertFalse(ui.restoreOffered)

        engine.translateResult = translated(count = 4)
        vm.retry()

        assertEquals(2, engine.translateCalls.size)
        ui = vm.ui.value
        assertEquals(TranslateBarPhase.TRANSLATED, ui.phase)
        assertEquals(4, ui.translatedCount)
        assertNull(ui.failureKind)
    }

    @Test
    fun `handoff failure surfaces the sanitized handoff url and is not retryable`() {
        val handoff = ExternalHandoff(
            url = "https://translate.google.com/translate?sl=auto&tl=en&u=https%3A%2F%2Fexample.com%2Ffr%2Farticle",
            serviceHost = "translate.google.com",
        )
        val engine = FakeEngine()
        engine.translateResult = failed(
            TranslationFailureKind.HANDOFF_ONLY,
            retryable = false,
            handoff = handoff,
        )
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")

        vm.translate()

        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.ERROR, ui.phase)
        assertEquals(TranslationFailureKind.HANDOFF_ONLY, ui.failureKind)
        assertEquals(handoff.url, ui.handoffUrl)
        assertFalse(ui.retryable)
        assertNotNull(ui.handoffUrl)
    }

    @Test
    fun `empty page failure maps to the empty state`() {
        val engine = FakeEngine()
        engine.translateResult = failed(TranslationFailureKind.EMPTY_PAGE)
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")

        vm.translate()

        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.EMPTY, ui.phase)
        assertEquals(TranslationFailureKind.EMPTY_PAGE, ui.failureKind)
        assertFalse(ui.optionsVisible)
        assertFalse(ui.retryable)
    }

    @Test
    fun `failure with applied text still offers show original`() {
        val engine = FakeEngine()
        engine.translateResult = failed(
            TranslationFailureKind.PROVIDER_FAILED,
            retryable = true,
            restoreOffered = true,
        )
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")

        vm.translate()

        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.ERROR, ui.phase)
        assertTrue(ui.restoreOffered)
        assertTrue(ui.retryable)
    }

    @Test
    fun `same source and target fails locally without calling the engine`() {
        val engine = FakeEngine()
        val prefs = InMemorySiteTranslationPreferences(
            mapOf(
                "example.com" to SiteTranslationPreference(
                    sourceLanguage = "en",
                    targetLanguage = "en",
                ),
            ),
        )
        val vm = TranslateViewModel(engine, prefs)
        vm.bindTab("tab-1", page, "en")

        vm.translate()

        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.ERROR, ui.phase)
        assertEquals(TranslationFailureKind.INVALID_REQUEST, ui.failureKind)
        assertFalse(ui.retryable)
        assertTrue(engine.translateCalls.isEmpty())
    }

    @Test
    fun `preference write failure surfaces a notice`() {
        val engine = FakeEngine()
        val vm = TranslateViewModel(engine, FailingPreferences())
        vm.bindTab("tab-1", page, "fr")

        vm.selectTargetLanguage("de")

        assertEquals(TranslateNotice.PREFERENCE_NOT_SAVED, vm.ui.value.notice)
        assertEquals("de", vm.ui.value.targetLanguage)
        assertTrue(engine.translateCalls.isEmpty())

        vm.consumeNotice()
        assertNull(vm.ui.value.notice)
    }

    // --- dismissal and tab lifecycle ----------------------------------------------------------

    @Test
    fun `dismiss hides the bar and ignores actions until rebound`() {
        val engine = FakeEngine()
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")

        vm.dismiss()

        assertEquals(TranslateBarPhase.HIDDEN, vm.ui.value.phase)
        assertFalse(vm.ui.value.visible)

        vm.translate()
        vm.selectTargetLanguage("de")
        vm.showOriginal()

        assertTrue(engine.translateCalls.isEmpty())
        assertTrue(engine.showOriginalCalls.isEmpty())
        assertEquals(TranslateBarPhase.HIDDEN, vm.ui.value.phase)

        vm.bindTab("tab-1", page, "fr")
        assertEquals(TranslateBarPhase.READY, vm.ui.value.phase)
        assertEquals("en", vm.ui.value.targetLanguage)
    }

    @Test
    fun `closing a tab forgets engine state and resets the bar`() {
        val engine = FakeEngine()
        engine.translateResult = translated(count = 3)
        val vm = TranslateViewModel(engine, InMemorySiteTranslationPreferences())
        vm.bindTab("tab-1", page, "fr")
        vm.translate()
        assertEquals(TranslateBarPhase.TRANSLATED, vm.ui.value.phase)

        vm.onTabClosed("tab-1")

        assertEquals(listOf("tab-1"), engine.forgotten)
        val ui = vm.ui.value
        assertEquals(TranslateBarPhase.HIDDEN, ui.phase)
        assertNull(ui.tabId)
        assertNull(ui.host)
    }
}
