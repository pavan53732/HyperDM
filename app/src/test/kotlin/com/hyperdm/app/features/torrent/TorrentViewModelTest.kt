package com.hyperdm.app.features.torrent

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.downloads.torrent.TorrentAddResult
import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentOperationResult
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TorrentRemovalMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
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
 * JVM unit tests for [TorrentViewModel] against the frozen `TorrentEngine` port (fake engine)
 * and the W11-01 pure models. No Android runtime, no emulator.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TorrentViewModelTest {

    private lateinit var engine: FakeTorrentEngine

    private val magnet = "magnet:?xt=urn:btih:${"a".repeat(40)}&dn=Example"
    private val infoHashHex = "b".repeat(40)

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
    // Loading, empty, populated, error
    // ---------------------------------------------------------------------------------------

    @Test
    fun initialLoadingThenEmpty() = runTest {
        val shared = MutableSharedFlow<List<com.hyperdm.downloads.torrent.TorrentJobState>>()
        engine.observeJobsFlow = shared
        val viewModel = TorrentViewModel(engine)

        assertThat(viewModel.ui.value.isLoading).isTrue()
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.LOADING)

        shared.emit(emptyList())

        assertThat(viewModel.ui.value.isLoading).isFalse()
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.EMPTY)
        assertThat(viewModel.ui.value.jobs).isEmpty()
        assertThat(viewModel.ui.value.jobRows).isEmpty()
    }

    @Test
    fun jobsEmissionPopulatesRowsAndFolderGroups() = runTest {
        val viewModel = TorrentViewModel(engine)
        val first = testJob("a", name = "Alpha", saveDirectory = null)
        val second = testJob("b", name = "Beta", saveDirectory = "content://tree/primary%3ADownload%2FTorrents")

        engine.jobsFlow.value = listOf(first, second)

        val state = viewModel.ui.value
        assertThat(state.listState).isEqualTo(TorrentListState.CONTENT)
        assertThat(state.jobs.map { it.id }).containsExactly("a", "b")
        assertThat(state.jobRows.map { it.job.id }).containsExactly("a", "b")
        assertThat(state.layout).isEqualTo(TorrentListLayout.FOLDERS)
        val groups = state.folderGroups
        assertThat(groups).hasSize(2)
        assertThat(groups[0].folderUri).isNull()
        assertThat(groups[0].rows.map { it.job.id }).containsExactly("a")
        assertThat(groups[1].folderUri).isEqualTo("content://tree/primary%3ADownload%2FTorrents")
        assertThat(groups[1].rows.map { it.job.id }).containsExactly("b")
    }

    @Test
    fun streamErrorShowsErrorStateAndRetryReloads() = runTest {
        engine.observeJobsFlow = flow { throw IllegalStateException("engine exploded") }
        val viewModel = TorrentViewModel(engine)

        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.ERROR)
        assertThat(viewModel.ui.value.loadError?.code).isEqualTo(TorrentErrorCode.ENGINE_ERROR)
        assertThat(viewModel.ui.value.isLoading).isFalse()

        engine.observeJobsFlow = MutableStateFlow(listOf(testJob("a")))
        viewModel.retryLoad()

        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.CONTENT)
        assertThat(viewModel.ui.value.loadError).isNull()
        assertThat(viewModel.ui.value.jobs.map { it.id }).containsExactly("a")
    }

    // ---------------------------------------------------------------------------------------
    // Search, filter, sort, layout
    // ---------------------------------------------------------------------------------------

    @Test
    fun searchMatchesNameAndFilePaths() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(
            testJob(
                "a",
                name = "Ubuntu ISO",
                files = listOf(TorrentFileEntry(index = 0, path = "ubuntu.iso", sizeBytes = 100L)),
            ),
            testJob(
                "b",
                name = "Vacation",
                files = listOf(TorrentFileEntry(index = 0, path = "photos/beach.jpg", sizeBytes = 100L)),
            ),
        )

        viewModel.setSearchQuery("ubuntu")
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("a")

        viewModel.setSearchQuery("BEACH")
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("b")

        viewModel.setSearchQuery("missing-torrent")
        assertThat(viewModel.ui.value.visibleJobs).isEmpty()
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.NO_MATCHES)

        viewModel.clearFilters()
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("a", "b")
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.CONTENT)
    }

    @Test
    fun statusFilterGroupsByLifecycle() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(
            testJob("a", status = TorrentJobStatus.DOWNLOADING),
            testJob("b", status = TorrentJobStatus.PAUSED),
            testJob("c", status = TorrentJobStatus.COMPLETED),
            testJob("d", status = TorrentJobStatus.FAILED),
            testJob("e", status = TorrentJobStatus.QUEUED),
        )

        viewModel.setStatusFilter(TorrentStatusFilter.ACTIVE)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("a", "e")
        viewModel.setStatusFilter(TorrentStatusFilter.PAUSED)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("b")
        viewModel.setStatusFilter(TorrentStatusFilter.COMPLETED)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("c")
        viewModel.setStatusFilter(TorrentStatusFilter.FAILED)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("d")
        viewModel.setStatusFilter(TorrentStatusFilter.ALL)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("a", "b", "c", "d", "e")
    }

    @Test
    fun sortByEveryOptionAndDirection() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(
            testJob("a", name = "Charlie", totalBytes = 300L, downloadedBytes = 300L, addedAt = 3L),
            testJob("b", name = "alpha", totalBytes = 100L, downloadedBytes = 10L, addedAt = 1L),
            testJob(
                "c",
                name = "Bravo",
                status = TorrentJobStatus.PAUSED,
                totalBytes = 200L,
                downloadedBytes = 100L,
                addedAt = 2L,
            ),
        )

        viewModel.setSortOption(TorrentSortOption.NAME)
        assertThat(viewModel.ui.value.sortDirection).isEqualTo(TorrentSortDirection.ASCENDING)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("b", "c", "a").inOrder()
        viewModel.toggleSortDirection()
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("a", "c", "b").inOrder()

        viewModel.setSortOption(TorrentSortOption.ADDED)
        assertThat(viewModel.ui.value.sortDirection).isEqualTo(TorrentSortDirection.DESCENDING)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("a", "c", "b").inOrder()

        viewModel.setSortOption(TorrentSortOption.SIZE)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("b", "c", "a").inOrder()

        viewModel.setSortOption(TorrentSortOption.PROGRESS)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("b", "c", "a").inOrder()

        viewModel.setSortOption(TorrentSortOption.STATUS)
        assertThat(viewModel.ui.value.visibleJobs.map { it.id }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun layoutTogglesBetweenFolderAndFlat() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(
            testJob("a", saveDirectory = null),
            testJob("b", saveDirectory = "content://tree/x"),
        )

        assertThat(viewModel.ui.value.layout).isEqualTo(TorrentListLayout.FOLDERS)
        viewModel.toggleLayout()
        assertThat(viewModel.ui.value.layout).isEqualTo(TorrentListLayout.FLAT)
        viewModel.toggleLayout()
        assertThat(viewModel.ui.value.layout).isEqualTo(TorrentListLayout.FOLDERS)
        viewModel.setLayout(TorrentListLayout.FLAT)
        assertThat(viewModel.ui.value.layout).isEqualTo(TorrentListLayout.FLAT)
    }

    // ---------------------------------------------------------------------------------------
    // Selection and bulk actions
    // ---------------------------------------------------------------------------------------

    @Test
    fun selectionModeTogglesAndLeavesWhenLastDeselected() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(testJob("a"), testJob("b"))

        viewModel.toggleSelectionMode()
        assertThat(viewModel.ui.value.selectionMode).isTrue()
        viewModel.toggleJobSelection("a")
        assertThat(viewModel.ui.value.selectedJobIds).containsExactly("a")
        viewModel.toggleJobSelection("a")
        assertThat(viewModel.ui.value.selectedJobIds).isEmpty()
        assertThat(viewModel.ui.value.selectionMode).isFalse()
        viewModel.toggleJobSelection("b")
        assertThat(viewModel.ui.value.selectionMode).isFalse()
        assertThat(viewModel.ui.value.selectedJobIds).isEmpty()
    }

    @Test
    fun selectAllVisibleRespectsSearchFilter() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(
            testJob("a", name = "Match one"),
            testJob("b", name = "Other"),
            testJob("c", name = "Match two"),
        )

        viewModel.setSearchQuery("match")
        viewModel.selectAllVisible()

        assertThat(viewModel.ui.value.selectionMode).isTrue()
        assertThat(viewModel.ui.value.selectedJobIds).containsExactly("a", "c")

        viewModel.clearSelection()
        assertThat(viewModel.ui.value.selectionMode).isFalse()
        assertThat(viewModel.ui.value.selectedJobIds).isEmpty()
    }

    @Test
    fun bulkPausePausesOnlyPausableSelectedJobs() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(
            testJob("a", status = TorrentJobStatus.DOWNLOADING),
            testJob("b", status = TorrentJobStatus.PAUSED),
            testJob("c", status = TorrentJobStatus.COMPLETED),
        )
        viewModel.selectAllVisible()

        viewModel.bulkPauseSelected()

        assertThat(engine.pauseCalls).containsExactly("a", "b").inOrder()
        assertThat(viewModel.ui.value.selectionMode).isFalse()
        assertThat(viewModel.ui.value.selectedJobIds).isEmpty()
        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_notice_bulk_done)
        assertThat(notice.text.args).containsExactly(2)
    }

    @Test
    fun bulkResumeResumesOnlyResumableSelectedJobs() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(
            testJob("a", status = TorrentJobStatus.PAUSED),
            testJob("b", status = TorrentJobStatus.DOWNLOADING),
            testJob("c", status = TorrentJobStatus.FAILED),
            testJob("d", status = TorrentJobStatus.COMPLETED),
        )
        viewModel.startSelection(listOf("a", "b", "c", "d", "missing"))
        assertThat(viewModel.ui.value.selectedJobIds).containsExactly("a", "b", "c", "d")

        viewModel.bulkResumeSelected()

        assertThat(engine.resumeCalls).containsExactly("a", "c").inOrder()
        assertThat(viewModel.ui.value.selectionMode).isFalse()
    }

    @Test
    fun bulkRemoveOpensConfirmationAndPassesRemovalMode() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(testJob("a"), testJob("b"))
        viewModel.startSelection(listOf("a", "b"))

        viewModel.bulkRemoveSelected()
        assertThat(viewModel.ui.value.pendingRemoval?.jobIds).containsExactly("a", "b")
        assertThat(engine.removeCalls).isEmpty()

        viewModel.confirmRemove(TorrentRemovalMode.DELETE_TORRENT_FILES)

        assertThat(engine.removeCalls.map { it.first }).containsExactly("a", "b").inOrder()
        assertThat(engine.removeCalls.map { it.second })
            .containsExactly(TorrentRemovalMode.DELETE_TORRENT_FILES, TorrentRemovalMode.DELETE_TORRENT_FILES)
        assertThat(viewModel.ui.value.pendingRemoval).isNull()
        assertThat(viewModel.ui.value.selectionMode).isFalse()
    }

    // ---------------------------------------------------------------------------------------
    // Per-job actions and remove confirmation
    // ---------------------------------------------------------------------------------------

    @Test
    fun pauseResumeAndForceRecheckCallTheEngine() = runTest {
        val viewModel = TorrentViewModel(engine)

        viewModel.pauseJob("a")
        viewModel.resumeJob("b")
        viewModel.forceRecheckJob("c")

        assertThat(engine.pauseCalls).containsExactly("a")
        assertThat(engine.resumeCalls).containsExactly("b")
        assertThat(engine.recheckCalls).containsExactly("c")
    }

    @Test
    fun removeConfirmationCancelsAndPassesKeepFilesMode() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(testJob("a"))

        viewModel.requestRemoveJob("a")
        assertThat(viewModel.ui.value.pendingRemoval?.jobIds).containsExactly("a")
        viewModel.cancelRemove()
        assertThat(viewModel.ui.value.pendingRemoval).isNull()
        assertThat(engine.removeCalls).isEmpty()

        viewModel.requestRemoveJob("a")
        viewModel.confirmRemove(TorrentRemovalMode.KEEP_FILES)

        assertThat(engine.removeCalls).containsExactly("a" to TorrentRemovalMode.KEEP_FILES)
    }

    @Test
    fun removeRequestForUnknownJobIsIgnored() = runTest {
        val viewModel = TorrentViewModel(engine)
        viewModel.requestRemoveJob("missing")
        assertThat(viewModel.ui.value.pendingRemoval).isNull()
        viewModel.confirmRemove(TorrentRemovalMode.KEEP_FILES)
        assertThat(engine.removeCalls).isEmpty()
    }

    @Test
    fun jobDisappearingClearsSelectionDetailAndPendingRemoval() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(testJob("a"), testJob("b"))
        viewModel.startSelection(listOf("a"))
        viewModel.openJobDetails("a")
        viewModel.requestRemoveJob("a")

        engine.jobsFlow.value = listOf(testJob("b"))

        assertThat(viewModel.ui.value.selectedJobIds).isEmpty()
        assertThat(viewModel.ui.value.selectionMode).isFalse()
        assertThat(viewModel.ui.value.detailJobId).isNull()
        assertThat(viewModel.ui.value.pendingRemoval).isNull()
        assertThat(viewModel.ui.value.detailJob).isNull()
    }

    // ---------------------------------------------------------------------------------------
    // Add torrent: validation and request options
    // ---------------------------------------------------------------------------------------

    @Test
    fun blankAndInvalidAddInputFailWithoutCallingEngine() = runTest {
        val viewModel = TorrentViewModel(engine)

        assertThat(viewModel.submitAddText()).isFalse()
        assertThat(viewModel.ui.value.addInputError?.code)
            .isEqualTo(TorrentErrorCode.INVALID_INFO_HASH_INPUT)

        viewModel.onAddInputChange("not a magnet or a hash")
        assertThat(viewModel.submitAddText()).isFalse()
        assertThat(viewModel.ui.value.addInputError?.code)
            .isEqualTo(TorrentErrorCode.INVALID_INFO_HASH_INPUT)

        viewModel.onAddInputChange("magnet:?xt=urn:btih:short")
        assertThat(viewModel.submitAddText()).isFalse()
        assertThat(viewModel.ui.value.addInputError).isNotNull()

        viewModel.onAddInputChange(magnet)
        assertThat(viewModel.ui.value.addInputError).isNull()
        assertThat(engine.totalAddCalls).isEqualTo(0)
    }

    @Test
    fun validMagnetIsAddedWithDefaultOptions() = runTest {
        val viewModel = TorrentViewModel(engine)
        viewModel.onAddInputChange("  $magnet  ")

        assertThat(viewModel.submitAddText()).isTrue()

        assertThat(engine.addMagnetCalls).hasSize(1)
        val (uri, request) = engine.addMagnetCalls.single()
        assertThat(uri).isEqualTo(magnet)
        assertThat(request.saveDirectory).isNull()
        assertThat(request.startPaused).isFalse()
        assertThat(request.boundaryPriority.prioritizeFirstPiece).isTrue()
        assertThat(request.boundaryPriority.prioritizeLastPiece).isTrue()
        assertThat(request.autoSave).isEqualTo(TorrentAutoSavePolicy.OFF)
        assertThat(viewModel.ui.value.addInput).isEmpty()
        assertThat(viewModel.ui.value.isAdding).isFalse()
        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_notice_added)
    }

    @Test
    fun validInfoHashIsAddedByHash() = runTest {
        val viewModel = TorrentViewModel(engine)
        viewModel.onAddInputChange(infoHashHex)

        assertThat(viewModel.submitAddText()).isTrue()

        assertThat(engine.addMagnetCalls).isEmpty()
        assertThat(engine.addInfoHashCalls).hasSize(1)
        assertThat(engine.addInfoHashCalls.single().first).isEqualTo(TorrentInfoHash(v1 = infoHashHex))
    }

    @Test
    fun addRequestCarriesFolderBoundaryAndAutoSaveOptions() = runTest {
        val viewModel = TorrentViewModel(engine)
        viewModel.setSaveFolder("content://tree/saves")
        viewModel.setAddStartPaused(true)
        viewModel.setPrioritizeFirstPiece(false)
        viewModel.setPrioritizeLastPiece(true)
        viewModel.setAutoSaveFolder("content://tree/torrents")
        viewModel.setAutoSaveEnabled(true)
        viewModel.onAddInputChange(magnet)

        viewModel.submitAddText()

        val request = engine.addMagnetCalls.single().second
        assertThat(request.saveDirectory).isEqualTo("content://tree/saves")
        assertThat(request.startPaused).isTrue()
        assertThat(request.boundaryPriority.prioritizeFirstPiece).isFalse()
        assertThat(request.boundaryPriority.prioritizeLastPiece).isTrue()
        assertThat(request.boundaryPriority.isActive).isTrue()
        assertThat(request.autoSave).isEqualTo(
            TorrentAutoSavePolicy(enabled = true, folderUri = "content://tree/torrents"),
        )
    }

    @Test
    fun duplicateAddReportsInlineErrorAndNoticeWithExistingName() = runTest {
        val existing = testJob("existing", name = "Already Here")
        engine.jobsFlow.value = listOf(existing)
        engine.addMagnetResult = TorrentAddResult.Duplicate(
            existingJobId = "existing",
            infoHash = testInfoHash("existing"),
        )
        val viewModel = TorrentViewModel(engine)
        viewModel.onAddInputChange(magnet)

        assertThat(viewModel.submitAddText()).isTrue()

        assertThat(viewModel.ui.value.addInputError?.code).isEqualTo(TorrentErrorCode.DUPLICATE_TORRENT)
        assertThat(viewModel.ui.value.addInput).isEqualTo(magnet)
        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_duplicate_torrent)
        assertThat(notice.text.args).containsExactly("Already Here")
    }

    @Test
    fun rejectedAddKeepsInputAndShowsInlineError() = runTest {
        engine.addMagnetResult = TorrentAddResult.Rejected(
            TorrentError(TorrentErrorCode.INVALID_V1_INFO_HASH, "bad hash"),
        )
        val viewModel = TorrentViewModel(engine)
        viewModel.onAddInputChange(magnet)

        viewModel.submitAddText()

        assertThat(viewModel.ui.value.addInputError?.code).isEqualTo(TorrentErrorCode.INVALID_V1_INFO_HASH)
        assertThat(viewModel.ui.value.isAdding).isFalse()
        assertThat(viewModel.ui.value.addInput).isEqualTo(magnet)
    }

    @Test
    fun torrentFileBytesAreAddedAndEmptyBytesRejected() = runTest {
        val viewModel = TorrentViewModel(engine)

        viewModel.addTorrentFileBytes(byteArrayOf(1, 2, 3))
        assertThat(engine.addTorrentFileCalls).hasSize(1)
        assertThat(engine.addTorrentFileCalls.single().first).isEqualTo(byteArrayOf(1, 2, 3))

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_notice_added)

        viewModel.addTorrentFileBytes(ByteArray(0))
        assertThat(engine.addTorrentFileCalls).hasSize(1)
        val errorNotice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(errorNotice.text.res).isEqualTo(R.string.w11_error_invalid_torrent_file)
    }

    @Test
    fun torrentFileAddPassesConfiguredSaveFolder() = runTest {
        val viewModel = TorrentViewModel(engine)
        viewModel.setSaveFolder("content://tree/iso")

        viewModel.addTorrentFileBytes(byteArrayOf(7))

        assertThat(engine.addTorrentFileCalls.single().second.saveDirectory)
            .isEqualTo("content://tree/iso")
    }

    // ---------------------------------------------------------------------------------------
    // Auto-save policy (2.10.7)
    // ---------------------------------------------------------------------------------------

    @Test
    fun autoSaveDefaultsOffAndRequiresFolder() = runTest {
        val viewModel = TorrentViewModel(engine)

        assertThat(viewModel.ui.value.autoSavePolicy).isEqualTo(TorrentAutoSavePolicy.OFF)
        assertThat(viewModel.ui.value.autoSavePolicy.isActive).isFalse()

        viewModel.setAutoSaveEnabled(true)
        assertThat(viewModel.ui.value.autoSaveEnabled).isFalse()
        assertThat(viewModel.ui.value.autoSavePolicy).isEqualTo(TorrentAutoSavePolicy.OFF)
        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_add_auto_save_requires_folder)

        viewModel.setAutoSaveFolder("content://tree/torrents")
        viewModel.setAutoSaveEnabled(true)
        assertThat(viewModel.ui.value.autoSavePolicy.isActive).isTrue()
        assertThat(viewModel.ui.value.autoSavePolicy.folderUri).isEqualTo("content://tree/torrents")

        viewModel.setAutoSaveFolder(null)
        assertThat(viewModel.ui.value.autoSaveEnabled).isFalse()
        assertThat(viewModel.ui.value.autoSavePolicy).isEqualTo(TorrentAutoSavePolicy.OFF)
    }

    // ---------------------------------------------------------------------------------------
    // File priorities and details (2.10.4, 2.10.5)
    // ---------------------------------------------------------------------------------------

    @Test
    fun filePriorityChangesReachTheEngine() = runTest {
        val files = listOf(
            TorrentFileEntry(index = 0, path = "a/video.mp4", sizeBytes = 100L, priority = TorrentPriority.NORMAL),
            TorrentFileEntry(index = 1, path = "a/sample.txt", sizeBytes = 10L, priority = TorrentPriority.SKIP),
        )
        engine.jobsFlow.value = listOf(testJob("a", files = files))
        val viewModel = TorrentViewModel(engine)

        viewModel.toggleFileSelected("a", files[0])
        assertThat(engine.priorityCalls.last())
            .isEqualTo("a" to mapOf(0 to TorrentPriority.SKIP))

        viewModel.toggleFileSelected("a", files[1])
        assertThat(engine.priorityCalls.last())
            .isEqualTo("a" to mapOf(1 to TorrentPriority.NORMAL))

        viewModel.setFilePriority("a", 0, TorrentPriority.MAXIMUM)
        assertThat(engine.priorityCalls.last())
            .isEqualTo("a" to mapOf(0 to TorrentPriority.MAXIMUM))

        viewModel.setFilePriorities("a", mapOf(0 to TorrentPriority.HIGH, 1 to TorrentPriority.LOW))
        assertThat(engine.priorityCalls.last())
            .isEqualTo("a" to mapOf(0 to TorrentPriority.HIGH, 1 to TorrentPriority.LOW))

        viewModel.setAllFilePriorities("a", TorrentPriority.SKIP)
        assertThat(engine.priorityCalls.last())
            .isEqualTo("a" to mapOf(0 to TorrentPriority.SKIP, 1 to TorrentPriority.SKIP))
    }

    @Test
    fun negativeFileIndexIsNotSentToEngine() = runTest {
        val viewModel = TorrentViewModel(engine)

        viewModel.setFilePriorities("a", mapOf(-1 to TorrentPriority.HIGH))

        assertThat(engine.priorityCalls).isEmpty()
    }

    @Test
    fun jobDetailsOpenAndClose() = runTest {
        val viewModel = TorrentViewModel(engine)
        engine.jobsFlow.value = listOf(testJob("a", name = "Alpha"))

        viewModel.openJobDetails("a")
        assertThat(viewModel.ui.value.detailJob?.id).isEqualTo("a")
        viewModel.openJobDetails("missing")
        assertThat(viewModel.ui.value.detailJob?.id).isEqualTo("a")
        viewModel.closeJobDetails()
        assertThat(viewModel.ui.value.detailJob).isNull()
    }

    // ---------------------------------------------------------------------------------------
    // Errors and disabled states
    // ---------------------------------------------------------------------------------------

    @Test
    fun operationFailureEmitsLocalizedNotice() = runTest {
        engine.pauseResult = TorrentOperationResult.Failure(
            TorrentError(TorrentErrorCode.JOB_NOT_FOUND, "gone"),
        )
        val viewModel = TorrentViewModel(engine)

        viewModel.pauseJob("a")

        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_job_not_found)
        assertThat(viewModel.ui.value.engineUnavailable).isFalse()
        assertThat(viewModel.ui.value.busyJobIds).isEmpty()
    }

    @Test
    fun engineUnavailableDisablesMutations() = runTest {
        engine.jobsFlow.value = listOf(testJob("a", status = TorrentJobStatus.PAUSED))
        engine.pauseResult = TorrentOperationResult.Failure(
            TorrentError(TorrentErrorCode.ENGINE_UNAVAILABLE, "no engine"),
        )
        val viewModel = TorrentViewModel(engine)
        viewModel.onAddInputChange(magnet)

        viewModel.pauseJob("a")

        assertThat(viewModel.ui.value.engineUnavailable).isTrue()
        assertThat(viewModel.ui.value.canSubmitAdd).isFalse()

        assertThat(viewModel.submitAddText()).isFalse()
        assertThat(engine.addMagnetCalls).isEmpty()

        viewModel.addTorrentFileBytes(byteArrayOf(1))
        assertThat(engine.addTorrentFileCalls).isEmpty()

        viewModel.setFilePriority("a", 0, TorrentPriority.SKIP)
        assertThat(engine.priorityCalls).isEmpty()

        viewModel.pauseJob("a")
        assertThat(engine.pauseCalls).hasSize(1)
    }

    @Test
    fun engineUnavailableOnEmptyListShowsErrorState() = runTest {
        engine.addMagnetResult = TorrentAddResult.Failed(
            TorrentError(TorrentErrorCode.ENGINE_UNAVAILABLE, "no engine"),
        )
        val viewModel = TorrentViewModel(engine)
        viewModel.onAddInputChange(magnet)

        // A Rejected add is an input problem and must not disable the screen...
        engine.addMagnetResult = TorrentAddResult.Rejected(
            TorrentError(TorrentErrorCode.INVALID_INFO_HASH_INPUT, "bad input"),
        )
        viewModel.submitAddText()
        assertThat(viewModel.ui.value.engineUnavailable).isFalse()
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.EMPTY)

        // ...while the engine reporting itself unavailable does.
        engine.addMagnetResult = TorrentAddResult.Failed(
            TorrentError(TorrentErrorCode.ENGINE_UNAVAILABLE, "no engine"),
        )
        viewModel.onAddInputChange(magnet)
        viewModel.submitAddText()
        assertThat(viewModel.ui.value.engineUnavailable).isTrue()
        assertThat(viewModel.ui.value.listState).isEqualTo(TorrentListState.ERROR)
        assertThat(viewModel.ui.value.loadError?.code).isEqualTo(TorrentErrorCode.ENGINE_UNAVAILABLE)
    }

    @Test
    fun folderPermissionFailureEmitsNotice() = runTest {
        val viewModel = TorrentViewModel(engine)
        viewModel.onFolderPermissionFailed()
        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_permission_denied)
    }

    @Test
    fun torrentFileReadFailureEmitsNotice() = runTest {
        val viewModel = TorrentViewModel(engine)
        viewModel.onTorrentFileReadFailed()
        val notice = viewModel.events.first() as TorrentUiEvent.Notice
        assertThat(notice.text.res).isEqualTo(R.string.w11_error_torrent_file_unreadable)
    }
}
