package com.hyperdm.browser.manage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Ordered, process-wide scope for mirroring in-memory state to a [SiteControlPersistence] or
 * [HistoryPersistence] adapter.
 *
 * Those ports are synchronous, so writing on the caller's thread would block Main whenever a
 * control toggle or a committed visit is recorded from the UI. Writes are instead queued on a
 * single IO worker: the caller returns immediately, and the single parallelism keeps mutations in
 * the order they were requested, so a later upsert can never overtake an earlier one.
 *
 * A [SupervisorJob] keeps one failed write from cancelling the rest. Failures are swallowed
 * deliberately: the in-memory state is already authoritative for the session, and a persistence
 * error must not crash the browser.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal object PersistenceWrites {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun submit(block: () -> Unit) {
        if (!isAndroidMainThread()) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Best-effort mirror; the in-memory state stays authoritative.
            }
            return
        }
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Best-effort mirror; the in-memory state stays authoritative.
            }
        }
    }

    private fun isAndroidMainThread(): Boolean = runCatching {
        android.os.Looper.getMainLooper()?.isCurrentThread == true
    }.getOrDefault(false)
}
