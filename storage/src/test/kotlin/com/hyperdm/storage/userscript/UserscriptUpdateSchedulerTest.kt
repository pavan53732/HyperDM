package com.hyperdm.storage.userscript

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.userscript.ScriptAccessLevel
import com.hyperdm.browser.userscript.ScriptManifestSide
import com.hyperdm.core.userscript.UserscriptLimits
import kotlinx.coroutines.test.runTest
import org.junit.Test

class UserscriptUpdateSchedulerTest {

    private val dao = FakeUserscriptDao()
    private val store: UserscriptStore = RoomUserscriptStore(dao)

    private fun source(
        version: String = "1.0.0",
        grants: List<String> = listOf("GM_setValue"),
        updateUrl: String? = UserscriptFixtures.UPDATE_URL,
        name: String = "Test Script",
    ): String = UserscriptFixtures.scriptSource(name = name, version = version, grants = grants, updateUrl = updateUrl)

    private suspend fun installed(
        id: String = "script-1",
        source: String = source(),
        at: Long = UserscriptFixtures.T0,
        enabled: Boolean = true,
    ): UserscriptRecord = (store.install(UserscriptInstallRequest(id, source, at, enabled)) as UserscriptInstallResult.Installed).record

    private class MutableClock(var now: Long) : UserscriptClock {
        override fun nowEpochMs(): Long = now
    }

    // ---- due computation ----

    @Test
    fun freshScriptIsNotDueUntilCadenceElapsed() = runTest {
        val record = installed()
        assertThat(record.lastUpdateCheckEpochMs).isNull()
        val anchor = record.updatedAtEpochMs
        assertThat(UserscriptUpdateScheduler.isDue(record, anchor)).isFalse()
        assertThat(UserscriptUpdateScheduler.isDue(record, anchor + UserscriptFixtures.DAY - 1)).isFalse()
        assertThat(UserscriptUpdateScheduler.isDue(record, anchor + UserscriptFixtures.DAY)).isTrue()
        assertThat(UserscriptUpdateScheduler.isDue(record, anchor + UserscriptFixtures.DAY + 1)).isTrue()
    }

    @Test
    fun lastCheckAnchorsCadence() = runTest {
        installed()
        val checkedAt = UserscriptFixtures.T0 + 5_000
        store.recordUpdateCheck("script-1", checkedAt)
        val record = store.get("script-1")!!
        assertThat(UserscriptUpdateScheduler.isDue(record, checkedAt)).isFalse()
        assertThat(UserscriptUpdateScheduler.isDue(record, checkedAt + UserscriptFixtures.DAY - 1)).isFalse()
        assertThat(UserscriptUpdateScheduler.isDue(record, checkedAt + UserscriptFixtures.DAY)).isTrue()
    }

    @Test
    fun clockSkewBeforeReferenceIsNeverDue() = runTest {
        val record = installed(at = UserscriptFixtures.T0)
        assertThat(UserscriptUpdateScheduler.isDue(record, UserscriptFixtures.T0 - 1)).isFalse()
        assertThat(UserscriptUpdateScheduler.isDue(record, Long.MIN_VALUE)).isFalse()
    }

    @Test
    fun manualForceBypassesIntervalForEligibleScriptsOnly() = runTest {
        val active = installed(id = "active")
        val paused = installed(id = "paused", enabled = false)
        val noSource = installed(id = "nosource", source = source(updateUrl = null, name = "No Source"))
        val downloadOnly = installed(
            id = "download",
            source = UserscriptFixtures.scriptSource(
                name = "Download Only",
                updateUrl = null,
                downloadUrl = "https://example.com/scripts/test.meta.js",
            ),
        )
        installed(id = "pending")
        store.applyUpdate(
            "pending",
            source(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue")),
            UserscriptFixtures.T0 + 10,
        )
        val pending = store.get("pending")!!
        assertThat(pending.pendingUpdate).isNotNull()

        assertThat(downloadOnly.hasUpdateSource).isTrue()
        assertThat(noSource.hasUpdateSource).isFalse()

        assertThat(UserscriptUpdateScheduler.isDue(active, UserscriptFixtures.T0, force = true)).isTrue()
        assertThat(UserscriptUpdateScheduler.isDue(downloadOnly, UserscriptFixtures.T0, force = true)).isTrue()
        assertThat(UserscriptUpdateScheduler.isDue(paused, UserscriptFixtures.T0, force = true)).isFalse()
        assertThat(UserscriptUpdateScheduler.isDue(noSource, UserscriptFixtures.T0, force = true)).isFalse()
        assertThat(UserscriptUpdateScheduler.isDue(pending, UserscriptFixtures.T0, force = true)).isFalse()

        assertThat(UserscriptUpdateScheduler.isEligible(active)).isTrue()
        assertThat(UserscriptUpdateScheduler.isEligible(paused)).isFalse()
        assertThat(UserscriptUpdateScheduler.isEligible(noSource)).isFalse()
        assertThat(UserscriptUpdateScheduler.isEligible(pending)).isFalse()
    }

    @Test
    fun dueScriptsAreOrderedMostOverdueFirstThenById() = runTest {
        val anchor = UserscriptFixtures.T0
        val now = anchor + 4 * UserscriptFixtures.DAY
        installed(id = "a", at = anchor)
        installed(id = "b", at = anchor)
        installed(id = "c", at = anchor + 2 * UserscriptFixtures.DAY)
        // a: last check 3 days ago (most overdue). b: last check 1 day ago. c: never checked,
        // anchor at its update time (2 days ago).
        store.recordUpdateCheck("a", now - 3 * UserscriptFixtures.DAY)
        store.recordUpdateCheck("b", now - UserscriptFixtures.DAY)
        store.recordUpdateCheck("c", now - 2 * UserscriptFixtures.DAY + UserscriptFixtures.DAY)
        store.recordUpdateCheck("c", now - 2 * UserscriptFixtures.DAY)

        val due = UserscriptUpdateScheduler.dueScripts(store.list(), now)
        assertThat(due.map { it.id }).containsExactly("a", "c", "b").inOrder()
        assertThat(UserscriptUpdateScheduler.dueScripts(store.list(), now, limit = 2).map { it.id })
            .containsExactly("a", "c").inOrder()
        assertThat(UserscriptUpdateScheduler.dueScripts(store.list(), now, limit = 0)).isEmpty()
        assertThat(UserscriptUpdateScheduler.dueScripts(store.list(), now, limit = -5)).isEmpty()
    }

    @Test
    fun dueScriptsClampToHardPerRunCap() = runTest {
        val count = UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN + 5
        for (index in 0 until count) {
            installed(id = "s-%02d".format(index))
        }
        val now = UserscriptFixtures.T0 + UserscriptFixtures.DAY
        val all = store.list()
        assertThat(UserscriptUpdateScheduler.dueScripts(all, now, limit = 1000)).hasSize(UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN)
        assertThat(UserscriptUpdateScheduler.dueScripts(all, now)).hasSize(UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN)
        assertThat(UserscriptUpdateScheduler.dueScripts(all, now, limit = 3)).hasSize(3)
    }

    @Test
    fun clockPortOverloadsAgreeWithEpochOverloads() = runTest {
        val record = installed()
        val dueAt = UserscriptFixtures.T0 + UserscriptFixtures.DAY
        assertThat(UserscriptUpdateScheduler.isDue(record, MutableClock(dueAt - 1), force = false)).isFalse()
        assertThat(UserscriptUpdateScheduler.isDue(record, MutableClock(dueAt), force = false)).isTrue()
        assertThat(UserscriptUpdateScheduler.dueScripts(listOf(record), MutableClock(dueAt))).hasSize(1)
        assertThat(UserscriptUpdateScheduler.dueScripts(listOf(record), MutableClock(dueAt), force = true)).hasSize(1)
    }

    @Test
    fun nextCheckTimeAndReference() = runTest {
        val record = installed()
        assertThat(UserscriptUpdateScheduler.referenceEpochMs(record)).isEqualTo(UserscriptFixtures.T0)
        assertThat(UserscriptUpdateScheduler.nextCheckEpochMs(record)).isEqualTo(UserscriptFixtures.T0 + UserscriptFixtures.DAY)

        val checked = record.copy(lastUpdateCheckEpochMs = UserscriptFixtures.T0 + 999)
        assertThat(UserscriptUpdateScheduler.referenceEpochMs(checked)).isEqualTo(UserscriptFixtures.T0 + 999)
        assertThat(UserscriptUpdateScheduler.nextCheckEpochMs(checked))
            .isEqualTo(UserscriptFixtures.T0 + 999 + UserscriptFixtures.DAY)

        assertThat(UserscriptUpdateScheduler.nextCheckEpochMs(record.copy(enabled = false))).isNull()
        assertThat(UserscriptUpdateScheduler.nextCheckEpochMs(record.copy(updateUrl = null, downloadUrl = null))).isNull()
        val pending = record.copy(
            pendingUpdate = PendingUserscriptUpdate(
                availableVersion = "2.0.0",
                source = source(version = "2.0.0"),
                detectedAtEpochMs = UserscriptFixtures.T0 + 1,
                access = ScriptAccessLevel.WIDER_ACCESS,
                changes = emptyList(),
            ),
        )
        assertThat(UserscriptUpdateScheduler.nextCheckEpochMs(pending)).isNull()

        // Overflow-safe: a timestamp near Long.MAX_VALUE clamps instead of wrapping.
        val nearMax = record.copy(lastUpdateCheckEpochMs = Long.MAX_VALUE - 10)
        assertThat(UserscriptUpdateScheduler.nextCheckEpochMs(nearMax)).isEqualTo(Long.MAX_VALUE)
    }

    @Test
    fun schedulerConstants() {
        assertThat(UserscriptUpdateScheduler.DAILY_INTERVAL_MS).isEqualTo(24L * 60L * 60L * 1000L)
        assertThat(UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN).isEqualTo(25)
        assertThat(UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS).isEqualTo(6L * 60L * 60L * 1000L)
        assertThat(UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS)
            .isLessThan(UserscriptUpdateScheduler.DAILY_INTERVAL_MS)
        assertThat(UserscriptUpdateScheduler.MAX_UPDATE_BYTES).isEqualTo(UserscriptLimits.MAX_SCRIPT_BYTES)
        assertThat(UserscriptUpdateScheduler.MAX_UPDATE_BYTES).isEqualTo(5L * 1024 * 1024)
    }

    @Test
    fun dueForUpdateExtensionQueriesStore() = runTest {
        installed(id = "a")
        installed(id = "b")
        val now = UserscriptFixtures.T0 + UserscriptFixtures.DAY
        assertThat(store.dueForUpdate(now, force = false).map { it.id }).containsExactly("a", "b")
        assertThat(store.dueForUpdate(UserscriptFixtures.T0, force = true).map { it.id }).containsExactly("a", "b")
        assertThat(store.dueForUpdate(UserscriptFixtures.T0, force = false)).isEmpty()
    }

    // ---- evaluator ----

    @Test
    fun evaluatorAutoAppliesSameAccess() {
        val decision = UserscriptUpdateEvaluator.evaluate(
            approvedSource = source(version = "1.0.0", name = "Same"),
            downloadedSource = source(version = "1.0.1", name = "Same"),
        )
        assertThat(decision).isInstanceOf(UserscriptUpdateEvaluator.Decision.AutoApply::class.java)
        val diff = (decision as UserscriptUpdateEvaluator.Decision.AutoApply).diff
        assertThat(diff.access).isEqualTo(ScriptAccessLevel.SAME_ACCESS)
        assertThat(diff.approvalRequired).isFalse()
    }

    @Test
    fun evaluatorAutoAppliesReducedAccess() {
        val decision = UserscriptUpdateEvaluator.evaluate(
            approvedSource = source(version = "1.0.0", grants = listOf("GM_setValue", "GM_getValue"), name = "Reduced"),
            downloadedSource = source(version = "1.1.0", grants = listOf("GM_setValue"), name = "Reduced"),
        )
        assertThat(decision).isInstanceOf(UserscriptUpdateEvaluator.Decision.AutoApply::class.java)
        val diff = (decision as UserscriptUpdateEvaluator.Decision.AutoApply).diff
        assertThat(diff.access).isEqualTo(ScriptAccessLevel.REDUCED_ACCESS)
        assertThat(diff.approvalRequired).isFalse()
    }

    @Test
    fun evaluatorRequiresApprovalForWiderAccess() {
        val decision = UserscriptUpdateEvaluator.evaluate(
            approvedSource = source(version = "1.0.0", grants = listOf("GM_setValue"), name = "Wider"),
            downloadedSource = source(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue"), name = "Wider"),
        )
        assertThat(decision).isInstanceOf(UserscriptUpdateEvaluator.Decision.NeedsApproval::class.java)
        val diff = (decision as UserscriptUpdateEvaluator.Decision.NeedsApproval).diff
        assertThat(diff.access).isEqualTo(ScriptAccessLevel.WIDER_ACCESS)
        assertThat(diff.approvalRequired).isTrue()
    }

    @Test
    fun evaluatorRejectsMalformedOnEitherSide() {
        val updatedBad = UserscriptUpdateEvaluator.evaluate(
            approvedSource = source(),
            downloadedSource = "not a userscript",
        )
        assertThat(updatedBad).isInstanceOf(UserscriptUpdateEvaluator.Decision.RejectedMalformed::class.java)
        val updated = updatedBad as UserscriptUpdateEvaluator.Decision.RejectedMalformed
        assertThat(updated.side).isEqualTo(ScriptManifestSide.UPDATED)
        assertThat(updated.errors).isNotEmpty()

        val previousBad = UserscriptUpdateEvaluator.evaluate(
            approvedSource = "garbage",
            downloadedSource = source(),
        )
        assertThat(previousBad).isInstanceOf(UserscriptUpdateEvaluator.Decision.RejectedMalformed::class.java)
        assertThat((previousBad as UserscriptUpdateEvaluator.Decision.RejectedMalformed).side)
            .isEqualTo(ScriptManifestSide.PREVIOUS)
        assertThat(previousBad.errors).isNotEmpty()
    }

    @Test
    fun evaluatorRejectsOversizedCandidateBeforeParsing() {
        val candidate = source(version = "1.0.1", name = "Big")
        val bytes = UserscriptUpdateEvaluator.utf8ByteLength(candidate)
        val decision = UserscriptUpdateEvaluator.evaluate(
            approvedSource = source(),
            downloadedSource = candidate,
            maxBytes = bytes - 1,
        )
        assertThat(decision).isInstanceOf(UserscriptUpdateEvaluator.Decision.RejectedTooLarge::class.java)
        val rejected = decision as UserscriptUpdateEvaluator.Decision.RejectedTooLarge
        assertThat(rejected.utf8Bytes).isEqualTo(bytes)
        assertThat(rejected.maxBytes).isEqualTo(bytes - 1)

        // At exactly the limit it is parsed and evaluated normally.
        assertThat(
            UserscriptUpdateEvaluator.evaluate(source(), candidate, maxBytes = bytes),
        ).isInstanceOf(UserscriptUpdateEvaluator.Decision.AutoApply::class.java)
    }

    @Test
    fun utf8ByteLengthCountsMultiByteCharacters() {
        assertThat(UserscriptUpdateEvaluator.utf8ByteLength("abc")).isEqualTo(3L)
        assertThat(UserscriptUpdateEvaluator.utf8ByteLength("é")).isEqualTo(2L)
        assertThat(UserscriptUpdateEvaluator.utf8ByteLength("日本語")).isEqualTo(9L)
        assertThat(UserscriptUpdateEvaluator.utf8ByteLength("")).isEqualTo(0L)
    }

    // ---- runner ----

    private class FakeFetcher(
        val responses: MutableMap<String, UserscriptUpdateDownload> = mutableMapOf(),
    ) : UserscriptUpdateFetcher {
        val fetched: MutableList<String> = mutableListOf()
        override suspend fun fetch(script: UserscriptRecord): UserscriptUpdateDownload {
            fetched += script.id
            return responses[script.id] ?: UserscriptUpdateDownload.NotModified
        }
    }

    @Test
    fun runnerAppliesSameAccessStoresWiderAsPendingAndAdvancesClock() = runTest {
        installed(id = "same", source = source(version = "1.0.0", name = "Same"))
        installed(id = "wider", source = source(version = "1.0.0", name = "Wider"))
        val now = UserscriptFixtures.T0 + UserscriptFixtures.DAY
        val clock = MutableClock(now)
        val fetcher = FakeFetcher(
            mutableMapOf(
                "same" to UserscriptUpdateDownload.Downloaded(source(version = "1.0.1", name = "Same")),
                "wider" to UserscriptUpdateDownload.Downloaded(
                    source(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue"), name = "Wider"),
                ),
            ),
        )
        val runner = UserscriptUpdateRunner(store, fetcher, clock)

        val report = runner.run()

        assertThat(report.forced).isFalse()
        assertThat(report.ranAtEpochMs).isEqualTo(now)
        assertThat(report.checkedCount).isEqualTo(2)
        assertThat(report.appliedIds).containsExactly("same")
        assertThat(report.pendingApprovalIds).containsExactly("wider")
        assertThat(fetcher.fetched).containsExactly("same", "wider")

        val same = store.get("same")!!
        assertThat(same.version).isEqualTo("1.0.1")
        assertThat(same.source).isEqualTo(source(version = "1.0.1", name = "Same"))
        assertThat(same.lastUpdateCheckEpochMs).isEqualTo(now)
        assertThat(same.pendingUpdate).isNull()

        val wider = store.get("wider")!!
        assertThat(wider.version).isEqualTo("1.0.0")
        assertThat(wider.source).isEqualTo(source(version = "1.0.0", name = "Wider"))
        assertThat(wider.lastUpdateCheckEpochMs).isEqualTo(now)
        assertThat(wider.pendingUpdate).isNotNull()
        assertThat(wider.pendingUpdate!!.availableVersion).isEqualTo("2.0.0")
        assertThat(wider.pendingUpdate!!.approvalRequired).isTrue()

        // Immediately after, nothing is due again automatically.
        val second = runner.run()
        assertThat(second.checkedCount).isEqualTo(0)
        assertThat(second.outcomes).isEmpty()
        assertThat(fetcher.fetched).hasSize(2)

        // A forced manual check re-checks the auto-applied script but never the pending one.
        fetcher.responses["same"] = UserscriptUpdateDownload.NotModified
        val forced = runner.run(force = true)
        assertThat(forced.forced).isTrue()
        assertThat(forced.outcomes).containsExactly(
            UserscriptUpdateCheckOutcome.NotModified("same"),
        )
        assertThat(fetcher.fetched).containsExactly("same", "wider", "same")
    }

    @Test
    fun runnerRecordsFailureWithBackoffAndRetriesLater() = runTest {
        installed(id = "flaky")
        val now = UserscriptFixtures.T0 + UserscriptFixtures.DAY
        val clock = MutableClock(now)
        val fetcher = FakeFetcher(mutableMapOf("flaky" to UserscriptUpdateDownload.Failed("network_unavailable")))
        val runner = UserscriptUpdateRunner(store, fetcher, clock)

        val report = runner.run()

        assertThat(report.outcomes).containsExactly(
            UserscriptUpdateCheckOutcome.Failed("flaky", "network_unavailable"),
        )
        val afterFailure = store.get("flaky")!!
        val backoffPoint = now - UserscriptUpdateScheduler.DAILY_INTERVAL_MS +
            UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS
        assertThat(afterFailure.lastUpdateCheckEpochMs).isEqualTo(backoffPoint)
        assertThat(afterFailure.source).isEqualTo(source())
        assertThat(UserscriptUpdateScheduler.isDue(afterFailure, now)).isFalse()
        assertThat(
            UserscriptUpdateScheduler.isDue(afterFailure, now + UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS - 1),
        ).isFalse()
        assertThat(
            UserscriptUpdateScheduler.isDue(afterFailure, now + UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS),
        ).isTrue()

        // Once the backoff elapsed the runner retries and succeeds.
        clock.now = now + UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS
        fetcher.responses["flaky"] = UserscriptUpdateDownload.NotModified
        val retry = runner.run()
        assertThat(retry.outcomes).containsExactly(UserscriptUpdateCheckOutcome.NotModified("flaky"))
        assertThat(store.get("flaky")!!.lastUpdateCheckEpochMs).isEqualTo(clock.now)
    }

    @Test
    fun runnerRejectsMalformedAndOversizedDownloads() = runTest {
        installed(id = "malformed")
        installed(id = "huge")
        installed(id = "notmodified")
        val now = UserscriptFixtures.T0 + UserscriptFixtures.DAY
        val clock = MutableClock(now)
        val big = UserscriptFixtures.scriptSource(name = "Huge Candidate", version = "9.9.9")
        val fetcher = FakeFetcher(
            mutableMapOf(
                "malformed" to UserscriptUpdateDownload.Downloaded("// ==UserScript==\n// @name Broken\n"),
                "huge" to UserscriptUpdateDownload.Downloaded(big),
            ),
        )
        val runner = UserscriptUpdateRunner(
            store,
            fetcher,
            clock,
            UserscriptUpdateRunner.Config(maxBytes = UserscriptUpdateEvaluator.utf8ByteLength(big) - 1),
        )

        val report = runner.run()

        assertThat(report.outcomes.map { it.scriptId }).containsExactly("malformed", "huge", "notmodified")
        val malformedOutcome = report.outcomes.single { it.scriptId == "malformed" }
        assertThat(malformedOutcome).isInstanceOf(UserscriptUpdateCheckOutcome.RejectedMalformed::class.java)
        assertThat((malformedOutcome as UserscriptUpdateCheckOutcome.RejectedMalformed).side)
            .isEqualTo(ScriptManifestSide.UPDATED)
        val hugeOutcome = report.outcomes.single { it.scriptId == "huge" }
        assertThat(hugeOutcome).isInstanceOf(UserscriptUpdateCheckOutcome.RejectedTooLarge::class.java)
        assertThat((hugeOutcome as UserscriptUpdateCheckOutcome.RejectedTooLarge).utf8Bytes)
            .isEqualTo(UserscriptUpdateEvaluator.utf8ByteLength(big))
        assertThat(report.outcomes.single { it.scriptId == "notmodified" })
            .isEqualTo(UserscriptUpdateCheckOutcome.NotModified("notmodified"))

        for (id in listOf("malformed", "huge", "notmodified")) {
            val stored = store.get(id)!!
            assertThat(stored.version).isEqualTo("1.0.0")
            assertThat(stored.source).isEqualTo(source())
            assertThat(stored.pendingUpdate).isNull()
            assertThat(stored.lastUpdateCheckEpochMs).isEqualTo(now)
        }
    }

    @Test
    fun runnerIsBoundedByConfigAndHardCap() = runTest {
        for (index in 0 until UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN + 2) {
            installed(id = "s-%02d".format(index))
        }
        val now = UserscriptFixtures.T0 + UserscriptFixtures.DAY
        val clock = MutableClock(now)
        val fetcher = FakeFetcher()
        val runner = UserscriptUpdateRunner(
            store,
            fetcher,
            clock,
            UserscriptUpdateRunner.Config(maxScriptsPerRun = 1000),
        )

        val first = runner.run()
        assertThat(first.checkedCount).isEqualTo(UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN)
        assertThat(fetcher.fetched).hasSize(UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN)

        // The remaining scripts are still due and picked up by a second run.
        val second = runner.run()
        assertThat(second.checkedCount).isEqualTo(2)

        // A smaller configured budget is honoured.
        val clock2 = MutableClock(now + 2 * UserscriptFixtures.DAY)
        val fetcher2 = FakeFetcher()
        val bounded = UserscriptUpdateRunner(store, fetcher2, clock2, UserscriptUpdateRunner.Config(maxScriptsPerRun = 4))
        val report = bounded.run()
        assertThat(report.checkedCount).isEqualTo(4)
        assertThat(fetcher2.fetched).hasSize(4)
    }

    @Test
    fun runnerNeverChecksIneligibleScriptsEvenWhenForced() = runTest {
        installed(id = "paused", enabled = false)
        installed(id = "nosource", source = source(updateUrl = null, name = "No Source"))
        installed(id = "pending")
        store.applyUpdate(
            "pending",
            source(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue")),
            UserscriptFixtures.T0 + 1,
        )
        installed(id = "eligible")
        val clock = MutableClock(UserscriptFixtures.T0 + 2)
        val fetcher = FakeFetcher()
        val runner = UserscriptUpdateRunner(store, fetcher, clock)

        val report = runner.run(force = true)

        assertThat(report.outcomes).containsExactly(UserscriptUpdateCheckOutcome.NotModified("eligible"))
        assertThat(fetcher.fetched).containsExactly("eligible")
    }

    @Test
    fun runnerConfigRejectsNonPositiveLimits() {
        try {
            UserscriptUpdateRunner.Config(maxBytes = 0)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertThat(expected).hasMessageThat().contains("maxBytes")
        }
    }
}
