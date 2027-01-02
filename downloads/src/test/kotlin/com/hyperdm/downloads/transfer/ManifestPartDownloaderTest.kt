package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class ManifestPartDownloaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `completed parts survive a new downloader and are not fetched again`() = runTest {
        val root = tmp.newFolder("parts")
        val fetcher = CountingFetcher()
        val requests = listOf(part("v-0", "https://cdn.example/0.ts"), part("v-1", "https://cdn.example/1.ts"))
        val first = ManifestPartDownloader(fetcher, RetryPolicy(maxAttempts = 1))
        val store = ManifestPartStore(root, "plan-a")

        val result = first.download(requests, store) { _, _ -> }
        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(fetcher.calls).isEqualTo(2)

        val resumed = ManifestPartDownloader(fetcher, RetryPolicy(maxAttempts = 1))
        resumed.download(requests, ManifestPartStore(root, "plan-a")) { _, _ -> }
        assertThat(fetcher.calls).isEqualTo(2)
        assertThat(store.completedKeys()).containsExactly("v-0", "v-1")
    }

    @Test
    fun `failed part leaves earlier durable parts and reports retryable failure`() = runTest {
        val store = ManifestPartStore(tmp.newFolder("parts"), "plan-a")
        val fetcher = CountingFetcher(failKeys = mutableSetOf("v-1"))
        val requests = listOf(part("v-0", "https://cdn.example/0.ts"), part("v-1", "https://cdn.example/1.ts"))
        val downloader = ManifestPartDownloader(
            fetcher,
            RetryPolicy(maxAttempts = 2, baseDelayMs = 1, jitterFraction = 0.0),
        )

        val result = downloader.download(requests, store) { _, _ -> }
        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        assertThat((result as TransferResult.Failed).retryable).isTrue()
        assertThat(fetcher.attempts("v-1")).isEqualTo(2)
        assertThat(store.completedKeys()).containsExactly("v-0")
        assertThat(store.missingKeys(requests)).containsExactly("v-1")
    }

    @Test
    fun `changed plan discards only its own staging directory`() = runTest {
        val root = tmp.newFolder("parts")
        val unrelated = File(root.parentFile, "unrelated.keep").apply { writeText("keep") }
        ManifestPartStore(root, "new-plan")
        assertThat(root.listFiles().orEmpty().filter { it.extension == "bin" }).isEmpty()
        assertThat(unrelated.exists()).isTrue()
        ManifestPartStore(root, "new-plan").cleanup()
        assertThat(root.exists()).isFalse()
        assertThat(unrelated.exists()).isTrue()
    }

    @Test
    fun `parallel download respects globalSemaphore cap and completes all parts`() = runTest {
        val root = tmp.newFolder("parts")
        val store = ManifestPartStore(root, "plan-cap")
        val inFlight = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)
        val fetcher = SegmentFetcher { request, target ->
            val current = inFlight.incrementAndGet()
            maxObserved.updateAndGet { prev -> maxOf(prev, current) }
            delay(10)
            target.parentFile?.mkdirs()
            val key = request.uri.substringAfterLast('/').substringBefore('.')
            target.writeText("part-$key")
            inFlight.decrementAndGet()
            SegmentFetchOutcome(true, bytesTransferred = target.length())
        }
        val requests = (0 until 6).map { idx -> part("v-$idx", "https://cdn.example/$idx.ts") }
        val downloader = ManifestPartDownloader(
            fetcher = fetcher,
            retryPolicy = RetryPolicy(maxAttempts = 1),
            maxConcurrency = 8,
            globalSemaphore = Semaphore(2),
        )

        val result = downloader.download(requests, store) { _, _ -> }
        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(maxObserved.get()).isAtMost(2)
        assertThat(store.completedKeys()).hasSize(6)
        assertThat(store.bytesComplete()).isGreaterThan(0L)
    }

    @Test
    fun `part failure cancels blocked sibling and does not mark it complete`() = runTest {
        val root = tmp.newFolder("parts")
        val store = ManifestPartStore(root, "plan-cancel")
        val slowCancelled = CompletableDeferred<Boolean>()
        val fetcher = SegmentFetcher { request, target ->
            if (request.uri.endsWith("0.ts")) {
                try {
                    CompletableDeferred<Unit>().await()
                } finally {
                    slowCancelled.complete(true)
                }
            }
            SegmentFetchOutcome(false, FailureClass.PERMANENT)
        }
        val requests = listOf(part("v-0", "https://cdn.example/0.ts"), part("v-1", "https://cdn.example/1.ts"))
        val downloader = ManifestPartDownloader(fetcher, RetryPolicy(maxAttempts = 1))

        val result = downloader.download(requests, store) { _, _ -> }
        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        assertThat(slowCancelled.await()).isTrue()
        assertThat(store.completedKeys()).isEmpty()
    }

    @Test
    fun `store cache and flush persist more than eight parts across reopen`() = runTest {
        val root = tmp.newFolder("parts")
        val store = ManifestPartStore(root, "plan-batch")
        val fetcher = CountingFetcher()
        val requests = (0 until 10).map { idx -> part("v-$idx", "https://cdn.example/$idx.ts") }
        val downloader = ManifestPartDownloader(fetcher, RetryPolicy(maxAttempts = 1))

        val result = downloader.download(requests, store) { _, _ -> }
        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        val expectedBytes = store.bytesComplete()

        val reopened = ManifestPartStore(root, "plan-batch")
        assertThat(reopened.completedKeys()).hasSize(10)
        assertThat(reopened.bytesComplete()).isEqualTo(expectedBytes)
    }

    private fun part(key: String, uri: String) = ManifestPartRequest(key, SegmentRequest(uri))

    private class CountingFetcher(
        private val failKeys: MutableSet<String> = mutableSetOf(),
    ) : SegmentFetcher {
        private val totalCalls = AtomicInteger(0)
        val calls: Int get() = totalCalls.get()
        private val callCounts = ConcurrentHashMap<String, AtomicInteger>()

        override suspend fun fetch(request: SegmentRequest, target: File): SegmentFetchOutcome {
            totalCalls.incrementAndGet()
            val key = request.uri.substringAfterLast('/').substringBefore('.').let { "v-$it" }
            callCounts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
            if (key in failKeys) return SegmentFetchOutcome(false, FailureClass.TRANSIENT)
            target.parentFile?.mkdirs()
            target.writeText(key)
            return SegmentFetchOutcome(true, bytesTransferred = target.length())
        }

        fun attempts(key: String) = callCounts[key]?.get() ?: 0
    }
}
