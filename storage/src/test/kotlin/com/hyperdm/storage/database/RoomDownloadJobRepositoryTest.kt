package com.hyperdm.storage.database

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class RoomDownloadJobRepositoryTest {

    private class FakeDownloadJobDao : DownloadJobDao {
        val rows = linkedMapOf<String, DownloadJobEntity>()
        private val changes = MutableStateFlow<List<DownloadJobEntity>>(emptyList())

        override suspend fun upsert(job: DownloadJobEntity) {
            rows[job.id] = job
            changes.value = rows.values.toList()
        }

        override suspend fun get(id: String): DownloadJobEntity? = rows[id]

        override suspend fun getAll(): List<DownloadJobEntity> = rows.values.toList()

        override fun observeAll(): Flow<List<DownloadJobEntity>> = changes

        override suspend fun delete(id: String) {
            rows.remove(id)
            changes.value = rows.values.toList()
        }
    }

    private fun job(
        headers: Map<String, String> = emptyMap(),
        referrer: String? = null,
    ) = DownloadJob(
        id = "job-1",
        url = "https://cdn.example.com/video.mp4",
        hostLabel = "cdn.example.com",
        fileName = "video.mp4",
        state = DownloadState.QUEUED,
        totalBytes = 1024,
        downloadedBytes = 0,
        tempPath = null,
        publishedUri = null,
        destination = null,
        errorReason = null,
        createdAt = 1L,
        updatedAt = 2L,
        headers = headers,
        referrer = referrer,
    )

    @Test
    fun `round trip does not persist request headers or referrer`() = runTest {
        val dao = FakeDownloadJobDao()
        val repository = RoomDownloadJobRepository(dao)
        val source = job(
            headers = mapOf(
                "Cookie" to "session=SECRET",
                "Authorization" to "Bearer SECRET",
            ),
            referrer = "https://example.com/page?token=SECRET",
        )

        repository.upsert(source)

        val stored = dao.rows.getValue("job-1")
        assertThat(stored.headersJson).isEqualTo("{}")
        assertThat(stored.headersJson).doesNotContain("SECRET")
        assertThat(stored.referrer).isNull()

        val restored = repository.get("job-1")!!
        assertThat(restored.headers).isEmpty()
        assertThat(restored.referrer).isNull()
    }

    @Test
    fun `rows written before redaction are not read back into memory`() = runTest {
        val dao = FakeDownloadJobDao()
        dao.rows["job-1"] = DownloadJobEntity(
            id = "job-1",
            url = "https://cdn.example.com/video.mp4",
            hostLabel = "cdn.example.com",
            fileName = "video.mp4",
            state = DownloadState.QUEUED.name,
            totalBytes = 1024,
            downloadedBytes = 0,
            tempPath = null,
            publishedUri = null,
            destination = null,
            errorReason = null,
            createdAt = 1L,
            updatedAt = 2L,
            tabId = null,
            documentId = null,
            headersJson = """{"Cookie":"session=SECRET"}""",
            referrer = "https://example.com/page?token=SECRET",
        )

        val restored = RoomDownloadJobRepository(dao).get("job-1")!!

        assertThat(restored.headers).isEmpty()
        assertThat(restored.referrer).isNull()
    }

    @Test
    fun `round trip preserves per job options subtitle sources and active time`() = runTest {
        val repository = RoomDownloadJobRepository(FakeDownloadJobDao())
        val source = job().copy(
            options = com.hyperdm.downloads.DownloadOptions(
                parts = 32,
                downloadLimitKbps = 256,
                uploadLimitKbps = 64,
                useProxy = true,
                retryOnFailure = false,
                wifiOnly = true,
                allowPartialMerge = false,
                forceMerge = true,
            ),
            subtitles = listOf(
                com.hyperdm.downloads.SubtitleSource(
                    "https://cdn.example.com/sub.vtt?sig=transport-only",
                    "movie.en.vtt",
                    "en",
                ),
            ),
            activeTimeMs = 12_345L,
        )
        repository.upsert(source)
        assertThat(repository.get("job-1")).isEqualTo(source)
    }
}
