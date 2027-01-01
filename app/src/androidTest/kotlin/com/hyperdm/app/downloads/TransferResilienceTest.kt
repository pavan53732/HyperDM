package com.hyperdm.app.downloads

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hyperdm.app.testing.RangeFixtureServer
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.downloads.transfer.RetryPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Instrumentation gate for transfer resilience: pause/resume, restart recovery, range fallback
 * and cancellation, exercised against a real loopback HTTP server and the real OkHttp transfer
 * stack.
 *
 * The repository and publisher are in-memory fakes and the queue runs on a test-owned scope, so
 * no app singleton, database row or media file leaks between runs. Process restart is modeled at
 * the queue boundary: the queue instance and its scope are discarded while the persisted
 * repository keeps the RUNNING row (exactly the in-memory state a real process death clears); a
 * fresh queue then runs recover() and resumes the same job.
 */
@RunWith(AndroidJUnit4::class)
class TransferResilienceTest {

    private val fixtureBytes = ByteArray(FIXTURE_BYTES) { index -> ((index * 37 + 11) % 251).toByte() }
    private val fixtureSha256 = sha256(fixtureBytes)

    private lateinit var server: RangeFixtureServer
    private lateinit var root: File
    private lateinit var tempDir: File
    private lateinit var outputDir: File
    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        server = RangeFixtureServer(fixtureBytes)
        root = File(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "transfer-resilience-${System.nanoTime()}",
        ).apply { mkdirs() }
        tempDir = File(root, "tmp").apply { mkdirs() }
        outputDir = File(root, "out").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        scopes.clear()
        server.close()
        root.deleteRecursively()
    }

    // ---------- 1. pause mid-transfer, then resume ----------

    /**
     * Pins `RUNNING -> PAUSED -> QUEUED -> RUNNING -> FINALIZING -> COMPLETED`: the pause keeps the
     * bytes already on disk and the resumed request continues from them (validator + Range)
     * instead of restarting.
     */
    @Test
    fun pauseMidTransfer_thenResume_completesWithFixtureHash(): Unit = runBlocking {
        val repo = InMemoryJobRepository()
        val publisher = CopyingPublisher(outputDir)
        val queue = newQueue(repo, publisher, FixedPrefs(TransferPreferencesModel(segments = 1)), newScope())
        val id = "pause-resume"

        server.stallAfter(STALL_BYTES)
        queue.enqueue(job(id))
        awaitTrue("the stalled partial file") { partial(id).length() >= STALL_BYTES }

        val pause = launch(Dispatchers.IO) { queue.pause(id) }
        try {
            withTimeout(WAIT_TIMEOUT_MS) { pause.join() }
        } finally {
            server.releaseStall()
        }

        val paused = checkNotNull(repo.get(id)) { "The job was removed while pausing" }
        assertEquals(DownloadState.PAUSED, paused.state)
        assertTrue("The pause must keep the bytes already written", paused.downloadedBytes > 0L)
        assertEquals("The paused progress must match the partial file", partial(id).length(), paused.downloadedBytes)

        assertTrue("A paused job must be restartable", queue.retry(id))
        val done = awaitState(repo, id, DownloadState.COMPLETED)
        assertEquals(fixtureSha256, sha256(publishedFile(done)))
        assertTrue("The resume must have issued a byte-range request", server.rangedRequests.get() >= 1)
        assertStatePath(
            repo,
            listOf(
                DownloadState.QUEUED,
                DownloadState.RUNNING,
                DownloadState.PAUSED,
                DownloadState.QUEUED,
                DownloadState.RUNNING,
                DownloadState.FINALIZING,
                DownloadState.COMPLETED,
            ),
        )
    }

    // ---------- 2. resume after process restart ----------

    /**
     * Pins the restart recovery contract: a killed process leaves the row RUNNING; a new queue's
     * recover() turns it into PAUSED with progress synced to the partial file, and retry finishes
     * it to COMPLETED with the fixture hash.
     */
    @Test
    fun resumeAfterProcessRestart_completesWithFixtureHash(): Unit = runBlocking {
        val repo = InMemoryJobRepository()
        val publisher = CopyingPublisher(outputDir)
        val firstScope = newScope()
        val firstQueue = newQueue(repo, publisher, FixedPrefs(TransferPreferencesModel(segments = 1)), firstScope)
        val id = "restart-resume"

        server.stallAfter(STALL_BYTES)
        firstQueue.enqueue(job(id))
        awaitTrue("the stalled partial file") { partial(id).length() >= STALL_BYTES }

        // Process death: the queue's in-memory scope dies, the persisted row stays RUNNING.
        val process = checkNotNull(firstScope.coroutineContext[Job]) { "The queue scope must have a job" }
        process.cancel()
        try {
            withTimeout(WAIT_TIMEOUT_MS) { process.join() }
        } finally {
            server.releaseStall()
        }
        assertEquals(
            "An interrupted transfer must stay RUNNING until recovery",
            DownloadState.RUNNING,
            checkNotNull(repo.get(id)).state,
        )

        val secondQueue = newQueue(repo, publisher, FixedPrefs(TransferPreferencesModel(segments = 1)), newScope())
        secondQueue.recover()
        val recovered = checkNotNull(repo.get(id))
        assertEquals(DownloadState.PAUSED, recovered.state)
        assertEquals(partial(id).length(), recovered.downloadedBytes)

        assertTrue(secondQueue.retry(id))
        val done = awaitState(repo, id, DownloadState.COMPLETED)
        assertEquals(fixtureSha256, sha256(publishedFile(done)))
        assertTrue(server.rangedRequests.get() >= 1)
        assertStatePath(
            repo,
            listOf(
                DownloadState.QUEUED,
                DownloadState.RUNNING,
                DownloadState.PAUSED,
                DownloadState.QUEUED,
                DownloadState.RUNNING,
                DownloadState.FINALIZING,
                DownloadState.COMPLETED,
            ),
        )
    }

    // ---------- 3. malformed range response falls back ----------

    /**
     * Pins the segmented `RUNNING -> fallback -> RUNNING -> COMPLETED` path: a `206` whose
     * `Content-Range` cannot be trusted fails the segment, and with no checkpointed progress the
     * queue discards the partial and re-fetches the whole resource as one stream.
     */
    @Test
    fun malformedContentRange_fallsBackToFullStream_andCompletes(): Unit = runBlocking {
        val repo = InMemoryJobRepository()
        val publisher = CopyingPublisher(outputDir)
        val queue = newQueue(repo, publisher, FixedPrefs(TransferPreferencesModel(segments = 4)), newScope())
        val id = "malformed-range"
        server.rangeMode = RangeFixtureServer.RangeMode.MALFORMED_CONTENT_RANGE

        queue.enqueue(job(id))
        val done = awaitState(repo, id, DownloadState.COMPLETED)

        assertEquals(fixtureSha256, sha256(publishedFile(done)))
        assertEquals("Only the first segment may be attempted before the fallback", 1, server.rangedRequests.get())
        assertEquals("The fallback must re-request the whole resource once", 1, server.fullRequests.get())
    }

    // ---------- 4. 416 range rejection falls back ----------

    /** Pins the same fallback when the server rejects the range outright with `416`. */
    @Test
    fun rejectedRange_fallsBackToFullStream_andCompletes(): Unit = runBlocking {
        val repo = InMemoryJobRepository()
        val publisher = CopyingPublisher(outputDir)
        val queue = newQueue(repo, publisher, FixedPrefs(TransferPreferencesModel(segments = 4)), newScope())
        val id = "rejected-range"
        server.rangeMode = RangeFixtureServer.RangeMode.REJECT_RANGE

        queue.enqueue(job(id))
        val done = awaitState(repo, id, DownloadState.COMPLETED)

        assertEquals(fixtureSha256, sha256(publishedFile(done)))
        assertEquals(1, server.rangedRequests.get())
        assertEquals(1, server.fullRequests.get())
    }

    // ---------- 5. cancellation ----------

    /**
     * Pins the cancellation contract of [DownloadQueue.cancel]: the row is removed (the queue never
     * persists [DownloadState.CANCELLED]), nothing is published or completed, and the partial,
     * checkpoint and staging files are deleted.
     */
    @Test
    fun cancelMidTransfer_removesTheJob_andCleansPartialFiles(): Unit = runBlocking {
        val repo = InMemoryJobRepository()
        val publisher = CopyingPublisher(outputDir)
        val queue = newQueue(repo, publisher, FixedPrefs(TransferPreferencesModel(segments = 4)), newScope())
        val id = "cancel-mid-transfer"

        server.stallAfter(STALL_BYTES)
        queue.enqueue(job(id))
        awaitTrue("the first segment to reach the stall") { server.bytesSent.get() >= STALL_BYTES }

        val cancel = launch(Dispatchers.IO) { queue.cancel(id) }
        try {
            withTimeout(WAIT_TIMEOUT_MS) { cancel.join() }
        } finally {
            server.releaseStall()
        }

        assertNull("Cancel must remove the row instead of persisting a terminal state", repo.get(id))
        assertTrue(
            "A cancelled job must never be recorded as completed",
            repo.transitions.none { it == DownloadState.COMPLETED },
        )
        assertEquals("Cancel must not publish output", 0, publisher.publishCount.get())
        val leftovers = tempDir.listFiles().orEmpty().filter { it.name.startsWith(id) }
        assertTrue("Cancel must delete the partial, checkpoint and staging files; left: $leftovers", leftovers.isEmpty())
        assertEquals(0, queue.activeCount.value)
    }

    // ---------- harness ----------

    private fun newScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    private fun newQueue(
        repo: DownloadJobRepository,
        publisher: OutputPublisher,
        prefs: TransferPreferencesProvider,
        scope: CoroutineScope,
    ): DownloadQueue = DownloadQueue(
        repo = repo,
        publisher = publisher,
        transfer = DirectTransfer(HttpClient(blockPrivateAddresses = false)),
        prefs = prefs,
        tempDir = tempDir,
        scope = scope,
        retryPolicy = RetryPolicy(maxAttempts = 3, baseDelayMs = 200L, jitterFraction = 0.0),
    )

    private fun job(id: String): DownloadJob {
        val now = System.currentTimeMillis()
        return DownloadJob(
            id = id,
            url = server.url(),
            hostLabel = "127.0.0.1",
            fileName = "$id.bin",
            state = DownloadState.QUEUED,
            totalBytes = fixtureBytes.size.toLong(),
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            destination = null,
            errorReason = null,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun partial(id: String): File = File(tempDir, "$id.part")

    private fun publishedFile(job: DownloadJob): File {
        val uri = job.publishedUri
        checkNotNull(uri) { "A completed job must have a published URI" }
        return File(java.net.URI(uri))
    }

    private suspend fun awaitTrue(what: String, condition: suspend () -> Boolean) {
        val deadline = System.nanoTime() + WAIT_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            delay(POLL_MS)
        }
        fail("Timed out waiting for $what")
    }

    private suspend fun awaitState(
        repo: InMemoryJobRepository,
        id: String,
        expected: DownloadState,
        timeoutMs: Long = WAIT_TIMEOUT_MS,
    ): DownloadJob {
        val job = withTimeoutOrNull(timeoutMs) {
            var current = repo.get(id)
            while (current?.state != expected) {
                if (current != null && current.state in STOPPED_STATES) {
                    fail("Job $id stopped in ${current.state}: ${current.errorReason}")
                }
                delay(POLL_MS)
                current = repo.get(id)
            }
            current
        }
        return checkNotNull(job) { "Timed out waiting for job $id to reach $expected" }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun sha256(file: File): String = sha256(file.readBytes())

    /** Asserts [expected] appears in order within the persisted transitions, ignoring repeats. */
    private fun assertStatePath(repo: InMemoryJobRepository, expected: List<DownloadState>) {
        val collapsed = ArrayList<DownloadState>()
        repo.transitions.forEach { state -> if (collapsed.lastOrNull() != state) collapsed += state }
        var matched = 0
        collapsed.forEach { state ->
            if (matched < expected.size && state == expected[matched]) matched++
        }
        assertEquals("Expected $expected in order, saw $collapsed", expected.size, matched)
    }

    private class FixedPrefs(private val model: TransferPreferencesModel) : TransferPreferencesProvider {
        override fun current(): TransferPreferencesModel = model
    }

    private class InMemoryJobRepository : DownloadJobRepository {
        private val jobs = ConcurrentHashMap<String, DownloadJob>()
        private val state = MutableStateFlow<List<DownloadJob>>(emptyList())

        /** Every persisted state, in write order, for terminal-state assertions. */
        val transitions = CopyOnWriteArrayList<DownloadState>()

        override suspend fun upsert(job: DownloadJob) {
            jobs[job.id] = job
            transitions += job.state
            state.value = jobs.values.toList()
        }

        override suspend fun get(id: String): DownloadJob? = jobs[id]

        override suspend fun getAll(): List<DownloadJob> = jobs.values.toList()

        override fun observeAll(): Flow<List<DownloadJob>> = state.asStateFlow()

        override suspend fun remove(id: String) {
            jobs.remove(id)
            state.value = jobs.values.toList()
        }
    }

    private class CopyingPublisher(private val outputDir: File) : OutputPublisher {
        val publishCount = AtomicInteger()

        override suspend fun publish(
            tempFile: File,
            job: DownloadJob,
            stage: suspend (String) -> Unit,
        ): String {
            publishCount.incrementAndGet()
            val target = File(outputDir, job.fileName)
            tempFile.copyTo(target, overwrite = true)
            val uri = target.toURI().toString()
            stage(uri)
            return uri
        }

        override suspend fun recover(uri: String, expectedBytes: Long): Boolean {
            val file = runCatching { File(java.net.URI(uri)) }.getOrNull() ?: return false
            return file.isFile && (expectedBytes <= 0L || file.length() == expectedBytes)
        }
    }

    private companion object {
        const val FIXTURE_BYTES = 512 * 1024
        const val STALL_BYTES = 32L * 1024
        const val WAIT_TIMEOUT_MS = 60_000L
        const val POLL_MS = 25L

        val STOPPED_STATES = setOf(DownloadState.FAILED, DownloadState.ACTION_REQUIRED)
    }
}
