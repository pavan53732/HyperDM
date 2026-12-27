package com.hyperdm.storage.userscript

import com.hyperdm.browser.userscript.ScriptAccessLevel
import com.hyperdm.browser.userscript.ScriptManifestSide
import com.hyperdm.browser.userscript.ScriptPermissionDiff
import com.hyperdm.browser.userscript.ScriptPermissionDiffResult
import com.hyperdm.core.userscript.UserscriptLimits
import com.hyperdm.core.userscript.UserscriptParseError

/** Injectable wall clock for the update scheduler/runner (epoch milliseconds). */
fun interface UserscriptClock {
    fun nowEpochMs(): Long
}

/** Production clock used by the app/WorkManager wiring. */
object SystemUserscriptClock : UserscriptClock {
    override fun nowEpochMs(): Long = System.currentTimeMillis()
}

/**
 * Pure, network-free policy for the daily userscript update check (catalog 2.14.4).
 *
 * Cadence and bounds:
 * - [DAILY_INTERVAL_MS]: automatic checks run at most once per 24 h per script. A script that was
 *   never checked anchors its cadence at [UserscriptRecord.updatedAtEpochMs] (install or last
 *   approved change), so a freshly installed script is not due until 24 h later.
 * - `force = true` (manual "Check for updates now") bypasses the interval for every eligible
 *   script.
 * - Ineligible scripts are never due: paused scripts (`enabled == false`), scripts with no
 *   `@updateURL`/`@downloadURL`, and scripts that already hold a pending wider-access update
 *   (the user must approve or discard it first; a forced check never overwrites pending state).
 * - A run is bounded to [MAX_SCRIPTS_PER_RUN] scripts (most overdue first, ties by id); callers
 *   may request a smaller limit but cannot exceed the hard cap.
 * - [FAILURE_RETRY_BACKOFF_MS] is the retry delay after a failed fetch/check; the runner encodes
 *   it as a back-dated check timestamp (`now - DAILY_INTERVAL_MS + FAILURE_RETRY_BACKOFF_MS`) so
 *   the next automatic check becomes due after the backoff instead of a full day.
 * - [MAX_UPDATE_BYTES]: maximum UTF-8 size of a downloaded update source; larger downloads are
 *   rejected before parsing (W14-01's parser separately enforces the same
 *   [UserscriptLimits.MAX_SCRIPT_BYTES] cap).
 */
object UserscriptUpdateScheduler {

    const val DAILY_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

    /** Hard cap of scripts checked in one scheduled run. */
    const val MAX_SCRIPTS_PER_RUN: Int = 25

    /** Retry delay after a failed update check. */
    const val FAILURE_RETRY_BACKOFF_MS: Long = 6L * 60L * 60L * 1000L

    /** Maximum accepted update source size (same bound as script install). */
    const val MAX_UPDATE_BYTES: Long = UserscriptLimits.MAX_SCRIPT_BYTES

    /** True when [script] is eligible for an update check at all (ignoring cadence). */
    fun isEligible(script: UserscriptRecord): Boolean =
        script.enabled && script.hasUpdateSource && script.pendingUpdate == null

    /**
     * True when [script] is due for a check at [nowEpochMs]: eligible, and either [force] is set
     * or at least [DAILY_INTERVAL_MS] elapsed since the last check (or the update baseline, when
     * never checked). Clock skew (`now` before the reference) is never due.
     */
    fun isDue(script: UserscriptRecord, nowEpochMs: Long, force: Boolean = false): Boolean {
        if (!isEligible(script)) return false
        if (force) return true
        val reference = referenceEpochMs(script)
        // Overflow-safe: compare before subtracting so Long.MIN_VALUE/negative clocks cannot wrap.
        if (nowEpochMs < reference) return false
        return nowEpochMs - reference >= DAILY_INTERVAL_MS
    }

    /** Clock-port overload of [isDue]. */
    fun isDue(script: UserscriptRecord, clock: UserscriptClock, force: Boolean = false): Boolean =
        isDue(script, clock.nowEpochMs(), force)

    /**
     * Returns up to [limit] due scripts ordered most-overdue first (reference ascending, then id
     * ascending). [limit] is clamped to `1..MAX_SCRIPTS_PER_RUN`; a non-positive limit returns an
     * empty list.
     */
    fun dueScripts(
        scripts: List<UserscriptRecord>,
        nowEpochMs: Long,
        force: Boolean = false,
        limit: Int = MAX_SCRIPTS_PER_RUN,
    ): List<UserscriptRecord> {
        if (limit <= 0) return emptyList()
        val cap = limit.coerceAtMost(MAX_SCRIPTS_PER_RUN)
        return scripts
            .asSequence()
            .filter { isDue(it, nowEpochMs, force) }
            .sortedWith(compareBy<UserscriptRecord> { referenceEpochMs(it) }.thenBy { it.id })
            .take(cap)
            .toList()
    }

    /** Clock-port overload of [dueScripts]. */
    fun dueScripts(
        scripts: List<UserscriptRecord>,
        clock: UserscriptClock,
        force: Boolean = false,
        limit: Int = MAX_SCRIPTS_PER_RUN,
    ): List<UserscriptRecord> = dueScripts(scripts, clock.nowEpochMs(), force, limit)

    /**
     * Next automatic check time for [script], or null when it is ineligible (paused, no update
     * source, or pending approval).
     */
    fun nextCheckEpochMs(script: UserscriptRecord): Long? {
        if (!isEligible(script)) return null
        val reference = referenceEpochMs(script)
        val next = reference + DAILY_INTERVAL_MS
        return if (next < reference) Long.MAX_VALUE else next
    }

    /** Cadence anchor: last check when known, otherwise the approved-update timestamp. */
    fun referenceEpochMs(script: UserscriptRecord): Long =
        script.lastUpdateCheckEpochMs ?: script.updatedAtEpochMs
}

/**
 * Pure evaluation of a downloaded update against the approved source, built on W14-02's
 * [ScriptPermissionDiff.evaluateUpdate]. Never auto-applies wider access.
 *
 * Decisions:
 * - [Decision.AutoApply] for [ScriptAccessLevel.SAME_ACCESS] and [ScriptAccessLevel.REDUCED_ACCESS].
 * - [Decision.NeedsApproval] for [ScriptAccessLevel.WIDER_ACCESS] (diff.approvalRequired).
 * - [Decision.RejectedMalformed] when either header fails W14-01 parsing.
 * - [Decision.RejectedTooLarge] when the downloaded source exceeds [maxBytes] (checked before
 *   parsing so an oversized candidate never reaches the parser).
 */
object UserscriptUpdateEvaluator {

    sealed interface Decision {
        data class AutoApply(val diff: ScriptPermissionDiff) : Decision
        data class NeedsApproval(val diff: ScriptPermissionDiff) : Decision
        data class RejectedMalformed(
            val side: ScriptManifestSide,
            val errors: List<UserscriptParseError>,
        ) : Decision
        data class RejectedTooLarge(val utf8Bytes: Long, val maxBytes: Long) : Decision
    }

    /** UTF-8 byte length of a source string. */
    fun utf8ByteLength(source: String): Long = source.toByteArray(Charsets.UTF_8).size.toLong()

    fun evaluate(
        approvedSource: String,
        downloadedSource: String,
        maxBytes: Long = UserscriptUpdateScheduler.MAX_UPDATE_BYTES,
    ): Decision {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val size = utf8ByteLength(downloadedSource)
        if (size > maxBytes) return Decision.RejectedTooLarge(size, maxBytes)
        return when (val result = ScriptPermissionDiff.evaluateUpdate(approvedSource, downloadedSource)) {
            is ScriptPermissionDiffResult.Malformed -> Decision.RejectedMalformed(result.side, result.errors)
            is ScriptPermissionDiffResult.Evaluated -> {
                val diff = result.diff
                if (diff.approvalRequired) Decision.NeedsApproval(diff) else Decision.AutoApply(diff)
            }
        }
    }
}

/** Result of fetching the candidate source for one script from its update URL. */
sealed interface UserscriptUpdateDownload {
    /** The candidate source was downloaded (bounded later by the runner/evaluator). */
    data class Downloaded(val source: String) : UserscriptUpdateDownload

    /** The server reported no newer script (e.g. HTTP 304 or identical content). */
    object NotModified : UserscriptUpdateDownload

    /** The fetch failed; [reason] must be a short, log-safe token (no URLs/tokens). */
    data class Failed(val reason: String) : UserscriptUpdateDownload
}

/**
 * Port implemented by the app/network layer: fetches the raw candidate source for [script] from
 * its `@updateURL` (preferred) or `@downloadURL`. The storage layer performs no network I/O.
 */
fun interface UserscriptUpdateFetcher {
    suspend fun fetch(script: UserscriptRecord): UserscriptUpdateDownload
}

/** Outcome for one script processed by [UserscriptUpdateRunner]. */
sealed interface UserscriptUpdateCheckOutcome {
    val scriptId: String

    data class Applied(
        override val scriptId: String,
        val access: ScriptAccessLevel,
    ) : UserscriptUpdateCheckOutcome

    data class PendingApproval(
        override val scriptId: String,
        val access: ScriptAccessLevel,
    ) : UserscriptUpdateCheckOutcome

    data class NotModified(override val scriptId: String) : UserscriptUpdateCheckOutcome

    data class RejectedMalformed(
        override val scriptId: String,
        val side: ScriptManifestSide,
    ) : UserscriptUpdateCheckOutcome

    data class RejectedTooLarge(
        override val scriptId: String,
        val utf8Bytes: Long,
    ) : UserscriptUpdateCheckOutcome

    data class Failed(
        override val scriptId: String,
        val reason: String,
    ) : UserscriptUpdateCheckOutcome
}

/** Report of a scheduled or forced update run. */
data class UserscriptUpdateRunReport(
    val forced: Boolean,
    val ranAtEpochMs: Long,
    val outcomes: List<UserscriptUpdateCheckOutcome>,
) {
    val checkedCount: Int get() = outcomes.size
    val appliedIds: List<String> get() = outcomes.filterIsInstance<UserscriptUpdateCheckOutcome.Applied>().map { it.scriptId }
    val pendingApprovalIds: List<String>
        get() = outcomes.filterIsInstance<UserscriptUpdateCheckOutcome.PendingApproval>().map { it.scriptId }
}

/**
 * Bounded orchestrator for one update check pass: picks due scripts via
 * [UserscriptUpdateScheduler], fetches through [UserscriptUpdateFetcher], evaluates with
 * [UserscriptUpdateEvaluator] and delegates persistence to [UserscriptStore].
 *
 * The app's WorkManager/coroutine worker calls [run] once a day (or on a manual "Check now"
 * action with `force = true`). No Android/WorkManager types are referenced here.
 *
 * Check timestamps:
 * - Applied/PendingApproval: [UserscriptStore.applyUpdate] sets `lastUpdateCheckEpochMs = now`.
 * - NotModified / RejectedMalformed / RejectedTooLarge: `lastUpdateCheckEpochMs = now`
 *   (next automatic check in 24 h).
 * - Failed: `lastUpdateCheckEpochMs = now - DAILY_INTERVAL_MS + FAILURE_RETRY_BACKOFF_MS`, so the
 *   script becomes due again after [UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS].
 */
class UserscriptUpdateRunner(
    private val store: UserscriptStore,
    private val fetcher: UserscriptUpdateFetcher,
    private val clock: UserscriptClock,
    private val config: Config = Config(),
) {
    data class Config(
        val maxBytes: Long = UserscriptUpdateScheduler.MAX_UPDATE_BYTES,
        val maxScriptsPerRun: Int = UserscriptUpdateScheduler.MAX_SCRIPTS_PER_RUN,
    ) {
        init {
            require(maxBytes > 0) { "maxBytes must be positive" }
        }
    }

    suspend fun run(force: Boolean = false): UserscriptUpdateRunReport {
        val now = clock.nowEpochMs()
        val candidates = UserscriptUpdateScheduler.dueScripts(
            scripts = store.list(),
            nowEpochMs = now,
            force = force,
            limit = config.maxScriptsPerRun,
        )
        val outcomes = ArrayList<UserscriptUpdateCheckOutcome>(candidates.size)
        for (script in candidates) {
            outcomes += check(script, now)
        }
        return UserscriptUpdateRunReport(forced = force, ranAtEpochMs = now, outcomes = outcomes.toList())
    }

    private suspend fun check(script: UserscriptRecord, now: Long): UserscriptUpdateCheckOutcome {
        return when (val download = fetcher.fetch(script)) {
            is UserscriptUpdateDownload.Failed -> {
                val backoffPoint = now - UserscriptUpdateScheduler.DAILY_INTERVAL_MS +
                    UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS
                store.recordUpdateCheck(script.id, backoffPoint)
                UserscriptUpdateCheckOutcome.Failed(script.id, download.reason)
            }
            UserscriptUpdateDownload.NotModified -> {
                store.recordUpdateCheck(script.id, now)
                UserscriptUpdateCheckOutcome.NotModified(script.id)
            }
            is UserscriptUpdateDownload.Downloaded -> {
                val size = UserscriptUpdateEvaluator.utf8ByteLength(download.source)
                if (size > config.maxBytes) {
                    store.recordUpdateCheck(script.id, now)
                    return UserscriptUpdateCheckOutcome.RejectedTooLarge(script.id, size)
                }
                when (
                    val decision = UserscriptUpdateEvaluator.evaluate(
                        approvedSource = script.source,
                        downloadedSource = download.source,
                        maxBytes = config.maxBytes,
                    )
                ) {
                    is UserscriptUpdateEvaluator.Decision.AutoApply,
                    is UserscriptUpdateEvaluator.Decision.NeedsApproval,
                    -> when (val result = store.applyUpdate(script.id, download.source, now)) {
                        is UserscriptUpdateOutcome.Applied ->
                            UserscriptUpdateCheckOutcome.Applied(script.id, result.access)
                        is UserscriptUpdateOutcome.PendingApproval ->
                            UserscriptUpdateCheckOutcome.PendingApproval(script.id, result.diff.access)
                        is UserscriptUpdateOutcome.RejectedMalformed ->
                            UserscriptUpdateCheckOutcome.RejectedMalformed(script.id, result.side)
                        is UserscriptUpdateOutcome.RejectedTooLarge ->
                            UserscriptUpdateCheckOutcome.RejectedTooLarge(script.id, result.utf8Bytes)
                        UserscriptUpdateOutcome.NotFound ->
                            UserscriptUpdateCheckOutcome.Failed(script.id, "script_missing")
                    }
                    is UserscriptUpdateEvaluator.Decision.RejectedMalformed -> {
                        store.recordUpdateCheck(script.id, now)
                        UserscriptUpdateCheckOutcome.RejectedMalformed(script.id, decision.side)
                    }
                    is UserscriptUpdateEvaluator.Decision.RejectedTooLarge -> {
                        store.recordUpdateCheck(script.id, now)
                        UserscriptUpdateCheckOutcome.RejectedTooLarge(script.id, decision.utf8Bytes)
                    }
                }
            }
        }
    }
}
