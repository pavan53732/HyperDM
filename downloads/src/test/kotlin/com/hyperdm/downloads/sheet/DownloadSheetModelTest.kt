package com.hyperdm.downloads.sheet

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadSheetModelTest {

    private val model = DownloadSheetModel()

    // ---------- helpers ----------

    private fun candidate(
        id: String,
        url: String = "https://cdn.example/videos/$id.mp4",
        confirmed: Boolean = true,
        documentId: String? = "d1",
        variants: List<SheetVariant> = emptyList(),
        tracks: List<SheetTrack> = emptyList(),
        durationMs: Long? = null,
        contentLength: Long? = null,
        displayName: String? = null,
        availability: SheetAvailability = SheetAvailability.AVAILABLE,
        sessionRequirement: SheetSessionRequirement = SheetSessionRequirement.UNKNOWN,
        sourceType: SheetSourceType? = null,
        contentType: String? = null,
        estimatedSizeBytes: Long? = null,
    ) = SheetCandidate(
        id = id,
        url = url,
        sourceType = sourceType ?: if (variants.isEmpty()) SheetSourceType.DIRECT else SheetSourceType.HLS,
        confirmed = confirmed,
        tabId = "t1",
        documentId = documentId,
        contentType = contentType ?: if (variants.isEmpty()) "video/mp4" else "application/vnd.apple.mpegurl",
        contentLength = contentLength,
        durationMs = durationMs,
        displayName = displayName,
        variants = variants,
        tracks = tracks,
        sessionRequirement = sessionRequirement,
        availability = availability,
        estimatedSizeBytes = estimatedSizeBytes,
    )

    private fun variant(resolution: String, bandwidth: Int) = SheetVariant(
        url = "https://cdn.example/videos/main_${resolution.lowercase()}.m3u8?bandwidth=$bandwidth",
        resolution = resolution,
        bandwidth = bandwidth,
    )

    // ---------- grouping and ordering ----------

    @Test
    fun `main video first then other videos, qualities grouped`() {
        val state = model.build(
            listOf(
                candidate("clip", url = "https://cdn.example/videos/clip.mp4", durationMs = 3_000L, contentLength = 2_000_000L),
                candidate(
                    "main",
                    url = "https://cdn.example/videos/main.m3u8",
                    durationMs = 900_000L,
                    contentLength = 150_000_000L,
                    variants = listOf(variant("720p", 2_500_000), variant("1080p", 5_000_000)),
                    displayName = "Main video",
                ),
            ),
        )
        assertThat(state.videos).hasSize(2)
        assertThat(state.videos[0].displayName).isEqualTo("Main video")
        assertThat(state.videos[0].isMain).isTrue()
        assertThat(state.videos[0].qualities).hasSize(2)
        assertThat(state.videos[0].qualities.map { it.resolution }).containsExactly("720p", "1080p").inOrder()
        assertThat(state.videos[1].isMain).isFalse()
        assertThat(state.confirmedVideoCount).isEqualTo(2)
    }

    @Test
    fun `manifest and direct file of same video merge under one group`() {
        val state = model.build(
            listOf(
                candidate("m1", url = "https://cdn.example/videos/main.m3u8", variants = listOf(variant("720p", 2_500_000))),
                candidate("m2", url = "https://cdn.example/videos/main.mp4", contentLength = 90_000_000L),
            ),
        )
        assertThat(state.videos).hasSize(1)
        val group = state.videos.single()
        assertThat(group.qualities).hasSize(2)
        assertThat(group.candidateIds).containsExactly("m1", "m2").inOrder()
        assertThat(state.confirmedVideoCount).isEqualTo(1)
    }

    @Test
    fun `same-stem videos in different documents do not merge`() {
        val state = model.build(
            listOf(
                candidate("a", documentId = "d1"),
                candidate("b", documentId = "d2"),
            ),
        )
        assertThat(state.videos).hasSize(2)
    }

    @Test
    fun `different videos on same page stay separate`() {
        val state = model.build(
            listOf(
                candidate("main", url = "https://cdn.example/videos/main.mp4"),
                candidate("trailer", url = "https://cdn.example/videos/trailer.mp4"),
            ),
        )
        assertThat(state.videos).hasSize(2)
        assertThat(state.confirmedVideoCount).isEqualTo(2)
    }

    @Test
    fun `inferred candidates appear under possible links, not count`() {
        val state = model.build(
            listOf(
                candidate("confirmed", url = "https://cdn.example/videos/main.mp4"),
                candidate("inferred", url = "https://cdn.example/videos/og.mp4", confirmed = false),
            ),
        )
        assertThat(state.videos).hasSize(1)
        assertThat(state.possibleLinks).hasSize(1)
        assertThat(state.confirmedVideoCount).isEqualTo(1)
    }

    @Test
    fun `live and drm confirmed videos are shown but not counted and offer no actions`() {
        val state = model.build(
            listOf(
                candidate("live", url = "https://cdn.example/live/stream.m3u8", availability = SheetAvailability.LIVE),
                candidate("drm", url = "https://cdn.example/drm/movie.mp4", availability = SheetAvailability.DRM),
                candidate("ok", url = "https://cdn.example/videos/main.mp4"),
            ),
        )
        assertThat(state.videos).hasSize(3)
        assertThat(state.confirmedVideoCount).isEqualTo(1)
        assertThat(model.actionsFor(state, state.videos[0].id, state.videos[0].qualities.first().id, saveForLaterSupported = true))
            .isEmpty()
    }

    // ---------- count updates ----------

    @Test
    fun `count updates as candidates are confirmed`() {
        val one = model.build(listOf(candidate("a")))
        assertThat(one.confirmedVideoCount).isEqualTo(1)

        val two = model.build(
            listOf(
                candidate("a"),
                candidate("b", url = "https://cdn.example/videos/other.mp4"),
            ),
        )
        assertThat(two.confirmedVideoCount).isEqualTo(2)
        assertThat(two.videos).hasSize(2)

        val duplicate = model.build(
            listOf(
                candidate("a"),
                candidate("a2", url = "https://cdn.example/videos/a.mp4"),
            ),
        )
        assertThat(duplicate.confirmedVideoCount).isEqualTo(1)
    }

    @Test
    fun `empty candidate list yields an empty sheet`() {
        val state = model.build(emptyList())
        assertThat(state.videos).isEmpty()
        assertThat(state.possibleLinks).isEmpty()
        assertThat(state.confirmedVideoCount).isEqualTo(0)
    }

    // ---------- quality picker state ----------

    @Test
    fun `default selection is the preferred first quality`() {
        val state = model.build(
            listOf(
                candidate(
                    "main",
                    url = "https://cdn.example/videos/main.m3u8",
                    variants = listOf(variant("360p", 1_000_000), variant("1080p", 5_000_000)),
                ),
            ),
        )
        val group = state.videos.single()
        assertThat(model.selectedQuality(state, group).resolution).isEqualTo("360p")
    }

    @Test
    fun `selecting a quality updates the picker state`() {
        val state = model.build(
            listOf(
                candidate(
                    "main",
                    url = "https://cdn.example/videos/main.m3u8",
                    variants = listOf(variant("360p", 1_000_000), variant("1080p", 5_000_000)),
                ),
            ),
        )
        val group = state.videos.single()
        val second = group.qualities[1]
        val updated = model.withSelectedQuality(state, group.id, second.id)
        assertThat(model.selectedQuality(updated, group).id).isEqualTo(second.id)
        // Original state untouched and other videos keep their default.
        assertThat(model.selectedQuality(state, group).id).isEqualTo(group.qualities[0].id)
    }

    @Test
    fun `selection for an unknown quality falls back to default`() {
        val state = model.build(listOf(candidate("main")))
        val group = state.videos.single()
        val updated = model.withSelectedQuality(state, group.id, "missing")
        assertThat(model.selectedQuality(updated, group).id).isEqualTo(group.qualities.first().id)
    }

    // ---------- actionable link mapping ----------

    @Test
    fun `available quality offers download now, reveal and copy`() {
        val state = model.build(listOf(candidate("main")))
        val group = state.videos.single()
        val quality = group.qualities.first()
        val actions = model.actionsFor(state, group.id, quality.id, saveForLaterSupported = false)
        assertThat(actions).containsExactly(
            LinkAction.DownloadNow(group.id, quality.id),
            LinkAction.RevealUrl(group.id, quality.id),
            LinkAction.CopyUrl(group.id, quality.id),
        ).inOrder()
    }

    @Test
    fun `save for later appears only when transfer contracts support held jobs`() {
        val state = model.build(listOf(candidate("main")))
        val group = state.videos.single()
        val quality = group.qualities.first()
        assertThat(model.actionsFor(state, group.id, quality.id, saveForLaterSupported = true))
            .contains(LinkAction.SaveForLater(group.id, quality.id))
        assertThat(model.actionsFor(state, group.id, quality.id, saveForLaterSupported = false))
            .doesNotContain(LinkAction.SaveForLater(group.id, quality.id))
    }

    @Test
    fun `unknown video or quality yields no actions`() {
        val state = model.build(listOf(candidate("main")))
        val group = state.videos.single()
        assertThat(model.actionsFor(state, "nope", group.qualities.first().id, saveForLaterSupported = true)).isEmpty()
        assertThat(model.actionsFor(state, group.id, "nope", saveForLaterSupported = true)).isEmpty()
    }

    // ---------- redaction ----------

    @Test
    fun `rendered labels never contain scheme path query or token`() {
        val tokenUrl = "https://cdn.example/videos/main.mp4?token=SECRET&expires=1&sig=abc"
        val state = model.build(listOf(candidate("main", url = tokenUrl)))
        val quality = state.videos.single().qualities.single()

        assertThat(quality.label).isEqualTo("MP4 · 1")
        assertThat(quality.label).doesNotContain("https://")
        assertThat(quality.label).doesNotContain("cdn.example")
        assertThat(quality.label).doesNotContain("videos")
        assertThat(quality.label).doesNotContain("SECRET")
        assertThat(quality.label).doesNotContain("sig")
        // The full source is kept only for the transfer / explicit reveal.
        assertThat(quality.url).isEqualTo(tokenUrl)
    }

    @Test
    fun `group host label is redacted`() {
        val state = model.build(
            listOf(
                candidate("main", url = "http://player.media.test/videos/main.mp4?token=SECRET"),
            ),
        )
        assertThat(state.videos.single().hostLabel).isEqualTo("player.media.test/…")
        assertThat(state.videos.single().displayName).isNull()
    }

    @Test
    fun `variant labels are redacted per quality`() {
        val state = model.build(
            listOf(
                candidate(
                    "main",
                    url = "https://cdn.example/videos/main.m3u8",
                    variants = listOf(variant("720p", 2_500_000), variant("1080p", 5_000_000)),
                ),
            ),
        )
        assertThat(state.videos.single().qualities.map { it.label })
            .containsExactly("720p · HLS · 2.5 Mbps", "1080p · HLS · 5.0 Mbps")
            .inOrder()
        assertThat(state.videos.single().qualities.map { it.label })
            .doesNotContain("cdn.example/…")
    }

    // ---------- segment collapsing and noise suppression ----------

    @Test
    fun `numbered segments collapse into one group`() {
        val state = model.build(
            listOf(
                candidate("s1", url = "https://cdn.example/v/seg-001.m4s", contentLength = 225_000L),
                candidate("s2", url = "https://cdn.example/v/seg-002.m4s", contentLength = 225_000L),
                candidate("s3", url = "https://cdn.example/v/00001.ts", contentLength = 225_000L),
                candidate("s4", url = "https://cdn.example/v/chunk_12.mp4", contentLength = 225_000L),
            ),
        )
        // Wave 4: numbered segments collapse into one synthetic group instead of being dropped
        // as noise (previously this asserted an empty sheet).
        assertThat(state.videos).hasSize(1)
        assertThat(state.videos.single().qualities).hasSize(1)
        assertThat(state.confirmedVideoCount).isEqualTo(1)
    }

    @Test
    fun `distinct numbered videos are not collapsed`() {
        val state = model.build(
            listOf(
                candidate("v1", url = "https://cdn.example/v/video1.mp4", contentLength = 5_000_000L),
                candidate("v2", url = "https://cdn.example/v/video2.mp4", contentLength = 6_000_000L),
            ),
        )
        assertThat(state.videos).hasSize(2)
    }

    @Test
    fun `tiny partial clips are dropped when an enriched manifest exists`() {
        val state = model.build(
            listOf(
                candidate(
                    "hls",
                    url = "https://cdn.example/v/main.m3u8",
                    durationMs = 120_000L,
                    variants = listOf(variant("720p", 2_000_000)),
                ),
                candidate("chunk", url = "https://cdn.example/v/part.mp4", contentLength = 225_000L),
            ),
        )
        assertThat(state.videos).hasSize(1)
        assertThat(state.confirmedVideoCount).isEqualTo(1)
        assertThat(state.videos.single().qualities.single().label).isEqualTo("720p · HLS · 2.0 Mbps")
    }

    // ---------- meaningful redacted labels ----------

    @Test
    fun `quality labels use format resolution and bandwidth instead of host`() {
        val state = model.build(
            listOf(
                candidate(
                    "webm",
                    url = "https://cdn.example/v/main.webm?token=SECRET",
                    sourceType = SheetSourceType.DIRECT,
                    contentType = "video/webm",
                ),
                candidate(
                    "audio",
                    url = "https://cdn.example/v/audio.m4a?token=SECRET",
                    sourceType = SheetSourceType.DIRECT,
                    contentType = "audio/mp4",
                ),
                candidate(
                    "dash",
                    url = "https://cdn.example/v/main.mpd",
                    sourceType = SheetSourceType.DASH,
                    contentType = "application/dash+xml",
                    variants = listOf(
                        SheetVariant("https://cdn.example/v/dash480", resolution = "480p", bandwidth = 1_200_000),
                        SheetVariant("https://cdn.example/v/dash1080", resolution = "1080p", bandwidth = 5_000_000),
                    ),
                ),
            ),
        )
        val labels = state.videos.flatMap { it.qualities }.map { it.label }
        assertThat(labels).contains("WebM · 1")
        assertThat(labels).contains("Audio · 1")
        assertThat(labels).contains("480p · DASH · 1.2 Mbps")
        assertThat(labels).contains("1080p · DASH · 5.0 Mbps")
        labels.forEach { label ->
            assertThat(label).doesNotContain("cdn.example")
            assertThat(label).doesNotContain("SECRET")
        }
    }

    @Test
    fun `renditions sharing the manifest url are not collapsed into one quality`() {
        val manifestUrl = "https://cdn.example/v/master.m3u8"
        val state = model.build(
            listOf(
                candidate(
                    "hls",
                    url = manifestUrl,
                    durationMs = 600_000L,
                    variants = listOf(
                        SheetVariant(manifestUrl + "#r0", resolution = "144p", bandwidth = 170_000),
                        SheetVariant(manifestUrl + "#r1", resolution = "720p", bandwidth = 2_500_000),
                        SheetVariant(manifestUrl + "#r2", resolution = "1080p", bandwidth = 5_000_000),
                    ),
                ),
            ),
        )
        val group = state.videos.single()
        assertThat(group.qualities).hasSize(3)
        assertThat(group.qualities.map { it.label }).containsExactly(
            "144p · HLS · 170 kbps",
            "720p · HLS · 2.5 Mbps",
            "1080p · HLS · 5.0 Mbps",
        ).inOrder()
        assertThat(group.qualities[1].estimatedSizeBytes).isEqualTo(187_500_000L)
    }

    @Test
    fun `bandwidth only variant gets bitrate label`() {
        val state = model.build(
            listOf(
                candidate(
                    "hls",
                    url = "https://cdn.example/v/main.m3u8",
                    variants = listOf(SheetVariant("https://cdn.example/v/v1", bandwidth = 1_500_000)),
                ),
            ),
        )
        assertThat(state.videos.single().qualities.single().label).isEqualTo("~1.5 Mbps · HLS")
    }

    @Test
    fun `display name that looks like a url is sanitized`() {
        val state = model.build(
            listOf(
                candidate("a", displayName = "https://cdn.example/v/main.mp4?token=SECRET"),
                candidate("b", displayName = "cdn.example/…"),
                candidate("c", displayName = "My Movie"),
            ),
        )
        assertThat(state.videos).hasSize(3)
        assertThat(state.videos.map { it.displayName }).containsExactly(null, null, "My Movie")
    }

    // ---------- estimated size ----------

    @Test
    fun `estimated size is derived from bandwidth times duration`() {
        val state = model.build(
            listOf(
                candidate(
                    "hls",
                    url = "https://cdn.example/v/main.m3u8",
                    durationMs = 60_000L,
                    variants = listOf(variant("720p", 2_000_000)),
                ),
            ),
        )
        val group = state.videos.single()
        assertNull(group.contentLength)
        assertThat(group.estimatedSizeBytes).isEqualTo(15_000_000L)
    }

    @Test
    fun `manifest text length is not presented as the video size`() {
        val state = model.build(
            listOf(
                candidate(
                    "hls",
                    url = "https://cdn.example/v/main.m3u8",
                    durationMs = 60_000L,
                    contentLength = 308L,
                    variants = listOf(variant("720p", 2_000_000)),
                ),
            ),
        )
        val group = state.videos.single()
        assertNull(group.contentLength)
        assertThat(group.estimatedSizeBytes).isEqualTo(15_000_000L)
    }

    @Test
    fun `enricher provided estimated size takes precedence`() {
        val state = model.build(
            listOf(
                candidate(
                    "hls",
                    url = "https://cdn.example/v/main.m3u8",
                    durationMs = 60_000L,
                    estimatedSizeBytes = 18_000_000L,
                    variants = listOf(variant("720p", 2_000_000)),
                ),
            ),
        )
        assertThat(state.videos.single().estimatedSizeBytes).isEqualTo(18_000_000L)
    }

    // ---------- page title, file names, redacted links ----------

    @Test
    fun `page title names the main video and drops a matching site suffix`() {
        val state = model.build(
            listOf(
                candidate(
                    "main",
                    url = "https://video-nss-a.xhmediacdn.com/videos/main.m3u8",
                    durationMs = 60_000L,
                    variants = listOf(variant("720p", 2_500_000)),
                ),
                candidate(
                    "other",
                    url = "https://video-nss-a.xhmediacdn.com/videos/other.mp4",
                    contentLength = 2_000_000L,
                ),
            ),
            pageTitle = "The stepfather mistakes his stepdaughter for his wife | xHamster",
            pageHostLabel = "xhamster46.desi/…",
        )
        assertThat(state.videos[0].displayName)
            .isEqualTo("The stepfather mistakes his stepdaughter for his wife")
        assertThat(state.videos[1].displayName).isNull()
    }

    @Test
    fun `page title is rejected when it looks like a url or carries a query`() {
        val state = model.build(
            listOf(candidate("main", url = "https://cdn.example/v/main.mp4")),
            pageTitle = "https://cdn.example/watch?v=SECRET",
        )
        assertNull(state.videos.single().displayName)
    }

    @Test
    fun `fileNameFor combines the video title with the quality tag`() {
        val state = model.build(
            listOf(
                candidate(
                    "hls",
                    url = "https://cdn.example/v/main.m3u8",
                    durationMs = 600_000L,
                    variants = listOf(
                        SheetVariant(
                            url = "https://cdn.example/v/main.m3u8#r0",
                            resolution = "2160p",
                            bandwidth = 2_400_000,
                            width = 3840,
                            height = 2160,
                        ),
                    ),
                ),
            ),
            pageTitle = "The stepfather accidentally mistakes his stepdaughter for his wife",
        )
        val group = state.videos.single()
        val quality = group.qualities.single()
        assertThat(quality.width).isEqualTo(3840)
        assertThat(quality.height).isEqualTo(2160)
        assertThat(model.fileNameFor(group, quality))
            .isEqualTo("The stepfather accidentally mistakes his stepdaughter for his wife - 2160p.mp4")
    }

    @Test
    fun `fileNameFor sanitizes forbidden characters and falls back to video`() {
        val state = model.build(
            listOf(candidate("clip", url = "https://cdn.example/v/clip.mp4", displayName = "A: C|D")),
        )
        val group = state.videos.single()
        assertThat(model.fileNameFor(group, group.qualities.single())).isEqualTo("A C D.mp4")

        val untitled = model.build(listOf(candidate("clip", url = "https://cdn.example/v/clip.mp4")))
        val untitledGroup = untitled.videos.single()
        assertThat(model.fileNameFor(untitledGroup, untitledGroup.qualities.single())).isEqualTo("video.mp4")
    }

    @Test
    fun `redactedUrl keeps host and plain file name but hides tokens and query`() {
        assertThat(
            model.redactedUrl("https://cdn.example/hls/secret-token/master.m3u8?token=SECRET#r5"),
        ).isEqualTo("cdn.example/…/master.m3u8")
        assertThat(model.redactedUrl("https://cdn.example/key=SECRET/")).isEqualTo("cdn.example/…")
        assertThat(model.redactedUrl("https://cdn.example/v/opaqueToken123")).isEqualTo("cdn.example/…")
        assertThat(model.redactedUrl("https://cdn.example/v/480p.h264.mp4?sig=SECRET"))
            .isEqualTo("cdn.example/…/480p.h264.mp4")
    }

    @Test
    fun `serverFileName returns the plain file name and never a token or query`() {
        assertThat(
            model.serverFileName("https://cdn.example/hls/secret-token/master.m3u8?token=SECRET#r5"),
        ).isEqualTo("master.m3u8")
        assertThat(model.serverFileName("https://cdn.example/v/480p.h264.mp4?sig=SECRET"))
            .isEqualTo("480p.h264.mp4")
        assertThat(model.serverFileName("https://cdn.example/v/file.mp4?x=1#y")).isEqualTo("file.mp4")
        // Opaque path tokens, empty tails and path-less URLs carry no printable file name.
        assertNull(model.serverFileName("https://cdn.example/v/opaqueToken123"))
        assertNull(model.serverFileName("https://cdn.example/key=SECRET/"))
        assertNull(model.serverFileName("https://cdn.example"))
        assertNull(model.serverFileName("not a url"))
        assertThat(model.serverFileName("https://cdn.example/v/file.mp4?sig=SECRET"))
            .doesNotContain("SECRET")
    }

    @Test
    fun `detectedFileCount counts quality rows and possible links`() {
        val state = model.build(
            listOf(
                candidate(
                    "main",
                    url = "https://cdn.example/v/main.m3u8",
                    variants = listOf(variant("720p", 2_500_000), variant("1080p", 5_000_000)),
                ),
                candidate("guess", url = "https://cdn.example/v/guess", confirmed = false),
            ),
        )
        assertThat(model.detectedFileCount(state)).isEqualTo(3)
        assertThat(model.withSelectionsCleared(state).selectedQualities).isEmpty()
    }
}
