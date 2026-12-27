package com.hyperdm.app.features.torrent

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.downloads.torrent.TorrentAddRequest
import com.hyperdm.downloads.torrent.TorrentAddResult
import com.hyperdm.downloads.torrent.TorrentEngine
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentInputParser
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentOperationResult
import com.hyperdm.downloads.torrent.TorrentParseResult
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TorrentRemovalMode
import com.hyperdm.downloads.torrent.TorrentTextInput
import com.hyperdm.downloads.torrent.TrackerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * W11-10 privacy and accessibility regression tests for the Wave 11 torrent surfaces.
 *
 * These are pure JVM tests (no Android runtime, no device): they lock the *data* properties the
 * zero-log and accessibility review depends on —
 * - typed errors and parse rejections carry fixed, user-safe text and never echo user input
 *   (raw magnet URI, tracker URL with passkey, info hash, SAF URI);
 * - every [TorrentErrorCode] renders through a dedicated `w11_error_*` string resource with no
 *   raw format arguments, so an engine-supplied message can never reach the screen;
 * - engine exceptions and stream failures are mapped to the fixed ViewModel fallback error;
 * - the `TorrentViewModel` caps its raw inputs, and keeps blocked (engine unavailable) states
 *   truthful;
 * - the folder label helper hides the raw SAF `content://` identifier.
 *
 * Layout properties (>= 48 dp touch targets, TalkBack ordering/labels, live regions) are checked
 * by code review of `TorrentScreen.kt` in the W11-10 report; they cannot be asserted from a JVM
 * test without Compose instrumentation, which this lane is not allowed to run.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TorrentPrivacyA11yTest {

    private lateinit var engine: FakeTorrentEngine

    /** Sentinel passkey a real magnet/tracker URL may carry; must never appear in any message. */
    private val passkey = "PASSKEY-9f3a7c1e"

    private val v1Hash = "0123456789abcdef0123456789abcdef01234567"
    private val otherV1Hash = "f".repeat(40)

    /** Tracker URL carrying a passkey, percent-encoded the way a magnet `tr` parameter is. */
    private val encodedTracker =
        "https%3A%2F%2Ftracker.example.invalid%2Fannounce%3Fpasskey%3D$passkey"
    private val trackerUrl = "https://tracker.example.invalid/announce?passkey=$passkey"

    private val validMagnet = "magnet:?xt=urn:btih:$v1Hash&dn=Example"
    private val validMagnetWithPasskeyTracker = "magnet:?xt=urn:btih:$v1Hash&tr=$encodedTracker"

    /** The exact text a hostile/buggy engine could put in `TorrentError.message`. */
    private val hostileRawMessage =
        "magnet:?xt=urn:btih:$v1Hash&tr=$encodedTracker&dn=Secret"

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
    // W11-01 parser rejections never echo the raw input
    // ---------------------------------------------------------------------------------------

    @Test
    fun magnetAndInfoHashRejectionsNeverEchoRawUserInput() {
        val rejectedInputs = listOf(
            // Not a magnet at all (a page URL with a token).
            "https://example.invalid/page?token=$passkey",
            // Magnet with no query.
            "magnet:$passkey",
            // Malformed parameter (no '=').
            "magnet:?xt=urn:btih:$v1Hash&$passkey",
            // Malformed percent encoding in dn.
            "magnet:?xt=urn:btih:$v1Hash&dn=%ZZ&tr=$encodedTracker",
            // Conflicting v1 hashes.
            "magnet:?xt=urn:btih:$v1Hash&xt=urn:btih:$otherV1Hash&tr=$encodedTracker",
            // No info hash at all.
            "magnet:?dn=$passkey&tr=$encodedTracker",
            // Invalid v1 digest.
            "magnet:?xt=urn:btih:$passkey",
            // Unsupported exact-topic scheme.
            "magnet:?xt=urn:sha1:$v1Hash",
            // Invalid v2 digest.
            "magnet:?xt=urn:btmh:1220$passkey",
            // Bare info-hash inputs.
            passkey,
            "urn:btih:$passkey",
            "urn:btmh:1220$passkey",
            "urn:sha1:$passkey",
        )

        val seenCodes = mutableSetOf<TorrentErrorCode>()
        for (raw in rejectedInputs) {
            val result = TorrentInputParser.parseTextInput(raw)
            assertThat(result.isValid).isFalse()
            val error = (result as TorrentParseResult.Invalid).error
            seenCodes += error.code
            assertUserSafeMessage(error.message, raw)
            // A rejected parse never yields an executable action to the engine.
            assertThat(error.retryable).isFalse()
        }
        // The battery really exercised the rejection paths it claims to.
        assertThat(seenCodes).containsAtLeast(
            TorrentErrorCode.INVALID_INFO_HASH_INPUT,
            TorrentErrorCode.MALFORMED_MAGNET_URI,
            TorrentErrorCode.INVALID_V1_INFO_HASH,
            TorrentErrorCode.INVALID_V2_INFO_HASH,
            TorrentErrorCode.MISSING_INFO_HASH,
            TorrentErrorCode.UNSUPPORTED_MAGNET_TOPIC,
        )
    }

    @Test
    fun validMagnetWithPasskeyTrackerParsesAndIsNotRetainedAsRawUri() {
        val result = TorrentInputParser.parseTextInput(validMagnetWithPasskeyTracker)
        assertThat(result.isValid).isTrue()
        val input = (result as TorrentParseResult.Success).value
        assertThat(input).isInstanceOf(TorrentTextInput.Magnet::class.java)
        val link = (input as TorrentTextInput.Magnet).link
        assertThat(link.infoHash.v1).isEqualTo(v1Hash)
        // The tracker is kept because the engine must announce to it; the whole magnet URI is not.
        assertThat(link.trackers).containsExactly(trackerUrl)
    }

    // ---------------------------------------------------------------------------------------
    // W11-07 typed error -> string resource mapping
    // ---------------------------------------------------------------------------------------

    @Test
    fun everyErrorCodeMapsToItsOwnStringResourceWithNoRawArguments() {
        val mapped = TorrentErrorCode.entries.map { code ->
            TorrentError(code, hostileRawMessage).toUiText()
        }

        // One dedicated resource per code: fails if a code is folded onto another message.
        assertThat(mapped.map { it.res }).containsNoDuplicates()

        // The resolved text is a fixed resource with no format arguments, so the engine-supplied
        // message text has nowhere to go, whatever it contains.
        mapped.forEach { text ->
            assertThat(text.args).isEmpty()
            assertThat(text.quantity).isNull()
            assertThat(text.toString()).doesNotContain(passkey)
            assertThat(text.toString()).doesNotContain("magnet:")
            assertThat(text.toString()).doesNotContain("tracker.example.invalid")
            assertThat(text.toString()).doesNotContain(v1Hash)
        }

        // The mapped ids are exactly the w11_error_* family declared in strings_wave11.xml
        // (the two parameterised duplicates are produced by the ViewModel, not by toUiText).
        assertThat(mapped.map { it.res }).containsExactlyElementsIn(W11_ERROR_STRINGS)
    }

    @Test
    fun duplicateNoticeUsesTheExistingTorrentNameNeverTheInfoHash() = runTest {
        val existing = testJob("existing", name = "Already Here")
        engine.jobsFlow.value = listOf(existing)
        engine.addMagnetResult = TorrentAddResult.Duplicate(
            existingJobId = "existing",
            infoHash = testInfoHash("existing"),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange(validMagnet)
        assertThat(viewModel.submitAddText()).isTrue()

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_duplicate_torrent)
        assertThat(notice.text.args).containsExactly("Already Here")
        assertThat(viewModel.ui.value.addInputError?.code)
            .isEqualTo(TorrentErrorCode.DUPLICATE_TORRENT)
        assertUserSafeMessage(viewModel.ui.value.addInputError!!.message, validMagnet)
        // The raw magnet input stays in the field for editing; it is cleared only on success.
        assertThat(viewModel.ui.value.addInput).isEqualTo(validMagnet)
    }

    // ---------------------------------------------------------------------------------------
    // ViewModel: rejection, engine failure and disabled states
    // ---------------------------------------------------------------------------------------

    @Test
    fun invalidMagnetTypedIntoAddFieldSetsInlineErrorAndNeverCallsTheEngine() = runTest {
        val viewModel = TorrentViewModel(engine)
        val badInput = "magnet:?xt=urn:btih:$passkey&tr=$encodedTracker"

        viewModel.onAddInputChange(badInput)
        val submitted = viewModel.submitAddText()

        assertThat(submitted).isFalse()
        val error = viewModel.ui.value.addInputError
        assertThat(error).isNotNull()
        assertThat(error!!.code).isEqualTo(TorrentErrorCode.INVALID_V1_INFO_HASH)
        assertUserSafeMessage(error.message, badInput)
        assertThat(error.toUiText().args).isEmpty()
        assertThat(engine.totalAddCalls).isEqualTo(0)
        assertThat(viewModel.ui.value.isAdding).isFalse()
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.EMPTY)
    }

    @Test
    fun engineRejectionKeepsItsCodeButItsRawMessageNeverReachesTheScreen() = runTest {
        engine.addMagnetResult = TorrentAddResult.Rejected(
            TorrentError(TorrentErrorCode.MALFORMED_MAGNET_URI, hostileRawMessage),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange(validMagnet)
        assertThat(viewModel.submitAddText()).isTrue()

        val stored = viewModel.ui.value.addInputError
        assertThat(stored).isNotNull()
        assertThat(stored!!.code).isEqualTo(TorrentErrorCode.MALFORMED_MAGNET_URI)
        assertThat(viewModel.ui.value.isAdding).isFalse()
        // Rendering goes through the resource map, never through TorrentError.message.
        val rendered = stored.toUiText()
        assertThat(rendered.res).isEqualTo(R.string.w11_error_malformed_magnet)
        assertThat(rendered.args).isEmpty()
        assertThat(rendered.toString()).doesNotContain(passkey)
        // The engine did receive the raw magnet (it is the only party that needs it).
        assertThat(engine.addMagnetCalls).hasSize(1)
        assertThat(engine.addMagnetCalls.single().first).isEqualTo(validMagnet)
    }

    @Test
    fun engineUnavailableFailureDisablesMutationsAndTheNoticeIsTheFixedResource() = runTest {
        engine.addMagnetResult = TorrentAddResult.Failed(
            TorrentError(TorrentErrorCode.ENGINE_UNAVAILABLE, hostileRawMessage),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange(validMagnet)
        assertThat(viewModel.submitAddText()).isTrue()

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_engine_unavailable)
        assertThat(notice.text.args).isEmpty()
        assertThat(notice.text.toString()).doesNotContain(passkey)

        val state = viewModel.ui.value
        assertThat(state.engineUnavailable).isTrue()
        assertThat(state.canSubmitAdd).isFalse()
        // Empty list + unavailable engine stays on the error state (with the screen's retry),
        // never on a silently empty list that invites an add that cannot work.
        assertThat(state.listState).isEqualTo(TorrentListState.ERROR)
        assertThat(state.loadError?.code).isEqualTo(TorrentErrorCode.ENGINE_UNAVAILABLE)

        // Every mutation path is a no-op while the engine is unavailable.
        viewModel.pauseJob("job-1")
        viewModel.resumeJob("job-1")
        viewModel.forceRecheckJob("job-1")
        viewModel.setFilePriority("job-1", 0, TorrentPriority.HIGH)
        assertThat(engine.pauseCalls).isEmpty()
        assertThat(engine.resumeCalls).isEmpty()
        assertThat(engine.recheckCalls).isEmpty()
        assertThat(engine.priorityCalls).isEmpty()
        assertThat(viewModel.submitAddText()).isFalse()
        assertThat(engine.totalAddCalls).isEqualTo(1)
    }

    @Test
    fun jobOperationExceptionBecomesFixedEngineErrorNoticeNotTheExceptionText() = runTest {
        val viewModel = TorrentViewModel(ThrowingPauseEngine(hostileRawMessage))

        viewModel.pauseJob("job-1")

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_engine)
        assertThat(notice.text.args).isEmpty()
        assertThat(notice.text.toString()).doesNotContain(passkey)
        assertThat(notice.text.toString()).doesNotContain("magnet:")
        // A thrown engine failure never flips the engine into the unavailable state.
        assertThat(viewModel.ui.value.engineUnavailable).isFalse()
        assertThat(viewModel.ui.value.busyJobIds).isEmpty()
    }

    @Test
    fun jobStreamExceptionBecomesFixedEngineErrorNotTheExceptionText() = runTest {
        val throwingEngine = ThrowingPauseEngine(hostileRawMessage)
        val viewModel = TorrentViewModel(throwingEngine)

        val state = viewModel.ui.value
        assertThat(state.listState).isEqualTo(TorrentListState.ERROR)
        assertThat(state.isLoading).isFalse()
        val loadError = state.loadError
        assertThat(loadError).isNotNull()
        assertThat(loadError!!.code).isEqualTo(TorrentErrorCode.ENGINE_ERROR)
        assertUserSafeMessage(loadError.message, hostileRawMessage)
        assertThat(loadError.toUiText().res).isEqualTo(R.string.w11_error_engine)
    }

    @Test
    fun failedJobCarriesATypedErrorRenderedOnlyThroughItsResource() {
        engine.jobsFlow.value = listOf(
            testJob(
                "failed",
                name = "Broken",
                status = TorrentJobStatus.FAILED,
                error = TorrentError(TorrentErrorCode.STORAGE_ERROR, hostileRawMessage, retryable = true),
            ),
        )
        val viewModel = TorrentViewModel(engine)

        val job = viewModel.ui.value.jobs.single()
        assertThat(job.status).isEqualTo(TorrentJobStatus.FAILED)
        val error = job.error
        assertThat(error).isNotNull()
        val rendered = error!!.toUiText()
        assertThat(rendered.res).isEqualTo(R.string.w11_error_storage)
        assertThat(rendered.args).isEmpty()
        assertThat(rendered.toString()).doesNotContain(passkey)
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.CONTENT)
    }

    @Test
    fun addInputAndSearchLengthsAreCappedSoRawPastesCannotGrowStateUnbounded() = runTest {
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange("m".repeat(100_000))
        assertThat(viewModel.ui.value.addInput).hasLength(16_384)

        viewModel.setSearchQuery("q".repeat(10_000))
        assertThat(viewModel.ui.value.searchQuery).hasLength(200)

        // Clearing the filters resets both the query and the status chip.
        viewModel.setStatusFilter(TorrentStatusFilter.FAILED)
        viewModel.clearFilters()
        assertThat(viewModel.ui.value.searchQuery).isEmpty()
        assertThat(viewModel.ui.value.statusFilter).isEqualTo(TorrentStatusFilter.ALL)
    }

    @Test
    fun emptyAndNoMatchesStatesAreExplicitForScreenBranching() = runTest {
        val viewModel = TorrentViewModel(engine)
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.EMPTY)

        engine.jobsFlow.value = listOf(testJob("a", name = "Alpha"))
        viewModel.setSearchQuery("no-such-torrent")
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.NO_MATCHES)

        viewModel.clearFilters()
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.CONTENT)
    }

    // ---------------------------------------------------------------------------------------
    // W11-07 folder label helper
    // ---------------------------------------------------------------------------------------

    @Test
    fun folderDisplayNameShowsOnlyTheFolderPathNotTheRawSafUri() {
        assertThat(torrentFolderDisplayName(null)).isNull()

        val saf = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FTorrents"
        val label = torrentFolderDisplayName(saf)
        assertThat(label).isEqualTo("Download/Torrents")
        assertThat(label!!).doesNotContain("content://")
        assertThat(label).doesNotContain("com.android.externalstorage.documents")
        assertThat(label).doesNotContain("%")

        val nested = torrentFolderDisplayName(
            "content://com.example.docs/tree/primary%3APrivate%2FVault%2FTorrents",
        )
        assertThat(nested).isEqualTo("Private/Vault/Torrents")
        assertThat(nested!!).doesNotContain("com.example.docs")
    }

    // ---------------------------------------------------------------------------------------
    // W11-10 audit findings F-01/F-02 and F-04, re-enabled by W11-12 now that the fixes landed.
    // ---------------------------------------------------------------------------------------

    @Test
    fun modelToStringNeverExposesRawTorrentIdentifiers() {
        val hash = TorrentInfoHash(v1 = v1Hash)
        assertThat(hash.toString()).doesNotContain(v1Hash)

        val tracker = TrackerConfig(url = trackerUrl)
        assertThat(tracker.toString()).doesNotContain(passkey)

        val job = testJob(
            "a",
            status = TorrentJobStatus.FAILED,
            saveDirectory = "content://com.example.docs/tree/primary%3ATorrents",
            error = TorrentError(TorrentErrorCode.MALFORMED_MAGNET_URI, hostileRawMessage),
        )
        assertThat(job.toString()).doesNotContain(passkey)
        assertThat(job.toString()).doesNotContain("content://")

        val viewModel = TorrentViewModel(engine)
        viewModel.onAddInputChange(validMagnetWithPasskeyTracker)
        assertThat(viewModel.ui.value.toString()).doesNotContain(passkey)
    }

    @Test
    fun rejectedAddFromTheEngineEmitsAUserVisibleNotice() = runTest {
        engine.addMagnetResult = TorrentAddResult.Rejected(
            TorrentError(TorrentErrorCode.STORAGE_ERROR, "The download folder could not be accessed."),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.onAddInputChange(validMagnet)
        assertThat(viewModel.submitAddText()).isTrue()

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_storage)
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    /** A message shown to the user must be fixed text: no sentinel, no URL, no echoed input. */
    private fun assertUserSafeMessage(message: String, rawInput: String) {
        assertThat(message).isNotEmpty()
        assertThat(message.length).isAtMost(80)
        assertThat(message).doesNotContain(rawInput)
        assertThat(message).doesNotContain(passkey)
        assertThat(message).doesNotContain("passkey")
        assertThat(message).doesNotContain("://")
        assertThat(message).doesNotContain("magnet:")
        assertThat(message).doesNotContain("tracker.example.invalid")
        assertThat(message).doesNotContain("http")
        assertThat(message).doesNotContain("content://")
        assertThat(message).doesNotContain("%")
        assertThat(message).doesNotContain(otherV1Hash)
    }

    /**
     * Minimal engine whose job stream and pause call fail with a message that looks like a raw
     * magnet URI; the ViewModel must never copy that text into state or a notice.
     */
    private class ThrowingPauseEngine(private val hostileText: String) : TorrentEngine {
        override suspend fun addMagnet(magnetUri: String, request: TorrentAddRequest): TorrentAddResult =
            TorrentAddResult.Failed(TorrentError(TorrentErrorCode.ENGINE_ERROR, hostileText))

        override suspend fun addTorrentFile(
            torrentBytes: ByteArray,
            request: TorrentAddRequest,
        ): TorrentAddResult = TorrentAddResult.Failed(TorrentError(TorrentErrorCode.ENGINE_ERROR, hostileText))

        override suspend fun addInfoHash(
            infoHash: TorrentInfoHash,
            request: TorrentAddRequest,
        ): TorrentAddResult = TorrentAddResult.Failed(TorrentError(TorrentErrorCode.ENGINE_ERROR, hostileText))

        override suspend fun pause(jobId: String): TorrentOperationResult =
            throw IllegalStateException(hostileText)

        override suspend fun resume(jobId: String): TorrentOperationResult =
            TorrentOperationResult.Success(jobId)

        override suspend fun remove(jobId: String, mode: TorrentRemovalMode): TorrentOperationResult =
            TorrentOperationResult.Success(jobId)

        override suspend fun forceRecheck(jobId: String): TorrentOperationResult =
            TorrentOperationResult.Success(jobId)

        override suspend fun setFilePriorities(
            jobId: String,
            priorities: Map<Int, TorrentPriority>,
        ): TorrentOperationResult = TorrentOperationResult.Success(jobId)

        override fun observeJob(jobId: String): Flow<TorrentJobState> = flowOf()

        override fun observeJobs(): Flow<List<TorrentJobState>> =
            flow { throw IllegalStateException(hostileText) }
    }

    private companion object {
        /** Every `w11_error_*` resource that [TorrentError.toUiText] can select, one per code. */
        val W11_ERROR_STRINGS = listOf(
            R.string.w11_error_not_a_magnet,
            R.string.w11_error_malformed_magnet,
            R.string.w11_error_missing_info_hash,
            R.string.w11_error_unsupported_magnet_topic,
            R.string.w11_error_invalid_v1_hash,
            R.string.w11_error_invalid_v2_hash,
            R.string.w11_error_invalid_info_hash,
            R.string.w11_error_invalid_torrent_file,
            R.string.w11_error_invalid_tracker_url,
            R.string.w11_error_unsupported_hash_version,
            R.string.w11_error_duplicate,
            R.string.w11_error_engine_unavailable,
            R.string.w11_error_engine,
            R.string.w11_error_job_not_found,
            R.string.w11_error_invalid_state,
            R.string.w11_error_invalid_file_index,
            R.string.w11_error_storage,
            R.string.w11_error_permission_denied,
            R.string.w11_error_network,
        )
    }
}
