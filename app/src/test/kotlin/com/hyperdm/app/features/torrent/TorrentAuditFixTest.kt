package com.hyperdm.app.features.torrent

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.downloads.torrent.MagnetLink
import com.hyperdm.downloads.torrent.TorrentAddRequest
import com.hyperdm.downloads.torrent.TorrentAddResult
import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TrackerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Regression tests for the W11-10 torrent audit findings fixed by W11-12 (F-01..F-09).
 *
 * JVM-only coverage: model/state redaction (F-01, F-02), the folder label fallback (F-03),
 * the add-rejection notice (F-04) and the retryable-failure path (F-08). The Compose
 * semantics changes (F-05 live regions, F-06 SwitchRow role/state, F-07 per-file progress
 * semantics and height, F-09 selection-row checkbox semantics) live in TorrentScreen.kt and
 * are verified by compilation and code review, not by a JVM unit test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TorrentAuditFixTest {

    private lateinit var engine: FakeTorrentEngine

    private val v1Hash = "a".repeat(40)
    private val v2Hash = "b".repeat(64)
    private val passkey = "SECRETPASSKEY123"
    private val trackerUrl = "https://tracker.example.invalid/announce?passkey=$passkey"
    private val saveUri = "content://com.example.docs/tree/primary%3ADownload%2FTorrents"
    private val autoSaveUri = "content://com.example.docs/tree/primary%3AAndroid%2Fautosave"
    private val validMagnet = "magnet:?xt=urn:btih:$v1Hash&dn=Example"

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        engine = FakeTorrentEngine()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ---------------------------------------------------------------------------------------
    // F-01: data-class toString() redaction on privacy-bearing torrent models
    // ---------------------------------------------------------------------------------------

    @Test
    fun infoHashToStringRedactsHashesAndKeepsDataClassSemantics() {
        val v1 = TorrentInfoHash(v1 = v1Hash)
        val sameV1 = TorrentInfoHash(v1 = v1Hash)
        val otherV1 = TorrentInfoHash(v1 = "c".repeat(40))
        val hybrid = TorrentInfoHash(v1 = v1Hash, v2 = v2Hash)

        assertThat(v1.toString()).doesNotContain(v1Hash)
        assertThat(hybrid.toString()).doesNotContain(v1Hash)
        assertThat(hybrid.toString()).doesNotContain(v2Hash)

        // equals/hashCode/data-class copy semantics stay intact.
        assertThat(v1).isEqualTo(sameV1)
        assertThat(v1.hashCode()).isEqualTo(sameV1.hashCode())
        assertThat(v1).isNotEqualTo(otherV1)
        assertThat(v1.copy(v2 = v2Hash)).isEqualTo(hybrid)
    }

    @Test
    fun trackerConfigAndMagnetLinkToStringRedactTrackerAndWebSeedUrls() {
        val tracker = TrackerConfig(url = trackerUrl)
        assertThat(tracker.toString()).doesNotContain(passkey)
        assertThat(tracker.toString()).doesNotContain(trackerUrl)
        assertThat(tracker.toString()).doesNotContain("https://")

        val magnet = MagnetLink(
            infoHash = TorrentInfoHash(v1 = v1Hash),
            displayName = "Example",
            trackers = listOf(trackerUrl),
            webSeeds = listOf("https://seed.example.invalid/file?token=$passkey"),
        )
        val text = magnet.toString()
        assertThat(text).doesNotContain(passkey)
        assertThat(text).doesNotContain(trackerUrl)
        assertThat(text).doesNotContain("seed.example.invalid")
        assertThat(text).doesNotContain(v1Hash)
        assertThat(text).contains("displayName=Example")
        assertThat(magnet).isEqualTo(magnet.copy())
    }

    @Test
    fun jobStateToStringRedactsSaveDirectoryHashAndErrorTextButKeepsDisplayName() {
        val job = testJob(
            "a",
            name = "Ubuntu ISO",
            status = TorrentJobStatus.FAILED,
            saveDirectory = saveUri,
            error = TorrentError(
                TorrentErrorCode.MALFORMED_MAGNET_URI,
                "magnet:?xt=urn:btih:$v1Hash&tr=$trackerUrl",
            ),
        )
        val text = job.toString()

        assertThat(text).doesNotContain("content://")
        assertThat(text).doesNotContain("primary%3A")
        assertThat(text).doesNotContain(passkey)
        assertThat(text).doesNotContain("magnet:")
        assertThat(text).doesNotContain(job.infoHash.v1!!)
        // The display name is not private and must remain available to diagnostics.
        assertThat(text).contains("displayName=Ubuntu ISO")
        assertThat(job.displayName).isEqualTo("Ubuntu ISO")
    }

    @Test
    fun addRequestAutoSavePolicyAndErrorToStringRedactFolderUrisAndMessages() {
        val policy = TorrentAutoSavePolicy(enabled = true, folderUri = autoSaveUri)
        assertThat(policy.toString()).doesNotContain("content://")
        assertThat(policy.toString()).doesNotContain("autosave")

        val request = TorrentAddRequest(
            saveDirectory = saveUri,
            displayName = "Example",
            autoSave = policy,
        )
        val text = request.toString()
        assertThat(text).doesNotContain("content://")
        assertThat(text).doesNotContain("primary%3A")
        assertThat(text).doesNotContain("autosave")
        assertThat(text).contains("displayName=Example")

        val error = TorrentError(TorrentErrorCode.NETWORK_UNAVAILABLE, "Failed: magnet:?xt=urn:btih:$v1Hash")
        assertThat(error.toString()).doesNotContain("magnet:")
        assertThat(error.toString()).doesNotContain(v1Hash)
        assertThat(error.toString()).contains("NETWORK_UNAVAILABLE")
    }

    // ---------------------------------------------------------------------------------------
    // F-02: TorrentUiState.toString() redacts the raw add input and chosen folder URIs
    // ---------------------------------------------------------------------------------------

    @Test
    fun uiStateToStringRedactsAddInputAndFolderUris() {
        val viewModel = TorrentViewModel(engine)
        viewModel.onAddInputChange(
            "magnet:?xt=urn:btih:$v1Hash&dn=Example&tr=" + java.net.URLEncoder.encode(
                trackerUrl,
                "UTF-8",
            ),
        )
        viewModel.setSaveFolder(saveUri)
        viewModel.setAutoSaveFolder(autoSaveUri)

        val state = viewModel.ui.value
        val text = state.toString()

        assertThat(text).doesNotContain(passkey)
        assertThat(text).doesNotContain("magnet:")
        assertThat(text).doesNotContain("content://")
        assertThat(text).doesNotContain("primary%3A")
        assertThat(text).doesNotContain("tracker.example.invalid")
        assertThat(text).doesNotContain(v1Hash)

        // Data-class equality/hashCode still work after overriding toString().
        assertThat(state).isEqualTo(state.copy())
        assertThat(state.hashCode()).isEqualTo(state.copy().hashCode())
        assertThat(state.jobs).isEmpty()

        val group = TorrentFolderGroup(
            folderUri = saveUri,
            rows = listOf(TorrentJobRow(testJob("a"), isSelected = false, isBusy = false)),
        )
        assertThat(group.toString()).doesNotContain("content://")
        assertThat(group.toString()).contains("rows=1")
    }

    // ---------------------------------------------------------------------------------------
    // F-03: the folder display name never falls back to the raw URI/authority
    // ---------------------------------------------------------------------------------------

    @Test
    fun folderDisplayNameNeverReturnsTheRawUriOrAuthority() {
        assertThat(torrentFolderDisplayName(null)).isNull()
        assertThat(torrentFolderDisplayName("")).isNull()
        assertThat(torrentFolderDisplayName("   ")).isNull()
        // A content:// identifier without a SAF /tree/ path has no user-meaningful folder name.
        assertThat(torrentFolderDisplayName("content://com.example.docs")).isNull()
        assertThat(torrentFolderDisplayName("content://com.example.docs/")).isNull()
        // A SAF tree whose decoded label is blank has no name to show.
        assertThat(torrentFolderDisplayName("content://com.example.docs/tree/primary%3A")).isNull()
        assertThat(torrentFolderDisplayName("content://com.example.docs/tree/primary%3A%20")).isNull()

        // A valid SAF tree URI still decodes to its folder path.
        assertThat(torrentFolderDisplayName(saveUri)).isEqualTo("Download/Torrents")

        // Whatever the input, the fallback is never the raw identifier itself.
        val inputs = listOf(
            saveUri,
            "content://com.example.docs/tree/primary%3A",
            "content://com.example.docs",
            "content://com.example.docs/tree/primary%3A%2F",
            "plain-folder",
        )
        for (input in inputs) {
            val label = torrentFolderDisplayName(input)
            if (input.contains("://")) {
                assertThat(label).isNotEqualTo(input)
                assertThat(label ?: "").doesNotContain("content://")
                assertThat(label ?: "").doesNotContain("com.example.docs")
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // F-04: every rejected add is announced with a fixed, non-echoing notice
    // ---------------------------------------------------------------------------------------

    @Test
    fun nonEngineAddRejectionEmitsAFixedNotice() = runTest {
        engine.addMagnetResult = TorrentAddResult.Rejected(
            TorrentError(TorrentErrorCode.STORAGE_ERROR, "Failed for magnet:?xt=urn:btih:$v1Hash"),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange(validMagnet)
        assertThat(viewModel.submitAddText()).isTrue()

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_storage)
        assertThat(viewModel.ui.value.addInputError?.code)
            .isEqualTo(TorrentErrorCode.STORAGE_ERROR)
        assertThat(viewModel.ui.value.engineUnavailable).isFalse()
    }

    @Test
    fun engineUnavailableRejectionEmitsEngineNoticeAndMarksUnavailable() = runTest {
        engine.addMagnetResult = TorrentAddResult.Rejected(
            TorrentError(TorrentErrorCode.ENGINE_UNAVAILABLE, "The torrent engine is not available."),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange(validMagnet)
        assertThat(viewModel.submitAddText()).isTrue()

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_engine_unavailable)
        assertThat(viewModel.ui.value.engineUnavailable).isTrue()
    }

    @Test
    fun failedAddAlsoEmitsNoticeWithFixedMessage() = runTest {
        engine.addMagnetResult = TorrentAddResult.Failed(
            TorrentError(TorrentErrorCode.NETWORK_UNAVAILABLE, "Network down: $saveUri"),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange(validMagnet)
        assertThat(viewModel.submitAddText()).isTrue()

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_network)
    }

    // ---------------------------------------------------------------------------------------
    // F-08: TorrentError.retryable drives the retry affordance state
    // ---------------------------------------------------------------------------------------

    @Test
    fun streamFailureIsRetryableSoTheRetryAffordanceIsOffered() = runTest {
        engine.observeJobsFlow = flow { throw IllegalStateException("engine exploded") }
        val viewModel = TorrentViewModel(engine)

        val state = viewModel.ui.value
        assertThat(state.listState).isEqualTo(TorrentListState.ERROR)
        assertThat(state.loadError?.code).isEqualTo(TorrentErrorCode.ENGINE_ERROR)
        assertThat(state.loadError?.retryable).isTrue()
        assertThat(state.canRetryLoad).isTrue()

        engine.observeJobsFlow = engine.jobsFlow
        engine.jobsFlow.value = listOf(testJob("a"))
        viewModel.retryLoad()
        assertThat(viewModel.ui.value.canRetryLoad).isFalse()
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.CONTENT)
    }

    @Test
    fun nonRetryableEngineUnavailableErrorDisablesTheRetryAffordance() = runTest {
        engine.addMagnetResult = TorrentAddResult.Rejected(
            TorrentError(TorrentErrorCode.ENGINE_UNAVAILABLE, "The torrent engine is not available."),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange(validMagnet)
        assertThat(viewModel.submitAddText()).isTrue()

        val state = viewModel.ui.value
        assertThat(state.listState).isEqualTo(TorrentListState.ERROR)
        assertThat(state.loadError?.code).isEqualTo(TorrentErrorCode.ENGINE_UNAVAILABLE)
        assertThat(state.loadError?.retryable).isFalse()
        assertThat(state.canRetryLoad).isFalse()
    }

    @Test
    fun retryableErrorIsPreservedByTorrentErrorContract() {
        val defaultError = TorrentError(TorrentErrorCode.STORAGE_ERROR, "Storage failed.")
        val retryableError = TorrentError(TorrentErrorCode.NETWORK_UNAVAILABLE, "Network down.", retryable = true)

        assertThat(defaultError.retryable).isFalse()
        assertThat(retryableError.retryable).isTrue()
        assertThat(retryableError).isEqualTo(
            TorrentError(TorrentErrorCode.NETWORK_UNAVAILABLE, "Network down.", retryable = true),
        )
    }
}
