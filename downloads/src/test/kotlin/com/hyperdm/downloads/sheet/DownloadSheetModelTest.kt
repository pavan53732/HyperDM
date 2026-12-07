package com.hyperdm.downloads.sheet

import com.google.common.truth.Truth.assertThat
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
    ) = SheetCandidate(
        id = id,
        url = url,
        sourceType = if (variants.isEmpty()) SheetSourceType.DIRECT else SheetSourceType.HLS,
        confirmed = confirmed,
        tabId = "t1",
        documentId = documentId,
        contentType = if (variants.isEmpty()) "video/mp4" else "application/vnd.apple.mpegurl",
        contentLength = contentLength,
        durationMs = durationMs,
        displayName = displayName,
        variants = variants,
        tracks = tracks,
        sessionRequirement = sessionRequirement,
        availability = availability,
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

        assertThat(quality.label).isEqualTo("cdn.example/…")
        assertThat(quality.label).doesNotContain("https://")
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
            .containsExactly("cdn.example/…", "cdn.example/…")
    }
}
