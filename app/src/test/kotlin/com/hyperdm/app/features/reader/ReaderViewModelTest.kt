package com.hyperdm.app.features.reader

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.reader.ReaderBridgeProtocol
import com.hyperdm.browser.reader.ReaderDocument
import com.hyperdm.browser.reader.ReaderFailure
import com.hyperdm.browser.reader.ReaderJsBridge
import com.hyperdm.browser.reader.ReaderSaveOutcome
import com.hyperdm.browser.reader.ReaderSaveRequest
import com.hyperdm.browser.reader.ReaderSaveSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {

    private lateinit var engine: TestTtsEngine

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        engine = TestTtsEngine()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        port: ReaderExtractionPort? = null,
        tts: TtsController? = null,
        sink: ReaderSaveSink? = null,
    ): ReaderViewModel = ReaderViewModel(
        controller = ReaderController(saveSink = sink),
        extractionPort = port,
        tts = tts,
    )

    private fun ttsController(maxChunkChars: Int = 40): TtsController =
        TtsController(engine, maxChunkChars = maxChunkChars)

    @Test
    fun open_withValidExtraction_showsContentAndParagraphs() = runTest {
        val vm = viewModel(
            port = FakeReaderPort(
                ReaderExtractionOutcome.Extracted(
                    document = sampleDocument(),
                    rawMessage = validMessage(),
                ),
            ),
        )
        vm.open("tab-1")

        val state = vm.state.value
        assertThat(state.reader.status).isEqualTo(ReaderUiStatus.READY)
        assertThat(state.reader.tabId).isEqualTo("tab-1")
        assertThat(state.extractorRunning).isFalse()
        val display = state.display
        assertThat(display).isInstanceOf(ReaderDisplayState.Content::class.java)
        val content = display as ReaderDisplayState.Content
        assertThat(content.document.title).isEqualTo("Sample Article")
        assertThat(content.document.byline).isEqualTo("Ada Lovelace")
        assertThat(content.paragraphs).containsExactly(
            "First paragraph is short.",
            "Second paragraph is short.",
        ).inOrder()
    }

    @Test
    fun open_withNoContentFailure_showsErrorWithFailureAndMessage() = runTest {
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Failed(ReaderFailure.NO_CONTENT, null)),
        )
        vm.open("tab-1")

        val state = vm.state.value
        assertThat(state.reader.status).isEqualTo(ReaderUiStatus.ERROR)
        val display = state.display
        assertThat(display).isInstanceOf(ReaderDisplayState.Error::class.java)
        val error = display as ReaderDisplayState.Error
        assertThat(error.failure).isEqualTo(ReaderFailure.NO_CONTENT)
        assertThat(error.detail).isEqualTo("no-content")
        assertThat(state.hasArticle).isFalse()
    }

    @Test
    fun open_withoutExtractionPort_reportsMalformedInsteadOfCrashing() = runTest {
        val vm = viewModel(port = null)
        vm.open("tab-1")

        val state = vm.state.value
        assertThat(state.reader.status).isEqualTo(ReaderUiStatus.ERROR)
        assertThat((state.display as ReaderDisplayState.Error).failure).isEqualTo(ReaderFailure.MALFORMED)
    }

    @Test
    fun open_withMalformedBridgeMessage_rejectsAsMalformed() = runTest {
        val bridge = ReaderJsExtractionBridge(
            evaluate = { "this is not a reader message" },
            requestId = { "req-1" },
        )
        val vm = viewModel(port = bridge)
        vm.open("tab-1")

        assertThat(vm.state.value.reader.status).isEqualTo(ReaderUiStatus.ERROR)
        assertThat((vm.state.value.display as ReaderDisplayState.Error).failure)
            .isEqualTo(ReaderFailure.MALFORMED)
    }

    @Test
    fun open_withBridgeFailedMessage_mapsScriptFailure() = runTest {
        val failed = """{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"req-1","ok":false,"errorId":"too-large"}"""
        val bridge = ReaderJsExtractionBridge(evaluate = { failed }, requestId = { "req-1" })
        val vm = viewModel(port = bridge)
        vm.open("tab-1")

        assertThat((vm.state.value.display as ReaderDisplayState.Error).failure)
            .isEqualTo(ReaderFailure.TOO_LARGE)
    }

    @Test
    fun open_withEvaluatorThrowing_reportsMalformed() = runTest {
        val bridge = ReaderJsExtractionBridge(
            evaluate = { throw IllegalStateException("tab gone") },
            requestId = { "req-1" },
        )
        val vm = viewModel(port = bridge)
        vm.open("tab-1")

        assertThat((vm.state.value.display as ReaderDisplayState.Error).failure)
            .isEqualTo(ReaderFailure.MALFORMED)
    }

    @Test
    fun retry_reextractsLastTab() = runTest {
        val port = FakeReaderPort(
            ReaderExtractionOutcome.Failed(ReaderFailure.NO_CONTENT, null),
            ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage()),
        )
        val vm = viewModel(port = port)
        vm.open("tab-7")
        assertThat(vm.state.value.reader.status).isEqualTo(ReaderUiStatus.ERROR)

        vm.retry()
        assertThat(port.calls).isEqualTo(2)
        assertThat(vm.state.value.reader.tabId).isEqualTo("tab-7")
        assertThat(vm.state.value.display).isInstanceOf(ReaderDisplayState.Content::class.java)
    }

    @Test
    fun fontControls_changeSizeAndClampAtBounds() = runTest {
        val vm = viewModel()
        assertThat(vm.state.value.preferences.fontSizeSp).isEqualTo(ReaderPreferences.DEFAULT_FONT_SIZE_SP)

        vm.increaseFontSize()
        assertThat(vm.state.value.preferences.fontSizeSp)
            .isEqualTo(ReaderPreferences.DEFAULT_FONT_SIZE_SP + ReaderPreferences.FONT_SIZE_STEP_SP)

        repeat(20) { vm.increaseFontSize() }
        assertThat(vm.state.value.preferences.fontSizeSp).isEqualTo(ReaderPreferences.MAX_FONT_SIZE_SP)

        repeat(40) { vm.decreaseFontSize() }
        assertThat(vm.state.value.preferences.fontSizeSp).isEqualTo(ReaderPreferences.MIN_FONT_SIZE_SP)

        vm.setFontSize(999)
        assertThat(vm.state.value.preferences.fontSizeSp).isEqualTo(ReaderPreferences.MAX_FONT_SIZE_SP)
        vm.setFontSize(1)
        assertThat(vm.state.value.preferences.fontSizeSp).isEqualTo(ReaderPreferences.MIN_FONT_SIZE_SP)
    }

    @Test
    fun themeAlignmentAndSpacingControls_updateAndClamp() = runTest {
        val vm = viewModel()
        assertThat(vm.state.value.preferences.theme).isEqualTo(ReaderTheme.LIGHT)

        vm.setTheme(ReaderTheme.SEPIA)
        assertThat(vm.state.value.preferences.theme).isEqualTo(ReaderTheme.SEPIA)
        vm.setTheme(ReaderTheme.DARK)
        assertThat(vm.state.value.preferences.theme).isEqualTo(ReaderTheme.DARK)

        vm.setTextAlign(ReaderTextAlign.JUSTIFIED)
        assertThat(vm.state.value.preferences.textAlign).isEqualTo(ReaderTextAlign.JUSTIFIED)
        vm.setTextAlign(ReaderTextAlign.CENTER)
        assertThat(vm.state.value.preferences.textAlign).isEqualTo(ReaderTextAlign.CENTER)

        repeat(30) { vm.increaseLineSpacing() }
        assertThat(vm.state.value.preferences.lineSpacing)
            .isEqualTo(ReaderPreferences.MAX_LINE_SPACING)
        repeat(40) { vm.decreaseLineSpacing() }
        assertThat(vm.state.value.preferences.lineSpacing)
            .isEqualTo(ReaderPreferences.MIN_LINE_SPACING)
        vm.setLineSpacing(Float.NaN)
        assertThat(vm.state.value.preferences.lineSpacing)
            .isEqualTo(ReaderPreferences.DEFAULT_LINE_SPACING)
    }

    @Test
    fun readAloud_startPauseResumeStop_updatesState() = runTest {
        engine.autoReady = true
        val tts = ttsController()
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage())),
            tts = tts,
        )
        vm.open("tab-1")
        assertThat(vm.state.value.readAloudAvailable).isTrue()
        assertThat(vm.state.value.tts.status).isEqualTo(TtsStatus.IDLE)

        assertThat(vm.startReadAloud()).isTrue()
        assertThat(vm.state.value.tts.status).isEqualTo(TtsStatus.SPEAKING)
        assertThat(vm.state.value.tts.title).isEqualTo("Sample Article")
        assertThat(engine.spoken).hasSize(2)

        assertThat(vm.pauseReadAloud()).isTrue()
        assertThat(vm.state.value.tts.status).isEqualTo(TtsStatus.PAUSED)

        assertThat(vm.resumeReadAloud()).isTrue()
        assertThat(vm.state.value.tts.status).isEqualTo(TtsStatus.SPEAKING)

        assertThat(vm.stopReadAloud()).isTrue()
        assertThat(vm.state.value.tts.status).isEqualTo(TtsStatus.IDLE)
        assertThat(vm.state.value.tts.title).isNull()
    }

    @Test
    fun readAloud_highlightsParagraphOfCurrentChunk() = runTest {
        engine.autoReady = true
        val tts = ttsController(maxChunkChars = 40)
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage())),
            tts = tts,
        )
        vm.open("tab-1")
        assertThat(vm.state.value.activeParagraphIndex).isEqualTo(-1)

        vm.startReadAloud()
        assertThat(vm.state.value.tts.chunkCount).isEqualTo(2)
        assertThat(vm.state.value.activeParagraphIndex).isEqualTo(0)

        engine.done("hdy:reader:1:0")
        assertThat(vm.state.value.tts.chunkIndex).isEqualTo(1)
        assertThat(vm.state.value.activeParagraphIndex).isEqualTo(1)
    }

    @Test
    fun readAloud_withUnavailableVoice_reportsUnavailable() = runTest {
        engine.autoReady = false
        val tts = ttsController()
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage())),
            tts = tts,
        )
        vm.open("tab-1")

        assertThat(vm.startReadAloud()).isFalse()
        assertThat(vm.state.value.tts.status).isEqualTo(TtsStatus.UNAVAILABLE)
        assertThat(vm.state.value.tts.error).isEqualTo(TtsErrorKind.LANGUAGE_UNAVAILABLE)
        assertThat(engine.spoken).isEmpty()
    }

    @Test
    fun readAloud_withoutControllerOrArticle_staysIdle() = runTest {
        val noTts = viewModel(port = FakeReaderPort(ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage())))
        noTts.open("tab-1")
        assertThat(noTts.state.value.readAloudAvailable).isFalse()
        assertThat(noTts.startReadAloud()).isFalse()
        assertThat(noTts.pauseReadAloud()).isFalse()
        assertThat(noTts.resumeReadAloud()).isFalse()
        assertThat(noTts.stopReadAloud()).isFalse()

        val withTts = viewModel(tts = ttsController())
        assertThat(withTts.startReadAloud()).isFalse()
        assertThat(engine.initializeCalls).isEqualTo(0)
    }

    @Test
    fun setSpeechRate_coercesIntoSupportedRange() = runTest {
        val tts = ttsController()
        val vm = viewModel(tts = tts)
        assertThat(vm.setSpeechRate(3.0f)).isEqualTo(TtsSpeechRate.MAX)
        assertThat(vm.state.value.tts.rate).isEqualTo(TtsSpeechRate.MAX)
        assertThat(vm.setSpeechRate(0.1f)).isEqualTo(TtsSpeechRate.MIN)
    }

    @Test
    fun search_reportsMatchCountAndCyclesMatches() = runTest {
        val blocks = """[{"k":"p","t":"Reader one has reader words."},{"k":"p","t":"Reader two also says reader."}]"""
        val document = sampleDocument(blocks)
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Extracted(document, validMessage(blocks))),
        )
        vm.open("tab-1")
        assertThat(vm.state.value.reader.find.matchCount).isEqualTo(0)

        val count = vm.find("reader")
        assertThat(count).isEqualTo(4)
        assertThat(vm.state.value.reader.find.matchCount).isEqualTo(4)
        assertThat(vm.state.value.reader.find.currentIndex).isEqualTo(0)

        assertThat(vm.nextMatch()).isEqualTo(1)
        assertThat(vm.nextMatch()).isEqualTo(2)
        assertThat(vm.previousMatch()).isEqualTo(1)
        assertThat(vm.previousMatch()).isEqualTo(0)
        assertThat(vm.previousMatch()).isEqualTo(3)

        assertThat(vm.find("missing-term")).isEqualTo(0)
        assertThat(vm.state.value.reader.find.matchCount).isEqualTo(0)
        assertThat(vm.nextMatch()).isEqualTo(0)
        assertThat(vm.previousMatch()).isEqualTo(0)
    }

    @Test
    fun toggleSearch_closesAndClearsFindState() = runTest {
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage())),
        )
        vm.open("tab-1")
        assertThat(vm.state.value.searchOpen).isFalse()

        vm.toggleSearch()
        assertThat(vm.state.value.searchOpen).isTrue()
        vm.find("paragraph")
        assertThat(vm.state.value.reader.find.matchCount).isEqualTo(2)

        vm.toggleSearch()
        assertThat(vm.state.value.searchOpen).isFalse()
        assertThat(vm.state.value.reader.find.matchCount).isEqualTo(0)
        assertThat(vm.state.value.reader.find.query).isEmpty()
    }

    @Test
    fun save_withSink_marksSavedToLibrary() = runTest {
        val requests = ArrayList<ReaderSaveRequest>()
        val sink = object : ReaderSaveSink {
            override suspend fun save(request: ReaderSaveRequest): ReaderSaveOutcome {
                requests.add(request)
                return ReaderSaveOutcome.Saved
            }
        }
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage())),
            sink = sink,
        )
        vm.open("tab-1")
        vm.save(sourceUrl = "https://example.com/story")

        assertThat(requests).hasSize(1)
        assertThat(requests[0].title).isEqualTo("Sample Article")
        assertThat(requests[0].sourceUrl).isEqualTo("https://example.com/story")
        assertThat(requests[0].tabId).isEqualTo("tab-1")
        assertThat(requests[0].plainText).contains("First paragraph is short.")
        assertThat(vm.state.value.reader.saveState).isEqualTo(ReaderSaveState.SAVED)
        assertThat(vm.state.value.reader.savedToLibrary).isTrue()
    }

    @Test
    fun save_withoutSink_reportsFailure() = runTest {
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage())),
        )
        vm.open("tab-1")
        vm.save()

        assertThat(vm.state.value.saveStateForUi).isEqualTo(ReaderSaveState.FAILED)
        assertThat(vm.state.value.saveFailed).isTrue()
        assertThat(vm.state.value.reader.savedToLibrary).isFalse()
        // W14-08 gap: ReaderController.save() returns Failed("unavailable") without setting FAILED.
        assertThat(vm.state.value.reader.saveState).isEqualTo(ReaderSaveState.IDLE)
    }

    @Test
    fun close_stopsSpeechAndResetsToClosed() = runTest {
        engine.autoReady = true
        val tts = ttsController()
        val vm = viewModel(
            port = FakeReaderPort(ReaderExtractionOutcome.Extracted(sampleDocument(), validMessage())),
            tts = tts,
        )
        vm.open("tab-1")
        vm.startReadAloud()
        assertThat(vm.state.value.tts.status).isEqualTo(TtsStatus.SPEAKING)

        vm.close()
        assertThat(vm.state.value.tts.status).isEqualTo(TtsStatus.IDLE)
        assertThat(vm.state.value.reader.status).isEqualTo(ReaderUiStatus.CLOSED)
        assertThat(vm.state.value.display).isEqualTo(ReaderDisplayState.Closed)
        assertThat(vm.state.value.searchOpen).isFalse()
    }

    @Test
    fun activeParagraphIndex_handlesChunkSpansAndUnknownChunks() {
        val paragraphs = ReaderParagraphs.split("Alpha paragraph.\n\nBeta paragraph.\n\nGamma paragraph.")
        assertThat(paragraphs).hasSize(3)
        assertThat(ReaderParagraphs.activeIndex(paragraphs, "Alpha paragraph.")).isEqualTo(0)
        assertThat(ReaderParagraphs.activeIndex(paragraphs, "Beta paragraph.\n\nGamma")).isEqualTo(1)
        assertThat(ReaderParagraphs.activeIndex(paragraphs, "not in the article")).isEqualTo(-1)
        assertThat(ReaderParagraphs.activeIndex(paragraphs, null)).isEqualTo(-1)
        assertThat(ReaderParagraphs.split("   ")).isEmpty()
        assertThat(ReaderParagraphs.split(null)).isEmpty()
    }

    @Test
    fun display_emptyReadyDocument_isEmptyState() {
        // The bridge rejects blank-only blocks, so an empty READY state is only reachable through
        // a document with blank text (for example a controller state restored from elsewhere).
        val emptyDocument = ReaderDocument(
            title = "Empty",
            textContent = "   ",
            sanitizedHtml = "",
            wordCount = 0,
            readingTimeMinutes = 0,
        )
        val state = ReaderViewState(
            reader = ReaderUiState(
                tabId = "tab-1",
                status = ReaderUiStatus.READY,
                document = emptyDocument,
            ),
        )
        assertThat(state.display).isEqualTo(ReaderDisplayState.Empty)
    }

    @Test
    fun readAloudWiring_installsSessionForTileAndToggles() {
        engine.autoReady = true
        val tts = ttsController()
        var source: ReaderSpeechSource? = ReaderSpeechSource("Sample Article", "First paragraph is short.")
        var stateChanges = 0
        try {
            val session = ReaderReadAloudWiring.install(
                tts = tts,
                textProvider = { source },
                onStateChanged = { stateChanges++ },
            )
            assertThat(ReaderReadAloudHost.session()).isSameInstanceAs(session)
            assertThat(ReaderReadAloudWiring.installedSession()).isSameInstanceAs(session)

            assertThat(session.toggleReadAloud()).isTrue()
            assertThat(session.state.value.status).isEqualTo(TtsStatus.SPEAKING)
            assertThat(stateChanges).isAtLeast(1)

            assertThat(session.toggleReadAloud()).isTrue()
            assertThat(session.state.value.status).isEqualTo(TtsStatus.PAUSED)
            assertThat(session.toggleReadAloud()).isTrue()
            assertThat(session.state.value.status).isEqualTo(TtsStatus.SPEAKING)

            assertThat(session.stopReading()).isTrue()
            assertThat(session.state.value.status).isEqualTo(TtsStatus.IDLE)
            assertThat(session.stopReading()).isFalse()

            source = null
            assertThat(session.toggleReadAloud()).isFalse()
            assertThat(session.state.value.status).isEqualTo(TtsStatus.IDLE)
        } finally {
            ReaderReadAloudWiring.uninstall()
        }
        assertThat(ReaderReadAloudHost.session()).isNull()
        assertThat(ReaderReadAloudWiring.installedSession()).isNull()
    }

    @Test
    fun jsBridge_buildsScriptWithOptionalSourceAndTrigger() {
        val withSource = ReaderJsBridge.buildExtractionScript(
            "globalThis.__hyperdmReaderExtract=function(id){return '{}';};",
            "req-42",
        )
        assertThat(withSource).contains("__hyperdmReaderExtract=function")
        assertThat(withSource).contains("globalThis.__hyperdmReaderExtract(\"req-42\")")

        val withoutSource = ReaderJsBridge.buildExtractionScript(null, "req-7")
        assertThat(withoutSource).doesNotContain("__hyperdmReaderExtract=function")
        assertThat(withoutSource).contains("globalThis.__hyperdmReaderExtract(\"req-7\")")
        assertThat(ReaderJsBridge.buildExtractionScript("   ", "req-8"))
            .doesNotContain("__hyperdmReaderExtract=function")
    }

    @Test
    fun jsBridge_rejectsWrongEnvelopeKindVersionAndMalformedJson() {
        fun invalid(raw: String?) =
            ReaderJsBridge.parseResultMessage(raw) is ReaderBridgeProtocol.Response.Invalid

        assertThat(invalid(null)).isTrue()
        assertThat(invalid("")).isTrue()
        assertThat(invalid("not json")).isTrue()
        assertThat(invalid("""{"kind":"other","type":"reader-extract-result","v":1,"ok":false,"errorId":"no-content"}""")).isTrue()
        assertThat(invalid("""{"kind":"readerResult","type":"reader-extract-result","v":2,"ok":false,"errorId":"no-content"}""")).isTrue()
        assertThat(invalid("""{"kind":"readerResult","type":"not-ours","v":1,"ok":false}""")).isTrue()
        assertThat(ReaderJsBridge.parseResultMessage(validMessage()))
            .isInstanceOf(ReaderBridgeProtocol.Response.Extracted::class.java)
        assertThat(ReaderJsBridge.parseResultMessage("""{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"req-1","ok":false,"errorId":"too-large"}"""))
            .isEqualTo(ReaderBridgeProtocol.Response.Failed("req-1", ReaderFailure.TOO_LARGE))
    }
}

/** Pure-JVM [TextToSpeechEngine] fake for the Reader ViewModel tests. */
private class TestTtsEngine : TextToSpeechEngine {

    private var _listener: TextToSpeechEngine.Listener? = null
    val engineListener: TextToSpeechEngine.Listener? get() = _listener
    val spoken = ArrayList<String>()
    var autoReady: Boolean? = null
    var acceptSpeak: Boolean = true
    var initializeCalls = 0
    var stopCalls = 0
    var shutdownCalls = 0

    override fun setListener(listener: TextToSpeechEngine.Listener?) {
        _listener = listener
    }

    override fun initialize(locale: Locale?) {
        initializeCalls++
        autoReady?.let { _listener?.onEngineReady(it) }
    }

    override fun speak(text: String, utteranceId: String, flush: Boolean): Boolean {
        if (!acceptSpeak) return false
        spoken.add(utteranceId)
        return true
    }

    override fun setRate(rate: Float) = Unit

    override fun stop() {
        stopCalls++
    }

    override fun shutdown() {
        shutdownCalls++
    }

    fun ready(available: Boolean = true) = _listener?.onEngineReady(available)

    fun start(utteranceId: String) = _listener?.onUtteranceStarted(utteranceId)

    fun done(utteranceId: String) = _listener?.onUtteranceDone(utteranceId)

    fun range(utteranceId: String, start: Int, end: Int) =
        _listener?.onUtteranceRange(utteranceId, start, end)

    fun error(utteranceId: String?, code: Int) = _listener?.onEngineError(utteranceId, code)
}

private class FakeReaderPort(vararg outcomes: ReaderExtractionOutcome) : ReaderExtractionPort {

    private val queue = ArrayDeque(outcomes.toList())
    var calls = 0

    override suspend fun extract(tabId: String): ReaderExtractionOutcome {
        calls++
        return queue.removeFirstOrNull()
            ?: ReaderExtractionOutcome.Failed(ReaderFailure.NO_CONTENT, null)
    }
}

internal fun sampleDocument(
    blocks: String = """[{"k":"p","t":"First paragraph is short."},{"k":"p","t":"Second paragraph is short."}]""",
): com.hyperdm.browser.reader.ReaderDocument {
    val response = com.hyperdm.browser.reader.ReaderBridgeProtocol.parseResponseJson(validMessage(blocks))
    check(response is com.hyperdm.browser.reader.ReaderBridgeProtocol.Response.Extracted) {
        "sample document message must parse"
    }
    return response.document
}

internal fun validMessage(
    blocks: String = """[{"k":"p","t":"First paragraph is short."},{"k":"p","t":"Second paragraph is short."}]""",
): String =
    """{"kind":"readerResult","type":"reader-extract-result","v":1,"id":"req-1","ok":true,""" +
        """"title":"Sample Article","byline":"Ada Lovelace","siteName":"Example",""" +
        """"publishedTime":"","host":"example.com","blocks":$blocks}"""
