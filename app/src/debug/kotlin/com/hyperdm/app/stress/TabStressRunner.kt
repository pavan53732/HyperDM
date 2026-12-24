package com.hyperdm.app.stress

import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.hyperdm.app.FixtureServer
import com.hyperdm.browser.tabs.TabEvent
import com.hyperdm.browser.tabs.TabLimits
import com.hyperdm.browser.tabs.TabLoadState
import com.hyperdm.browser.tabs.TabManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Debug-only 1,000-tab stress harness.
 *
 * Launch the debug build with:
 * ```
 * adb shell am start -n com.hyperdm.app/.MainActivity \
 *   --ei stress_count 1000 \
 *   --es stress_mode fast \
 *   --ez stress_switch true \
 *   --ei stress_close_during_load 5 \
 *   --ez stress_pressure true \
 *   --ez stress_retry true
 * ```
 *
 * `stress_base` is optional; when omitted the in-app [FixtureServer] loopback base is used.
 * `stress_mode` is one of `fast`, `slow`, `timeout`, `heavy`, `mixed`.
 *
 * Results are machine-readable logcat lines under [TAG]:
 * ```
 * HYPERDM_STRESS start count=1000 mode=fast base=http://127.0.0.1:PORT
 * HYPERDM_STRESS marker=0
 * ...
 * HYPERDM_STRESS failed id=17 reason=Timed_out
 * HYPERDM_STRESS summary accepted=1000 ready=998 distinctMarkers=998 failed=2 closed=0 ...
 * ```
 * An external script verifies one distinct `marker=<id>` per completed page. URLs (and their
 * query strings) are never logged; only ids, markers and short reasons.
 */
object TabStressRunner {

    const val TAG = "HYPERDM_STRESS"

    private const val EXTRA_COUNT = "stress_count"
    private const val EXTRA_BASE = "stress_base"
    private const val EXTRA_MODE = "stress_mode"
    private const val EXTRA_SWITCH = "stress_switch"
    private const val EXTRA_CLOSE = "stress_close_during_load"
    private const val EXTRA_PRESSURE = "stress_pressure"
    private const val EXTRA_RETRY = "stress_retry"
    private const val EXTRA_CRASH = "stress_crash"

    private const val SAMPLE_MS = 500L
    private const val SWITCH_AT_MS = 1_000L
    private const val CLOSE_AT_MS = 2_000L
    private const val PRESSURE_AT_MS = 2_000L

    /** Extra window after a retry so retried tabs can reach a new terminal state. */
    private const val RETRY_WINDOW_MS = 30_000L
    private const val MIN_DEADLINE_MS = 60_000L
    private const val PER_TAB_BUDGET_MS = 2_000L

    private val MARKER = Regex("STRESS-(\\d+)-READY")
    private val UNSAFE = Regex("[^A-Za-z0-9_.-]+")

    /** One stress run per process: an activity recreation must not start a second burst. */
    private val consumed = AtomicBoolean(false)

    /**
     * Entry point used when the caller does not already hold the app-wide TabManager
     * (MainActivity is `@AndroidEntryPoint`, so field injection is the alternative).
     */
    fun maybeRun(activity: ComponentActivity, intent: Intent): Boolean {
        if (!intent.hasExtra(EXTRA_COUNT)) return false
        val manager = EntryPointAccessors.fromApplication(
            activity.applicationContext,
            TabStressEntryPoint::class.java,
        ).tabManager()
        return maybeRun(activity, intent, manager)
    }

    /** Returns true when a stress run was started from [intent]. */
    fun maybeRun(activity: ComponentActivity, intent: Intent, tabManager: TabManager): Boolean {
        val count = intent.getIntExtra(EXTRA_COUNT, 0)
        if (count <= 0) return false
        if (!consumed.compareAndSet(false, true)) {
            Log.w(TAG, "ignored: a stress run already started in this process")
            return false
        }

        val base = intent.getStringExtra(EXTRA_BASE)?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: FixtureServer.start(activity)?.let { FixtureServer.baseUrl() }
        if (base == null) {
            Log.e(TAG, "abort: fixture server unavailable")
            consumed.set(false)
            return false
        }

        val options = Options(
            count = count,
            base = base,
            mode = intent.getStringExtra(EXTRA_MODE) ?: "fast",
            switchDuringLoad = intent.getBooleanExtra(EXTRA_SWITCH, false),
            closeDuringLoad = intent.getIntExtra(EXTRA_CLOSE, 0),
            pressureDuringLoad = intent.getBooleanExtra(EXTRA_PRESSURE, false),
            retryFailed = intent.getBooleanExtra(EXTRA_RETRY, false),
            crashTab = intent.getBooleanExtra(EXTRA_CRASH, false),
        )
        activity.lifecycleScope.launch { run(tabManager, options) }
        return true
    }

    private data class Options(
        val count: Int,
        val base: String,
        val mode: String,
        val switchDuringLoad: Boolean,
        val closeDuringLoad: Int,
        val pressureDuringLoad: Boolean,
        val retryFailed: Boolean,
        val crashTab: Boolean,
    )

    private suspend fun run(tabManager: TabManager, options: Options) {
        val startAt = SystemClock.elapsedRealtime()
        val startPss = pssKb()
        Log.i(TAG, "start count=${options.count} mode=${options.mode} base=${options.base.substringBefore('?')}")

        var limitEvents = 0
        var crashEvents = 0
        // Main.immediate: subscribe before the burst below emits its first limit event.
        val eventScope = CoroutineScope(Dispatchers.Main.immediate)
        eventScope.launch {
            tabManager.events.collect { event ->
                when (event) {
                    is TabEvent.LimitReached -> limitEvents++
                    is TabEvent.TabCrashed -> crashEvents++
                    is TabEvent.TabClosed -> Unit
                }
            }
        }

        val tabToStress = LinkedHashMap<String, Int>()
        val closedIds = HashSet<String>()
        var rejected = 0
        var maxLive = 0
        var maxQueued = 0
        var peakPss = startPss
        var retriedCount = 0
        var stalled = 0
        var switchedId: String? = null
        // All switch latencies share one origin: just before tabManager.select().
        var switchOrigin = 0L
        var switchSelectMs = -1L
        var switchLoadStartMs = -1L
        var switchReadyMs = -1L
        var crashTabId: String? = null
        var crashTabState = "none"
        var crashRetryState = "none"

        try {
            tabManager.closeAll()

            val urls = List(options.count) { index ->
                "${options.base}/stress/$index?mode=${modeFor(options.mode, index)}"
            }

            // One burst. Repeat URLs are distinct tabs; the manager accepts up to its own cap.
            val first = tabManager.openTabs(urls)
            first.acceptedIds.forEachIndexed { index, tabId -> tabToStress[tabId] = index }
            rejected = first.rejected

            // A tab opened by another screen while we were clearing (the debug browser auto-opens
            // the test page when empty) would take a slot; close anything that is not ours.
            val burstIds = tabToStress.keys.toSet()
            tabManager.entries.value
                .filter { it.tabId !in burstIds }
                .forEach { tabManager.close(it.tabId) }

            // Retry the requests the cap rejected now that the stray tab is gone.
            if (rejected > 0) {
                val offset = tabToStress.size
                val second = tabManager.openTabs(urls.drop(offset))
                second.acceptedIds.forEachIndexed { index, tabId ->
                    tabToStress[tabId] = offset + index
                }
                rejected = second.rejected
            }

            // about:crashcontent kills this tab's content process, exercising crash recovery.
            if (options.crashTab) crashTabId = tabManager.openTab("about:crashcontent")

            val tracked: Set<String> = tabToStress.keys.toSet()
            val protectedIds: Set<String> = tracked + listOfNotNull(crashTabId)
            val deadline = startAt + maxOf(MIN_DEADLINE_MS, options.count.toLong() * PER_TAB_BUDGET_MS)
            val span = deadline - startAt
            var switched = false
            var closeTriggered = false
            var pressured = false
            var retried = false
            var retryDeadline = 0L

            while (true) {
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - startAt
                val entries = tabManager.entries.value

                // Restored ordinary tabs can appear asynchronously after the initial closeAll;
                // keep the run to exactly the tabs this harness opened.
                entries.filter { it.tabId !in protectedIds }.forEach { tabManager.close(it.tabId) }

                maxLive = maxOf(maxLive, entries.count { it.live })
                maxQueued = maxOf(maxQueued, entries.count { it.state == TabLoadState.QUEUED })
                peakPss = maxOf(peakPss, pssKb())

                if (options.switchDuringLoad && !switched && elapsed >= SWITCH_AT_MS) {
                    switched = true
                    entries.filter { it.tabId in tracked && it.tabId !in closedIds }
                        .randomOrNull()
                        ?.let { tab ->
                            val selectStart = SystemClock.elapsedRealtime()
                            tabManager.select(tab.tabId)
                            switchSelectMs = SystemClock.elapsedRealtime() - selectStart
                            switchOrigin = selectStart
                            switchedId = tab.tabId
                        }
                }
                switchedId?.let { id ->
                    // Fresh read: select() publishes synchronously and the load may start after it.
                    val entry = tabManager.entries.value.firstOrNull { it.tabId == id }
                    if (switchLoadStartMs < 0 && entry != null &&
                        (entry.state == TabLoadState.LOADING || entry.ready)
                    ) {
                        switchLoadStartMs = SystemClock.elapsedRealtime() - switchOrigin
                    }
                    if (switchReadyMs < 0 && entry?.ready == true) {
                        switchReadyMs = SystemClock.elapsedRealtime() - switchOrigin
                    }
                }
                if (options.closeDuringLoad > 0 && !closeTriggered && elapsed >= CLOSE_AT_MS) {
                    closeTriggered = true
                    entries.asSequence()
                        .filter { it.tabId in tracked && it.tabId !in closedIds }
                        .filter { it.state == TabLoadState.LOADING || it.state == TabLoadState.QUEUED }
                        .take(options.closeDuringLoad)
                        .map { it.tabId }
                        .toList()
                        .forEach { tabId ->
                            tabManager.close(tabId)
                            closedIds += tabId
                        }
                }
                if (options.pressureDuringLoad && !pressured && elapsed >= PRESSURE_AT_MS) {
                    pressured = true
                    tabManager.suspendInactive()
                }

                val active = tracked - closedIds
                val readyNow = entries.count { it.tabId in active && it.ready }
                val failedNow = entries.count { it.tabId in active && it.state == TabLoadState.FAILED }
                stalled = entries.count {
                    it.tabId in active && it.state == TabLoadState.SUSPENDED && !it.ready
                }
                val terminal = readyNow + failedNow + stalled

                val retryDue = options.retryFailed && !retried &&
                    (terminal >= active.size || elapsed >= span * 3 / 4)
                if (retryDue) {
                    retried = true
                    val failedIds = entries
                        .filter { it.tabId in active && it.state == TabLoadState.FAILED }
                        .map { it.tabId }
                    retriedCount = failedIds.size
                    failedIds.forEach { tabManager.retry(it) }
                    retryDeadline = now + RETRY_WINDOW_MS
                }

                // After a retry, give the retried tabs one more window instead of breaking.
                val retryPending = retried && now < retryDeadline && failedNow > 0
                if (!retryDue && !retryPending && terminal >= active.size) break
                if (now >= deadline) break
                delay(SAMPLE_MS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "error ${e.javaClass.simpleName}: ${reason(e.message)}")
        } finally {
            eventScope.cancel()
        }

        val entries = tabManager.entries.value
        val tracked = tabToStress.keys.toSet()
        val byId = entries.associateBy { it.tabId }

        // Every tracked tab lands in exactly one bucket. "ready" is marker-based: a page that
        // reports page stop without its STRESS-<id>-READY title (for example an error page) is
        // unmarked, not a successful load.
        var readyMarked = 0
        var unmarked = 0
        var failed = 0
        var closed = 0
        var activeAtEnd = 0
        val markerIds = ArrayList<Int>()
        tracked.forEach { id ->
            if (id in closedIds) {
                closed++
                return@forEach
            }
            val entry = byId[id]
            if (entry == null) {
                // The record disappeared without an explicit close (for example a manager reset).
                closed++
                return@forEach
            }
            if (entry.ready) {
                val marker = MARKER.find(entry.title)?.groupValues?.get(1)?.toIntOrNull()
                if (marker != null) {
                    readyMarked++
                    markerIds += marker
                    Log.i(TAG, "marker=$marker")
                } else {
                    unmarked++
                    Log.i(TAG, "marker=none tab=${entry.tabId}")
                }
            } else if (entry.state == TabLoadState.FAILED) {
                failed++
                Log.i(TAG, "failed id=${tabToStress[entry.tabId] ?: -1} reason=${reason(entry.lastError)}")
            } else {
                activeAtEnd++
            }
        }

        crashTabId?.let { id ->
            crashTabState = tabManager.entries.value.find { it.tabId == id }?.state?.name ?: "gone"
            if (crashEvents > 0) {
                tabManager.retry(id)
                delay(3_000)
                crashRetryState = tabManager.entries.value.find { it.tabId == id }?.state?.name ?: "gone"
            }
        }

        // TabManager keeps renderers per tab and has no separate pool, so pooled sessions
        // cannot be observed from here. AppModule constructs it with the default TabLimits.
        val liveCap = TabLimits().maxLiveSessions
        Log.i(
            TAG,
            "summary accepted=${tracked.size} ready=$readyMarked " +
                "distinctMarkers=${markerIds.distinct().size} unmarked=$unmarked " +
                "failed=$failed closed=$closed activeAtEnd=$activeAtEnd " +
                "maxLive=$maxLive maxQueued=$maxQueued liveCap=$liveCap " +
                "maxLiveOverCap=${maxOf(0, maxLive - liveCap)} pooled=not-observable " +
                "peakPssKb=$peakPss startPssKb=$startPss " +
                "elapsedMs=${SystemClock.elapsedRealtime() - startAt} limitEvents=$limitEvents " +
                "rejected=$rejected crashEvents=$crashEvents retried=$retriedCount stalled=$stalled " +
                "switchSelectMs=$switchSelectMs switchLoadStartMs=$switchLoadStartMs " +
                "switchReadyMs=$switchReadyMs crashTab=$crashTabState crashRetry=$crashRetryState",
        )
    }

    /** `mixed` interleaves the modes deterministically so a run covers stalls and heavy pages. */
    private fun modeFor(mode: String, index: Int): String = when (mode) {
        "mixed" -> when {
            index % 20 == 0 -> "timeout"
            index % 7 == 0 -> "heavy"
            index % 5 == 0 -> "slow"
            else -> "fast"
        }
        "fast", "slow", "timeout", "heavy" -> mode
        else -> "fast"
    }

    /** Process PSS in KB, or 0 when the platform cannot report it. */
    private fun pssKb(): Long = runCatching { Debug.getPss() }.getOrDefault(0L)

    /** Keeps reasons short and free of anything URL-shaped. */
    private fun reason(message: String?): String =
        (message ?: "unknown").replace(UNSAFE, "_").take(48)
}

/** Lets the debug harness obtain the app-wide TabManager without touching MainActivity. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface TabStressEntryPoint {
    fun tabManager(): TabManager
}
