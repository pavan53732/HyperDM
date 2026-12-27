package com.hyperdm.app.userscripts.runtime

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.core.userscript.UserscriptRunAt
import com.hyperdm.storage.userscript.UserscriptClock
import com.hyperdm.storage.userscript.UserscriptRecord
import com.hyperdm.storage.userscript.UserscriptUpdateCheckOutcome
import com.hyperdm.storage.userscript.UserscriptUpdateDownload
import com.hyperdm.storage.userscript.UserscriptUpdateRunner
import com.hyperdm.storage.userscript.UserscriptUpdateScheduler
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * JVM tests for the app-side userscript update fetcher. No network is touched: every test injects
 * a scripted [UserscriptUpdateTransport] fake, so the real HTTP client is never constructed.
 */
class AppUserscriptUpdateFetcherTest {

    private class RecordingTransport(
        private val responder: suspend (RequestContext, Long) -> HttpClient.ProbeResult,
    ) : UserscriptUpdateTransport {
        val requests = ArrayList<Pair<RequestContext, Long>>()

        override suspend fun get(request: RequestContext, maxBytes: Long): HttpClient.ProbeResult {
            requests += request to maxBytes
            return responder(request, maxBytes)
        }
    }

    private fun probe(
        code: Int = 200,
        bytes: ByteArray? = "// ==UserScript==\n// ==/UserScript==\n".toByteArray(),
        finalUrl: String = "https://updates.example/userscript.js",
    ) = HttpClient.ProbeResult(
        code = code,
        contentType = "text/javascript",
        contentLength = bytes?.size?.toLong(),
        contentDisposition = null,
        finalUrl = finalUrl,
        headers = emptyMap(),
        bytes = bytes,
    )

    private fun record(
        id: String = "script-1",
        updateUrl: String? = "https://updates.example/userscript.js?token=SECRET",
        downloadUrl: String? = null,
        source: String = "// ==UserScript==\n// @name x\n// ==/UserScript==\n",
    ) = UserscriptRecord(
        id = id,
        name = "x",
        namespace = null,
        version = "1.0",
        description = null,
        author = null,
        source = source,
        runAt = UserscriptRunAt.DEFAULT,
        noFrames = false,
        enabled = true,
        installedAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
        lastUpdateCheckEpochMs = null,
        approvedVersion = "1.0",
        approvedAtEpochMs = 0L,
        updateUrl = updateUrl,
        downloadUrl = downloadUrl,
        approvedSnapshot = com.hyperdm.browser.userscript.ScriptPermissionSnapshot(),
    )

    private fun noLogTail(reason: String): Boolean =
        !reason.contains("://") && !reason.contains("example") && !reason.contains("SECRET") &&
            !reason.contains("/") && !reason.contains("token")

    @Test
    fun `prefers updateUrl and sends a bare https request with no credentials or headers`() = runTest {
        val transport = RecordingTransport { _, _ -> probe(bytes = "// ==UserScript==\n// @version 2\n// ==/UserScript==\n".toByteArray()) }
        val fetcher = AppUserscriptUpdateFetcher(transport)
        val script = record(
            updateUrl = "https://updates.example/userscript.js?token=SECRET",
            downloadUrl = "https://mirror.example/userscript.js",
        )

        val result = fetcher.fetch(script)

        assertThat(result).isInstanceOf(UserscriptUpdateDownload.Downloaded::class.java)
        assertThat(transport.requests).hasSize(1)
        val (request, _) = transport.requests.single()
        assertThat(request.url).isEqualTo("https://updates.example/userscript.js?token=SECRET")
        assertThat(request.headers).isEmpty()
        assertThat(request.cookies).isEmpty()
        assertThat(request.referrer).isNull()
        assertThat(request.useProxy).isFalse()
        assertThat(request.tabId).isNull()
        assertThat(request.documentId).isNull()
    }

    @Test
    fun `falls back to downloadUrl and fails without a source`() = runTest {
        val transport = RecordingTransport { _, _ -> probe(bytes = "budget".toByteArray()) }
        val fetcher = AppUserscriptUpdateFetcher(transport)

        val downloaded = fetcher.fetch(
            record(updateUrl = null, downloadUrl = "https://updates.example/script.js"),
        )
        assertThat(downloaded).isEqualTo(UserscriptUpdateDownload.Downloaded("budget"))
        assertThat(transport.requests.single().first.url).isEqualTo("https://updates.example/script.js")

        val none = fetcher.fetch(record(updateUrl = null, downloadUrl = null))
        assertThat(none).isEqualTo(UserscriptUpdateDownload.Failed(AppUserscriptUpdateFetcher.REASON_NO_UPDATE_SOURCE))
        assertThat(transport.requests).hasSize(1)
    }

    @Test
    fun `reads one byte over the bound so an oversized candidate is exposed as truncated`() = runTest {
        val transport = RecordingTransport { _, maxBytes -> probe(bytes = ByteArray(maxBytes.toInt()) { 'a'.code.toByte() }) }
        val fetcher = AppUserscriptUpdateFetcher(transport, maxBytes = 16L)

        val result = fetcher.fetch(record())

        assertThat(transport.requests.single().second).isEqualTo(17L)
        assertThat(result).isInstanceOf(UserscriptUpdateDownload.Downloaded::class.java)
        assertThat((result as UserscriptUpdateDownload.Downloaded).source.length).isEqualTo(17)
    }

    @Test
    fun `runner rejects an oversized download as RejectedTooLarge without applying it`() = runTest {
        val transport = RecordingTransport { _, maxBytes ->
            probe(bytes = ByteArray(maxBytes.toInt()) { 'a'.code.toByte() })
        }
        val fetcher = AppUserscriptUpdateFetcher(transport, maxBytes = 16L)
        val store = FakeUserscriptStore(
            listOf(record(source = "// ==UserScript==\n// ==/UserScript==\n")),
        )
        val clock = UserscriptClock { 1_000_000_000_000L }
        val runner = UserscriptUpdateRunner(
            store = store,
            fetcher = fetcher,
            clock = clock,
            config = UserscriptUpdateRunner.Config(maxBytes = 16L),
        )

        val report = runner.run()

        assertThat(report.outcomes).hasSize(1)
        val outcome = report.outcomes.single()
        assertThat(outcome).isInstanceOf(UserscriptUpdateCheckOutcome.RejectedTooLarge::class.java)
        assertThat((outcome as UserscriptUpdateCheckOutcome.RejectedTooLarge).utf8Bytes).isEqualTo(17L)
        assertThat(store.applyUpdateCalls).isEmpty()
        assertThat(store.updateChecks).containsExactly("script-1" to clock.nowEpochMs())
    }

    @Test
    fun `identical content and http 304 are both NotModified`() = runTest {
        val script = record(source = "same source")
        val identical = AppUserscriptUpdateFetcher(RecordingTransport { _, _ -> probe(bytes = "same source".toByteArray()) })
        assertThat(identical.fetch(script)).isEqualTo(UserscriptUpdateDownload.NotModified)

        var sawRequest = false
        val notModified = AppUserscriptUpdateFetcher(
            RecordingTransport { _, _ ->
                sawRequest = true
                probe(code = 304, bytes = ByteArray(0))
            },
        )
        assertThat(notModified.fetch(script)).isEqualTo(UserscriptUpdateDownload.NotModified)
        assertThat(sawRequest).isTrue()
    }

    @Test
    fun `non 2xx maps to a numeric status token and never logs the url`() = runTest {
        val fetcher = AppUserscriptUpdateFetcher(RecordingTransport { _, _ -> probe(code = 404) })

        val result = fetcher.fetch(record())

        assertThat(result).isEqualTo(UserscriptUpdateDownload.Failed("http_status_404"))
        assertThat(noLogTail((result as UserscriptUpdateDownload.Failed).reason)).isTrue()
    }

    @Test
    fun `only https update targets without credentials or control characters are fetched`() = runTest {
        val transport = RecordingTransport { _, _ -> probe() }
        val fetcher = AppUserscriptUpdateFetcher(transport)
        val rejected = listOf(
            "http://updates.example/script.js" to AppUserscriptUpdateFetcher.REASON_INSECURE_URL,
            "https://user:pass@updates.example/script.js" to AppUserscriptUpdateFetcher.REASON_INVALID_URL,
            "https:///script.js" to AppUserscriptUpdateFetcher.REASON_INVALID_URL,
            "https://updates.example/script.js\nX-Evil: 1" to AppUserscriptUpdateFetcher.REASON_INVALID_URL,
            "not a url" to AppUserscriptUpdateFetcher.REASON_INVALID_URL,
            "javascript:alert(1)" to AppUserscriptUpdateFetcher.REASON_INSECURE_URL,
            "   " to AppUserscriptUpdateFetcher.REASON_INVALID_URL,
        )
        for ((url, expected) in rejected) {
            val result = fetcher.fetch(record(updateUrl = url))
            assertThat(result).isEqualTo(UserscriptUpdateDownload.Failed(expected))
        }
        assertThat(transport.requests).isEmpty()
    }

    @Test
    fun `transport failures become fixed tokens without exception or url text`() = runTest {
        val io = AppUserscriptUpdateFetcher(
            RecordingTransport { _, _ ->
                throw java.io.IOException("failed https://updates.example/script.js?token=SECRET")
            },
        )
        val ioResult = io.fetch(record()) as UserscriptUpdateDownload.Failed
        assertThat(ioResult.reason).isEqualTo(AppUserscriptUpdateFetcher.REASON_NETWORK)
        assertThat(noLogTail(ioResult.reason)).isTrue()

        val unexpected = AppUserscriptUpdateFetcher(
            RecordingTransport { _, _ ->
                throw IllegalStateException("https://updates.example/script.js?token=SECRET")
            },
        )
        val unexpectedResult = unexpected.fetch(record()) as UserscriptUpdateDownload.Failed
        assertThat(unexpectedResult.reason).isEqualTo(AppUserscriptUpdateFetcher.REASON_NETWORK)
        assertThat(noLogTail(unexpectedResult.reason)).isTrue()

        val illegalArgument = AppUserscriptUpdateFetcher(
            RecordingTransport { _, _ ->
                throw IllegalArgumentException("Expected URL scheme 'http' or 'https' but was 'HTTPS'")
            },
        )
        assertThat(illegalArgument.fetch(record()))
            .isEqualTo(UserscriptUpdateDownload.Failed(AppUserscriptUpdateFetcher.REASON_INVALID_URL))
    }

    @Test
    fun `a hanging transport is cut off by the timeout and reported as fetch_timeout`() = runTest {
        val fetcher = AppUserscriptUpdateFetcher(
            RecordingTransport { _, _ ->
                delay(60_000L)
                probe()
            },
            timeoutMs = 50L,
        )

        val result = fetcher.fetch(record())

        assertThat(result).isEqualTo(UserscriptUpdateDownload.Failed(AppUserscriptUpdateFetcher.REASON_TIMEOUT))
    }

    @Test
    fun `empty body is a failed fetch and a failed fetch arms the runner retry backoff`() = runTest {
        val empty = AppUserscriptUpdateFetcher(RecordingTransport { _, _ -> probe(bytes = ByteArray(0)) })
        assertThat(empty.fetch(record()))
            .isEqualTo(UserscriptUpdateDownload.Failed(AppUserscriptUpdateFetcher.REASON_EMPTY_BODY))
        val nullBody = AppUserscriptUpdateFetcher(RecordingTransport { _, _ -> probe(bytes = null) })
        assertThat(nullBody.fetch(record()))
            .isEqualTo(UserscriptUpdateDownload.Failed(AppUserscriptUpdateFetcher.REASON_EMPTY_BODY))

        val failing = AppUserscriptUpdateFetcher(
            RecordingTransport { _, _ -> throw java.io.IOException("offline") },
        )
        val store = FakeUserscriptStore(listOf(record()))
        val now = 1_000_000_000_000L
        val runner = UserscriptUpdateRunner(store, failing, UserscriptClock { now })

        val report = runner.run()

        val outcome = report.outcomes.single() as UserscriptUpdateCheckOutcome.Failed
        assertThat(outcome.reason).isEqualTo(AppUserscriptUpdateFetcher.REASON_NETWORK)
        assertThat(noLogTail(outcome.reason)).isTrue()
        assertThat(store.updateChecks).containsExactly(
            "script-1" to (now - UserscriptUpdateScheduler.DAILY_INTERVAL_MS +
                UserscriptUpdateScheduler.FAILURE_RETRY_BACKOFF_MS),
        )
        assertThat(store.applyUpdateCalls).isEmpty()
    }

    @Test
    fun `schedule constants match the W14-04 daily cadence`() {
        assertThat(UserscriptUpdateSchedule.isConsistent()).isTrue()
        assertThat(UserscriptUpdateSchedule.INTERVAL_HOURS * 60L * 60L * 1000L)
            .isEqualTo(UserscriptUpdateScheduler.DAILY_INTERVAL_MS)
        assertThat(UserscriptUpdateSchedule.FLEX_HOURS).isLessThan(UserscriptUpdateSchedule.INTERVAL_HOURS)
        assertThat(UserscriptUpdateSchedule.UNIQUE_WORK_NAME).isNotEmpty()
    }
}
