package com.hyperdm.app.features.userscripts

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.userscript.ScriptAccessLevel
import com.hyperdm.browser.userscript.ScriptPermissionChange
import com.hyperdm.browser.userscript.ScriptPermissionChangeReason
import com.hyperdm.browser.userscript.ScriptPermissionSnapshot
import com.hyperdm.browser.userscript.UserscriptInstallError
import com.hyperdm.browser.userscript.UserscriptLogEntry
import com.hyperdm.browser.userscript.UserscriptLogLevel
import com.hyperdm.core.userscript.UserscriptHeaderParser
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptParseResult
import com.hyperdm.core.userscript.UserscriptRunAt
import com.hyperdm.storage.userscript.PendingUserscriptUpdate
import com.hyperdm.storage.userscript.UserscriptApprovalOutcome
import com.hyperdm.storage.userscript.UserscriptInstallRejectReason
import com.hyperdm.storage.userscript.UserscriptInstallRequest
import com.hyperdm.storage.userscript.UserscriptInstallResult
import com.hyperdm.storage.userscript.UserscriptMutationResult
import com.hyperdm.storage.userscript.UserscriptRecord
import com.hyperdm.storage.userscript.UserscriptUpdateCheckOutcome
import com.hyperdm.storage.userscript.UserscriptUpdateRunReport
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * JVM state-machine tests for [UserscriptManagerViewModel] using in-memory fakes for the
 * runtime (W14-03) and storage/update (W14-04) ports. No I/O, no Android types.
 */
class UserscriptManagerViewModelTest {

    // -------------------------------------------------------------------------------------
    // Fixtures
    // -------------------------------------------------------------------------------------

    private val clockMs = 42_000L

    private val sampleV1 = """
        // ==UserScript==
        // @name         Sample Helper
        // @namespace    https://scripts.example.test/
        // @version      1.0.0
        // @description  Adds a helper panel
        // @author       Test Author
        // @match        https://example.com/*
        // @exclude      https://example.com/private/*
        // @connect      api.example.com
        // @require      https://cdn.example.test/lib.js?token=supersecret123
        // @resource     logo https://cdn.example.test/logo.png
        // @grant        GM_getValue
        // @grant        GM_setValue
        // @run-at       document-end
        // ==/UserScript==
        (() => { console.log("SAMPLE_BODY_MARKER"); })();
    """.trimIndent()

    private val sampleV2Wider = """
        // ==UserScript==
        // @name         Sample Helper
        // @namespace    https://scripts.example.test/
        // @version      2.0.0
        // @description  Adds a helper panel
        // @author       Test Author
        // @match        https://example.com/*
        // @match        https://other.example.test/*
        // @exclude      https://example.com/private/*
        // @connect      api.example.com
        // @require      https://cdn.example.test/lib.js?token=supersecret123
        // @resource     logo https://cdn.example.test/logo.png
        // @grant        GM_getValue
        // @grant        GM_setValue
        // @run-at       document-end
        // ==/UserScript==
        (() => { console.log("SAMPLE_V2_BODY"); })();
    """.trimIndent()

    private val sampleV2Narrower = """
        // ==UserScript==
        // @name         Sample Helper
        // @namespace    https://scripts.example.test/
        // @version      2.0.0
        // @description  Narrower helper
        // @match        https://example.com/*
        // @run-at       document-end
        // ==/UserScript==
        (() => { console.log("SAMPLE_V2_NARROW"); })();
    """.trimIndent()

    private val garbageSource = "this is not a userscript at all"

    private fun manifestOf(source: String): UserscriptManifest =
        (UserscriptHeaderParser.parse(source) as UserscriptParseResult.Success).manifest

    private fun sampleId(): String = UserscriptPresentation.deriveScriptId(manifestOf(sampleV1))

    private fun record(
        id: String,
        name: String = "Sample Helper",
        version: String? = "1.0.0",
        enabled: Boolean = true,
        updateUrl: String? = "https://updates.example.test/sample.meta.js",
        pendingUpdate: PendingUserscriptUpdate? = null,
    ): UserscriptRecord = UserscriptRecord(
        id = id,
        name = name,
        namespace = "https://scripts.example.test/",
        version = version,
        description = "desc",
        author = "Test Author",
        source = sampleV1,
        runAt = UserscriptRunAt.DOCUMENT_END,
        noFrames = false,
        enabled = enabled,
        installedAtEpochMs = 1_000L,
        updatedAtEpochMs = 2_000L,
        lastUpdateCheckEpochMs = null,
        approvedVersion = version,
        approvedAtEpochMs = 1_500L,
        updateUrl = updateUrl,
        downloadUrl = null,
        approvedSnapshot = ScriptPermissionSnapshot.from(manifestOf(sampleV1)),
        pendingUpdate = pendingUpdate,
    )

    private fun widerPending(source: String = sampleV2Wider): PendingUserscriptUpdate =
        PendingUserscriptUpdate(
            availableVersion = "2.0.0",
            source = source,
            detectedAtEpochMs = 3_000L,
            access = ScriptAccessLevel.WIDER_ACCESS,
            changes = listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_ADDED,
                    target = "https://other.example.test/*",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
        )

    private fun logEntry(scriptId: String, seq: Long, message: String, level: UserscriptLogLevel = UserscriptLogLevel.INFO) =
        UserscriptLogEntry(
            seq = seq,
            scriptId = scriptId,
            level = level,
            message = message,
            truncated = false,
        )

    private fun TestScope.viewModel(
        runtime: FakeRuntime,
        storage: FakeStorage,
    ): UserscriptManagerViewModel = UserscriptManagerViewModel(
        runtime = runtime,
        storage = storage,
        scope = this,
        clock = { clockMs },
    )

    // -------------------------------------------------------------------------------------
    // Loading and list states
    // -------------------------------------------------------------------------------------

    @Test
    fun `initial state is loading and load produces an empty list`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        assertThat(vm.state.value.loading).isTrue()
        vm.load()
        advanceUntilIdle()

        val state = vm.state.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isFalse()
        assertThat(state.scripts).isEmpty()
        assertThat(storage.listCalls).isEqualTo(1)
    }

    @Test
    fun `load maps records to summaries sorted by name with paused state`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        storage.records += record(id = "zebra", name = "Zebra Script", version = "1.2.0", enabled = true)
        storage.records += record(id = "alpha", name = "alpha Script", version = "0.9.0", enabled = false)
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()

        val scripts = vm.state.value.scripts
        assertThat(scripts.map { it.name }).containsExactly("alpha Script", "Zebra Script").inOrder()
        val paused = scripts.first { it.name == "alpha Script" }
        assertThat(paused.enabled).isFalse()
        assertThat(paused.paused).isTrue()
        assertThat(paused.version).isEqualTo("0.9.0")
        assertThat(paused.canCheckForUpdates).isFalse()
        val active = scripts.first { it.name == "Zebra Script" }
        assertThat(active.enabled).isTrue()
        assertThat(active.canCheckForUpdates).isTrue()
    }

    @Test
    fun `load failure sets loadError and retry clears it`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        storage.listFailure = IllegalStateException("db unavailable")
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        assertThat(vm.state.value.loadError).isTrue()
        assertThat(vm.state.value.loading).isFalse()
        assertThat(vm.state.value.scripts).isEmpty()

        storage.listFailure = null
        storage.records += record(id = "alpha", name = "Alpha")
        vm.retryLoad()
        advanceUntilIdle()
        assertThat(vm.state.value.loadError).isFalse()
        assertThat(vm.state.value.scripts).hasSize(1)
    }

    // -------------------------------------------------------------------------------------
    // Install review
    // -------------------------------------------------------------------------------------

    @Test
    fun `prepareInstall shows review metadata and permission groups without installing`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.openInstallInput()
        assertThat(vm.state.value.installInputOpen).isTrue()
        vm.prepareInstall(sampleV1)

        val state = vm.state.value
        assertThat(state.installInputOpen).isFalse()
        val review = state.installReview
        assertThat(review).isNotNull()
        review!!
        assertThat(review.name).isEqualTo("Sample Helper")
        assertThat(review.version).isEqualTo("1.0.0")
        assertThat(review.description).isEqualTo("Adds a helper panel")
        assertThat(review.author).isEqualTo("Test Author")
        assertThat(review.runAt).isEqualTo(UserscriptRunAt.DOCUMENT_END)
        assertThat(review.hasUpdateUrl).isFalse()
        assertThat(review.scriptId).isEqualTo(sampleId())
        assertThat(review.permissionGroups.map { it.kind }).containsAtLeast(
            UserscriptPermissionGroupKind.GRANTS,
            UserscriptPermissionGroupKind.MATCHES,
            UserscriptPermissionGroupKind.EXCLUDES,
            UserscriptPermissionGroupKind.CONNECTS,
            UserscriptPermissionGroupKind.REQUIRES,
            UserscriptPermissionGroupKind.RESOURCES,
        )
        // Nothing is installed or persisted before approval.
        assertThat(runtime.installed).isEmpty()
        assertThat(storage.installRequests).isEmpty()
    }

    @Test
    fun `install review redacts query strings and never exposes source or secrets`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(sampleV1)

        val state = vm.state.value
        val requiresGroup = state.installReview!!.permissionGroups
            .first { it.kind == UserscriptPermissionGroupKind.REQUIRES }
        assertThat(requiresGroup.entries).hasSize(1)
        val token = requiresGroup.entries.single()
        assertThat(token).contains("?…")
        assertThat(token).doesNotContain("supersecret123")

        val stateText = state.toString()
        assertThat(stateText).doesNotContain("supersecret123")
        assertThat(stateText).doesNotContain("SAMPLE_BODY_MARKER")
        assertThat(stateText).doesNotContain("console.log")
    }

    @Test
    fun `parse error shows typed errors, reopens input and does not expose raw source`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(garbageSource)

        val state = vm.state.value
        assertThat(state.installReview).isNull()
        assertThat(state.installInputOpen).isTrue()
        assertThat(state.installParseErrors).isNotEmpty()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.INSTALL_PARSE_FAILED)
        assertThat(state.notice?.parseErrors).isEqualTo(state.installParseErrors)
        assertThat(state.toString()).doesNotContain(garbageSource)
        assertThat(runtime.installed).isEmpty()
        assertThat(storage.installRequests).isEmpty()
    }

    @Test
    fun `cancelInstall discards the review and installs nothing`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(sampleV1)
        assertThat(vm.state.value.installReview).isNotNull()
        vm.cancelInstall()

        assertThat(vm.state.value.installReview).isNull()
        // Even a later approveInstall is a no-op because nothing is pending.
        vm.approveInstall()
        advanceUntilIdle()
        assertThat(runtime.installed).isEmpty()
        assertThat(storage.installRequests).isEmpty()
    }

    @Test
    fun `approveInstall installs into runtime then storage and reloads the list`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(sampleV1)
        vm.approveInstall()
        advanceUntilIdle()

        assertThat(runtime.installed).hasSize(1)
        val installed = runtime.installed.single()
        assertThat(installed.scriptId).isEqualTo(sampleId())
        assertThat(installed.source).isEqualTo(sampleV1)
        assertThat(installed.manifest.name).isEqualTo("Sample Helper")

        assertThat(storage.installRequests).hasSize(1)
        val request = storage.installRequests.single()
        assertThat(request.id).isEqualTo(sampleId())
        assertThat(request.enabled).isTrue()
        assertThat(request.atEpochMs).isEqualTo(clockMs)

        val state = vm.state.value
        assertThat(state.installReview).isNull()
        assertThat(state.installBusy).isFalse()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.INSTALLED)
        assertThat(state.notice?.scriptName).isEqualTo("Sample Helper")
        assertThat(state.scripts.map { it.id }).containsExactly(sampleId())
    }

    @Test
    fun `duplicate script id is rejected before approval with a typed notice`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        storage.records += record(id = sampleId())
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.prepareInstall(sampleV1)

        val state = vm.state.value
        assertThat(state.installReview).isNull()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.INSTALL_DUPLICATE_ID)
        assertThat(runtime.installed).isEmpty()
        assertThat(storage.installRequests).isEmpty()
    }

    @Test
    fun `runtime duplicate rejection on approve drops the review`() = runTest {
        val runtime = FakeRuntime()
        runtime.installOutcome = UserscriptRuntimeInstall.Rejected(UserscriptInstallError.DUPLICATE_SCRIPT_ID)
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(sampleV1)
        vm.approveInstall()
        advanceUntilIdle()

        val state = vm.state.value
        assertThat(state.installReview).isNull()
        assertThat(state.installBusy).isFalse()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.INSTALL_DUPLICATE_ID)
        assertThat(state.notice?.runtimeError).isEqualTo(UserscriptInstallError.DUPLICATE_SCRIPT_ID)
        assertThat(storage.installRequests).isEmpty()
    }

    @Test
    fun `runtime failure on approve keeps the review and reports a typed failure`() = runTest {
        val runtime = FakeRuntime()
        runtime.installOutcome = UserscriptRuntimeInstall.Rejected(UserscriptInstallError.TOO_MANY_SCRIPTS)
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(sampleV1)
        vm.approveInstall()
        advanceUntilIdle()

        val state = vm.state.value
        assertThat(state.installReview).isNotNull()
        assertThat(state.installBusy).isFalse()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.INSTALL_FAILED)
        assertThat(state.notice?.runtimeError).isEqualTo(UserscriptInstallError.TOO_MANY_SCRIPTS)
        assertThat(storage.installRequests).isEmpty()
    }

    @Test
    fun `storage rejection after runtime install rolls the runtime back`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        storage.installResult = UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.TOO_MANY_SCRIPTS)
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(sampleV1)
        vm.approveInstall()
        advanceUntilIdle()

        assertThat(runtime.uninstalled).containsExactly(sampleId() to true)
        val state = vm.state.value
        assertThat(state.installReview).isNull()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.INSTALL_REJECTED)
        assertThat(state.notice?.rejectReason).isEqualTo(UserscriptInstallRejectReason.TOO_MANY_SCRIPTS)
    }

    @Test
    fun `storage malformed result after runtime install rolls back and reports parse errors`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val failure = UserscriptHeaderParser.parse(garbageSource) as UserscriptParseResult.Failure
        storage.installResult = UserscriptInstallResult.Malformed(failure.errors)
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(sampleV1)
        vm.approveInstall()
        advanceUntilIdle()

        assertThat(runtime.uninstalled).containsExactly(sampleId() to true)
        assertThat(vm.state.value.notice?.kind).isEqualTo(UserscriptNotice.Kind.INSTALL_PARSE_FAILED)
        assertThat(vm.state.value.notice?.parseErrors).isNotEmpty()
    }

    @Test
    fun `runtime exception during approve reports OPERATION_FAILED and clears busy`() = runTest {
        val runtime = FakeRuntime()
        runtime.installFailure = IllegalStateException("engine crashed")
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.prepareInstall(sampleV1)
        vm.approveInstall()
        advanceUntilIdle()

        val state = vm.state.value
        assertThat(state.installBusy).isFalse()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.OPERATION_FAILED)
        assertThat(storage.installRequests).isEmpty()
    }

    // -------------------------------------------------------------------------------------
    // Update review
    // -------------------------------------------------------------------------------------

    @Test
    fun `checkForUpdates surfaces a wider-access pending update as an explicit review`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, pendingUpdate = widerPending())
        storage.updateReport = UserscriptUpdateRunReport(
            forced = true,
            ranAtEpochMs = clockMs,
            outcomes = listOf(UserscriptUpdateCheckOutcome.PendingApproval(id, ScriptAccessLevel.WIDER_ACCESS)),
        )
        val vm = viewModel(runtime, storage)

        vm.checkForUpdates()
        advanceUntilIdle()

        assertThat(storage.updateCheckCalls).isEqualTo(1)
        assertThat(storage.lastForce).isTrue()
        val state = vm.state.value
        val review = state.updateReview
        assertThat(review).isNotNull()
        review!!
        assertThat(review.scriptId).isEqualTo(id)
        assertThat(review.approvedVersion).isEqualTo("1.0.0")
        assertThat(review.availableVersion).isEqualTo("2.0.0")
        assertThat(review.approvedAtEpochMs).isEqualTo(1_500L)
        assertThat(review.approvalRequired).isTrue()
        assertThat(review.changes.map { it.target }).containsExactly("https://other.example.test/*")
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.UPDATE_CHECK_DONE)
        assertThat(state.notice?.count).isEqualTo(1)
        assertThat(state.notice?.pendingCount).isEqualTo(1)
        assertThat(state.notice?.appliedCount).isEqualTo(0)
        // The review alone never mutates runtime or storage.
        assertThat(runtime.updated).isEmpty()
        assertThat(storage.approvedUpdates).isEmpty()
    }

    @Test
    fun `checkForUpdates auto-applied narrower update reports counts and shows no review`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, version = "2.0.0")
        storage.updateReport = UserscriptUpdateRunReport(
            forced = true,
            ranAtEpochMs = clockMs,
            outcomes = listOf(UserscriptUpdateCheckOutcome.Applied(id, ScriptAccessLevel.REDUCED_ACCESS)),
        )
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.checkForUpdates()
        advanceUntilIdle()

        val state = vm.state.value
        assertThat(state.updateReview).isNull()
        assertThat(state.updating).isFalse()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.UPDATE_CHECK_DONE)
        assertThat(state.notice?.appliedCount).isEqualTo(1)
        assertThat(state.notice?.pendingCount).isEqualTo(0)
        assertThat(state.notice?.failedCount).isEqualTo(0)
        assertThat(state.scripts.single().version).isEqualTo("2.0.0")
        assertThat(storage.approvedUpdates).isEmpty()
    }

    @Test
    fun `checkForUpdates counts failed and rejected outcomes`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, version = "2.0.0")
        storage.updateReport = UserscriptUpdateRunReport(
            forced = true,
            ranAtEpochMs = clockMs,
            outcomes = listOf(
                UserscriptUpdateCheckOutcome.Failed(id, "network"),
                UserscriptUpdateCheckOutcome.RejectedTooLarge(id, 9_000_000L),
            ),
        )
        val vm = viewModel(runtime, storage)

        vm.checkForUpdates()
        advanceUntilIdle()

        val notice = vm.state.value.notice
        assertThat(notice?.kind).isEqualTo(UserscriptNotice.Kind.UPDATE_CHECK_DONE)
        assertThat(notice?.failedCount).isEqualTo(2)
        assertThat(notice?.appliedCount).isEqualTo(0)
        assertThat(notice?.pendingCount).isEqualTo(0)
    }

    @Test
    fun `checkForUpdates without a fetcher shows UPDATE_CHECK_UNAVAILABLE`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        storage.updateReport = null
        val vm = viewModel(runtime, storage)

        vm.checkForUpdates()
        advanceUntilIdle()

        assertThat(vm.state.value.notice?.kind).isEqualTo(UserscriptNotice.Kind.UPDATE_CHECK_UNAVAILABLE)
        assertThat(vm.state.value.updating).isFalse()
    }

    @Test
    fun `checkForUpdates exception shows UPDATE_CHECK_FAILED`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        storage.updateCheckFailure = IllegalStateException("offline")
        val vm = viewModel(runtime, storage)

        vm.checkForUpdates()
        advanceUntilIdle()

        assertThat(vm.state.value.notice?.kind).isEqualTo(UserscriptNotice.Kind.UPDATE_CHECK_FAILED)
        assertThat(vm.state.value.updating).isFalse()
    }

    @Test
    fun `approvePendingUpdate updates runtime first, approves in storage and reloads`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, pendingUpdate = widerPending())
        val vm = viewModel(runtime, storage)
        vm.load()
        advanceUntilIdle()

        vm.openUpdateReview(id)
        assertThat(vm.state.value.updateReview).isNotNull()
        vm.approvePendingUpdate()
        advanceUntilIdle()

        assertThat(runtime.updated).hasSize(1)
        assertThat(runtime.updated.single().scriptId).isEqualTo(id)
        assertThat(runtime.updated.single().manifest.version).isEqualTo("2.0.0")
        assertThat(storage.approvedUpdates).containsExactly(id to clockMs)

        val state = vm.state.value
        assertThat(state.updateReview).isNull()
        assertThat(state.updating).isFalse()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.UPDATE_APPROVED)
        val summary = state.scripts.single()
        assertThat(summary.hasPendingUpdate).isFalse()
        assertThat(summary.version).isEqualTo("2.0.0")
        assertThat(summary.approvedVersion).isEqualTo("2.0.0")
        assertThat(summary.approvedAtEpochMs).isEqualTo(clockMs)
    }

    @Test
    fun `approvePendingUpdate runtime rejection leaves storage pending and reports failure`() = runTest {
        val runtime = FakeRuntime()
        runtime.updateOutcome = UserscriptRuntimeInstall.Rejected(UserscriptInstallError.UNKNOWN_SCRIPT)
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, pendingUpdate = widerPending())
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.openUpdateReview(id)
        vm.approvePendingUpdate()
        advanceUntilIdle()

        assertThat(storage.approvedUpdates).isEmpty()
        val state = vm.state.value
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.UPDATE_APPROVAL_FAILED)
        assertThat(state.notice?.runtimeError).isEqualTo(UserscriptInstallError.UNKNOWN_SCRIPT)
        assertThat(state.scripts.single().hasPendingUpdate).isTrue()
    }

    @Test
    fun `declinePendingUpdate discards the pending update and defers re-prompting`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, pendingUpdate = widerPending())
        storage.updateReport = UserscriptUpdateRunReport(
            forced = true,
            ranAtEpochMs = clockMs,
            outcomes = listOf(UserscriptUpdateCheckOutcome.PendingApproval(id, ScriptAccessLevel.WIDER_ACCESS)),
        )
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.openUpdateReview(id)
        vm.declinePendingUpdate()
        advanceUntilIdle()

        assertThat(storage.discarded).containsExactly(id)
        var state = vm.state.value
        assertThat(state.updateReview).isNull()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.UPDATE_DECLINED)
        assertThat(runtime.updated).isEmpty()
        assertThat(state.scripts.single().hasPendingUpdate).isFalse()

        // A later manual check must not re-open the declined review.
        vm.checkForUpdates()
        advanceUntilIdle()
        state = vm.state.value
        assertThat(state.updateReview).isNull()
    }

    @Test
    fun `dismissUpdateReview closes the dialog without mutating storage`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, pendingUpdate = widerPending())
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.openUpdateReview(id)
        vm.dismissUpdateReview()

        assertThat(vm.state.value.updateReview).isNull()
        assertThat(storage.discarded).isEmpty()
        assertThat(storage.approvedUpdates).isEmpty()
        // The pending update is still stored and can be reviewed again.
        assertThat(vm.state.value.scripts.single().hasPendingUpdate).isTrue()
        vm.openUpdateReview(id)
        assertThat(vm.state.value.updateReview).isNotNull()
    }

    // -------------------------------------------------------------------------------------
    // Enable / pause and uninstall
    // -------------------------------------------------------------------------------------

    @Test
    fun `setScriptEnabled pauses then resumes in storage and runtime`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, enabled = true)
        val vm = viewModel(runtime, storage)
        vm.load()
        advanceUntilIdle()

        vm.setScriptEnabled(id, false)
        advanceUntilIdle()

        assertThat(runtime.paused).containsExactly(id)
        assertThat(runtime.resumed).isEmpty()
        var state = vm.state.value
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.SCRIPT_PAUSED)
        assertThat(state.scripts.single().paused).isTrue()
        assertThat(state.scripts.single().enabled).isFalse()

        vm.setScriptEnabled(id, true)
        advanceUntilIdle()

        assertThat(runtime.resumed).containsExactly(id)
        state = vm.state.value
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.SCRIPT_ENABLED)
        assertThat(state.scripts.single().enabled).isTrue()
    }

    @Test
    fun `setScriptEnabled for an unknown script reports SCRIPT_UNKNOWN`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val vm = viewModel(runtime, storage)

        vm.setScriptEnabled("missing-id", false)
        advanceUntilIdle()

        assertThat(vm.state.value.notice?.kind).isEqualTo(UserscriptNotice.Kind.SCRIPT_UNKNOWN)
        assertThat(runtime.paused).isEmpty()
        assertThat(vm.state.value.updating).isFalse()
    }

    @Test
    fun `uninstallScript removes from runtime and storage and closes its log view`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id)
        runtime.logLines[id] = listOf(logEntry(id, 1, "hello"))
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.openLogs(id)
        advanceUntilIdle()
        assertThat(vm.state.value.logs).hasSize(1)

        vm.uninstallScript(id)
        advanceUntilIdle()

        assertThat(runtime.uninstalled).containsExactly(id to true)
        val state = vm.state.value
        assertThat(state.scripts).isEmpty()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.SCRIPT_UNINSTALLED)
        assertThat(state.notice?.count).isEqualTo(2)
        assertThat(state.logsScriptId).isNull()
        assertThat(state.logs).isEmpty()
    }

    @Test
    fun `uninstallScript failure reports OPERATION_FAILED and keeps the script`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id)
        storage.removeFailure = IllegalStateException("db locked")
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.uninstallScript(id)
        advanceUntilIdle()

        assertThat(vm.state.value.notice?.kind).isEqualTo(UserscriptNotice.Kind.OPERATION_FAILED)
        assertThat(vm.state.value.updating).isFalse()
        assertThat(vm.state.value.scripts).hasSize(1)
    }

    // -------------------------------------------------------------------------------------
    // Logs
    // -------------------------------------------------------------------------------------

    @Test
    fun `openLogs shows only the selected script's redacted lines newest first`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, name = "Sample Helper")
        runtime.logLines[id] = listOf(
            logEntry(id, 1, "first line", UserscriptLogLevel.INFO),
            logEntry(id, 4, "third line", UserscriptLogLevel.WARN),
            logEntry(id, 2, "second line", UserscriptLogLevel.ERROR),
        )
        runtime.logLines["other-script"] = listOf(logEntry("other-script", 3, "other script line"))
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.openLogs(id)
        advanceUntilIdle()

        val state = vm.state.value
        assertThat(state.logsScriptId).isEqualTo(id)
        assertThat(state.logsScriptName).isEqualTo("Sample Helper")
        assertThat(state.logsLoading).isFalse()
        assertThat(state.logsError).isFalse()
        assertThat(state.logs.map { it.sequence }).containsExactly(4L, 2L, 1L).inOrder()
        assertThat(state.logs.map { it.message }).containsExactly("third line", "second line", "first line").inOrder()
        assertThat(state.logs.first().level).isEqualTo(UserscriptUiLogLevel.WARN)
        assertThat(state.logs.last().level).isEqualTo(UserscriptUiLogLevel.INFO)
        assertThat(state.logs.map { it.message }).doesNotContain("other script line")

        vm.closeLogs()
        assertThat(vm.state.value.logsScriptId).isNull()
        assertThat(vm.state.value.logs).isEmpty()
    }

    @Test
    fun `clearLogsForCurrentScript clears only the open script's lines and reports the count`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id)
        runtime.logLines[id] = listOf(logEntry(id, 1, "one"), logEntry(id, 2, "two"))
        runtime.logLines["other-script"] = listOf(logEntry("other-script", 3, "kept"))
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.openLogs(id)
        advanceUntilIdle()
        vm.clearLogsForCurrentScript()
        advanceUntilIdle()

        assertThat(runtime.clearLogsForCalls).containsExactly(id)
        assertThat(vm.state.value.logs).isEmpty()
        assertThat(vm.state.value.notice?.kind).isEqualTo(UserscriptNotice.Kind.LOGS_CLEARED)
        assertThat(vm.state.value.notice?.count).isEqualTo(2)
        assertThat(runtime.logLines["other-script"]).hasSize(1)
    }

    @Test
    fun `clearAllLogs clears every buffer line and empties the open log view`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id)
        runtime.logLines[id] = listOf(logEntry(id, 1, "one"))
        runtime.logLines["other-script"] = listOf(logEntry("other-script", 2, "two"), logEntry("other-script", 3, "three"))
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.openLogs(id)
        advanceUntilIdle()
        vm.clearAllLogs()
        advanceUntilIdle()

        assertThat(runtime.clearAllLogsCalls).isEqualTo(1)
        assertThat(runtime.logLines).isEmpty()
        assertThat(vm.state.value.logs).isEmpty()
        assertThat(vm.state.value.notice?.kind).isEqualTo(UserscriptNotice.Kind.LOGS_CLEARED)
        assertThat(vm.state.value.notice?.count).isEqualTo(3)
    }

    @Test
    fun `log load failure sets logsError and keeps the log view open`() = runTest {
        val runtime = FakeRuntime()
        runtime.logFailure = IllegalStateException("buffer unavailable")
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id)
        val vm = viewModel(runtime, storage)

        vm.load()
        advanceUntilIdle()
        vm.openLogs(id)
        advanceUntilIdle()

        val state = vm.state.value
        assertThat(state.logsScriptId).isEqualTo(id)
        assertThat(state.logsError).isTrue()
        assertThat(state.logsLoading).isFalse()
        assertThat(state.logs).isEmpty()
    }

    // -------------------------------------------------------------------------------------
    // Clear with data
    // -------------------------------------------------------------------------------------

    @Test
    fun `requestClearAll shows counts and cancel leaves everything untouched`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        storage.records += record(id = "a", pendingUpdate = widerPending())
        storage.records += record(id = "b")
        runtime.totalLogs = 7
        val vm = viewModel(runtime, storage)
        vm.load()
        advanceUntilIdle()

        vm.requestClearAll()

        val prompt = vm.state.value.clearPrompt
        assertThat(prompt).isNotNull()
        prompt!!
        assertThat(prompt.scriptCount).isEqualTo(2)
        assertThat(prompt.pendingUpdateCount).isEqualTo(1)
        assertThat(prompt.logCount).isEqualTo(7)

        vm.cancelClearAll()
        assertThat(vm.state.value.clearPrompt).isNull()
        assertThat(runtime.clearCalls).isEqualTo(0)
        assertThat(storage.clearAllCalls).isEqualTo(0)
        assertThat(storage.records).hasSize(2)
    }

    @Test
    fun `confirmClearAll clears runtime and storage and resets the manager state`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id)
        runtime.logLines[id] = listOf(logEntry(id, 1, "one"))
        val vm = viewModel(runtime, storage)
        vm.load()
        advanceUntilIdle()
        vm.openLogs(id)
        advanceUntilIdle()

        vm.requestClearAll()
        vm.confirmClearAll()
        advanceUntilIdle()

        assertThat(runtime.clearCalls).isEqualTo(1)
        assertThat(storage.clearAllCalls).isEqualTo(1)
        val state = vm.state.value
        assertThat(state.clearing).isFalse()
        assertThat(state.clearPrompt).isNull()
        assertThat(state.scripts).isEmpty()
        assertThat(state.logsScriptId).isNull()
        assertThat(state.logs).isEmpty()
        assertThat(state.updateReview).isNull()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.CLEAR_CONFIRMED)
        assertThat(state.notice?.count).isEqualTo(1)
    }

    @Test
    fun `confirmClearAll failure reports OPERATION_FAILED and closes the prompt`() = runTest {
        val runtime = FakeRuntime()
        runtime.clearFailure = IllegalStateException("runtime busy")
        val storage = FakeStorage()
        storage.records += record(id = "a")
        val vm = viewModel(runtime, storage)
        vm.load()
        advanceUntilIdle()

        vm.requestClearAll()
        vm.confirmClearAll()
        advanceUntilIdle()

        val state = vm.state.value
        assertThat(state.clearing).isFalse()
        assertThat(state.clearPrompt).isNull()
        assertThat(state.notice?.kind).isEqualTo(UserscriptNotice.Kind.OPERATION_FAILED)
        assertThat(storage.clearAllCalls).isEqualTo(0)
    }

    // -------------------------------------------------------------------------------------
    // Presentation helpers and safety
    // -------------------------------------------------------------------------------------

    @Test
    fun `deriveScriptId is deterministic, runtime compatible and distinguishes namespace or name`() {
        val manifest = manifestOf(sampleV1)
        val id = UserscriptPresentation.deriveScriptId(manifest)
        assertThat(UserscriptPresentation.deriveScriptId(manifest)).isEqualTo(id)
        assertThat(id.length).isAtMost(64)
        assertThat(Regex("^[A-Za-z0-9._-]{1,64}$").matches(id)).isTrue()

        val otherNamespace = manifest.copy(namespace = "https://other.example.test/")
        val otherName = manifest.copy(name = "Other Helper")
        assertThat(UserscriptPresentation.deriveScriptId(otherNamespace)).isNotEqualTo(id)
        assertThat(UserscriptPresentation.deriveScriptId(otherName)).isNotEqualTo(id)
    }

    @Test
    fun `summary and review models never hold script source or raw URLs`() {
        val summary = UserscriptPresentation.summary(record(id = "a", updateUrl = "https://updates.example.test/sample.meta.js"))
        val summaryText = summary.toString()
        assertThat(summaryText).doesNotContain("SAMPLE_BODY_MARKER")
        assertThat(summaryText).doesNotContain("updates.example.test")
        assertThat(summary.hasUpdateSource).isTrue()

        val manifest = manifestOf(sampleV1)
        val review = UserscriptPresentation.installReview(manifest, "a")
        val reviewText = review.toString()
        assertThat(reviewText).doesNotContain("SAMPLE_BODY_MARKER")
        assertThat(reviewText).doesNotContain("supersecret123")
    }

    @Test
    fun `update review carries the approved-at baseline and typed changes`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        val id = sampleId()
        storage.records += record(id = id, pendingUpdate = widerPending())
        val vm = viewModel(runtime, storage)
        vm.load()
        advanceUntilIdle()

        vm.openUpdateReview(id)

        val review = vm.state.value.updateReview!!
        assertThat(review.approvedAtEpochMs).isEqualTo(1_500L)
        assertThat(review.detectedAtEpochMs).isEqualTo(3_000L)
        assertThat(review.approvalRequired).isTrue()
        assertThat(review.changes).hasSize(1)
        assertThat(review.changes.single().reason).isEqualTo(ScriptPermissionChangeReason.MATCH_ADDED)
        assertThat(review.toString()).doesNotContain("SAMPLE_V2_BODY")
    }

    @Test
    fun `openUpdateReview ignores scripts without a pending approval requiring update`() = runTest {
        val runtime = FakeRuntime()
        val storage = FakeStorage()
        storage.records += record(id = "plain")
        val vm = viewModel(runtime, storage)
        vm.load()
        advanceUntilIdle()

        vm.openUpdateReview("plain")
        assertThat(vm.state.value.updateReview).isNull()
        vm.openUpdateReview("unknown")
        assertThat(vm.state.value.updateReview).isNull()
    }

    @Test
    fun `narrower pending source is not approve-required in presentation`() {
        val narrower = manifestOf(sampleV2Narrower)
        val narrowRecord = record(id = "a").copy(
            version = "1.0.0",
            pendingUpdate = PendingUserscriptUpdate(
                availableVersion = "2.0.0",
                source = sampleV2Narrower,
                detectedAtEpochMs = 3_000L,
                access = ScriptAccessLevel.REDUCED_ACCESS,
                changes = emptyList(),
            ),
        )
        val summary = UserscriptPresentation.summary(narrowRecord)
        assertThat(summary.pendingApprovalRequired).isFalse()
        assertThat(summary.approvedVersion).isEqualTo("1.0.0")
        assertThat(narrower.name).isEqualTo("Sample Helper")
    }

    // -------------------------------------------------------------------------------------
    // Fakes
    // -------------------------------------------------------------------------------------

    private class FakeRuntime : UserscriptRuntimePort {
        data class InstallCall(val scriptId: String, val source: String, val manifest: UserscriptManifest)
        data class UpdateCall(val scriptId: String, val source: String, val manifest: UserscriptManifest)

        val installed = mutableListOf<InstallCall>()
        val updated = mutableListOf<UpdateCall>()
        val paused = mutableListOf<String>()
        val resumed = mutableListOf<String>()
        val uninstalled = mutableListOf<Pair<String, Boolean>>()
        var clearCalls = 0
        val logLines = mutableMapOf<String, List<UserscriptLogEntry>>()
        val clearLogsForCalls = mutableListOf<String>()
        var clearAllLogsCalls = 0
        var totalLogs = 0

        var installOutcome: UserscriptRuntimeInstall = UserscriptRuntimeInstall.Installed
        var updateOutcome: UserscriptRuntimeInstall = UserscriptRuntimeInstall.Installed
        var installFailure: RuntimeException? = null
        var clearFailure: RuntimeException? = null
        var logFailure: RuntimeException? = null
        var clearLogsFailure: RuntimeException? = null

        override fun install(scriptId: String, source: String, manifest: UserscriptManifest): UserscriptRuntimeInstall {
            installFailure?.let { throw it }
            installed += InstallCall(scriptId, source, manifest)
            return installOutcome
        }

        override fun updateScript(scriptId: String, source: String, manifest: UserscriptManifest): UserscriptRuntimeInstall {
            updated += UpdateCall(scriptId, source, manifest)
            return updateOutcome
        }

        override fun pauseScript(scriptId: String) {
            paused += scriptId
        }

        override fun resumeScript(scriptId: String) {
            resumed += scriptId
        }

        override fun uninstallScript(scriptId: String, clearValues: Boolean): UserscriptRuntimeRemoval {
            uninstalled += scriptId to clearValues
            logLines.remove(scriptId)
            return UserscriptRuntimeRemoval(removed = true, clearedLogEntries = 2)
        }

        override fun clearWithData(): UserscriptRuntimeClear {
            clearCalls++
            clearFailure?.let { throw it }
            logLines.clear()
            return UserscriptRuntimeClear(
                clearedScriptCount = 1,
                clearedValueEntries = 1,
                clearedLogEntries = 1,
            )
        }

        override fun logEntriesFor(scriptId: String): List<UserscriptLogEntry> {
            logFailure?.let { throw it }
            return logLines[scriptId] ?: emptyList()
        }

        override fun totalLogCount(): Int = totalLogs

        override fun clearLogsFor(scriptId: String): Int {
            clearLogsFailure?.let { throw it }
            clearLogsForCalls += scriptId
            return logLines.remove(scriptId)?.size ?: 0
        }

        override fun clearAllLogs(): Int {
            clearLogsFailure?.let { throw it }
            clearAllLogsCalls++
            val removed = logLines.values.sumOf { it.size }
            logLines.clear()
            return removed
        }
    }

    private class FakeStorage : UserscriptStoragePort {
        val records = mutableListOf<UserscriptRecord>()
        val installRequests = mutableListOf<UserscriptInstallRequest>()
        val approvedUpdates = mutableListOf<Pair<String, Long>>()
        val discarded = mutableListOf<String>()
        var installResult: UserscriptInstallResult? = null
        var listFailure: RuntimeException? = null
        var setEnabledFailure: RuntimeException? = null
        var setEnabledOverride: UserscriptMutationResult? = null
        var removeFailure: RuntimeException? = null
        var removeOutcome: Boolean? = null
        var clearAllCalls = 0
        var clearAllFailure: RuntimeException? = null
        var approveOutcome: UserscriptApprovalOutcome? = null
        var discardOutcome: UserscriptMutationResult? = null
        var updateCheckCalls = 0
        var lastForce: Boolean? = null
        var updateReport: UserscriptUpdateRunReport? = null
        var updateCheckFailure: RuntimeException? = null
        var listCalls = 0

        override suspend fun list(): List<UserscriptRecord> {
            listCalls++
            listFailure?.let { throw it }
            return records.toList()
        }

        override suspend fun install(request: UserscriptInstallRequest): UserscriptInstallResult {
            installRequests += request
            installResult?.let { return it }
            val manifest = (UserscriptHeaderParser.parse(request.source) as UserscriptParseResult.Success).manifest
            val record = UserscriptRecord(
                id = request.id,
                name = manifest.name,
                namespace = manifest.namespace,
                version = manifest.version,
                description = manifest.description,
                author = manifest.author,
                source = request.source,
                runAt = manifest.runAt,
                noFrames = manifest.noFrames,
                enabled = request.enabled,
                installedAtEpochMs = request.atEpochMs,
                updatedAtEpochMs = request.atEpochMs,
                lastUpdateCheckEpochMs = null,
                approvedVersion = manifest.version,
                approvedAtEpochMs = request.atEpochMs,
                updateUrl = manifest.updateUrl,
                downloadUrl = manifest.downloadUrl,
                approvedSnapshot = ScriptPermissionSnapshot.from(manifest),
                pendingUpdate = null,
            )
            records.removeAll { it.id == request.id }
            records += record
            return UserscriptInstallResult.Installed(record)
        }

        override suspend fun setEnabled(id: String, enabled: Boolean): UserscriptMutationResult {
            setEnabledFailure?.let { throw it }
            setEnabledOverride?.let { return it }
            val index = records.indexOfFirst { it.id == id }
            if (index < 0) return UserscriptMutationResult.NotFound
            val updated = records[index].copy(enabled = enabled)
            records[index] = updated
            return UserscriptMutationResult.Updated(updated)
        }

        override suspend fun remove(id: String): Boolean {
            removeFailure?.let { throw it }
            val existed = records.removeAll { it.id == id }
            return removeOutcome ?: existed
        }

        override suspend fun clearAllWithData() {
            clearAllCalls++
            clearAllFailure?.let { throw it }
            records.clear()
        }

        override suspend fun approvePendingUpdate(id: String, atEpochMs: Long): UserscriptApprovalOutcome {
            approvedUpdates += id to atEpochMs
            approveOutcome?.let { return it }
            val index = records.indexOfFirst { it.id == id }
            if (index < 0) return UserscriptApprovalOutcome.NotFound
            val pending = records[index].pendingUpdate ?: return UserscriptApprovalOutcome.NothingPending
            val parsed = UserscriptHeaderParser.parse(pending.source)
            if (parsed !is UserscriptParseResult.Success) {
                return UserscriptApprovalOutcome.Malformed((parsed as UserscriptParseResult.Failure).errors)
            }
            val manifest = parsed.manifest
            val updated = records[index].copy(
                name = manifest.name,
                version = manifest.version,
                description = manifest.description,
                author = manifest.author,
                source = pending.source,
                runAt = manifest.runAt,
                noFrames = manifest.noFrames,
                updatedAtEpochMs = atEpochMs,
                lastUpdateCheckEpochMs = atEpochMs,
                approvedVersion = manifest.version,
                approvedAtEpochMs = atEpochMs,
                updateUrl = manifest.updateUrl,
                downloadUrl = manifest.downloadUrl,
                approvedSnapshot = ScriptPermissionSnapshot.from(manifest),
                pendingUpdate = null,
            )
            records[index] = updated
            return UserscriptApprovalOutcome.Approved(updated)
        }

        override suspend fun discardPendingUpdate(id: String): UserscriptMutationResult {
            discarded += id
            discardOutcome?.let { return it }
            val index = records.indexOfFirst { it.id == id }
            if (index < 0) return UserscriptMutationResult.NotFound
            val updated = records[index].copy(pendingUpdate = null)
            records[index] = updated
            return UserscriptMutationResult.Updated(updated)
        }

        override suspend fun runUpdateCheck(force: Boolean): UserscriptUpdateRunReport? {
            updateCheckCalls++
            lastForce = force
            updateCheckFailure?.let { throw it }
            return updateReport
        }
    }
}
