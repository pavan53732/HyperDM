package com.hyperdm.downloads.cloud

import com.google.common.truth.Truth.assertThat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Test

/**
 * Self-tests for the synthetic cloud mock fixtures.
 *
 * They prove that every fixture loads, is valid JSON where it is meant to be, is rejected where it
 * is deliberately malformed, keeps the synthetic-only data invariants (reserved `.example.invalid`
 * hosts, `syn-not-a-real-` placeholders, no real account data), and is actually served over a
 * canned OkHttp client without touching the network.
 */
class CloudMockFixturesTest {

    private val jsonMediaType = "application/json".toMediaType()

    // ---------------------------------------------------------------- generic JSON fixtures

    @Test
    fun `every provider exposes non-empty json fixtures and all of them parse strictly`() {
        val all = CloudMockFixtures.allJsonFixtures
        assertThat(all.keys).containsExactly(
            CloudProvider.GOOGLE_DRIVE,
            CloudProvider.DROPBOX,
            CloudProvider.MEGA,
        )
        all.forEach { (provider, fixtures) ->
            assertThat(fixtures).isNotEmpty()
            fixtures.forEach { (name, body) ->
                val parsed = try {
                    SyntheticJson.parse(body)
                } catch (error: SyntheticJsonParseException) {
                    throw AssertionError("$provider.$name is not valid JSON: ${error.message}")
                }
                assertThat(parsed).isNotNull()
            }
        }
    }

    @Test
    fun `malformed fixtures are rejected by the strict parser for every provider`() {
        val all = CloudMockFixtures.allMalformedFixtures
        assertThat(all.keys).containsExactly(
            CloudProvider.GOOGLE_DRIVE,
            CloudProvider.DROPBOX,
            CloudProvider.MEGA,
        )
        all.forEach { (provider, fixtures) ->
            assertThat(fixtures).isNotEmpty()
            fixtures.forEach { (name, body) ->
                assertThat(SyntheticJson.isValid(body))
                    .isFalse()
                // Sanity: the body is non-empty truncation, not an empty string.
                assertThat(body.length).isGreaterThan(10)
                assertThat(provider).isNotNull()
                assertThat(name).isEqualTo("malformedJson")
            }
        }
    }

    @Test
    fun `strict parser rejects trailing commas and trailing data`() {
        assertThat(SyntheticJson.isValid("""{"a": 1,}""")).isFalse()
        assertThat(SyntheticJson.isValid("""{"a": 1} {"b": 2}""")).isFalse()
        assertThat(SyntheticJson.isValid("""{"a": "unterminated}""")).isFalse()
        assertThat(SyntheticJson.isValid("""{"a": 1}""")).isTrue()
    }

    // ---------------------------------------------------------------- Google Drive

    @Test
    fun `drive video metadata is a downloadable mp4 owned by a synthetic account`() {
        val file = SyntheticJson.parseObject(CloudMockFixtures.Drive.fileMetadataVideoJson)
        assertThat(file.str("kind")).isEqualTo("drive#file")
        assertThat(file.str("id")).isEqualTo(CloudMockFixtures.Drive.FILE_ID_VIDEO)
        assertThat(file.str("mimeType")).isEqualTo(CloudMockFixtures.Drive.MP4_MIME_TYPE)
        assertThat(file.str("size")?.toLong()).isEqualTo(CloudMockFixtures.Drive.VIDEO_SIZE_BYTES)
        assertThat(file.obj("capabilities").bool("canDownload")).isTrue()
        val owner = file.arr("owners").values.single().asObject()
        assertThat(owner.str("displayName")).isEqualTo("Synthetic Test Owner")
        assertThat(owner.str("emailAddress")).isEqualTo(CloudMockFixtures.Drive.SYNTHETIC_OWNER_EMAIL)
        val link = file.str("webContentLink")!!
        assertThat(link).startsWith("https://downloads.example.invalid/")
        assertThat(file.str("webViewLink")).startsWith("https://drive.example.invalid/")
    }

    @Test
    fun `drive locked video disables download and copy and exposes no content link`() {
        val file = SyntheticJson.parseObject(CloudMockFixtures.Drive.fileMetadataLockedVideoJson)
        val capabilities = file.obj("capabilities")
        assertThat(capabilities.bool("canDownload")).isFalse()
        assertThat(capabilities.bool("canCopy")).isFalse()
        assertThat(file.containsKey("webContentLink")).isFalse()
        assertThat(file.arr("contentRestrictions").values).isNotEmpty()
        assertThat(file.arr("contentRestrictions").values.first().asObject().bool("readOnly")).isTrue()
    }

    @Test
    fun `drive owner disabled file keeps metadata but points at a disabled synthetic owner`() {
        val file = SyntheticJson.parseObject(CloudMockFixtures.Drive.fileMetadataOwnerDisabledJson)
        val owner = file.arr("owners").values.single().asObject()
        assertThat(owner.str("emailAddress"))
            .isEqualTo(CloudMockFixtures.Drive.SYNTHETIC_DISABLED_OWNER_EMAIL)
        assertThat(file.obj("capabilities").bool("canDownload")).isTrue()
    }

    @Test
    fun `drive folders are folders with listing capability and no download capability`() {
        listOf(
            CloudMockFixtures.Drive.fileMetadataFolderJson to CloudMockFixtures.Drive.FOLDER_ID_ROOT,
            CloudMockFixtures.Drive.fileMetadataChildFolderJson to CloudMockFixtures.Drive.FOLDER_ID_CHILD,
            CloudMockFixtures.Drive.fileMetadataEmptyFolderJson to CloudMockFixtures.Drive.FOLDER_ID_EMPTY,
        ).forEach { (json, expectedId) ->
            val folder = SyntheticJson.parseObject(json)
            assertThat(folder.str("id")).isEqualTo(expectedId)
            assertThat(folder.str("mimeType")).isEqualTo(CloudMockFixtures.Drive.FOLDER_MIME_TYPE)
            val capabilities = folder.obj("capabilities")
            assertThat(capabilities.bool("canDownload")).isFalse()
            assertThat(capabilities.bool("canCopy")).isFalse()
            assertThat(capabilities.bool("canListChildren")).isTrue()
        }
        val child = SyntheticJson.parseObject(CloudMockFixtures.Drive.fileMetadataChildFolderJson)
        assertThat(child.arr("parents").values.single().asString())
            .isEqualTo(CloudMockFixtures.Drive.FOLDER_ID_ROOT)
    }

    @Test
    fun `drive root listing paginates and includes media subfolder locked and disabled entries`() {
        val page1 = SyntheticJson.parseObject(CloudMockFixtures.Drive.rootFolderChildrenJson)
        assertThat(page1.str("kind")).isEqualTo("drive#fileList")
        assertThat(page1.str("nextPageToken")).isEqualTo(CloudMockFixtures.Drive.PAGE_TOKEN_NEXT)
        val page1Ids = page1.arr("files").values.map { it.asObject().str("id") }
        assertThat(page1Ids).containsExactly(
            CloudMockFixtures.Drive.FILE_ID_VIDEO,
            CloudMockFixtures.Drive.FILE_ID_IMAGE,
            CloudMockFixtures.Drive.FOLDER_ID_CHILD,
            CloudMockFixtures.Drive.FILE_ID_LOCKED_VIDEO,
            CloudMockFixtures.Drive.FILE_ID_OWNER_DISABLED,
        ).inOrder()

        val page2 = SyntheticJson.parseObject(CloudMockFixtures.Drive.rootFolderChildrenPage2Json)
        assertThat(page2.containsKey("nextPageToken")).isFalse()
        val page2Ids = page2.arr("files").values.map { it.asObject().str("id") }
        assertThat(page2Ids).containsExactly(
            CloudMockFixtures.Drive.FILE_ID_PDF,
            CloudMockFixtures.Drive.FOLDER_ID_EMPTY,
        ).inOrder()
    }

    @Test
    fun `drive child and empty folder listings parse with the expected file counts`() {
        val child = SyntheticJson.parseObject(CloudMockFixtures.Drive.childFolderChildrenJson)
        assertThat(child.arr("files").values.single().asObject().str("id"))
            .isEqualTo(CloudMockFixtures.Drive.FILE_ID_TEXT)
        assertThat(child.containsKey("nextPageToken")).isFalse()

        val empty = SyntheticJson.parseObject(CloudMockFixtures.Drive.emptyFileListJson)
        assertThat(empty.arr("files").values).isEmpty()
        assertThat(empty.str("kind")).isEqualTo("drive#fileList")
    }

    @Test
    fun `drive oauth token fixture only contains clearly synthetic placeholders`() {
        val token = SyntheticJson.parseObject(CloudMockFixtures.Drive.oauthTokenResponseJson)
        assertThat(token.str("access_token")).startsWith("syn-not-a-real-")
        assertThat(token.str("refresh_token")).startsWith("syn-not-a-real-")
        assertThat(token.long("expires_in")).isEqualTo(3600L)
        assertThat(token.str("token_type")).isEqualTo("Bearer")
    }

    @Test
    fun `drive error payloads use the google error envelope with matching http status codes`() {
        val expectedCodes = mapOf(
            "bad_request" to 400,
            "expired_token" to 401,
            "locked_video" to 403,
            "owner_disabled" to 403,
            "insufficient_permissions" to 403,
            "not_found" to 404,
            "rate_limit" to 429,
            "internal" to 500,
            "service_unavailable" to 503,
        )
        val fixtures = CloudMockFixtures.Drive.errorFixtures
        assertThat(fixtures.map { it.reason })
            .containsExactlyElementsIn(expectedCodes.keys)
        fixtures.forEach { fixture ->
            assertThat(fixture.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
            assertThat(fixture.status).isEqualTo(expectedCodes.getValue(fixture.reason))
            val error = SyntheticJson.parseObject(fixture.body).obj("error")
            assertThat(error.long("code")?.toInt()).isEqualTo(fixture.status)
            assertThat(error.str("message")).isNotEmpty()
            assertThat(error.str("status")).isNotEmpty()
            assertThat(error.arr("errors").values).isNotEmpty()
        }
        val locked = SyntheticJson.parseObject(CloudMockFixtures.Drive.errorLockedVideoJson)
            .obj("error").arr("errors").values.single().asObject()
        assertThat(locked.str("reason")).isEqualTo("cannotDownloadFile")
        val ownerDisabled = SyntheticJson.parseObject(CloudMockFixtures.Drive.errorOwnerDisabledJson)
            .obj("error").arr("errors").values.single().asObject()
        assertThat(ownerDisabled.str("reason")).isEqualTo("ownerNotActive")
        val expired = SyntheticJson.parseObject(CloudMockFixtures.Drive.errorExpiredTokenJson)
            .obj("error")
        assertThat(expired.str("status")).isEqualTo("UNAUTHENTICATED")
        assertThat(CloudMockFixtures.Drive.errorRateLimit.header("Retry-After")).isEqualTo("30")
        assertThat(CloudMockFixtures.Drive.errorExpiredToken.header("WWW-Authenticate"))
            .contains("invalid_token")
    }

    // ---------------------------------------------------------------- Dropbox

    @Test
    fun `dropbox shared file metadata is a downloadable file with synthetic identity`() {
        val file = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.sharedFileMetadataJson)
        assertThat(file.str(".tag")).isEqualTo("file")
        assertThat(file.str("id")).isEqualTo(CloudMockFixtures.Dropbox.SHARED_FILE_ID)
        assertThat(file.long("size")).isEqualTo(CloudMockFixtures.Dropbox.SHARED_FILE_SIZE_BYTES)
        assertThat(file.bool("is_downloadable")).isTrue()
        assertThat(file.str("content_hash")).isEqualTo(CloudMockFixtures.Dropbox.CONTENT_HASH)
    }

    @Test
    fun `dropbox restricted file is marked not downloadable`() {
        val file = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.restrictedFileMetadataJson)
        assertThat(file.str("id")).isEqualTo(CloudMockFixtures.Dropbox.RESTRICTED_FILE_ID)
        assertThat(file.bool("is_downloadable")).isFalse()
        assertThat(file.long("size")).isEqualTo(CloudMockFixtures.Dropbox.RESTRICTED_FILE_SIZE_BYTES)
    }

    @Test
    fun `dropbox shared folder listing contains downloadable files a restricted file and a subfolder`() {
        val listing = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.sharedFolderListingJson)
        assertThat(listing.bool("has_more")).isFalse()
        assertThat(listing.str("cursor")).isEqualTo(CloudMockFixtures.Dropbox.CURSOR_FIRST)
        val entries = listing.arr("entries").values.map { it.asObject() }
        assertThat(entries.map { it.str("id") }).containsExactly(
            CloudMockFixtures.Dropbox.FOLDER_VIDEO_ID,
            CloudMockFixtures.Dropbox.FOLDER_NOTES_ID,
            CloudMockFixtures.Dropbox.RESTRICTED_FILE_ID,
            CloudMockFixtures.Dropbox.SUBFOLDER_ID,
        ).inOrder()
        assertThat(entries.map { it.str(".tag") }).containsExactly("file", "file", "file", "folder").inOrder()
        val selectable = entries
            .filter { it.str(".tag") == "file" && it.bool("is_downloadable") == true }
            .mapNotNull { it.long("size") }
        assertThat(selectable)
            .containsExactly(
                CloudMockFixtures.Dropbox.FOLDER_VIDEO_SIZE_BYTES,
                CloudMockFixtures.Dropbox.FOLDER_NOTES_SIZE_BYTES,
            )
            .inOrder()
        val allowed = (selectable.sum() + CloudMockFixtures.Dropbox.SUBFOLDER_FILE_SIZE_BYTES)
        assertThat(allowed).isEqualTo(CloudMockFixtures.Dropbox.SHARED_FOLDER_SELECTABLE_BYTES)
        assertThat(allowed + CloudMockFixtures.Dropbox.RESTRICTED_FILE_SIZE_BYTES)
            .isEqualTo(CloudMockFixtures.Dropbox.SHARED_FOLDER_TOTAL_BYTES_INCLUDING_RESTRICTED)
    }

    @Test
    fun `dropbox folder listing pagination and empty listing fixtures are consistent`() {
        val page1 = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.sharedFolderListingPage1Json)
        assertThat(page1.bool("has_more")).isTrue()
        assertThat(page1.str("cursor")).isEqualTo(CloudMockFixtures.Dropbox.CURSOR_FIRST)
        val page2 = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.sharedFolderListingPage2Json)
        assertThat(page2.bool("has_more")).isFalse()
        assertThat(page2.str("cursor")).isEqualTo(CloudMockFixtures.Dropbox.CURSOR_NEXT)
        assertThat(page1.arr("entries").values.size + page2.arr("entries").values.size)
            .isEqualTo(SyntheticJson.parseObject(CloudMockFixtures.Dropbox.sharedFolderListingJson)
                .arr("entries").values.size)
        val empty = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.emptyFolderListingJson)
        assertThat(empty.arr("entries").values).isEmpty()
        val subfolder = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.subfolderListingJson)
        assertThat(subfolder.arr("entries").values.single().asObject().str("id"))
            .isEqualTo(CloudMockFixtures.Dropbox.SUBFOLDER_FILE_ID)
    }

    @Test
    fun `dropbox shared link metadata envelopes distinguish files and folders`() {
        val fileLink = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.sharedFileLinkMetadataJson)
        assertThat(fileLink.obj("metadata").str(".tag")).isEqualTo("file")
        assertThat(fileLink.obj("link_permissions").bool("allow_download")).isTrue()
        val folderLink = SyntheticJson.parseObject(CloudMockFixtures.Dropbox.sharedFolderLinkMetadataJson)
        assertThat(folderLink.obj("metadata").str(".tag")).isEqualTo("folder")
        assertThat(CloudMockFixtures.Dropbox.sharedFileLinkUrl)
            .startsWith("https://www.dropbox.example.invalid/s/syn-not-a-real-shared-link-file-0001/")
        assertThat(CloudMockFixtures.Dropbox.sharedFolderLinkUrl)
            .startsWith("https://www.dropbox.example.invalid/s/syn-not-a-real-shared-link-folder-0001?")
    }

    @Test
    fun `dropbox zip and file downloads carry synthetic bytes and api result headers`() {
        val zip = CloudMockFixtures.Dropbox.zipDownloadResponse
        assertThat(zip.status).isEqualTo(200)
        assertThat(zip.contentType).isEqualTo("application/zip")
        val bytes = zip.bodyBytes
        assertThat(bytes).hasLength(22)
        assertThat(bytes.copyOfRange(0, 4)).isEqualTo(byteArrayOf(0x50, 0x4b, 0x05, 0x06))
        val zipHeader = SyntheticJson.parseObject(zip.header("Dropbox-API-Result")!!)
        assertThat(zipHeader.obj("metadata").str(".tag")).isEqualTo("folder")
        assertThat(zipHeader.obj("metadata").str("id")).isEqualTo(CloudMockFixtures.Dropbox.SHARED_FOLDER_ID)

        val file = CloudMockFixtures.Dropbox.fileDownloadResponse
        assertThat(file.status).isEqualTo(200)
        assertThat(file.contentType).isEqualTo("application/octet-stream")
        assertThat(file.body).isEqualTo(CloudMockFixtures.Dropbox.SYNTHETIC_DOWNLOAD_BODY)
        val fileHeader = SyntheticJson.parseObject(file.header("Dropbox-API-Result")!!)
        assertThat(fileHeader.str("id")).isEqualTo(CloudMockFixtures.Dropbox.SHARED_FILE_ID)
    }

    @Test
    fun `dropbox error payloads use error_summary and error tag shapes with the documented statuses`() {
        val expectedStatuses = mapOf(
            "bad_request" to 400,
            "expired_token" to 401,
            "access_denied" to 403,
            "restricted_path" to 409,
            "expired_shared_link" to 409,
            "not_found" to 409,
            "not_found_http" to 404,
            "rate_limit" to 429,
            "internal" to 500,
            "service_unavailable" to 503,
        )
        val fixtures = CloudMockFixtures.Dropbox.errorFixtures
        assertThat(fixtures.map { it.reason })
            .containsExactlyElementsIn(expectedStatuses.keys)
        fixtures.forEach { fixture ->
            assertThat(fixture.provider).isEqualTo(CloudProvider.DROPBOX)
            assertThat(fixture.status).isEqualTo(expectedStatuses.getValue(fixture.reason))
            val body = SyntheticJson.parseObject(fixture.body)
            assertThat(body.str("error_summary")).isNotEmpty()
            assertThat(body.obj("error").str(".tag")).isNotEmpty()
        }
        assertThat(SyntheticJson.parseObject(CloudMockFixtures.Dropbox.errorRestrictedPathJson)
            .obj("error").obj("path").str(".tag")).isEqualTo("insufficient_permissions")
        assertThat(SyntheticJson.parseObject(CloudMockFixtures.Dropbox.errorNotFoundJson)
            .obj("error").obj("path").str(".tag")).isEqualTo("not_found")
        assertThat(CloudMockFixtures.Dropbox.errorRateLimit.header("Retry-After")).isEqualTo("60")
    }

    // ---------------------------------------------------------------- MEGA

    @Test
    fun `mega login fixture is array shaped and uses only synthetic placeholders`() {
        val login = SyntheticJson.parseArray(CloudMockFixtures.Mega.loginResponseJson).values.single().asObject()
        assertThat(login.long("ok")).isEqualTo(1L)
        assertThat(login.str("sessid")).isEqualTo(CloudMockFixtures.Mega.SESSION_PLACEHOLDER)
        assertThat(login.str("sessid")).startsWith("syn-not-a-real-")
        assertThat(CloudMockFixtures.Mega.SYNTHETIC_EMAIL).endsWith("@example.invalid")
        assertThat(CloudMockFixtures.Mega.EXPIRED_ACCOUNT_EMAIL).endsWith("@example.invalid")
        assertThat(CloudMockFixtures.Mega.RESTRICTED_ACCOUNT_EMAIL).endsWith("@example.invalid")
    }

    @Test
    fun `mega node listing contains folders and files with the handles resolvers must find`() {
        val rootEnvelope = SyntheticJson.parseArray(CloudMockFixtures.Mega.fetchNodesResponseJson)
            .values.single().asObject()
        val nodes = rootEnvelope.arr("f").values.map { it.asObject() }
        assertThat(nodes).hasSize(8)

        val folders = nodes.filter { it.long("t") == 1L }
        val files = nodes.filter { it.long("t") == 0L }
        assertThat(folders.map { it.str("h") }).containsExactly(
            CloudMockFixtures.Mega.ROOT_FOLDER_HANDLE,
            CloudMockFixtures.Mega.CHILD_FOLDER_HANDLE,
            CloudMockFixtures.Mega.EMPTY_FOLDER_HANDLE,
        ).inOrder()
        assertThat(files.map { it.str("h") }).containsExactly(
            CloudMockFixtures.Mega.FILE_VIDEO_ONE_HANDLE,
            CloudMockFixtures.Mega.FILE_VIDEO_TWO_HANDLE,
            CloudMockFixtures.Mega.FILE_ZERO_BYTE_HANDLE,
            CloudMockFixtures.Mega.FILE_PHOTO_HANDLE,
            CloudMockFixtures.Mega.FILE_ARCHIVE_HANDLE,
        ).inOrder()

        val root = folders.single { it.str("h") == CloudMockFixtures.Mega.ROOT_FOLDER_HANDLE }
        assertThat(root.str("p")).isEmpty()
        assertThat(root.obj("a").str("n")).isEqualTo("Synthetic Folder")
        assertThat(folders.single { it.str("h") == CloudMockFixtures.Mega.CHILD_FOLDER_HANDLE }.str("p"))
            .isEqualTo(CloudMockFixtures.Mega.ROOT_FOLDER_HANDLE)
        assertThat(files.single { it.str("h") == CloudMockFixtures.Mega.FILE_VIDEO_ONE_HANDLE }
            .obj("a").str("n")).isEqualTo("Synthetic Video One.mp4")
        assertThat(files.single { it.str("h") == CloudMockFixtures.Mega.FILE_ZERO_BYTE_HANDLE }
            .obj("a").long("s")).isEqualTo(0L)
    }

    @Test
    fun `mega folder size totals match the node sizes in the listing`() {
        val mega = CloudMockFixtures.Mega
        val nodes = SyntheticJson.parseArray(mega.fetchNodesResponseJson)
            .values.single().asObject().arr("f").values.map { it.asObject() }

        fun fileSize(handle: String): Long =
            nodes.single { it.str("h") == handle }.obj("a").long("s")!!

        assertThat(fileSize(mega.FILE_VIDEO_ONE_HANDLE)).isEqualTo(mega.VIDEO_ONE_SIZE_BYTES)
        assertThat(fileSize(mega.FILE_VIDEO_TWO_HANDLE)).isEqualTo(mega.VIDEO_TWO_SIZE_BYTES)
        assertThat(fileSize(mega.FILE_PHOTO_HANDLE)).isEqualTo(mega.PHOTO_SIZE_BYTES)
        assertThat(fileSize(mega.FILE_ARCHIVE_HANDLE)).isEqualTo(mega.ARCHIVE_SIZE_BYTES)

        fun directBytes(parent: String): Long = nodes
            .filter { it.long("t") == 0L && it.str("p") == parent }
            .sumOf { it.obj("a").long("s") ?: 0L }

        val rootDirect = directBytes(mega.ROOT_FOLDER_HANDLE)
        val childBytes = directBytes(mega.CHILD_FOLDER_HANDLE)
        assertThat(rootDirect).isEqualTo(mega.ROOT_FOLDER_DIRECT_BYTES)
        assertThat(childBytes).isEqualTo(mega.CHILD_FOLDER_BYTES)
        assertThat(rootDirect + childBytes).isEqualTo(mega.ROOT_FOLDER_TOTAL_BYTES)
        assertThat(directBytes(mega.EMPTY_FOLDER_HANDLE)).isEqualTo(mega.EMPTY_FOLDER_TOTAL_BYTES)
    }

    @Test
    fun `mega empty listing and download link response fixtures are consistent`() {
        val empty = SyntheticJson.parseArray(CloudMockFixtures.Mega.emptyNodesResponseJson)
            .values.single().asObject()
        assertThat(empty.arr("f").values).isEmpty()

        val link = SyntheticJson.parseArray(CloudMockFixtures.Mega.fileDownloadLinkResponseJson)
            .values.single().asObject()
        assertThat(link.str("g")).isEqualTo(CloudMockFixtures.Mega.fileDownloadUrl)
        assertThat(link.long("s")).isEqualTo(CloudMockFixtures.Mega.VIDEO_ONE_SIZE_BYTES)
        assertThat(link.str("at")).startsWith("syn-not-a-real-")
    }

    @Test
    fun `mega error payloads carry the documented negative error codes`() {
        val expectedCodes = mapOf(
            "bad_request" to -2L,
            "expired" to -8L,
            "restricted" to -9L,
            "decryption_key" to -11L,
            "not_found" to -5L,
            "rate_limit" to -4L,
            "internal" to -1L,
            "service_unavailable" to -14L,
        )
        val fixtures = CloudMockFixtures.Mega.errorFixtures
        assertThat(fixtures.map { it.reason })
            .containsExactlyElementsIn(expectedCodes.keys)
        fixtures.forEach { fixture ->
            assertThat(fixture.provider).isEqualTo(CloudProvider.MEGA)
            val error = SyntheticJson.parseArray(fixture.body).values.single().asObject()
            assertThat(error.long("e")).isEqualTo(expectedCodes.getValue(fixture.reason))
        }
        assertThat(CloudMockFixtures.Mega.errorFixtures.associate { it.reason to it.status })
            .containsExactly(
                "bad_request", 400,
                "expired", 401,
                "restricted", 403,
                "decryption_key", 403,
                "not_found", 404,
                "rate_limit", 429,
                "internal", 500,
                "service_unavailable", 503,
            )
        assertThat(CloudMockFixtures.Mega.errorRateLimit.header("Retry-After")).isEqualTo("30")
    }

    @Test
    fun `every canned response header is a single-line value that okhttp accepts`() {
        val responses = CloudMockFixtures.defaultRoutes.map { it.response } +
            CloudMockFixtures.Dropbox.paginatedFolderRoutes.map { it.response } +
            listOf(
                CloudMockFixtures.Drive.mediaVideoResponse,
                CloudMockFixtures.Dropbox.zipDownloadResponse,
                CloudMockFixtures.Dropbox.fileDownloadResponse,
                CloudMockFixtures.Mega.mediaDownloadResponse,
            )
        responses.forEach { response ->
            response.headers.forEach { (name, value) ->
                assertThat(name).isNotEmpty()
                assertThat(value).doesNotContain("\r")
                assertThat(value).doesNotContain("\n")
            }
        }
        val compact = CloudMockFixtures.singleLineJson(CloudMockFixtures.Dropbox.zipDownloadApiResultHeaderJson)
        assertThat(compact).doesNotContain("\n")
        assertThat(SyntheticJson.parseObject(compact).obj("metadata").str(".tag")).isEqualTo("folder")
        val fileHeader = CloudMockFixtures.Dropbox.fileDownloadResponse.header("Dropbox-API-Result")!!
        assertThat(SyntheticJson.parseObject(fileHeader).str("id"))
            .isEqualTo(CloudMockFixtures.Dropbox.SHARED_FILE_ID)
    }

    // ---------------------------------------------------------------- router behaviour

    @Test
    fun `router routes are uniquely named and their hosts match the declared provider`() {
        val routes = CloudMockFixtures.defaultRoutes
        val names = routes.map { it.name }
        assertThat(names).containsNoDuplicates()
        assertThat(names).isNotEmpty()
        assertThat(CloudMockFixtures.providerForUrl("https://www.googleapis.com/"))
            .isEqualTo(CloudProvider.GOOGLE_DRIVE)
        routes.forEach { route ->
            route.host?.let { host ->
                if (host.endsWith(CloudMockFixtures.SYNTHETIC_HOST_SUFFIX)) {
                    // Synthetic content host shared by Drive webContentLink and MEGA download URLs.
                    assertThat(host).isEqualTo("downloads.example.invalid")
                } else {
                    assertThat(CloudMockFixtures.providerForUrl("https://$host/"))
                        .isEqualTo(route.provider)
                }
            }
        }
        assertThat(CloudMockFixtures.providerForUrl("https://api.dropboxapi.com/")).isEqualTo(CloudProvider.DROPBOX)
        assertThat(CloudMockFixtures.providerForUrl("https://content.dropboxapi.com/")).isEqualTo(CloudProvider.DROPBOX)
        assertThat(CloudMockFixtures.providerForUrl("https://g.api.mega.co.nz/")).isEqualTo(CloudProvider.MEGA)
        assertThat(CloudMockFixtures.providerForUrl("https://example.invalid/")).isNull()
    }

    @Test
    fun `router error routes serve the documented statuses and every json route body parses`() {
        val malformedBodies = CloudMockFixtures.allMalformedFixtures.values
            .flatMap { it.values }
            .toSet()
        CloudMockFixtures.defaultRoutes.forEach { route ->
            val response = route.response
            val isJson = response.contentType?.startsWith("application/json") == true
            if (isJson && response.status >= 400) {
                assertThat(SyntheticJson.isValid(response.body))
                    .isTrue()
            }
            if (isJson && response.body.isNotBlank() && response.body !in malformedBodies) {
                assertThat(SyntheticJson.isValid(response.body))
                    .isTrue()
            }
            assertThat(response.status).isAtLeast(200)
        }
        val errorRoutes = CloudMockFixtures.defaultRoutes.filter { it.response.status >= 400 }
        assertThat(errorRoutes.map { it.name }).isNotEmpty()
    }

    @Test
    fun `canned okhttp client serves drive metadata media and session errors without network`() {
        val router = CloudMockFixtures.router()
        val client = router.okHttpClient()
        val drive = CloudMockFixtures.Drive

        val metadata = client.get("${drive.API_BASE}/drive/v3/files/${drive.FILE_ID_VIDEO}", drive.SYNTHETIC_ACCESS_TOKEN)
        assertThat(metadata.code).isEqualTo(200)
        assertThat(metadata.header("Content-Type")).startsWith("application/json")
        assertThat(metadata.body!!.string()).contains("\"mimeType\": \"video/mp4\"")

        val media = client.get(
            "${drive.API_BASE}/drive/v3/files/${drive.FILE_ID_VIDEO}?alt=media",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(media.code).isEqualTo(200)
        assertThat(media.header("Content-Type")).isEqualTo(drive.MP4_MIME_TYPE)
        assertThat(media.body!!.string()).isEqualTo(drive.SYNTHETIC_MEDIA_BODY)
        assertThat(media.header("Content-Disposition")).contains("Synthetic Demo Video.mp4")

        val expired = client.get(
            "${drive.API_BASE}/drive/v3/files/${drive.FILE_ID_VIDEO}",
            drive.EXPIRED_ACCESS_TOKEN,
        )
        assertThat(expired.code).isEqualTo(401)
        assertThat(expired.body!!.string()).contains("UNAUTHENTICATED")

        val lockedMedia = client.get(
            "${drive.API_BASE}/drive/v3/files/${drive.FILE_ID_LOCKED_VIDEO}?alt=media",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(lockedMedia.code).isEqualTo(403)
        assertThat(lockedMedia.body!!.string()).contains("cannotDownloadFile")

        val lockedMetadata = client.get(
            "${drive.API_BASE}/drive/v3/files/${drive.FILE_ID_LOCKED_VIDEO}",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(lockedMetadata.code).isEqualTo(200)
        assertThat(lockedMetadata.body!!.string()).contains("\"canDownload\": false")

        val ownerDisabledMedia = client.get(
            "${drive.API_BASE}/drive/v3/files/${drive.FILE_ID_OWNER_DISABLED}?alt=media",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(ownerDisabledMedia.code).isEqualTo(403)
        assertThat(ownerDisabledMedia.body!!.string()).contains("ownerNotActive")

        val childListing = client.get(
            "${drive.API_BASE}/drive/v3/files?q='${drive.FOLDER_ID_CHILD}'+in+parents",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(childListing.code).isEqualTo(200)
        assertThat(childListing.body!!.string()).contains(drive.FILE_ID_TEXT)

        val page2 = client.get(
            "${drive.API_BASE}/drive/v3/files?q='${drive.FOLDER_ID_ROOT}'+in+parents&pageToken=${drive.PAGE_TOKEN_NEXT}",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(page2.code).isEqualTo(200)
        assertThat(page2.body!!.string()).contains(drive.FILE_ID_PDF)

        val malformed = client.get(
            "${drive.API_BASE}/drive/v3/files/${drive.FILE_ID_MALFORMED}",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(malformed.code).isEqualTo(200)
        assertThat(SyntheticJson.isValid(malformed.body!!.string())).isFalse()

        val missing = client.get(
            "${drive.API_BASE}/drive/v3/files/${drive.FILE_ID_MISSING}",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(missing.code).isEqualTo(404)

        val webContent = client.get(
            "https://downloads.example.invalid/drive/uc?id=${drive.FILE_ID_VIDEO}&export=download",
            drive.SYNTHETIC_ACCESS_TOKEN,
        )
        assertThat(webContent.code).isEqualTo(200)
        assertThat(webContent.body!!.string()).isEqualTo(drive.SYNTHETIC_MEDIA_BODY)

        assertThat(router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `canned okhttp client serves dropbox shared link folder zip and restricted flows`() {
        val router = CloudMockFixtures.router()
        val client = router.okHttpClient()
        val dropbox = CloudMockFixtures.Dropbox

        val expiredLink = client.postJson(
            "${dropbox.API_BASE}/2/sharing/get_shared_link_metadata",
            """{"url": "${dropbox.expiredSharedLinkUrl}"}""",
        )
        assertThat(expiredLink.code).isEqualTo(409)
        assertThat(expiredLink.body!!.string()).contains("shared_link_not_found")

        val folderLink = client.postJson(
            "${dropbox.API_BASE}/2/sharing/get_shared_link_metadata",
            """{"url": "${dropbox.sharedFolderLinkUrl}"}""",
        )
        assertThat(folderLink.code).isEqualTo(200)
        assertThat(folderLink.body!!.string()).contains("\".tag\": \"folder\"")

        val restrictedLink = client.postJson(
            "${dropbox.API_BASE}/2/sharing/get_shared_link_metadata",
            """{"url": "${dropbox.restrictedSharedLinkUrl}"}""",
        )
        assertThat(restrictedLink.code).isEqualTo(403)
        assertThat(restrictedLink.body!!.string()).contains("shared_link_access_denied")

        val listing = client.postJson(
            "${dropbox.API_BASE}/2/files/list_folder",
            """{"path": "${dropbox.SHARED_FOLDER_ID}"}""",
        )
        assertThat(listing.code).isEqualTo(200)
        val listingBody = listing.body!!.string()
        assertThat(listingBody).contains(dropbox.FOLDER_VIDEO_ID)
        assertThat(listingBody).contains(dropbox.RESTRICTED_FILE_ID)

        val zip = client.postJson(
            "${dropbox.CONTENT_BASE}/2/files/download_zip",
            """{"path": "${dropbox.SHARED_FOLDER_ID}"}""",
        )
        assertThat(zip.code).isEqualTo(200)
        assertThat(zip.header("Content-Type")).isEqualTo("application/zip")
        val zipBytes = zip.body!!.bytes()
        assertThat(zipBytes.copyOfRange(0, 4)).isEqualTo(byteArrayOf(0x50, 0x4b, 0x05, 0x06))
        val zipHeader = SyntheticJson.parseObject(zip.header("Dropbox-API-Result")!!)
        assertThat(zipHeader.obj("metadata").str(".tag")).isEqualTo("folder")

        val restrictedDownload = client.post(
            "${dropbox.CONTENT_BASE}/2/files/download",
            """{"path": "${dropbox.RESTRICTED_FILE_ID}"}""",
            dropbox.SYNTHETIC_ACCESS_TOKEN,
            mapOf("Dropbox-API-Arg" to """{"path": "${dropbox.RESTRICTED_FILE_ID}"}"""),
        )
        assertThat(restrictedDownload.code).isEqualTo(409)
        assertThat(restrictedDownload.body!!.string()).contains("insufficient_permissions")

        val fileDownload = client.postJson(
            "${dropbox.CONTENT_BASE}/2/files/download",
            """{"path": "${dropbox.SHARED_FILE_ID}"}""",
        )
        assertThat(fileDownload.code).isEqualTo(200)
        assertThat(fileDownload.header("Content-Type")).isEqualTo("application/octet-stream")
        assertThat(fileDownload.body!!.string()).isEqualTo(dropbox.SYNTHETIC_DOWNLOAD_BODY)

        val expiredSession = client.post(
            "${dropbox.API_BASE}/2/files/list_folder",
            """{"path": ""}""",
            dropbox.EXPIRED_ACCESS_TOKEN,
        )
        assertThat(expiredSession.code).isEqualTo(401)
        assertThat(expiredSession.body!!.string()).contains("expired_access_token")

        assertThat(router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `canned okhttp client serves mega login nodes download link and media flows`() {
        val router = CloudMockFixtures.router()
        val client = router.okHttpClient()
        val mega = CloudMockFixtures.Mega

        val login = client.postJson(
            "${mega.API_BASE}/cs?domain=example.invalid",
            """[{"a":"us","user":"${mega.SYNTHETIC_EMAIL}","uh":"${mega.USER_HANDLE_PLACEHOLDER}"}]""",
        )
        assertThat(login.code).isEqualTo(200)
        val loginBody = SyntheticJson.parseArray(login.body!!.string()).values.single().asObject()
        assertThat(loginBody.str("sessid")).isEqualTo(mega.SESSION_PLACEHOLDER)

        val expiredLogin = client.postJson(
            "${mega.API_BASE}/cs?domain=example.invalid",
            """[{"a":"us","user":"${mega.EXPIRED_ACCOUNT_EMAIL}","uh":"${mega.USER_HANDLE_PLACEHOLDER}"}]""",
        )
        assertThat(expiredLogin.code).isEqualTo(401)
        assertThat(SyntheticJson.parseArray(expiredLogin.body!!.string())
            .values.single().asObject().long("e")).isEqualTo(-8L)

        val restrictedLogin = client.postJson(
            "${mega.API_BASE}/cs?domain=example.invalid",
            """[{"a":"us","user":"${mega.RESTRICTED_ACCOUNT_EMAIL}","uh":"${mega.USER_HANDLE_PLACEHOLDER}"}]""",
        )
        assertThat(restrictedLogin.code).isEqualTo(403)
        assertThat(SyntheticJson.parseArray(restrictedLogin.body!!.string())
            .values.single().asObject().long("e")).isEqualTo(-9L)

        val nodes = client.postJson(
            "${mega.API_BASE}/cs?domain=example.invalid&sid=${mega.SESSION_PLACEHOLDER}",
            """[{"a":"f","c":1}]""",
        )
        assertThat(nodes.code).isEqualTo(200)
        val nodeList = SyntheticJson.parseArray(nodes.body!!.string())
            .values.single().asObject().arr("f").values
        assertThat(nodeList).hasSize(8)

        val downloadLink = client.postJson(
            "${mega.API_BASE}/cs?domain=example.invalid&sid=${mega.SESSION_PLACEHOLDER}",
            """[{"a":"g","g":1,"n":"${mega.FILE_VIDEO_ONE_HANDLE}"}]""",
        )
        assertThat(downloadLink.code).isEqualTo(200)
        assertThat(downloadLink.body!!.string()).contains("syn-not-a-real-token-0003")

        val restrictedLink = client.postJson(
            "${mega.API_BASE}/cs?domain=example.invalid&sid=${mega.SESSION_PLACEHOLDER}",
            """[{"a":"g","g":1,"n":"${mega.RESTRICTED_FILE_HANDLE}"}]""",
        )
        assertThat(restrictedLink.code).isEqualTo(403)
        assertThat(SyntheticJson.parseArray(restrictedLink.body!!.string())
            .values.single().asObject().long("e")).isEqualTo(-11L)

        val expiredSession = client.postJson(
            "${mega.API_BASE}/cs?domain=example.invalid&sid=${mega.EXPIRED_SESSION_PLACEHOLDER}",
            """[{"a":"f","c":1}]""",
        )
        assertThat(expiredSession.code).isEqualTo(401)
        assertThat(SyntheticJson.parseArray(expiredSession.body!!.string())
            .values.single().asObject().long("e")).isEqualTo(-8L)

        val media = client.get(mega.fileDownloadUrl)
        assertThat(media.code).isEqualTo(200)
        assertThat(media.header("Content-Type")).isEqualTo("video/mp4")
        assertThat(media.body!!.string()).isEqualTo(mega.SYNTHETIC_DOWNLOAD_BODY)

        assertThat(router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `router records requests returns provider shaped 404 for unmatched calls and can clear records`() {
        val router = CloudMockFixtures.router()
        val driveUnknown = router.handle(
            CloudMockRequest("GET", "https://www.googleapis.com/drive/v3/files/syn_unknown_file"),
        )
        assertThat(driveUnknown.status).isEqualTo(404)
        assertThat(SyntheticJson.parseObject(driveUnknown.body).obj("error").str("status"))
            .isEqualTo("NOT_FOUND")

        val dropboxUnknown = router.handle(
            CloudMockRequest("POST", "https://api.dropboxapi.com/2/files/unknown_endpoint", body = "{}"),
        )
        assertThat(dropboxUnknown.status).isEqualTo(404)
        assertThat(SyntheticJson.parseObject(dropboxUnknown.body).str("error_summary"))
            .contains("not_found")

        val megaUnknown = router.handle(
            CloudMockRequest("POST", "https://g.api.mega.co.nz/cs?sid=syn_unknown", body = """[{"a":"zz"}]"""),
        )
        assertThat(megaUnknown.status).isEqualTo(404)
        assertThat(SyntheticJson.parseArray(megaUnknown.body).values.single().asObject().long("e"))
            .isEqualTo(-5L)

        val otherUnknown = router.handle(CloudMockRequest("GET", "https://example.invalid/anything"))
        assertThat(otherUnknown.status).isEqualTo(404)
        assertThat(SyntheticJson.isValid(otherUnknown.body)).isTrue()

        assertThat(router.requests).hasSize(4)
        assertThat(router.unmatchedRequests).hasSize(4)
        assertThat(router.responseFor(CloudMockRequest("GET", "https://example.invalid/anything")))
            .isNull()

        router.clearRecords()
        assertThat(router.requests).isEmpty()
        assertThat(router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `paginated dropbox route set serves both pages`() {
        val router = CloudMockFixtures.router(CloudMockFixtures.Dropbox.paginatedFolderRoutes)
        val firstPage = router.handle(
            CloudMockRequest("POST", "https://api.dropboxapi.com/2/files/list_folder", body = """{"path": ""}"""),
        )
        assertThat(firstPage.status).isEqualTo(200)
        assertThat(SyntheticJson.parseObject(firstPage.body).bool("has_more")).isTrue()
        val secondPage = router.handle(
            CloudMockRequest(
                "POST",
                "https://api.dropboxapi.com/2/files/list_folder/continue",
                body = """{"cursor": "${CloudMockFixtures.Dropbox.CURSOR_FIRST}"}""",
            ),
        )
        assertThat(secondPage.status).isEqualTo(200)
        assertThat(SyntheticJson.parseObject(secondPage.body).bool("has_more")).isFalse()
        assertThat(router.unmatchedRequests).isEmpty()
    }

    // ---------------------------------------------------------------- synthetic-only hygiene

    @Test
    fun `no fixture embeds real-looking credentials or non-reserved urls`() {
        val forbidden = listOf(
            "ya29.",
            "AIza",
            "BEGIN PRIVATE KEY",
            "googleusercontent.com",
            "google.com",
            "gmail.com",
            "dropbox.com",
            "mega.nz",
            "mega.co.nz",
            "1drv.ms",
        )
        val urlPattern = Regex("https?://([^/\"\\\\\\s]+)")
        val fixtures = CloudMockFixtures.allJsonFixtures.values.flatMap { it.entries }
        assertThat(fixtures).isNotEmpty()
        fixtures.forEach { (name, body) ->
            forbidden.forEach { needle ->
                assertThat(body.lowercase()).doesNotContain(needle.lowercase())
            }
            assertThat(body.contains("\n\t")).isFalse()
            urlPattern.findAll(body).forEach { match ->
                val host = match.groupValues[1]
                assertThat(host).endsWith(".example.invalid")
                assertThat(name).isNotEmpty()
            }
        }
        val extraBodies = listOf(
            CloudMockFixtures.Drive.oauthTokenResponseJson,
            CloudMockFixtures.Dropbox.zipDownloadApiResultHeaderJson,
            CloudMockFixtures.Mega.fileDownloadUrl,
            CloudMockFixtures.Dropbox.sharedFileLinkUrl,
            CloudMockFixtures.Dropbox.sharedFolderLinkUrl,
            CloudMockFixtures.Dropbox.expiredSharedLinkUrl,
            CloudMockFixtures.Dropbox.restrictedSharedLinkUrl,
            CloudMockFixtures.Mega.SYNTHETIC_DOWNLOAD_BODY,
            CloudMockFixtures.Drive.SYNTHETIC_MEDIA_BODY,
        )
        extraBodies.forEach { body ->
            forbidden.forEach { needle ->
                assertThat(body.lowercase()).doesNotContain(needle.lowercase())
            }
            urlPattern.findAll(body).forEach { match ->
                assertThat(match.groupValues[1]).endsWith(".example.invalid")
            }
        }
    }

    @Test
    fun `synthetic placeholders follow the syn-not-a-real convention`() {
        val placeholders = listOf(
            CloudMockFixtures.Drive.SYNTHETIC_ACCESS_TOKEN,
            CloudMockFixtures.Drive.SYNTHETIC_REFRESH_TOKEN,
            CloudMockFixtures.Drive.EXPIRED_ACCESS_TOKEN,
            CloudMockFixtures.Dropbox.SYNTHETIC_ACCESS_TOKEN,
            CloudMockFixtures.Dropbox.EXPIRED_ACCESS_TOKEN,
            CloudMockFixtures.Dropbox.SHARED_FILE_LINK_TOKEN,
            CloudMockFixtures.Dropbox.SHARED_FOLDER_LINK_TOKEN,
            CloudMockFixtures.Mega.SESSION_PLACEHOLDER,
            CloudMockFixtures.Mega.EXPIRED_SESSION_PLACEHOLDER,
            CloudMockFixtures.Mega.RESTRICTED_SESSION_PLACEHOLDER,
            CloudMockFixtures.Mega.DOWNLOAD_TOKEN_PLACEHOLDER,
        )
        placeholders.forEach { token ->
            assertThat(token).startsWith("syn-not-a-real-")
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun OkHttpClient.get(url: String, bearer: String? = null) =
        newCall(
            Request.Builder()
                .url(url)
                .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
                .get()
                .build(),
        ).execute()

    private fun OkHttpClient.postJson(url: String, body: String) =
        post(url, body, CloudMockFixtures.Dropbox.SYNTHETIC_ACCESS_TOKEN)

    private fun OkHttpClient.post(
        url: String,
        body: String,
        bearer: String? = null,
        headers: Map<String, String> = emptyMap(),
    ) = newCall(
        Request.Builder()
            .url(url)
            .apply {
                if (bearer != null) header("Authorization", "Bearer $bearer")
                headers.forEach { (name, value) -> header(name, value) }
            }
            .post(body.toRequestBody(jsonMediaType))
            .build(),
    ).execute()
}

private fun SyntheticJsonValue.Obj.str(key: String): String? =
    (this[key] as? SyntheticJsonValue.Str)?.value

private fun SyntheticJsonValue.Obj.long(key: String): Long? =
    (this[key] as? SyntheticJsonValue.Num)?.longOrNull

private fun SyntheticJsonValue.Obj.bool(key: String): Boolean? =
    (this[key] as? SyntheticJsonValue.Bool)?.value

private fun SyntheticJsonValue.Obj.obj(key: String): SyntheticJsonValue.Obj =
    requireNotNull(this[key] as? SyntheticJsonValue.Obj) { "Expected object at '$key'" }

private fun SyntheticJsonValue.Obj.arr(key: String): SyntheticJsonValue.Arr =
    requireNotNull(this[key] as? SyntheticJsonValue.Arr) { "Expected array at '$key'" }
