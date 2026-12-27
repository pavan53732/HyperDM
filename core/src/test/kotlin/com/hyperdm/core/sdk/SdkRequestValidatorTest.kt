package com.hyperdm.core.sdk

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class SdkRequestValidatorTest {

    private fun reject(
        url: String,
        expected: SdkResultCode,
    ) {
        assertWithMessage("url=%s", url)
            .that(SdkRequestValidator.validateUrl(url))
            .isEqualTo(expected)
    }

    private fun accept(url: String) {
        assertWithMessage("url=%s", url)
            .that(SdkRequestValidator.validateUrl(url))
            .isEqualTo(SdkResultCode.OK)
    }

    @Test
    fun `youtube hosts short links and cdn domains are rejected`() {
        val youtubeUrls = listOf(
            "https://youtube.com/watch?v=abc123",
            "https://www.youtube.com/watch?v=abc123",
            "https://m.youtube.com/watch?v=abc123",
            "https://music.youtube.com/watch?v=abc123",
            "http://youtu.be/abc123",
            "https://youtu.be/abc123?si=trackingtoken",
            "https://www.youtube-nocookie.com/embed/abc123",
            "https://rr1---sn-abc.googlevideo.com/videoplayback?expire=1",
            "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            "https://youtube.googleapis.com/youtube/v3/videos",
            "https://youtubei.googleapis.com/youtubei/v1/player",
            "https://yt.be/abc123",
        )
        youtubeUrls.forEach { reject(it, SdkResultCode.YOUTUBE_NOT_SUPPORTED) }

        // Scheme and host casing must not bypass the policy.
        reject("HTTPS://WWW.YOUTUBE.COM/watch?v=abc123", SdkResultCode.YOUTUBE_NOT_SUPPORTED)
        reject("https://WWW.YOUTUBE.COM/watch?v=abc123", SdkResultCode.YOUTUBE_NOT_SUPPORTED)
        // Deep links into the YouTube app.
        reject("vnd.youtube:abc123", SdkResultCode.YOUTUBE_NOT_SUPPORTED)
        reject("youtube://watch?v=abc123", SdkResultCode.YOUTUBE_NOT_SUPPORTED)
    }

    @Test
    fun `isYoutubeHost handles subdomains and trailing dots`() {
        assertThat(SdkRequestValidator.isYoutubeHost("youtube.com")).isTrue()
        assertThat(SdkRequestValidator.isYoutubeHost("www.youtube.com")).isTrue()
        assertThat(SdkRequestValidator.isYoutubeHost("m.youtube.com")).isTrue()
        assertThat(SdkRequestValidator.isYoutubeHost("youtube.com.")).isTrue()
        assertThat(SdkRequestValidator.isYoutubeHost("YOUTU.BE")).isTrue()
        assertThat(SdkRequestValidator.isYoutubeHost("rr1.googlevideo.com")).isTrue()
        assertThat(SdkRequestValidator.isYoutubeHost("notyoutube.com")).isFalse()
        assertThat(SdkRequestValidator.isYoutubeHost("youtube.com.evil.example")).isFalse()
        assertThat(SdkRequestValidator.isYoutubeHost("example.com")).isFalse()
        assertThat(SdkRequestValidator.isYoutubeHost("")).isFalse()
    }

    @Test
    fun `lookalike and unrelated hosts are not treated as youtube`() {
        accept("https://notyoutube.com/file.mp4")
        accept("https://youtube.com.evil.example/file.mp4")
        accept("https://youtu.be.evil.example/file.mp4")
        accept("https://example-youtu.be.example.com/file.mp4")
        accept("https://example.com/youtube.com/watch?v=x")
        accept("https://example.com/download?ref=youtube.com")
    }

    @Test
    fun `drm and encrypted stream url indicators are rejected`() {
        val drmUrls = listOf(
            "https://license.widevine.com/license",
            "https://example.com/widevine/proxy",
            "https://example.com/playready/license",
            "https://example.com/fairplay/stream",
            "https://example.com/clearkey",
            "https://example.com/drm/play",
            "https://example.com/media?drm=1",
            "https://drm.example.com/file.mp4",
            "https://manifest.drmtoday.com/asset",
            "https://example.com/manifest.ism/Manifest",
            "https://example.com/video/asset.isml",
            "https://example.com/stream.wvm",
            "https://example.com/content.dcf",
            "https://example.com/content?edef8ba9-79d6-4ace-a3c8-27dcd51d21ed=1",
            "https://example.com/contentprotection/manifest",
        )
        drmUrls.forEach { reject(it, SdkResultCode.DRM_PROTECTED) }
    }

    @Test
    fun `clear direct media and clear manifests are accepted`() {
        listOf(
            "https://example.com/video.mp4",
            "https://cdn.example.com/files/archive.zip?token=signed",
            "http://192.168.1.10:8080/download/file.bin",
            "https://example.com/playlist.m3u8",
            "https://example.com/manifest.mpd",
            "https://example.com/software-license.pdf",
            "https://drmstore.example.com/file.mp4",
        ).forEach { accept(it) }
    }

    @Test
    fun `explicit content protection flags are rejected with typed codes`() {
        val clean = SdkDownloadRequest(url = "https://example.com/video.mp4")
        assertThat(SdkRequestValidator.validate(clean)).isEqualTo(SdkResultCode.OK)
        assertThat(
            SdkRequestValidator.validate(clean, SdkContentProtection.ENCRYPTED_STREAM),
        ).isEqualTo(SdkResultCode.ENCRYPTED_STREAM_NOT_SUPPORTED)
        assertThat(
            SdkRequestValidator.validate(clean, SdkContentProtection.DRM_PROTECTED),
        ).isEqualTo(SdkResultCode.DRM_PROTECTED)
    }

    @Test
    fun `youtube rejection wins over content protection and field validation`() {
        val request = SdkDownloadRequest(
            url = "https://www.youtube.com/watch?v=abc123",
            fileName = "bad/name.mp4",
            destination = SdkDestination.SubFolder(".."),
            clientRequestId = "bad id",
        )
        assertThat(SdkRequestValidator.validate(request, SdkContentProtection.DRM_PROTECTED))
            .isEqualTo(SdkResultCode.YOUTUBE_NOT_SUPPORTED)
    }

    @Test
    fun `blank malformed and credential-bearing urls are invalid`() {
        val invalidUrls = listOf(
            "",
            "   ",
            "\t\n",
            "not a url",
            "example.com/file.mp4",
            "http://",
            "https://",
            "https:///path/file.mp4",
            "https://exa mple.com/file.mp4",
            "https://exa\nmple.com/file.mp4",
            "https://user:pass@example.com/file.mp4",
            "https://user@example.com/file.mp4",
        )
        invalidUrls.forEach { reject(it, SdkResultCode.INVALID_URL) }
    }

    @Test
    fun `surrounding whitespace is trimmed before validation`() {
        accept("  https://example.com/video.mp4  ")
        accept("\thttps://example.com/video.mp4\n")
    }

    @Test
    fun `non http schemes are unsupported`() {
        val unsupported = listOf(
            "ftp://example.com/archive.zip",
            "ftps://example.com/archive.zip",
            "file:///sdcard/Download/file.mp4",
            "content://media/external/video/media/1",
            "javascript:alert(1)",
            "data:application/octet-stream;base64,AAAA",
            "magnet:?xt=urn:btih:ABCDEF0123456789",
            "ws://example.com/socket",
            "wss://example.com/socket",
            "tel:+123456",
        )
        unsupported.forEach { reject(it, SdkResultCode.UNSUPPORTED_SCHEME) }
    }

    @Test
    fun `valid request with all optional fields is accepted`() {
        val request = SdkDownloadRequest(
            url = "https://cdn.example.com/video.mp4?token=signed",
            fileName = "clip.mp4",
            destination = SdkDestination.SubFolder("Movies 2026"),
            options = SdkTransferOptions(wifiOnly = true, overwriteExisting = true),
            clientRequestId = "req-123_abc.1",
        )
        assertThat(SdkRequestValidator.validate(request)).isEqualTo(SdkResultCode.OK)
    }

    @Test
    fun `invalid file names are rejected`() {
        val badNames = listOf(
            "",
            " ",
            " clip.mp4",
            "clip.mp4 ",
            ".",
            "..",
            "dir/clip.mp4",
            "dir\\clip.mp4",
            "clip\n.mp4",
            "clip\u0000.mp4",
            "a".repeat(SdkRequestValidator.MAX_FILE_NAME_LENGTH + 1),
        )
        badNames.forEach { name ->
            assertWithMessage("fileName=%s", name)
                .that(SdkRequestValidator.validateFileName(name))
                .isEqualTo(SdkResultCode.INVALID_REQUEST)
            assertWithMessage("request fileName=%s", name)
                .that(
                    SdkRequestValidator.validate(
                        SdkDownloadRequest(url = "https://example.com/a.mp4", fileName = name),
                    ),
                )
                .isEqualTo(SdkResultCode.INVALID_REQUEST)
        }
        assertThat(SdkRequestValidator.validateFileName("a".repeat(SdkRequestValidator.MAX_FILE_NAME_LENGTH)))
            .isEqualTo(SdkResultCode.OK)
    }

    @Test
    fun `invalid destination folders are rejected`() {
        assertThat(SdkRequestValidator.validateDestination(SdkDestination.AppDefault))
            .isEqualTo(SdkResultCode.OK)
        assertThat(SdkRequestValidator.validateDestination(SdkDestination.SubFolder("Movies")))
            .isEqualTo(SdkResultCode.OK)
        val badFolders = listOf(
            "",
            " ",
            " Movies",
            "Movies ",
            ".",
            "..",
            ".hidden",
            "Movies.",
            "a/b",
            "a\\b",
            "a..b",
            "Movies\n",
            "a".repeat(SdkRequestValidator.MAX_FOLDER_NAME_LENGTH + 1),
        )
        badFolders.forEach { folder ->
            assertWithMessage("folder=%s", folder)
                .that(SdkRequestValidator.validateDestination(SdkDestination.SubFolder(folder)))
                .isEqualTo(SdkResultCode.INVALID_DESTINATION)
            assertWithMessage("request folder=%s", folder)
                .that(
                    SdkRequestValidator.validate(
                        SdkDownloadRequest(
                            url = "https://example.com/a.mp4",
                            destination = SdkDestination.SubFolder(folder),
                        ),
                    ),
                )
                .isEqualTo(SdkResultCode.INVALID_DESTINATION)
        }
    }

    @Test
    fun `invalid client request ids are rejected`() {
        val badIds = listOf(
            "",
            " ",
            " req-1",
            "req 1",
            "req\n1",
            "a".repeat(SdkRequestValidator.MAX_ID_LENGTH + 1),
        )
        badIds.forEach { id ->
            assertWithMessage("clientRequestId=%s", id)
                .that(
                    SdkRequestValidator.validate(
                        SdkDownloadRequest(url = "https://example.com/a.mp4", clientRequestId = id),
                    ),
                )
                .isEqualTo(SdkResultCode.INVALID_REQUEST)
        }
        assertThat(
            SdkRequestValidator.validate(
                SdkDownloadRequest(
                    url = "https://example.com/a.mp4",
                    clientRequestId = "a".repeat(SdkRequestValidator.MAX_ID_LENGTH),
                ),
            ),
        ).isEqualTo(SdkResultCode.OK)
    }

    @Test
    fun `download ids are validated before lookup`() {
        val badIds = listOf(
            "",
            " ",
            " id",
            "id ",
            "id with space",
            "id/1",
            "id\\1",
            "id\n1",
            "a".repeat(SdkRequestValidator.MAX_ID_LENGTH + 1),
        )
        badIds.forEach { id ->
            assertWithMessage("downloadId=%s", id)
                .that(SdkRequestValidator.validateDownloadId(id))
                .isEqualTo(SdkResultCode.INVALID_REQUEST)
        }
        assertThat(SdkRequestValidator.validateDownloadId("dl-1234_abcd")).isEqualTo(SdkResultCode.OK)
        assertThat(SdkRequestValidator.validateDownloadId("a".repeat(SdkRequestValidator.MAX_ID_LENGTH)))
            .isEqualTo(SdkResultCode.OK)
    }

    @Test
    fun `validation never embeds the rejected url in a message`() {
        val secret = "https://cdn.example.com/private/video.mp4?token=SUPERSECRET"
        assertThat(SdkRequestValidator.validateUrl(secret)).isEqualTo(SdkResultCode.OK)
        val rejected = "https://www.youtube.com/watch?token=SUPERSECRET"
        val code = SdkRequestValidator.validateUrl(rejected)
        assertThat(code).isEqualTo(SdkResultCode.YOUTUBE_NOT_SUPPORTED)
        assertThat(code.toString()).doesNotContain("SUPERSECRET")
        assertThat(code.name).doesNotContain("SUPERSECRET")
    }
}
