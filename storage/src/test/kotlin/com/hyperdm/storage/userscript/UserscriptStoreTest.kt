package com.hyperdm.storage.userscript

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.userscript.ScriptAccessLevel
import com.hyperdm.browser.userscript.ScriptManifestSide
import com.hyperdm.core.userscript.UserscriptLimits
import com.hyperdm.core.userscript.UserscriptRunAt
import kotlinx.coroutines.test.runTest
import org.junit.Test

class UserscriptStoreTest {

    private val dao = FakeUserscriptDao()
    private val store: UserscriptStore = RoomUserscriptStore(dao)

    private fun source(
        version: String = "1.0.0",
        grants: List<String> = listOf("GM_setValue"),
        updateUrl: String? = UserscriptFixtures.UPDATE_URL,
        description: String = "Storage test script",
    ): String = UserscriptFixtures.scriptSource(
        version = version,
        grants = grants,
        updateUrl = updateUrl,
        description = description,
    )

    private fun installRequest(
        id: String = "script-1",
        at: Long = UserscriptFixtures.T0,
        source: String = source(),
        enabled: Boolean = true,
    ) = UserscriptInstallRequest(id = id, source = source, atEpochMs = at, enabled = enabled)

    private suspend fun installed(
        id: String = "script-1",
        source: String = source(),
        at: Long = UserscriptFixtures.T0,
    ): UserscriptRecord {
        val result = store.install(installRequest(id = id, source = source, at = at))
        return (result as UserscriptInstallResult.Installed).record
    }

    // ---- install / CRUD ----

    @Test
    fun installStoresParsedMetadataSnapshotAndProjection() = runTest {
        val src = UserscriptFixtures.scriptSource(
            name = "Projection Script",
            version = "2.3.4",
            grants = listOf("GM_setValue", "GM_getValue", "GM_xmlhttpRequest"),
            connects = listOf("api.example.com"),
            requires = listOf("https://cdn.example.com/lib.js"),
            resources = listOf("logo" to "https://cdn.example.com/logo.png"),
            runAt = "document-start",
            noFrames = true,
            updateUrl = UserscriptFixtures.UPDATE_URL,
            downloadUrl = "https://example.com/scripts/test.meta.js",
        )
        val result = store.install(UserscriptInstallRequest("script-1", src, UserscriptFixtures.T0))
        assertThat(result).isInstanceOf(UserscriptInstallResult.Installed::class.java)
        val record = (result as UserscriptInstallResult.Installed).record

        assertThat(record.id).isEqualTo("script-1")
        assertThat(record.name).isEqualTo("Projection Script")
        assertThat(record.namespace).isEqualTo("hyperdm-test")
        assertThat(record.version).isEqualTo("2.3.4")
        assertThat(record.description).isEqualTo("Storage test script")
        assertThat(record.author).isEqualTo("tester")
        assertThat(record.source).isEqualTo(src)
        assertThat(record.runAt).isEqualTo(UserscriptRunAt.DOCUMENT_START)
        assertThat(record.noFrames).isTrue()
        assertThat(record.enabled).isTrue()
        assertThat(record.isPaused).isFalse()
        assertThat(record.installedAtEpochMs).isEqualTo(UserscriptFixtures.T0)
        assertThat(record.updatedAtEpochMs).isEqualTo(UserscriptFixtures.T0)
        assertThat(record.approvedVersion).isEqualTo("2.3.4")
        assertThat(record.approvedAtEpochMs).isEqualTo(UserscriptFixtures.T0)
        assertThat(record.lastUpdateCheckEpochMs).isNull()
        assertThat(record.updateUrl).isEqualTo(UserscriptFixtures.UPDATE_URL)
        assertThat(record.downloadUrl).isEqualTo("https://example.com/scripts/test.meta.js")
        assertThat(record.hasUpdateSource).isTrue()
        assertThat(record.pendingUpdate).isNull()
        assertThat(record.hasPendingUpdate).isFalse()
        assertThat(record.approvedSnapshotCorrupt).isFalse()

        val snapshot = record.approvedSnapshot
        assertThat(snapshot.version).isEqualTo("2.3.4")
        assertThat(snapshot.grants).containsExactly("GM_getValue", "GM_setValue", "GM_xmlhttpRequest")
        assertThat(snapshot.matches).containsExactly("https://example.com/*")
        assertThat(snapshot.connects).containsExactly("api.example.com")
        assertThat(snapshot.requires).hasSize(1)
        assertThat(snapshot.resources).hasSize(1)

        // Normalised permission rows mirror the snapshot, one category per list.
        val rows = store.permissionsFor("script-1")
        assertThat(rows.filter { it.category == "GRANT" }.map { it.value })
            .containsExactly("GM_getValue", "GM_setValue", "GM_xmlhttpRequest").inOrder()
        assertThat(rows.filter { it.category == "GRANT" }.map { it.position }).containsExactly(0, 1, 2).inOrder()
        assertThat(rows.filter { it.category == "MATCH" }.map { it.value }).containsExactly("https://example.com/*")
        assertThat(rows.filter { it.category == "CONNECT" }.map { it.value }).containsExactly("api.example.com")
        assertThat(rows.filter { it.category == "REQUIRE" }).hasSize(1)
        assertThat(rows.filter { it.category == "RESOURCE" }).hasSize(1)
        assertThat(rows.map { it.category }.distinct())
            .containsExactly("CONNECT", "GRANT", "MATCH", "REQUIRE", "RESOURCE")
        assertThat(rows.all { it.scriptId == "script-1" }).isTrue()

        // Reading back through a fresh DAO value reproduces the same record.
        assertThat(store.get("script-1")).isEqualTo(record)
        assertThat(store.count()).isEqualTo(1)
        assertThat(store.list()).containsExactly(record)
        assertThat(dao.replaceScriptCalls).isEqualTo(1)
    }

    @Test
    fun installMalformedSourceReturnsTypedErrorsAndStoresNothing() = runTest {
        val malformed = "this is not a userscript at all"
        val result = store.install(UserscriptInstallRequest("bad", malformed, UserscriptFixtures.T0))
        assertThat(result).isInstanceOf(UserscriptInstallResult.Malformed::class.java)
        assertThat((result as UserscriptInstallResult.Malformed).errors).isNotEmpty()
        assertThat(store.count()).isEqualTo(0)
        assertThat(store.get("bad")).isNull()
        assertThat(store.permissionsFor("bad")).isEmpty()
        assertThat(dao.logRows).isEmpty()
    }

    @Test
    fun installMalformedUnterminatedHeaderStoresNothing() = runTest {
        val unterminated = "// ==UserScript==\n// @name Broken\n// @match https://example.com/*\n"
        val result = store.install(UserscriptInstallRequest("bad", unterminated, UserscriptFixtures.T0))
        assertThat(result).isInstanceOf(UserscriptInstallResult.Malformed::class.java)
        assertThat(store.count()).isEqualTo(0)
    }

    @Test
    fun installRejectsInvalidIds() = runTest {
        assertThat(store.install(installRequest(id = "")))
            .isEqualTo(UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.INVALID_ID))
        assertThat(store.install(installRequest(id = "   ")))
            .isEqualTo(UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.INVALID_ID))
        assertThat(store.install(installRequest(id = "bad\u0001id")))
            .isEqualTo(UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.INVALID_ID))
        assertThat(store.install(installRequest(id = "x".repeat(UserscriptStorageLimits.MAX_SCRIPT_ID_LENGTH + 1))))
            .isEqualTo(UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.ID_TOO_LONG))
        assertThat(store.count()).isEqualTo(0)
    }

    @Test
    fun installRejectsWhenScriptLimitReached() = runTest {
        val src = source()
        for (index in 0 until UserscriptStorageLimits.MAX_INSTALLED_SCRIPTS) {
            val r = store.install(UserscriptInstallRequest("s-$index", src, UserscriptFixtures.T0))
            assertThat(r).isInstanceOf(UserscriptInstallResult.Installed::class.java)
        }
        val overflow = store.install(UserscriptInstallRequest("s-overflow", src, UserscriptFixtures.T0))
        assertThat(overflow).isEqualTo(UserscriptInstallResult.Rejected(UserscriptInstallRejectReason.TOO_MANY_SCRIPTS))

        // Reinstalling an existing id is allowed at the cap.
        val reinstall = store.install(UserscriptInstallRequest("s-0", src, UserscriptFixtures.T0 + 1))
        assertThat(reinstall).isInstanceOf(UserscriptInstallResult.Installed::class.java)
        assertThat(store.count()).isEqualTo(UserscriptStorageLimits.MAX_INSTALLED_SCRIPTS)
    }

    @Test
    fun reinstallKeepsInstalledAtAndDropsPendingUpdate() = runTest {
        val first = installed(at = UserscriptFixtures.T0)
        val wider = source(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue"))
        val pending = store.applyUpdate("script-1", wider, UserscriptFixtures.T0 + 1000)
        assertThat(pending).isInstanceOf(UserscriptUpdateOutcome.PendingApproval::class.java)

        val reinstallSource = source(version = "3.0.0", grants = listOf("GM_setValue"))
        val reinstalled = (store.install(
            UserscriptInstallRequest("script-1", reinstallSource, UserscriptFixtures.T0 + 5000),
        ) as UserscriptInstallResult.Installed).record

        assertThat(reinstalled.installedAtEpochMs).isEqualTo(first.installedAtEpochMs)
        assertThat(reinstalled.updatedAtEpochMs).isEqualTo(UserscriptFixtures.T0 + 5000)
        assertThat(reinstalled.approvedAtEpochMs).isEqualTo(UserscriptFixtures.T0 + 5000)
        assertThat(reinstalled.version).isEqualTo("3.0.0")
        assertThat(reinstalled.source).isEqualTo(reinstallSource)
        assertThat(reinstalled.pendingUpdate).isNull()
        assertThat(reinstalled.lastUpdateCheckEpochMs).isNull()
        assertThat(store.count()).isEqualTo(1)
        assertThat(store.permissionsFor("script-1").filter { it.category == "GRANT" }.map { it.value })
            .containsExactly("GM_setValue")
    }

    @Test
    fun installWithPausedFlagStoresDisabledScript() = runTest {
        val result = store.install(installRequest(enabled = false))
        val record = (result as UserscriptInstallResult.Installed).record
        assertThat(record.enabled).isFalse()
        assertThat(record.isPaused).isTrue()
        assertThat(store.get("script-1")!!.enabled).isFalse()
    }

    @Test
    fun listOrdersByNameCaseInsensitiveThenId() = runTest {
        installed(id = "b", source = UserscriptFixtures.scriptSource(name = "zeta"))
        installed(id = "c", source = UserscriptFixtures.scriptSource(name = "Alpha"))
        installed(id = "a", source = UserscriptFixtures.scriptSource(name = "alpha"))
        assertThat(store.list().map { it.id }).containsExactly("a", "c", "b").inOrder()
    }

    @Test
    fun setEnabledTogglesPausedStateAndReportsUnknownId() = runTest {
        installed()
        val paused = store.setEnabled("script-1", false)
        assertThat(paused).isInstanceOf(UserscriptMutationResult.Updated::class.java)
        assertThat((paused as UserscriptMutationResult.Updated).record.enabled).isFalse()
        assertThat(store.get("script-1")!!.enabled).isFalse()

        val enabled = store.setEnabled("script-1", true)
        assertThat((enabled as UserscriptMutationResult.Updated).record.enabled).isTrue()
        assertThat(store.get("script-1")!!.enabled).isTrue()

        assertThat(store.setEnabled("missing", false)).isEqualTo(UserscriptMutationResult.NotFound)
    }

    @Test
    fun removeDeletesScriptPermissionsAndLogs() = runTest {
        installed(id = "keep")
        installed(id = "drop")
        store.appendLog(UserscriptLogAppendRequest("drop", UserscriptFixtures.T0, UserscriptLogLevel.INFO, "hello"))
        store.appendLog(UserscriptLogAppendRequest("keep", UserscriptFixtures.T0, UserscriptLogLevel.INFO, "kept"))

        assertThat(store.remove("drop")).isTrue()
        assertThat(store.remove("drop")).isFalse()
        assertThat(store.get("drop")).isNull()
        assertThat(store.permissionsFor("drop")).isEmpty()
        assertThat(store.logs("drop")).isEmpty()
        assertThat(store.count()).isEqualTo(1)
        assertThat(store.get("keep")).isNotNull()
        assertThat(store.permissionsFor("keep")).isNotEmpty()
        assertThat(store.logs("keep")).hasSize(1)
    }

    @Test
    fun clearAllWithDataEmptiesScriptsPermissionsAndLogs() = runTest {
        installed(id = "one")
        installed(id = "two")
        store.appendLog(UserscriptLogAppendRequest("one", UserscriptFixtures.T0, UserscriptLogLevel.WARN, "line"))
        store.appendLog(UserscriptLogAppendRequest("two", UserscriptFixtures.T0, UserscriptLogLevel.ERROR, "line"))
        assertThat(dao.permissionRows).isNotEmpty()
        assertThat(dao.countLogs()).isEqualTo(2)

        store.clearAllWithData()

        assertThat(store.count()).isEqualTo(0)
        assertThat(store.list()).isEmpty()
        assertThat(dao.permissionRows).isEmpty()
        assertThat(dao.countLogs()).isEqualTo(0)
        assertThat(store.get("one")).isNull()
        assertThat(store.get("two")).isNull()
    }

    // ---- update flow ----

    @Test
    fun applyUpdateSameAccessAutoApplies() = runTest {
        val record = installed()
        val updated = source(version = "1.0.1", description = "Only metadata changed")
        val at = UserscriptFixtures.T0 + 10_000

        val outcome = store.applyUpdate("script-1", updated, at)

        assertThat(outcome).isInstanceOf(UserscriptUpdateOutcome.Applied::class.java)
        val applied = outcome as UserscriptUpdateOutcome.Applied
        assertThat(applied.access).isEqualTo(ScriptAccessLevel.SAME_ACCESS)
        assertThat(applied.diff.approvalRequired).isFalse()
        assertThat(applied.record.id).isEqualTo(record.id)
        assertThat(applied.record.version).isEqualTo("1.0.1")
        assertThat(applied.record.approvedVersion).isEqualTo("1.0.1")
        assertThat(applied.record.description).isEqualTo("Only metadata changed")
        assertThat(applied.record.source).isEqualTo(updated)
        assertThat(applied.record.updatedAtEpochMs).isEqualTo(at)
        assertThat(applied.record.approvedAtEpochMs).isEqualTo(at)
        assertThat(applied.record.lastUpdateCheckEpochMs).isEqualTo(at)
        assertThat(applied.record.installedAtEpochMs).isEqualTo(record.installedAtEpochMs)
        assertThat(applied.record.pendingUpdate).isNull()
        assertThat(applied.record.approvedSnapshot.version).isEqualTo("1.0.1")

        val stored = store.get("script-1")!!
        assertThat(stored.source).isEqualTo(updated)
        assertThat(stored.approvedSnapshot).isEqualTo(applied.record.approvedSnapshot)
    }

    @Test
    fun applyUpdateReducedAccessAutoAppliesAndDropsRemovedPermissions() = runTest {
        installed(source = source(version = "1.0.0", grants = listOf("GM_setValue", "GM_getValue")))
        val reduced = source(version = "1.1.0", grants = listOf("GM_setValue"))

        val outcome = store.applyUpdate("script-1", reduced, UserscriptFixtures.T0 + 1000)
        val applied = outcome as UserscriptUpdateOutcome.Applied
        assertThat(applied.access).isEqualTo(ScriptAccessLevel.REDUCED_ACCESS)
        assertThat(applied.diff.isReducedAccess).isTrue()
        assertThat(applied.record.approvedSnapshot.grants).containsExactly("GM_setValue")
        assertThat(store.permissionsFor("script-1").filter { it.category == "GRANT" }.map { it.value })
            .containsExactly("GM_setValue")
        assertThat(store.get("script-1")!!.source).isEqualTo(reduced)
    }

    @Test
    fun applyUpdateWiderAccessIsStoredPendingAndNeverApplied() = runTest {
        val record = installed()
        val wider = source(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue"))
        val at = UserscriptFixtures.T0 + 20_000

        val outcome = store.applyUpdate("script-1", wider, at)

        assertThat(outcome).isInstanceOf(UserscriptUpdateOutcome.PendingApproval::class.java)
        val pending = outcome as UserscriptUpdateOutcome.PendingApproval
        assertThat(pending.diff.access).isEqualTo(ScriptAccessLevel.WIDER_ACCESS)
        assertThat(pending.diff.approvalRequired).isTrue()
        assertThat(pending.diff.changes.map { it.reason.name }).contains("GRANT_ADDED")
        assertThat(pending.record.pendingUpdate).isNotNull()

        val storedPending = pending.record.pendingUpdate!!
        assertThat(storedPending.availableVersion).isEqualTo("2.0.0")
        assertThat(storedPending.source).isEqualTo(wider)
        assertThat(storedPending.detectedAtEpochMs).isEqualTo(at)
        assertThat(storedPending.access).isEqualTo(ScriptAccessLevel.WIDER_ACCESS)
        assertThat(storedPending.approvalRequired).isTrue()
        assertThat(storedPending.changes).isEqualTo(pending.diff.changes)

        // The approved baseline is untouched until explicit approval.
        val stored = store.get("script-1")!!
        assertThat(stored.source).isEqualTo(record.source)
        assertThat(stored.version).isEqualTo("1.0.0")
        assertThat(stored.approvedVersion).isEqualTo("1.0.0")
        assertThat(stored.approvedSnapshot).isEqualTo(record.approvedSnapshot)
        assertThat(stored.updatedAtEpochMs).isEqualTo(record.updatedAtEpochMs)
        assertThat(stored.approvedAtEpochMs).isEqualTo(record.approvedAtEpochMs)
        assertThat(stored.lastUpdateCheckEpochMs).isEqualTo(at)
        assertThat(stored.pendingUpdate).isEqualTo(storedPending)
        assertThat(store.permissionsFor("script-1").filter { it.category == "GRANT" }.map { it.value })
            .containsExactly("GM_setValue")
    }

    @Test
    fun approvePendingUpdateAppliesCandidateAndClearsPending() = runTest {
        installed()
        val wider = source(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue"))
        store.applyUpdate("script-1", wider, UserscriptFixtures.T0 + 1000)
        val approvedAt = UserscriptFixtures.T0 + 2000

        val outcome = store.approvePendingUpdate("script-1", approvedAt)

        assertThat(outcome).isInstanceOf(UserscriptApprovalOutcome.Approved::class.java)
        val record = (outcome as UserscriptApprovalOutcome.Approved).record
        assertThat(record.source).isEqualTo(wider)
        assertThat(record.version).isEqualTo("2.0.0")
        assertThat(record.approvedVersion).isEqualTo("2.0.0")
        assertThat(record.approvedAtEpochMs).isEqualTo(approvedAt)
        assertThat(record.updatedAtEpochMs).isEqualTo(approvedAt)
        assertThat(record.lastUpdateCheckEpochMs).isEqualTo(approvedAt)
        assertThat(record.pendingUpdate).isNull()
        assertThat(record.approvedSnapshot.grants).containsExactly("GM_getValue", "GM_setValue")

        val stored = store.get("script-1")!!
        assertThat(stored.source).isEqualTo(wider)
        assertThat(stored.pendingUpdate).isNull()
        assertThat(store.permissionsFor("script-1").filter { it.category == "GRANT" }.map { it.value })
            .containsExactly("GM_getValue", "GM_setValue")
    }

    @Test
    fun approvePendingUpdateWithoutPendingAndUnknownScript() = runTest {
        installed()
        assertThat(store.approvePendingUpdate("script-1", UserscriptFixtures.T0 + 1))
            .isEqualTo(UserscriptApprovalOutcome.NothingPending)
        assertThat(store.approvePendingUpdate("missing", UserscriptFixtures.T0 + 1))
            .isEqualTo(UserscriptApprovalOutcome.NotFound)
    }

    @Test
    fun discardPendingUpdateClearsPendingOnly() = runTest {
        val record = installed()
        val wider = source(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue"))
        store.applyUpdate("script-1", wider, UserscriptFixtures.T0 + 1000)

        val discarded = store.discardPendingUpdate("script-1")
        assertThat(discarded).isInstanceOf(UserscriptMutationResult.Updated::class.java)
        val updated = (discarded as UserscriptMutationResult.Updated).record
        assertThat(updated.pendingUpdate).isNull()
        assertThat(updated.source).isEqualTo(record.source)
        assertThat(updated.version).isEqualTo("1.0.0")
        assertThat(updated.lastUpdateCheckEpochMs).isEqualTo(UserscriptFixtures.T0 + 1000)
        assertThat(store.get("script-1")!!.pendingUpdate).isNull()

        // Nothing pending: idempotent.
        assertThat(store.discardPendingUpdate("script-1"))
            .isEqualTo(UserscriptMutationResult.Updated(store.get("script-1")!!))
        assertThat(store.discardPendingUpdate("missing")).isEqualTo(UserscriptMutationResult.NotFound)
    }

    @Test
    fun applyUpdateMalformedCandidateIsRejectedAndApprovedSourceKept() = runTest {
        val record = installed()
        val at = UserscriptFixtures.T0 + 1000

        val outcome = store.applyUpdate("script-1", "// not a header", at)

        assertThat(outcome).isInstanceOf(UserscriptUpdateOutcome.RejectedMalformed::class.java)
        val rejected = outcome as UserscriptUpdateOutcome.RejectedMalformed
        assertThat(rejected.side).isEqualTo(ScriptManifestSide.UPDATED)
        assertThat(rejected.errors).isNotEmpty()
        val stored = store.get("script-1")!!
        assertThat(stored.source).isEqualTo(record.source)
        assertThat(stored.approvedSnapshot).isEqualTo(record.approvedSnapshot)
        assertThat(stored.pendingUpdate).isNull()
        assertThat(stored.lastUpdateCheckEpochMs).isEqualTo(at)
    }

    @Test
    fun applyUpdateOversizedCandidateIsRejectedBeforeParsing() = runTest {
        val record = installed()
        val at = UserscriptFixtures.T0 + 1000
        // Smallest source that exceeds the script byte limit: header + padding comment.
        val padding = "x".repeat((UserscriptLimits.MAX_SCRIPT_BYTES + 1).toInt())
        val oversized = "// ==UserScript==\n// @name Huge\n// ==/UserScript==\n// $padding"

        val outcome = store.applyUpdate("script-1", oversized, at)

        assertThat(outcome).isInstanceOf(UserscriptUpdateOutcome.RejectedTooLarge::class.java)
        assertThat((outcome as UserscriptUpdateOutcome.RejectedTooLarge).utf8Bytes)
            .isGreaterThan(UserscriptLimits.MAX_SCRIPT_BYTES)
        val stored = store.get("script-1")!!
        assertThat(stored.source).isEqualTo(record.source)
        assertThat(stored.pendingUpdate).isNull()
        assertThat(stored.lastUpdateCheckEpochMs).isEqualTo(at)
    }

    @Test
    fun applyUpdateUnknownScriptReturnsNotFound() = runTest {
        assertThat(store.applyUpdate("missing", source(), UserscriptFixtures.T0))
            .isEqualTo(UserscriptUpdateOutcome.NotFound)
        assertThat(store.recordUpdateCheck("missing", UserscriptFixtures.T0)).isFalse()
    }

    @Test
    fun recordUpdateCheckUpdatesTimestamp() = runTest {
        installed()
        assertThat(store.recordUpdateCheck("script-1", UserscriptFixtures.T0 + 42)).isTrue()
        assertThat(store.get("script-1")!!.lastUpdateCheckEpochMs).isEqualTo(UserscriptFixtures.T0 + 42)
    }

    @Test
    fun corruptStoredSnapshotFailsClosed() = runTest {
        installed()
        // Simulate a corrupt baseline written by an older/corrupt build.
        val entity = dao.scripts["script-1"]!!
        dao.scripts["script-1"] = entity.copy(approvedSnapshotJson = "{not json")
        val record = store.get("script-1")!!
        assertThat(record.approvedSnapshotCorrupt).isTrue()
        assertThat(record.approvedSnapshot.grants).isEmpty()
        assertThat(record.approvedSnapshot.matches).isEmpty()
    }

    // ---- logs ----

    @Test
    fun appendLogStoresEntry() = runTest {
        installed()
        val result = store.appendLog(
            UserscriptLogAppendRequest("script-1", UserscriptFixtures.T0 + 5, UserscriptLogLevel.WARN, "GM_setValue denied"),
        )
        assertThat(result).isInstanceOf(UserscriptLogAppendResult.Stored::class.java)
        val stored = (result as UserscriptLogAppendResult.Stored).entry
        assertThat(stored.id).isGreaterThan(0L)
        assertThat(stored.scriptId).isEqualTo("script-1")
        assertThat(stored.timestampEpochMs).isEqualTo(UserscriptFixtures.T0 + 5)
        assertThat(stored.level).isEqualTo(UserscriptLogLevel.WARN)
        assertThat(stored.message).isEqualTo("GM_setValue denied")
        assertThat(store.logs("script-1")).containsExactly(stored)
    }

    @Test
    fun appendLogRejectsInvalidRequests() = runTest {
        installed()
        assertThat(store.appendLog(UserscriptLogAppendRequest("script-1", 1L, UserscriptLogLevel.INFO, "   ")))
            .isEqualTo(UserscriptLogAppendResult.Rejected(UserscriptLogRejectReason.EMPTY_MESSAGE))
        assertThat(store.appendLog(UserscriptLogAppendRequest("missing", 1L, UserscriptLogLevel.INFO, "x")))
            .isEqualTo(UserscriptLogAppendResult.Rejected(UserscriptLogRejectReason.UNKNOWN_SCRIPT))
        assertThat(store.appendLog(UserscriptLogAppendRequest("", 1L, UserscriptLogLevel.INFO, "x")))
            .isEqualTo(UserscriptLogAppendResult.Rejected(UserscriptLogRejectReason.INVALID_SCRIPT_ID))
        assertThat(store.appendLog(UserscriptLogAppendRequest("bad\u0007", 1L, UserscriptLogLevel.INFO, "x")))
            .isEqualTo(UserscriptLogAppendResult.Rejected(UserscriptLogRejectReason.INVALID_SCRIPT_ID))
        assertThat(dao.countLogs()).isEqualTo(0)
    }

    @Test
    fun appendLogTruncatesLongMessage() = runTest {
        installed()
        val long = "m".repeat(UserscriptStorageLimits.MAX_LOG_MESSAGE_LENGTH + 250)
        val result = store.appendLog(UserscriptLogAppendRequest("script-1", 1L, UserscriptLogLevel.ERROR, long))
        val entry = (result as UserscriptLogAppendResult.Stored).entry
        assertThat(entry.message).hasLength(UserscriptStorageLimits.MAX_LOG_MESSAGE_LENGTH)
        assertThat(store.logs("script-1").single().message).hasLength(UserscriptStorageLimits.MAX_LOG_MESSAGE_LENGTH)
    }

    @Test
    fun appendLogTrimsPerScriptRingKeepingNewest() = runTest {
        installed()
        val total = UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT + 5
        for (index in 0 until total) {
            val result = store.appendLog(
                UserscriptLogAppendRequest("script-1", UserscriptFixtures.T0 + index, UserscriptLogLevel.INFO, "line-$index"),
            )
            assertThat(result).isInstanceOf(UserscriptLogAppendResult.Stored::class.java)
        }
        assertThat(dao.countLogs()).isEqualTo(UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT)
        // logs() is newest-first, so the surviving ring is line-204 down to line-5.
        assertThat(store.logs("script-1").map { it.message })
            .containsExactlyElementsIn((5 until total).map { "line-$it" }.reversed()).inOrder()
        assertThat(dao.deleteCallsWithEmptyIdList).isEqualTo(0)
    }

    @Test
    fun appendLogTrimsGlobalRingAcrossScripts() = runTest {
        val scripts = UserscriptStorageLimits.MAX_LOGS_TOTAL / UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT + 1
        for (index in 0 until scripts) {
            installed(id = "s-$index")
        }
        var seq = 0L
        // Fill every script beyond its per-script cap and the global cap.
        for (round in 0 until UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT * 2) {
            for (index in 0 until scripts) {
                store.appendLog(
                    UserscriptLogAppendRequest("s-$index", UserscriptFixtures.T0 + seq, UserscriptLogLevel.DEBUG, "m-$seq"),
                )
                seq++
            }
        }
        assertThat(dao.countLogs()).isEqualTo(UserscriptStorageLimits.MAX_LOGS_TOTAL)
        assertThat(dao.countLogsFor("s-0")).isAtMost(UserscriptStorageLimits.MAX_LOGS_PER_SCRIPT)
        // The newest global row is still present.
        assertThat(dao.logRows.maxOf { it.id }).isEqualTo(seq)
        assertThat(dao.deleteCallsWithEmptyIdList).isEqualTo(0)
    }

    @Test
    fun logsAreNewestFirstAndLimitClamped() = runTest {
        installed()
        for (index in 0 until 5) {
            store.appendLog(UserscriptLogAppendRequest("script-1", UserscriptFixtures.T0 + index, UserscriptLogLevel.INFO, "l$index"))
        }
        assertThat(store.logs("script-1").map { it.message }).containsExactly("l4", "l3", "l2", "l1", "l0").inOrder()
        assertThat(store.logs("script-1", limit = 2).map { it.message }).containsExactly("l4", "l3").inOrder()
        assertThat(store.logs("script-1", limit = 0)).hasSize(1)
        assertThat(store.logs("script-1", limit = 100_000)).hasSize(5)
        assertThat(store.logs("missing")).isEmpty()
    }

    @Test
    fun clearLogsClearsOnlyThatScript() = runTest {
        installed(id = "one")
        installed(id = "two")
        store.appendLog(UserscriptLogAppendRequest("one", 1L, UserscriptLogLevel.INFO, "a"))
        store.appendLog(UserscriptLogAppendRequest("two", 2L, UserscriptLogLevel.INFO, "b"))
        store.clearLogs("one")
        assertThat(store.logs("one")).isEmpty()
        assertThat(store.logs("two")).hasSize(1)
    }
}
