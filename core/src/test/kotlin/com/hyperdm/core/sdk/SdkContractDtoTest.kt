package com.hyperdm.core.sdk

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

class SdkContractDtoTest {

    private val secretUrl = "https://cdn.example.com/private/video.mp4?token=SUPERSECRET&sig=TOPSECRET"

    @Test
    fun `download request toString redacts the url and its query`() {
        val request = SdkDownloadRequest(
            url = secretUrl,
            fileName = "clip.mp4",
            destination = SdkDestination.SubFolder("Movies"),
            options = SdkTransferOptions(wifiOnly = true),
            clientRequestId = "req-1",
        )
        val text = request.toString()
        assertThat(text).doesNotContain("SUPERSECRET")
        assertThat(text).doesNotContain("TOPSECRET")
        assertThat(text).doesNotContain("token")
        assertThat(text).doesNotContain("private")
        assertThat(text).doesNotContain("/video.mp4")
        assertThat(text).contains("cdn.example.com")
        assertThat(text).contains("clip.mp4")
        assertThat(text).contains("Movies")
        assertThat(text).contains("req-1")
    }

    @Test
    fun `download request toString survives blank and malformed urls`() {
        assertThat(SdkDownloadRequest(url = "").toString()).contains("unknown/…")
        val malformed = SdkDownloadRequest(url = "example.com/private?token=SUPERSECRET")
        val text = malformed.toString()
        assertThat(text).doesNotContain("SUPERSECRET")
        assertThat(text).doesNotContain("private")
    }

    @Test
    fun `download status toString redacts a raw url accidentally passed as host label`() {
        val safe = SdkDownloadStatus(
            downloadId = "dl-1",
            state = SdkDownloadState.RUNNING,
            downloadedBytes = 50L,
            totalBytes = 100L,
            fileName = "clip.mp4",
            hostLabel = "cdn.example.com",
        )
        assertThat(safe.toString()).contains("hostLabel=cdn.example.com")
        assertThat(safe.toString()).contains("downloadId=dl-1")

        val canonical = safe.copy(hostLabel = "cdn.example.com/…")
        assertThat(canonical.toString()).contains("hostLabel=cdn.example.com/…")

        val leaked = safe.copy(hostLabel = secretUrl)
        val leakedText = leaked.toString()
        assertThat(leakedText).doesNotContain("SUPERSECRET")
        assertThat(leakedText).doesNotContain("private")
        assertThat(leakedText).contains("cdn.example.com/…")

        val fragment = safe.copy(hostLabel = "cdn.example.com/private?token=SUPERSECRET")
        assertThat(fragment.toString()).doesNotContain("SUPERSECRET")
        assertThat(fragment.toString()).contains("unknown/…")
    }

    @Test
    fun `progress update carries no url and computes fraction`() {
        val update = SdkProgressUpdate(
            downloadId = "dl-1",
            state = SdkDownloadState.RUNNING,
            downloadedBytes = 25L,
            totalBytes = 100L,
            resultCode = SdkResultCode.OK,
            updatedAtMillis = 1234L,
        )
        assertThat(update.fraction).isEqualTo(0.25f)
        assertThat(update.toString()).doesNotContain("://")
        assertThat(update.toString()).contains("downloadId=dl-1")
        assertThat(update.toString()).doesNotContain("token")
        assertThat(update.copy(totalBytes = null).fraction).isNull()
        assertThat(update.copy(totalBytes = 0L).fraction).isNull()
        assertThat(update.copy(downloadedBytes = 150L).fraction).isEqualTo(1.0f)
    }

    @Test
    fun `status fraction handles unknown zero and overshoot totals`() {
        val status = SdkDownloadStatus(
            downloadId = "dl-1",
            state = SdkDownloadState.RUNNING,
            downloadedBytes = 50L,
            totalBytes = 100L,
            hostLabel = "cdn.example.com",
        )
        assertThat(status.fraction).isEqualTo(0.5f)
        assertThat(status.copy(totalBytes = null).fraction).isNull()
        assertThat(status.copy(totalBytes = 0L).fraction).isNull()
        assertThat(status.copy(downloadedBytes = 200L).fraction).isEqualTo(1.0f)
        assertThat(status.copy(downloadedBytes = 0L).fraction).isEqualTo(0.0f)
    }

    @Test
    fun `negative byte counters are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            SdkDownloadStatus(
                downloadId = "dl-1",
                state = SdkDownloadState.RUNNING,
                downloadedBytes = -1L,
                hostLabel = "cdn.example.com",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SdkDownloadStatus(
                downloadId = "dl-1",
                state = SdkDownloadState.RUNNING,
                downloadedBytes = 0L,
                totalBytes = -1L,
                hostLabel = "cdn.example.com",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SdkProgressUpdate(
                downloadId = "dl-1",
                state = SdkDownloadState.RUNNING,
                downloadedBytes = -1L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SdkProgressUpdate(
                downloadId = "dl-1",
                state = SdkDownloadState.RUNNING,
                downloadedBytes = 0L,
                totalBytes = -1L,
            )
        }
    }

    @Test
    fun `download state terminal and active flags`() {
        assertThat(SdkDownloadState.entries.filter { it.isTerminal })
            .containsExactly(
                SdkDownloadState.COMPLETED,
                SdkDownloadState.FAILED,
                SdkDownloadState.CANCELLED,
            )
        assertThat(SdkDownloadState.entries.filter { it.isActive })
            .containsExactly(SdkDownloadState.QUEUED, SdkDownloadState.RUNNING)
        assertThat(SdkDownloadState.PAUSED.isTerminal).isFalse()
        assertThat(SdkDownloadState.PAUSED.isActive).isFalse()
    }

    @Test
    fun `response envelope enforces matching codes`() {
        val status = SdkDownloadStatus(
            downloadId = "dl-1",
            state = SdkDownloadState.QUEUED,
            downloadedBytes = 0L,
            hostLabel = "cdn.example.com",
        )
        val ok: SdkResponse<SdkDownloadStatus> = SdkResponse.Success(status)
        assertThat(ok.code).isEqualTo(SdkResultCode.OK)
        assertThat(ok.isSuccess).isTrue()
        val accepted: SdkResponse<SdkDownloadStatus> = SdkResponse.Success(status, SdkResultCode.ACCEPTED)
        assertThat(accepted.code).isEqualTo(SdkResultCode.ACCEPTED)
        assertThat(accepted.isSuccess).isTrue()

        val failure: SdkResponse<SdkDownloadStatus> = SdkResponse.Failure(SdkResultCode.NOT_FOUND)
        assertThat(failure.isSuccess).isFalse()
        assertThat(failure.code).isEqualTo(SdkResultCode.NOT_FOUND)
        val cancelled: SdkResponse<SdkDownloadStatus> = SdkResponse.Failure(SdkResultCode.CANCELLED)
        assertThat(cancelled.code).isEqualTo(SdkResultCode.CANCELLED)
        assertThat(failure.toString()).doesNotContain("SUPERSECRET")

        assertThrows(IllegalArgumentException::class.java) {
            SdkResponse.Success(status, SdkResultCode.NOT_FOUND)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SdkResponse.Failure(SdkResultCode.OK)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SdkResponse.Failure(SdkResultCode.ACCEPTED)
        }
    }

    @Test
    fun `destination and options are value types with safe string forms`() {
        assertThat(SdkDestination.SubFolder("Movies")).isEqualTo(SdkDestination.SubFolder("Movies"))
        assertThat(SdkDestination.SubFolder("Movies")).isNotEqualTo(SdkDestination.SubFolder("Music"))
        assertThat(SdkDestination.AppDefault).isEqualTo(SdkDestination.AppDefault)
        assertThat(SdkTransferOptions()).isEqualTo(SdkTransferOptions(false, false))
        assertThat(SdkTransferOptions(wifiOnly = true)).isNotEqualTo(SdkTransferOptions())
        assertThat(SdkDestination.SubFolder("Movies").toString()).contains("Movies")
        assertThat(SdkContentProtection.entries).hasSize(3)
    }

    @Test
    fun `contract version and interface surface are usable by a fake implementation`() = runBlocking {
        assertThat(HyperDmDownloaderSdk.CONTRACT_VERSION).isEqualTo(1)
        val fake: HyperDmDownloaderSdk = FakeSdk()
        val request = SdkDownloadRequest(url = "https://example.com/video.mp4")
        val started = fake.start(request)
        assertThat(started.code).isEqualTo(SdkResultCode.ACCEPTED)
        val status = (started as SdkResponse.Success).value
        assertThat(status.downloadId).isEqualTo("dl-1")
        assertThat(fake.pause("dl-1").code).isEqualTo(SdkResultCode.OK)
        assertThat(fake.resume("dl-1").code).isEqualTo(SdkResultCode.OK)
        assertThat(fake.cancel("dl-1", deletePartialFile = true).code).isEqualTo(SdkResultCode.OK)
        assertThat(fake.queryStatus("dl-1").code).isEqualTo(SdkResultCode.OK)
        val listed = fake.listDownloads(includeTerminal = false)
        assertThat(listed.code).isEqualTo(SdkResultCode.OK)
        assertThat((listed as SdkResponse.Success).value).hasSize(1)
        val updates = mutableListOf<SdkProgressUpdate>()
        fake.observeProgress().collect { updates += it }
        assertThat(updates).hasSize(1)
        assertThat(fake.observeProgress(null)).isNotNull()
    }

    private class FakeSdk : HyperDmDownloaderSdk {

        private val status = SdkDownloadStatus(
            downloadId = "dl-1",
            state = SdkDownloadState.RUNNING,
            downloadedBytes = 10L,
            totalBytes = 100L,
            hostLabel = "example.com",
        )

        override suspend fun start(request: SdkDownloadRequest): SdkResponse<SdkDownloadStatus> =
            SdkResponse.Success(status, SdkResultCode.ACCEPTED)

        override suspend fun pause(downloadId: String): SdkResponse<SdkDownloadStatus> =
            SdkResponse.Success(status.copy(state = SdkDownloadState.PAUSED))

        override suspend fun resume(downloadId: String): SdkResponse<SdkDownloadStatus> =
            SdkResponse.Success(status)

        override suspend fun cancel(
            downloadId: String,
            deletePartialFile: Boolean,
        ): SdkResponse<SdkDownloadStatus> =
            SdkResponse.Success(status.copy(state = SdkDownloadState.CANCELLED), SdkResultCode.OK)

        override suspend fun queryStatus(downloadId: String): SdkResponse<SdkDownloadStatus> =
            SdkResponse.Success(status)

        override suspend fun listDownloads(
            includeTerminal: Boolean,
        ): SdkResponse<List<SdkDownloadStatus>> = SdkResponse.Success(listOf(status))

        override fun observeProgress(downloadId: String?): Flow<SdkProgressUpdate> = flowOf(
            SdkProgressUpdate(
                downloadId = downloadId ?: "dl-1",
                state = SdkDownloadState.RUNNING,
                downloadedBytes = 10L,
                totalBytes = 100L,
            ),
        )
    }
}
