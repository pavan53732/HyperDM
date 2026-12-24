package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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

    private fun part(key: String, uri: String) = ManifestPartRequest(key, SegmentRequest(uri))

    private class CountingFetcher(
        private val failKeys: MutableSet<String> = mutableSetOf(),
    ) : SegmentFetcher {
        var calls = 0
        private val callCounts = mutableMapOf<String, Int>()

        override suspend fun fetch(request: SegmentRequest, target: File): SegmentFetchOutcome {
            calls++
            val key = request.uri.substringAfterLast('/').substringBefore('.').let { "v-$it" }
            callCounts[key] = callCounts.getOrDefault(key, 0) + 1
            if (key in failKeys) return SegmentFetchOutcome(false, FailureClass.TRANSIENT)
            target.parentFile?.mkdirs()
            target.writeText(key)
            return SegmentFetchOutcome(true, bytesTransferred = target.length())
        }

        fun attempts(key: String) = callCounts.getOrDefault(key, 0)
    }
}
