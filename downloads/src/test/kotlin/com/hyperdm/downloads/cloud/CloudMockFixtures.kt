package com.hyperdm.downloads.cloud

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.util.Collections

/**
 * Synthetic mock HTTP fixtures for the Wave 12 cloud resolvers (Google Drive, Dropbox, MEGA).
 *
 * ## Safety invariants
 * - Zero real OAuth/MEGA tokens, zero real accounts/emails, zero real signed URLs. Every synthetic
 *   credential is a clearly fake placeholder (`syn-not-a-real-...`) and every URL embedded in a
 *   fixture body uses a reserved `.example.invalid` host.
 * - No network is used. [CloudMockRouter] serves canned OkHttp responses through an application
 *   interceptor, matching the existing `:downloads` unit-test convention
 *   (`DirectTransferHttpTest`, `HttpClientHeadTest`); `:downloads` unit tests have no MockWebServer
 *   dependency and its build file is owned by the Warp Captain.
 * - Google Drive follows decision H4: configurable OAuth client id plus mock fixtures only. No
 *   live Drive call is exercised or claimed.
 *
 * ## Shape fidelity
 * Payloads are **synthetic approximations** of each provider's public JSON shapes, not captured
 * traffic. Where a real provider differs (for example MEGA's encrypted node/size encoding, Drive's
 * owner-disabled reason code, or Dropbox's mix of HTTP 404/409 endpoint errors), the fixture is
 * documented next to its definition. Resolver tests must treat these fixtures as the mocked wire
 * contract and must not present them as evidence of live-service compatibility.
 */
/**
 * Compacts a pretty-printed fixture into single-line JSON suitable for an HTTP header value.
 *
 * OkHttp rejects header values containing CR/LF, so multi-line payloads such as Dropbox's
 * `Dropbox-API-Result` header must be compacted before they are served or asserted.
 *
 * This is deliberately a top-level function rather than a member of [CloudMockFixtures]: the
 * nested provider objects build header values in their own initializers, and calling back into
 * `CloudMockFixtures.<clinit>` from there re-enters that object while the provider's fixture map
 * is still null (a real `ExceptionInInitializerError` seen in the first test run).
 */
internal fun compactJsonHeader(json: String): String =
    json.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

object CloudMockFixtures {
    const val JSON_CONTENT_TYPE = "application/json; charset=utf-8"
    const val SYNTHETIC_HOST_SUFFIX = ".example.invalid"

    /**
     * Public alias of [compactJsonHeader] for resolver tests that assert header values.
     * It has no dependency on this object's initialization.
     */
    fun singleLineJson(json: String): String = compactJsonHeader(json)

    /** Reserved RFC 2606 domain fragment used by every synthetic URL in fixture bodies. */
    const val SYNTHETIC_DOMAIN = "example.invalid"

    fun router(routes: List<CloudMockRoute> = defaultRoutes): CloudMockRouter = CloudMockRouter(routes)

    fun okHttpClient(routes: List<CloudMockRoute> = defaultRoutes): OkHttpClient =
        CloudMockRouter(routes).okHttpClient()

    fun providerForUrl(url: String): CloudProvider? {
        val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?').lowercase()
        return when {
            host == "googleapis.com" || host.endsWith(".googleapis.com") -> CloudProvider.GOOGLE_DRIVE
            host == "dropboxapi.com" || host.endsWith(".dropboxapi.com") -> CloudProvider.DROPBOX
            host == "mega.co.nz" || host.endsWith(".mega.co.nz") -> CloudProvider.MEGA
            else -> null
        }
    }

    /** Provider-shaped 404 used when a test issues a request no synthetic route covers. */
    fun fallbackNotFound(request: CloudMockRequest): CloudMockResponse = when (providerForUrl(request.url)) {
        CloudProvider.GOOGLE_DRIVE -> CloudMockResponse(
            status = 404,
            body = """
                {
                  "error": {
                    "code": 404,
                    "message": "Synthetic fixture route not found.",
                    "errors": [
                      {
                        "domain": "global",
                        "reason": "notFound",
                        "message": "No synthetic Google Drive fixture route matched this request.",
                        "locationType": "parameter",
                        "location": "route"
                      }
                    ],
                    "status": "NOT_FOUND"
                  }
                }
            """.trimIndent(),
        )
        CloudProvider.DROPBOX -> CloudMockResponse(404, Dropbox.errorNotFoundHttpJson)
        CloudProvider.MEGA -> CloudMockResponse(404, Mega.errorNotFoundJson)
        null -> CloudMockResponse(
            status = 404,
            body = """
                {
                  "error": {
                    "code": 404,
                    "message": "No synthetic cloud fixture route matched this request.",
                    "status": "NOT_FOUND"
                  }
                }
            """.trimIndent(),
        )
    }

    /** Google Drive v3 mock payloads (synthetic approximations, decision H4 mock-only). */
    object Drive {
        const val API_BASE = "https://www.googleapis.com"
        const val OAUTH_BASE = "https://oauth2.googleapis.com"
        const val FILE_ID_VIDEO = "syn_drive_file_video_01"
        const val FILE_ID_IMAGE = "syn_drive_file_image_01"
        const val FILE_ID_PDF = "syn_drive_file_pdf_01"
        const val FILE_ID_TEXT = "syn_drive_file_text_01"
        const val FILE_ID_LOCKED_VIDEO = "syn_drive_file_locked_video_01"
        const val FILE_ID_OWNER_DISABLED = "syn_drive_file_owner_disabled_01"
        const val FILE_ID_MALFORMED = "syn_drive_malformed_response_01"
        const val FILE_ID_MISSING = "syn_drive_missing_file_01"
        const val FILE_ID_EXPIRED_SESSION = "syn_drive_expired_session_file_01"
        const val FOLDER_ID_ROOT = "syn_drive_folder_root_01"
        const val FOLDER_ID_CHILD = "syn_drive_folder_child_01"
        const val FOLDER_ID_EMPTY = "syn_drive_folder_empty_01"
        const val FOLDER_ID_MISSING = "syn_drive_folder_missing_01"
        const val PAGE_TOKEN_NEXT = "syn_drive_page_token_02"
        const val SYNTHETIC_ACCESS_TOKEN = "syn-not-a-real-drive-access-token-0001"
        const val SYNTHETIC_REFRESH_TOKEN = "syn-not-a-real-drive-refresh-token-0001"
        const val EXPIRED_ACCESS_TOKEN = "syn-not-a-real-expired-drive-access-token-0001"
        const val SYNTHETIC_OWNER_EMAIL = "owner@example.invalid"
        const val SYNTHETIC_DISABLED_OWNER_EMAIL = "disabled-owner@example.invalid"
        const val SYNTHETIC_MEDIA_BODY = "SYNTHETIC-DRIVE-MEDIA-BYTES-NOT-A-REAL-VIDEO"
        const val VIDEO_SIZE_BYTES = 1_048_576L
        const val IMAGE_SIZE_BYTES = 524_288L
        const val PDF_SIZE_BYTES = 262_144L
        const val TEXT_SIZE_BYTES = 2_048L
        const val LOCKED_VIDEO_SIZE_BYTES = 2_097_152L
        const val OWNER_DISABLED_VIDEO_SIZE_BYTES = 4_194_304L
        const val MP4_MIME_TYPE = "video/mp4"
        const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"

        val oauthTokenResponseJson: String = """
            {
              "access_token": "syn-not-a-real-drive-access-token-0001",
              "expires_in": 3600,
              "refresh_token": "syn-not-a-real-drive-refresh-token-0001",
              "scope": "https://scope.example.invalid/drive.readonly https://scope.example.invalid/drive.metadata.readonly",
              "token_type": "Bearer"
            }
        """.trimIndent()

        val fileMetadataVideoJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_file_video_01",
              "name": "Synthetic Demo Video.mp4",
              "mimeType": "video/mp4",
              "size": "1048576",
              "md5Checksum": "0123456789abcdef0123456789abcdef",
              "sha256Checksum": "0000000000000000000000000000000000000000000000000000000000000001",
              "trashed": false,
              "parents": ["syn_drive_folder_root_01"],
              "createdTime": "2026-01-01T00:00:00.000Z",
              "modifiedTime": "2026-01-02T00:00:00.000Z",
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Test Owner",
                  "emailAddress": "owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": true,
                "canCopy": true,
                "canListChildren": false,
                "canShare": true
              },
              "videoMediaMetadata": {
                "width": 1280,
                "height": 720,
                "durationMillis": "60000"
              },
              "webViewLink": "https://drive.example.invalid/file/d/syn_drive_file_video_01/view",
              "webContentLink": "https://downloads.example.invalid/drive/uc?id=syn_drive_file_video_01&export=download&synthetic_token=syn-not-a-real-token-0001"
            }
        """.trimIndent()

        val fileMetadataImageJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_file_image_01",
              "name": "Synthetic Photo.jpg",
              "mimeType": "image/jpeg",
              "size": "524288",
              "trashed": false,
              "parents": ["syn_drive_folder_root_01"],
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Test Owner",
                  "emailAddress": "owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": true,
                "canCopy": true,
                "canListChildren": false,
                "canShare": true
              },
              "webContentLink": "https://downloads.example.invalid/drive/uc?id=syn_drive_file_image_01&export=download&synthetic_token=syn-not-a-real-token-0001"
            }
        """.trimIndent()

        val fileMetadataPdfJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_file_pdf_01",
              "name": "Synthetic Document.pdf",
              "mimeType": "application/pdf",
              "size": "262144",
              "trashed": false,
              "parents": ["syn_drive_folder_root_01"],
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Test Owner",
                  "emailAddress": "owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": true,
                "canCopy": true,
                "canListChildren": false,
                "canShare": true
              },
              "webContentLink": "https://downloads.example.invalid/drive/uc?id=syn_drive_file_pdf_01&export=download&synthetic_token=syn-not-a-real-token-0001"
            }
        """.trimIndent()

        val fileMetadataTextJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_file_text_01",
              "name": "Synthetic Notes.txt",
              "mimeType": "text/plain",
              "size": "2048",
              "trashed": false,
              "parents": ["syn_drive_folder_child_01"],
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Test Owner",
                  "emailAddress": "owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": true,
                "canCopy": true,
                "canListChildren": false,
                "canShare": false
              }
            }
        """.trimIndent()

        val fileMetadataFolderJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_folder_root_01",
              "name": "Synthetic Folder",
              "mimeType": "application/vnd.google-apps.folder",
              "trashed": false,
              "parents": [],
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Test Owner",
                  "emailAddress": "owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": false,
                "canCopy": false,
                "canListChildren": true,
                "canShare": true
              }
            }
        """.trimIndent()

        val fileMetadataChildFolderJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_folder_child_01",
              "name": "Synthetic Subfolder",
              "mimeType": "application/vnd.google-apps.folder",
              "trashed": false,
              "parents": ["syn_drive_folder_root_01"],
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Test Owner",
                  "emailAddress": "owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": false,
                "canCopy": false,
                "canListChildren": true,
                "canShare": true
              }
            }
        """.trimIndent()

        val fileMetadataEmptyFolderJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_folder_empty_01",
              "name": "Synthetic Empty Folder",
              "mimeType": "application/vnd.google-apps.folder",
              "trashed": false,
              "parents": ["syn_drive_folder_root_01"],
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Test Owner",
                  "emailAddress": "owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": false,
                "canCopy": false,
                "canListChildren": true,
                "canShare": true
              }
            }
        """.trimIndent()

        /**
         * Locked video: the Drive player may stream it, but download and copy are disabled.
         * `capabilities.canDownload = false` / `canCopy = false` and `contentRestrictions` mark it so.
         */
        val fileMetadataLockedVideoJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_file_locked_video_01",
              "name": "Synthetic Locked Video.mp4",
              "mimeType": "video/mp4",
              "size": "2097152",
              "trashed": false,
              "parents": ["syn_drive_folder_root_01"],
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Test Owner",
                  "emailAddress": "owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": false,
                "canCopy": false,
                "canListChildren": false,
                "canShare": false
              },
              "contentRestrictions": [
                {
                  "readOnly": true,
                  "reason": "Synthetic locked video: download and copy are disabled",
                  "restrictionTime": "2026-01-01T00:00:00.000Z"
                }
              ],
              "videoMediaMetadata": {
                "width": 1920,
                "height": 1080,
                "durationMillis": "120000"
              },
              "webViewLink": "https://drive.example.invalid/file/d/syn_drive_file_locked_video_01/view"
            }
        """.trimIndent()

        /**
         * Metadata of a file whose owner account is disabled. The metadata call may still succeed
         * while the actual media download is rejected with [errorOwnerDisabled] (403).
         */
        val fileMetadataOwnerDisabledJson: String = """
            {
              "kind": "drive#file",
              "id": "syn_drive_file_owner_disabled_01",
              "name": "Synthetic Owner Disabled Video.mp4",
              "mimeType": "video/mp4",
              "size": "4194304",
              "trashed": false,
              "parents": ["syn_drive_folder_root_01"],
              "owners": [
                {
                  "kind": "drive#user",
                  "displayName": "Synthetic Disabled Owner",
                  "emailAddress": "disabled-owner@example.invalid",
                  "me": false
                }
              ],
              "capabilities": {
                "canDownload": true,
                "canCopy": true,
                "canListChildren": false,
                "canShare": false
              },
              "webViewLink": "https://drive.example.invalid/file/d/syn_drive_file_owner_disabled_01/view",
              "webContentLink": "https://downloads.example.invalid/drive/uc?id=syn_drive_file_owner_disabled_01&export=download&synthetic_token=syn-not-a-real-token-0001"
            }
        """.trimIndent()

        private fun fileListJson(files: List<String>, nextPageToken: String? = null): String = buildString {
            append("{\n")
            append("  \"kind\": \"drive#fileList\",\n")
            append("  \"incompleteSearch\": false,\n")
            if (nextPageToken != null) append("  \"nextPageToken\": \"$nextPageToken\",\n")
            append("  \"files\": [\n")
            files.forEachIndexed { index, file ->
                append(file.trimIndent().prependIndent("    "))
                if (index != files.lastIndex) append(",")
                append("\n")
            }
            append("  ]\n")
            append("}")
        }

        /** Root folder listing, page 1: mixed media, a subfolder, a locked video and a disabled-owner file. */
        val rootFolderChildrenJson: String = fileListJson(
            files = listOf(
                fileMetadataVideoJson,
                fileMetadataImageJson,
                fileMetadataChildFolderJson,
                fileMetadataLockedVideoJson,
                fileMetadataOwnerDisabledJson,
            ),
            nextPageToken = PAGE_TOKEN_NEXT,
        )

        /** Root folder listing, final page (no `nextPageToken`). */
        val rootFolderChildrenPage2Json: String = fileListJson(
            files = listOf(fileMetadataPdfJson, fileMetadataEmptyFolderJson),
        )

        val childFolderChildrenJson: String = fileListJson(files = listOf(fileMetadataTextJson))

        val emptyFileListJson: String = """
            {
              "kind": "drive#fileList",
              "incompleteSearch": false,
              "files": []
            }
        """.trimIndent()

        /** Truncated JSON returned by the malformed-response route so parsers must reject it. */
        val malformedJson: String =
            "{\"kind\":\"drive#fileList\",\"files\":[{\"id\":\"syn_drive_file_video_01\",\"name\":\"Synthetic Truncated"

        val errorBadRequestJson: String = """
            {
              "error": {
                "code": 400,
                "message": "Invalid value for query parameter 'q'.",
                "errors": [
                  {
                    "domain": "global",
                    "reason": "invalid",
                    "message": "Invalid value for query parameter 'q'.",
                    "locationType": "parameter",
                    "location": "q"
                  }
                ],
                "status": "INVALID_ARGUMENT"
              }
            }
        """.trimIndent()

        /** 401 expired/invalid OAuth session (Drive returns a Google API error envelope). */
        val errorExpiredTokenJson: String = """
            {
              "error": {
                "code": 401,
                "message": "Request had invalid authentication credentials. Expected OAuth 2 access token, login cookie or other valid authentication credential.",
                "errors": [
                  {
                    "domain": "global",
                    "reason": "authError",
                    "message": "Invalid Credentials",
                    "locationType": "header",
                    "location": "Authorization"
                  }
                ],
                "status": "UNAUTHENTICATED"
              }
            }
        """.trimIndent()

        /** 403 for a locked video that cannot be downloaded or copied. */
        val errorLockedVideoJson: String = """
            {
              "error": {
                "code": 403,
                "message": "This video is locked and cannot be downloaded or copied.",
                "errors": [
                  {
                    "domain": "global",
                    "reason": "cannotDownloadFile",
                    "message": "This video is locked and cannot be downloaded or copied.",
                    "extendedHelp": "https://errors.example.invalid/drive/cannotDownloadFile"
                  }
                ],
                "status": "PERMISSION_DENIED"
              }
            }
        """.trimIndent()

        /**
         * 403 honest owner-disabled payload. Synthetic approximation: the public API documents
         * `cannotDownloadFile` / `fileNotDownloadable`; this fixture uses the synthetic reason
         * `ownerNotActive` so the resolver can distinguish an owner-disabled file from a generic
         * permission error without prompting the user to sign in again.
         */
        val errorOwnerDisabledJson: String = """
            {
              "error": {
                "code": 403,
                "message": "The owner of this file has been disabled. Downloads are not available.",
                "errors": [
                  {
                    "domain": "global",
                    "reason": "ownerNotActive",
                    "message": "The owner of this file has been disabled.",
                    "extendedHelp": "https://errors.example.invalid/drive/ownerNotActive"
                  }
                ],
                "status": "PERMISSION_DENIED"
              }
            }
        """.trimIndent()

        val errorInsufficientPermissionsJson: String = """
            {
              "error": {
                "code": 403,
                "message": "The user does not have sufficient permissions for this file.",
                "errors": [
                  {
                    "domain": "global",
                    "reason": "insufficientFilePermissions",
                    "message": "The user does not have sufficient permissions for this file.",
                    "extendedHelp": "https://errors.example.invalid/drive/insufficientFilePermissions"
                  }
                ],
                "status": "PERMISSION_DENIED"
              }
            }
        """.trimIndent()

        val errorNotFoundJson: String = """
            {
              "error": {
                "code": 404,
                "message": "File not found: syn_drive_missing_file_01.",
                "errors": [
                  {
                    "domain": "global",
                    "reason": "notFound",
                    "message": "File not found: syn_drive_missing_file_01.",
                    "locationType": "parameter",
                    "location": "fileId"
                  }
                ],
                "status": "NOT_FOUND"
              }
            }
        """.trimIndent()

        val errorRateLimitJson: String = """
            {
              "error": {
                "code": 429,
                "message": "Rate Limit Exceeded",
                "errors": [
                  {
                    "domain": "usageLimits",
                    "reason": "rateLimitExceeded",
                    "message": "Quota exceeded for quota metric 'Queries' and limit 'Queries per minute per user'.",
                    "extendedHelp": "https://errors.example.invalid/drive/rateLimitExceeded"
                  }
                ],
                "status": "RESOURCE_EXHAUSTED"
              }
            }
        """.trimIndent()

        val errorInternalJson: String = """
            {
              "error": {
                "code": 500,
                "message": "Internal Error",
                "errors": [
                  {
                    "domain": "global",
                    "reason": "internalError",
                    "message": "Internal Error"
                  }
                ],
                "status": "INTERNAL"
              }
            }
        """.trimIndent()

        val errorServiceUnavailableJson: String = """
            {
              "error": {
                "code": 503,
                "message": "The service is currently unavailable.",
                "errors": [
                  {
                    "domain": "global",
                    "reason": "backendError",
                    "message": "Backend Error"
                  }
                ],
                "status": "UNAVAILABLE"
              }
            }
        """.trimIndent()

        val errorBadRequest: CloudMockResponse = CloudMockResponse(400, errorBadRequestJson)
        val errorExpiredToken: CloudMockResponse = CloudMockResponse(
            status = 401,
            body = errorExpiredTokenJson,
            headers = mapOf(
                "WWW-Authenticate" to "Bearer error=\"invalid_token\", error_description=\"Synthetic expired access token\"",
            ),
        )
        val errorLockedVideo: CloudMockResponse = CloudMockResponse(403, errorLockedVideoJson)
        val errorOwnerDisabled: CloudMockResponse = CloudMockResponse(403, errorOwnerDisabledJson)
        val errorInsufficientPermissions: CloudMockResponse = CloudMockResponse(403, errorInsufficientPermissionsJson)
        val errorNotFound: CloudMockResponse = CloudMockResponse(404, errorNotFoundJson)
        val errorRateLimit: CloudMockResponse = CloudMockResponse(
            status = 429,
            body = errorRateLimitJson,
            headers = mapOf("Retry-After" to "30"),
        )
        val errorInternal: CloudMockResponse = CloudMockResponse(500, errorInternalJson)
        val errorServiceUnavailable: CloudMockResponse = CloudMockResponse(503, errorServiceUnavailableJson)

        val errorFixtures: List<CloudErrorFixture> = listOf(
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "bad_request", errorBadRequest),
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "expired_token", errorExpiredToken),
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "locked_video", errorLockedVideo),
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "owner_disabled", errorOwnerDisabled),
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "insufficient_permissions", errorInsufficientPermissions),
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "not_found", errorNotFound),
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "rate_limit", errorRateLimit),
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "internal", errorInternal),
            CloudErrorFixture(CloudProvider.GOOGLE_DRIVE, "service_unavailable", errorServiceUnavailable),
        )

        val mediaVideoResponse: CloudMockResponse = CloudMockResponse(
            status = 200,
            body = SYNTHETIC_MEDIA_BODY,
            contentType = MP4_MIME_TYPE,
            headers = mapOf("Content-Disposition" to "attachment; filename=\"Synthetic Demo Video.mp4\""),
        )

        val jsonFixtures: Map<String, String> = linkedMapOf(
            "oauthTokenResponseJson" to oauthTokenResponseJson,
            "fileMetadataVideoJson" to fileMetadataVideoJson,
            "fileMetadataImageJson" to fileMetadataImageJson,
            "fileMetadataPdfJson" to fileMetadataPdfJson,
            "fileMetadataTextJson" to fileMetadataTextJson,
            "fileMetadataFolderJson" to fileMetadataFolderJson,
            "fileMetadataChildFolderJson" to fileMetadataChildFolderJson,
            "fileMetadataEmptyFolderJson" to fileMetadataEmptyFolderJson,
            "fileMetadataLockedVideoJson" to fileMetadataLockedVideoJson,
            "fileMetadataOwnerDisabledJson" to fileMetadataOwnerDisabledJson,
            "rootFolderChildrenJson" to rootFolderChildrenJson,
            "rootFolderChildrenPage2Json" to rootFolderChildrenPage2Json,
            "childFolderChildrenJson" to childFolderChildrenJson,
            "emptyFileListJson" to emptyFileListJson,
            "errorBadRequestJson" to errorBadRequestJson,
            "errorExpiredTokenJson" to errorExpiredTokenJson,
            "errorLockedVideoJson" to errorLockedVideoJson,
            "errorOwnerDisabledJson" to errorOwnerDisabledJson,
            "errorInsufficientPermissionsJson" to errorInsufficientPermissionsJson,
            "errorNotFoundJson" to errorNotFoundJson,
            "errorRateLimitJson" to errorRateLimitJson,
            "errorInternalJson" to errorInternalJson,
            "errorServiceUnavailableJson" to errorServiceUnavailableJson,
        )

        val malformedFixtures: Map<String, String> = linkedMapOf("malformedJson" to malformedJson)

        private fun jsonOk(name: String, body: String): CloudMockRoute =
            CloudMockRoute(name, CloudProvider.GOOGLE_DRIVE, "GET", "/drive/v3/files/$name", CloudMockResponse(200, body))

        private fun metadataRoute(fileId: String, response: CloudMockResponse): CloudMockRoute = CloudMockRoute(
            name = "drive_metadata_$fileId",
            provider = CloudProvider.GOOGLE_DRIVE,
            method = "GET",
            path = "/drive/v3/files/$fileId",
            response = response,
        )

        private fun mediaRoute(fileId: String, response: CloudMockResponse): CloudMockRoute = CloudMockRoute(
            name = "drive_media_$fileId",
            provider = CloudProvider.GOOGLE_DRIVE,
            method = "GET",
            path = "/drive/v3/files/$fileId",
            queryContains = mapOf("alt" to "media"),
            response = response,
        )

        private fun listRoute(name: String, queryContains: Map<String, String>, response: CloudMockResponse): CloudMockRoute =
            CloudMockRoute(
                name = name,
                provider = CloudProvider.GOOGLE_DRIVE,
                method = "GET",
                path = "/drive/v3/files",
                queryContains = queryContains,
                response = response,
            )

        val routes: List<CloudMockRoute> = listOf(
            // Expired-session responses take precedence when the caller sends the synthetic expired token.
            CloudMockRoute(
                name = "drive_expired_session_media",
                provider = CloudProvider.GOOGLE_DRIVE,
                method = "GET",
                path = "/drive/v3/files/$FILE_ID_VIDEO",
                queryContains = mapOf("alt" to "media"),
                headerContains = mapOf("Authorization" to EXPIRED_ACCESS_TOKEN),
                response = errorExpiredToken,
            ),
            CloudMockRoute(
                name = "drive_expired_session_metadata",
                provider = CloudProvider.GOOGLE_DRIVE,
                method = "GET",
                path = "/drive/v3/files/$FILE_ID_VIDEO",
                queryExcludes = mapOf("alt" to "media"),
                headerContains = mapOf("Authorization" to EXPIRED_ACCESS_TOKEN),
                response = errorExpiredToken,
            ),
            CloudMockRoute(
                name = "drive_expired_session_list",
                provider = CloudProvider.GOOGLE_DRIVE,
                method = "GET",
                path = "/drive/v3/files",
                headerContains = mapOf("Authorization" to EXPIRED_ACCESS_TOKEN),
                response = errorExpiredToken,
            ),

            // alt=media responses (must be checked before the metadata route for the same file id).
            mediaRoute(FILE_ID_VIDEO, mediaVideoResponse),
            mediaRoute(FILE_ID_LOCKED_VIDEO, errorLockedVideo),
            mediaRoute(FILE_ID_OWNER_DISABLED, errorOwnerDisabled),

            // Metadata responses.
            metadataRoute(FILE_ID_VIDEO, CloudMockResponse(200, fileMetadataVideoJson)),
            metadataRoute(FILE_ID_IMAGE, CloudMockResponse(200, fileMetadataImageJson)),
            metadataRoute(FILE_ID_PDF, CloudMockResponse(200, fileMetadataPdfJson)),
            metadataRoute(FILE_ID_TEXT, CloudMockResponse(200, fileMetadataTextJson)),
            metadataRoute(FILE_ID_LOCKED_VIDEO, CloudMockResponse(200, fileMetadataLockedVideoJson)),
            metadataRoute(FILE_ID_OWNER_DISABLED, CloudMockResponse(200, fileMetadataOwnerDisabledJson)),
            metadataRoute(FOLDER_ID_ROOT, CloudMockResponse(200, fileMetadataFolderJson)),
            metadataRoute(FOLDER_ID_CHILD, CloudMockResponse(200, fileMetadataChildFolderJson)),
            metadataRoute(FOLDER_ID_EMPTY, CloudMockResponse(200, fileMetadataEmptyFolderJson)),
            metadataRoute(FILE_ID_MALFORMED, CloudMockResponse(200, malformedJson)),
            metadataRoute(FILE_ID_MISSING, errorNotFound),
            metadataRoute(FILE_ID_EXPIRED_SESSION, errorExpiredToken),

            // Folder expansion (files.list) responses. Pagination route is checked before the root page.
            listRoute(
                "drive_list_root_page_2",
                mapOf("pageToken" to PAGE_TOKEN_NEXT),
                CloudMockResponse(200, rootFolderChildrenPage2Json),
            ),
            listRoute(
                "drive_list_empty_folder",
                mapOf("q" to FOLDER_ID_EMPTY),
                CloudMockResponse(200, emptyFileListJson),
            ),
            listRoute(
                "drive_list_child_folder",
                mapOf("q" to FOLDER_ID_CHILD),
                CloudMockResponse(200, childFolderChildrenJson),
            ),
            listRoute(
                "drive_list_root_page_1",
                mapOf("q" to FOLDER_ID_ROOT),
                CloudMockResponse(200, rootFolderChildrenJson),
            ),
            listRoute("drive_list_missing_folder", mapOf("q" to FOLDER_ID_MISSING), errorNotFound),

            // Synthetic webContentLink downloads on the reserved .example.invalid host.
            CloudMockRoute(
                name = "drive_web_content_locked",
                provider = CloudProvider.GOOGLE_DRIVE,
                method = "GET",
                path = "/drive/uc",
                host = "downloads.example.invalid",
                queryContains = mapOf("id" to FILE_ID_LOCKED_VIDEO),
                response = errorLockedVideo,
            ),
            CloudMockRoute(
                name = "drive_web_content_owner_disabled",
                provider = CloudProvider.GOOGLE_DRIVE,
                method = "GET",
                path = "/drive/uc",
                host = "downloads.example.invalid",
                queryContains = mapOf("id" to FILE_ID_OWNER_DISABLED),
                response = errorOwnerDisabled,
            ),
            CloudMockRoute(
                name = "drive_web_content_video",
                provider = CloudProvider.GOOGLE_DRIVE,
                method = "GET",
                path = "/drive/uc",
                host = "downloads.example.invalid",
                queryContains = mapOf("id" to FILE_ID_VIDEO),
                response = mediaVideoResponse,
            ),

            // Synthetic OAuth token response for H4 mock-only auth tests (never a live endpoint).
            CloudMockRoute(
                name = "drive_oauth_token",
                provider = CloudProvider.GOOGLE_DRIVE,
                method = "POST",
                path = "/token",
                host = "oauth2.googleapis.com",
                response = CloudMockResponse(200, oauthTokenResponseJson),
            ),
        )
    }

    /** Dropbox API v2 mock payloads (synthetic approximations). */
    object Dropbox {
        const val API_BASE = "https://api.dropboxapi.com"
        const val CONTENT_BASE = "https://content.dropboxapi.com"
        const val SYNTHETIC_HOST = "www.dropbox.example.invalid"
        const val SHARED_FILE_ID = "id:syn_dropbox_shared_file_01"
        const val FOLDER_VIDEO_ID = "id:syn_dropbox_folder_file_01"
        const val FOLDER_NOTES_ID = "id:syn_dropbox_folder_file_02"
        const val RESTRICTED_FILE_ID = "id:syn_dropbox_restricted_file_01"
        const val SHARED_FOLDER_ID = "id:syn_dropbox_shared_folder_01"
        const val SUBFOLDER_ID = "id:syn_dropbox_subfolder_01"
        const val SUBFOLDER_FILE_ID = "id:syn_dropbox_subfolder_file_01"
        const val EMPTY_FOLDER_ID = "id:syn_dropbox_empty_folder_01"
        const val CURSOR_FIRST = "syn_dropbox_cursor_001"
        const val CURSOR_NEXT = "syn_dropbox_cursor_002"
        const val CURSOR_EMPTY = "syn_dropbox_cursor_empty"
        const val CONTENT_HASH =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        const val SYNTHETIC_ACCESS_TOKEN = "syn-not-a-real-dropbox-access-token-0001"
        const val EXPIRED_ACCESS_TOKEN = "syn-not-a-real-expired-dropbox-access-token-0001"
        const val SHARED_FILE_LINK_TOKEN = "syn-not-a-real-shared-link-file-0001"
        const val SHARED_FOLDER_LINK_TOKEN = "syn-not-a-real-shared-link-folder-0001"
        const val EXPIRED_SHARED_LINK_TOKEN = "syn-not-a-real-expired-shared-link"
        const val RESTRICTED_SHARED_LINK_TOKEN = "syn-not-a-real-restricted-shared-link"
        const val SHARED_FILE_SIZE_BYTES = 5_242_880L
        const val FOLDER_VIDEO_SIZE_BYTES = 3_145_728L
        const val FOLDER_NOTES_SIZE_BYTES = 1_024L
        const val RESTRICTED_FILE_SIZE_BYTES = 4_096L
        const val SUBFOLDER_FILE_SIZE_BYTES = 1_048_576L
        const val SHARED_FOLDER_SELECTABLE_BYTES =
            FOLDER_VIDEO_SIZE_BYTES + FOLDER_NOTES_SIZE_BYTES + SUBFOLDER_FILE_SIZE_BYTES
        const val SHARED_FOLDER_TOTAL_BYTES_INCLUDING_RESTRICTED =
            SHARED_FOLDER_SELECTABLE_BYTES + RESTRICTED_FILE_SIZE_BYTES
        const val SYNTHETIC_DOWNLOAD_BODY = "SYNTHETIC-DROPBOX-FILE-BYTES-NOT-REAL-MEDIA"

        val sharedFileLinkUrl: String =
            "https://$SYNTHETIC_HOST/s/$SHARED_FILE_LINK_TOKEN/Synthetic%20Shared%20Clip.mp4?dl=1"
        val sharedFolderLinkUrl: String = "https://$SYNTHETIC_HOST/s/$SHARED_FOLDER_LINK_TOKEN?dl=1"
        val expiredSharedLinkUrl: String = "https://$SYNTHETIC_HOST/s/$EXPIRED_SHARED_LINK_TOKEN?dl=1"
        val restrictedSharedLinkUrl: String = "https://$SYNTHETIC_HOST/s/$RESTRICTED_SHARED_LINK_TOKEN?dl=1"

        val sharedFileMetadataJson: String = """
            {
              ".tag": "file",
              "id": "id:syn_dropbox_shared_file_01",
              "name": "Synthetic Shared Clip.mp4",
              "path_lower": "/synthetic shared clip.mp4",
              "path_display": "/Synthetic Shared Clip.mp4",
              "size": 5242880,
              "rev": "synrev0000000001",
              "content_hash": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
              "client_modified": "2026-01-01T00:00:00Z",
              "server_modified": "2026-01-02T00:00:00Z",
              "is_downloadable": true,
              "sharing_info": {
                "read_only": true,
                "parent_shared_folder_id": "id:syn_dropbox_shared_folder_01",
                "modified_by": "syn_dropbox_user_placeholder"
              }
            }
        """.trimIndent()

        val restrictedFileMetadataJson: String = """
            {
              ".tag": "file",
              "id": "id:syn_dropbox_restricted_file_01",
              "name": "Synthetic Restricted Document.pdf",
              "path_lower": "/synthetic shared folder/synthetic restricted document.pdf",
              "path_display": "/Synthetic Shared Folder/Synthetic Restricted Document.pdf",
              "size": 4096,
              "rev": "synrev0000000004",
              "content_hash": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
              "client_modified": "2026-01-04T00:00:00Z",
              "server_modified": "2026-01-04T00:00:00Z",
              "is_downloadable": false
            }
        """.trimIndent()

        val sharedFolderMetadataJson: String = """
            {
              ".tag": "folder",
              "id": "id:syn_dropbox_shared_folder_01",
              "name": "Synthetic Shared Folder",
              "path_lower": "/synthetic shared folder",
              "path_display": "/Synthetic Shared Folder"
            }
        """.trimIndent()

        val subfolderMetadataJson: String = """
            {
              ".tag": "folder",
              "id": "id:syn_dropbox_subfolder_01",
              "name": "Synthetic Subfolder",
              "path_lower": "/synthetic shared folder/synthetic subfolder",
              "path_display": "/Synthetic Shared Folder/Synthetic Subfolder"
            }
        """.trimIndent()

        val emptyFolderMetadataJson: String = """
            {
              ".tag": "folder",
              "id": "id:syn_dropbox_empty_folder_01",
              "name": "Synthetic Empty Folder",
              "path_lower": "/synthetic shared folder/synthetic empty folder",
              "path_display": "/Synthetic Shared Folder/Synthetic Empty Folder"
            }
        """.trimIndent()

        /** Response to `sharing/get_shared_link_metadata` for a shared file (synthetic envelope). */
        val sharedFileLinkMetadataJson: String = """
            {
              "metadata": {
                ".tag": "file",
                "id": "id:syn_dropbox_shared_file_01",
                "name": "Synthetic Shared Clip.mp4",
                "path_lower": "/synthetic shared clip.mp4",
                "path_display": "/Synthetic Shared Clip.mp4",
                "size": 5242880,
                "rev": "synrev0000000001",
                "content_hash": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                "client_modified": "2026-01-01T00:00:00Z",
                "server_modified": "2026-01-02T00:00:00Z",
                "is_downloadable": true
              },
              "link_permissions": {
                "can_revoke": false,
                "resolved_visibility": {".tag": "public"},
                "revoke_visibility": {".tag": "public"},
                "can_allow_download": true,
                "can_disallow_download": false,
                "allow_download": true,
                "require_password": false,
                "can_use_extended_sharing_controls": false
              }
            }
        """.trimIndent()

        /** Response to `sharing/get_shared_link_metadata` for a shared folder. */
        val sharedFolderLinkMetadataJson: String = """
            {
              "metadata": {
                ".tag": "folder",
                "id": "id:syn_dropbox_shared_folder_01",
                "name": "Synthetic Shared Folder",
                "path_lower": "/synthetic shared folder",
                "path_display": "/Synthetic Shared Folder"
              },
              "link_permissions": {
                "can_revoke": false,
                "resolved_visibility": {".tag": "public"},
                "revoke_visibility": {".tag": "public"},
                "can_allow_download": true,
                "can_disallow_download": false,
                "allow_download": true,
                "require_password": false,
                "can_use_extended_sharing_controls": false
              }
            }
        """.trimIndent()

        val folderFileVideoJson: String = """
            {
              ".tag": "file",
              "id": "id:syn_dropbox_folder_file_01",
              "name": "Synthetic Folder Video.mp4",
              "path_lower": "/synthetic shared folder/synthetic folder video.mp4",
              "path_display": "/Synthetic Shared Folder/Synthetic Folder Video.mp4",
              "size": 3145728,
              "rev": "synrev0000000002",
              "content_hash": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcde2",
              "client_modified": "2026-01-03T00:00:00Z",
              "server_modified": "2026-01-03T00:00:00Z",
              "is_downloadable": true
            }
        """.trimIndent()

        val folderFileNotesJson: String = """
            {
              ".tag": "file",
              "id": "id:syn_dropbox_folder_file_02",
              "name": "Synthetic Folder Notes.txt",
              "path_lower": "/synthetic shared folder/synthetic folder notes.txt",
              "path_display": "/Synthetic Shared Folder/Synthetic Folder Notes.txt",
              "size": 1024,
              "rev": "synrev0000000003",
              "content_hash": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcde3",
              "client_modified": "2026-01-03T00:00:00Z",
              "server_modified": "2026-01-03T00:00:00Z",
              "is_downloadable": true
            }
        """.trimIndent()

        val folderSubfolderJson: String = """
            {
              ".tag": "folder",
              "id": "id:syn_dropbox_subfolder_01",
              "name": "Synthetic Subfolder",
              "path_lower": "/synthetic shared folder/synthetic subfolder",
              "path_display": "/Synthetic Shared Folder/Synthetic Subfolder"
            }
        """.trimIndent()

        val subfolderFileAudioJson: String = """
            {
              ".tag": "file",
              "id": "id:syn_dropbox_subfolder_file_01",
              "name": "Synthetic Subfolder Audio.m4a",
              "path_lower": "/synthetic shared folder/synthetic subfolder/synthetic subfolder audio.m4a",
              "path_display": "/Synthetic Shared Folder/Synthetic Subfolder/Synthetic Subfolder Audio.m4a",
              "size": 1048576,
              "rev": "synrev0000000005",
              "content_hash": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcde5",
              "client_modified": "2026-01-05T00:00:00Z",
              "server_modified": "2026-01-05T00:00:00Z",
              "is_downloadable": true
            }
        """.trimIndent()

        private fun listFolderJson(entries: List<String>, cursor: String, hasMore: Boolean): String = buildString {
            append("{\n")
            append("  \"entries\": [\n")
            entries.forEachIndexed { index, entry ->
                append(entry.trimIndent().prependIndent("    "))
                if (index != entries.lastIndex) append(",")
                append("\n")
            }
            append("  ],\n")
            append("  \"cursor\": \"$cursor\",\n")
            append("  \"has_more\": $hasMore\n")
            append("}")
        }

        /** Complete shared-folder listing: two downloadable files, one restricted file and one subfolder. */
        val sharedFolderListingJson: String = listFolderJson(
            entries = listOf(folderFileVideoJson, folderFileNotesJson, restrictedFileMetadataJson, folderSubfolderJson),
            cursor = CURSOR_FIRST,
            hasMore = false,
        )

        /** Page 1 of a paginated shared-folder listing (`has_more = true`). */
        val sharedFolderListingPage1Json: String = listFolderJson(
            entries = listOf(folderFileVideoJson, folderFileNotesJson),
            cursor = CURSOR_FIRST,
            hasMore = true,
        )

        /** Page 2 (`list_folder/continue`) of a paginated shared-folder listing. */
        val sharedFolderListingPage2Json: String = listFolderJson(
            entries = listOf(restrictedFileMetadataJson, folderSubfolderJson),
            cursor = CURSOR_NEXT,
            hasMore = false,
        )

        val subfolderListingJson: String = listFolderJson(
            entries = listOf(subfolderFileAudioJson),
            cursor = CURSOR_NEXT,
            hasMore = false,
        )

        val emptyFolderListingJson: String = listFolderJson(
            entries = emptyList(),
            cursor = CURSOR_EMPTY,
            hasMore = false,
        )

        /**
         * Synthetic `Dropbox-API-Result` header value for `files/download_zip`. Dropbox's content
         * endpoint returns archive bytes with a JSON result header; this approximation keeps the
         * folder metadata shape so a ZIP plan can be asserted.
         */
        val zipDownloadApiResultHeaderJson: String = """
            {
              "metadata": {
                ".tag": "folder",
                "id": "id:syn_dropbox_shared_folder_01",
                "name": "Synthetic Shared Folder",
                "path_lower": "/synthetic shared folder",
                "path_display": "/Synthetic Shared Folder"
              }
            }
        """.trimIndent()

        /** Valid empty ZIP archive (end-of-central-directory record, 22 bytes), entirely synthetic. */
        private val syntheticEmptyZip: ByteArray = ByteArray(22).also { bytes ->
            bytes[0] = 0x50
            bytes[1] = 0x4b
            bytes[2] = 0x05
            bytes[3] = 0x06
        }

        val syntheticEmptyZipBytes: ByteArray get() = syntheticEmptyZip.copyOf()

        val zipDownloadResponse: CloudMockResponse = CloudMockResponse(
            status = 200,
            body = "",
            contentType = "application/zip",
            headers = mapOf(
                "Dropbox-API-Result" to compactJsonHeader(zipDownloadApiResultHeaderJson),
            ),
            rawBody = syntheticEmptyZipBytes,
        )

        val fileDownloadResponse: CloudMockResponse = CloudMockResponse(
            status = 200,
            body = SYNTHETIC_DOWNLOAD_BODY,
            contentType = "application/octet-stream",
            headers = mapOf(
                "Dropbox-API-Result" to compactJsonHeader(sharedFileMetadataJson),
            ),
        )

        val errorBadRequestJson: String = """
            {
              "error_summary": "malformed_json/...",
              "error": {
                ".tag": "malformed_json"
              }
            }
        """.trimIndent()

        val errorExpiredTokenJson: String = """
            {
              "error_summary": "expired_access_token/...",
              "error": {
                ".tag": "expired_access_token"
              }
            }
        """.trimIndent()

        val errorAccessDeniedJson: String = """
            {
              "error_summary": "shared_link_access_denied/...",
              "error": {
                ".tag": "shared_link_access_denied"
              }
            }
        """.trimIndent()

        /** 409 path error for a non-downloadable file inside a shared folder. */
        val errorRestrictedPathJson: String = """
            {
              "error_summary": "path/insufficient_permissions/...",
              "error": {
                ".tag": "path",
                "path": {
                  ".tag": "insufficient_permissions"
                }
              }
            }
        """.trimIndent()

        /**
         * Expired shared links are reported as not found by the public Dropbox API; this
         * synthetic payload uses that shape (HTTP 409).
         */
        val errorExpiredSharedLinkJson: String = """
            {
              "error_summary": "shared_link_not_found/...",
              "error": {
                ".tag": "shared_link_not_found"
              }
            }
        """.trimIndent()

        /** Dropbox endpoint-level not found (HTTP 409, the common Dropbox endpoint error status). */
        val errorNotFoundJson: String = """
            {
              "error_summary": "path/not_found/...",
              "error": {
                ".tag": "path",
                "path": {
                  ".tag": "not_found"
                }
              }
            }
        """.trimIndent()

        /** Transport/proxy-level 404 carrying the same Dropbox error shape. */
        val errorNotFoundHttpJson: String = errorNotFoundJson

        val errorRateLimitJson: String = """
            {
              "error_summary": "too_many_requests/...",
              "error": {
                ".tag": "too_many_requests"
              }
            }
        """.trimIndent()

        val errorInternalJson: String = """
            {
              "error_summary": "internal_server_error/...",
              "error": {
                ".tag": "internal_server_error"
              }
            }
        """.trimIndent()

        val errorServiceUnavailableJson: String = """
            {
              "error_summary": "service_unavailable/...",
              "error": {
                ".tag": "service_unavailable"
              }
            }
        """.trimIndent()

        val malformedJson: String =
            "{\"entries\": [{\"id\": \"id:syn_dropbox_truncated\", \".tag\": \"file\""

        val errorBadRequest: CloudMockResponse = CloudMockResponse(400, errorBadRequestJson)
        val errorExpiredToken: CloudMockResponse = CloudMockResponse(401, errorExpiredTokenJson)
        val errorAccessDenied: CloudMockResponse = CloudMockResponse(403, errorAccessDeniedJson)
        val errorRestrictedPath: CloudMockResponse = CloudMockResponse(409, errorRestrictedPathJson)
        val errorExpiredSharedLink: CloudMockResponse = CloudMockResponse(409, errorExpiredSharedLinkJson)
        val errorNotFound: CloudMockResponse = CloudMockResponse(409, errorNotFoundJson)
        val errorNotFoundHttp: CloudMockResponse = CloudMockResponse(404, errorNotFoundHttpJson)
        val errorRateLimit: CloudMockResponse = CloudMockResponse(
            status = 429,
            body = errorRateLimitJson,
            headers = mapOf("Retry-After" to "60"),
        )
        val errorInternal: CloudMockResponse = CloudMockResponse(500, errorInternalJson)
        val errorServiceUnavailable: CloudMockResponse = CloudMockResponse(503, errorServiceUnavailableJson)

        val errorFixtures: List<CloudErrorFixture> = listOf(
            CloudErrorFixture(CloudProvider.DROPBOX, "bad_request", errorBadRequest),
            CloudErrorFixture(CloudProvider.DROPBOX, "expired_token", errorExpiredToken),
            CloudErrorFixture(CloudProvider.DROPBOX, "access_denied", errorAccessDenied),
            CloudErrorFixture(CloudProvider.DROPBOX, "restricted_path", errorRestrictedPath),
            CloudErrorFixture(CloudProvider.DROPBOX, "expired_shared_link", errorExpiredSharedLink),
            CloudErrorFixture(CloudProvider.DROPBOX, "not_found", errorNotFound),
            CloudErrorFixture(CloudProvider.DROPBOX, "not_found_http", errorNotFoundHttp),
            CloudErrorFixture(CloudProvider.DROPBOX, "rate_limit", errorRateLimit),
            CloudErrorFixture(CloudProvider.DROPBOX, "internal", errorInternal),
            CloudErrorFixture(CloudProvider.DROPBOX, "service_unavailable", errorServiceUnavailable),
        )

        val jsonFixtures: Map<String, String> = linkedMapOf(
            "sharedFileMetadataJson" to sharedFileMetadataJson,
            "restrictedFileMetadataJson" to restrictedFileMetadataJson,
            "sharedFolderMetadataJson" to sharedFolderMetadataJson,
            "subfolderMetadataJson" to subfolderMetadataJson,
            "emptyFolderMetadataJson" to emptyFolderMetadataJson,
            "sharedFileLinkMetadataJson" to sharedFileLinkMetadataJson,
            "sharedFolderLinkMetadataJson" to sharedFolderLinkMetadataJson,
            "folderFileVideoJson" to folderFileVideoJson,
            "folderFileNotesJson" to folderFileNotesJson,
            "folderSubfolderJson" to folderSubfolderJson,
            "subfolderFileAudioJson" to subfolderFileAudioJson,
            "sharedFolderListingJson" to sharedFolderListingJson,
            "sharedFolderListingPage1Json" to sharedFolderListingPage1Json,
            "sharedFolderListingPage2Json" to sharedFolderListingPage2Json,
            "subfolderListingJson" to subfolderListingJson,
            "emptyFolderListingJson" to emptyFolderListingJson,
            "zipDownloadApiResultHeaderJson" to zipDownloadApiResultHeaderJson,
            "errorBadRequestJson" to errorBadRequestJson,
            "errorExpiredTokenJson" to errorExpiredTokenJson,
            "errorAccessDeniedJson" to errorAccessDeniedJson,
            "errorRestrictedPathJson" to errorRestrictedPathJson,
            "errorExpiredSharedLinkJson" to errorExpiredSharedLinkJson,
            "errorNotFoundJson" to errorNotFoundJson,
            "errorRateLimitJson" to errorRateLimitJson,
            "errorInternalJson" to errorInternalJson,
            "errorServiceUnavailableJson" to errorServiceUnavailableJson,
        )

        val malformedFixtures: Map<String, String> = linkedMapOf("malformedJson" to malformedJson)

        val routes: List<CloudMockRoute> = listOf(
            // Expired access token is distinguished by the synthetic Authorization header value.
            CloudMockRoute(
                name = "dropbox_expired_session_list_folder",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/list_folder",
                headerContains = mapOf("Authorization" to EXPIRED_ACCESS_TOKEN),
                response = errorExpiredToken,
            ),
            CloudMockRoute(
                name = "dropbox_expired_session_get_metadata",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/get_metadata",
                headerContains = mapOf("Authorization" to EXPIRED_ACCESS_TOKEN),
                response = errorExpiredToken,
            ),
            CloudMockRoute(
                name = "dropbox_expired_session_shared_link",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/sharing/get_shared_link_metadata",
                headerContains = mapOf("Authorization" to EXPIRED_ACCESS_TOKEN),
                response = errorExpiredToken,
            ),

            // Shared-link metadata: expired/restricted/folder links are checked before the file default.
            CloudMockRoute(
                name = "dropbox_shared_link_expired",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/sharing/get_shared_link_metadata",
                bodyContains = EXPIRED_SHARED_LINK_TOKEN,
                response = errorExpiredSharedLink,
            ),
            CloudMockRoute(
                name = "dropbox_shared_link_restricted",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/sharing/get_shared_link_metadata",
                bodyContains = RESTRICTED_SHARED_LINK_TOKEN,
                response = errorAccessDenied,
            ),
            CloudMockRoute(
                name = "dropbox_shared_link_folder",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/sharing/get_shared_link_metadata",
                bodyContains = SHARED_FOLDER_LINK_TOKEN,
                response = CloudMockResponse(200, sharedFolderLinkMetadataJson),
            ),
            CloudMockRoute(
                name = "dropbox_shared_link_file",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/sharing/get_shared_link_metadata",
                response = CloudMockResponse(200, sharedFileLinkMetadataJson),
            ),

            // Metadata lookups.
            CloudMockRoute(
                name = "dropbox_get_metadata_restricted",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/get_metadata",
                bodyContains = RESTRICTED_FILE_ID,
                response = CloudMockResponse(200, restrictedFileMetadataJson),
            ),
            CloudMockRoute(
                name = "dropbox_get_metadata_subfolder",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/get_metadata",
                bodyContains = SUBFOLDER_ID,
                response = CloudMockResponse(200, subfolderMetadataJson),
            ),
            CloudMockRoute(
                name = "dropbox_get_metadata_empty_folder",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/get_metadata",
                bodyContains = EMPTY_FOLDER_ID,
                response = CloudMockResponse(200, emptyFolderMetadataJson),
            ),
            CloudMockRoute(
                name = "dropbox_get_metadata_shared_folder",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/get_metadata",
                bodyContains = SHARED_FOLDER_ID,
                response = CloudMockResponse(200, sharedFolderMetadataJson),
            ),
            CloudMockRoute(
                name = "dropbox_get_metadata_file",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/get_metadata",
                response = CloudMockResponse(200, sharedFileMetadataJson),
            ),

            // Folder listings.
            CloudMockRoute(
                name = "dropbox_list_folder_empty",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/list_folder",
                bodyContains = EMPTY_FOLDER_ID,
                response = CloudMockResponse(200, emptyFolderListingJson),
            ),
            CloudMockRoute(
                name = "dropbox_list_folder_subfolder",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/list_folder",
                bodyContains = SUBFOLDER_ID,
                response = CloudMockResponse(200, subfolderListingJson),
            ),
            CloudMockRoute(
                name = "dropbox_list_folder_shared_folder",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/list_folder",
                response = CloudMockResponse(200, sharedFolderListingJson),
            ),

            // Whole-folder ZIP download.
            CloudMockRoute(
                name = "dropbox_download_zip",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/download_zip",
                response = zipDownloadResponse,
            ),

            // Content download: restricted file is rejected; any other file returns synthetic bytes.
            CloudMockRoute(
                name = "dropbox_download_restricted_header",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/download",
                host = "content.dropboxapi.com",
                headerContains = mapOf("Dropbox-API-Arg" to RESTRICTED_FILE_ID),
                response = errorRestrictedPath,
            ),
            CloudMockRoute(
                name = "dropbox_download_restricted_body",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/download",
                host = "content.dropboxapi.com",
                bodyContains = RESTRICTED_FILE_ID,
                response = errorRestrictedPath,
            ),
            CloudMockRoute(
                name = "dropbox_download_file",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/download",
                host = "content.dropboxapi.com",
                response = fileDownloadResponse,
            ),
        )

        /** Alternative route set that exercises `list_folder/continue` pagination. */
        val paginatedFolderRoutes: List<CloudMockRoute> = listOf(
            CloudMockRoute(
                name = "dropbox_list_folder_page_1",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/list_folder",
                response = CloudMockResponse(200, sharedFolderListingPage1Json),
            ),
            CloudMockRoute(
                name = "dropbox_list_folder_continue_page_2",
                provider = CloudProvider.DROPBOX,
                method = "POST",
                path = "/2/files/list_folder/continue",
                response = CloudMockResponse(200, sharedFolderListingPage2Json),
            ),
        )
    }

    /**
     * MEGA mock payloads (synthetic approximations).
     *
     * Shape notes: MEGA's JSON API is array-based; login (`"a":"us"`) and node fetch (`"a":"f"`)
     * responses are returned as `[ {...} ]`. Node sizes are placed under `a.s` and node names under
     * `a.n`; real MEGA responses may encode these values differently, so resolvers must treat this
     * as the synthetic test contract only.
     */
    object Mega {
        const val API_BASE = "https://g.api.mega.co.nz"
        const val SYNTHETIC_EMAIL = "synthetic-user@example.invalid"
        const val EXPIRED_ACCOUNT_EMAIL = "expired-synthetic-user@example.invalid"
        const val RESTRICTED_ACCOUNT_EMAIL = "restricted-synthetic-user@example.invalid"
        const val SESSION_PLACEHOLDER = "syn-not-a-real-mega-session-placeholder"
        const val EXPIRED_SESSION_PLACEHOLDER = "syn-not-a-real-expired-mega-session"
        const val RESTRICTED_SESSION_PLACEHOLDER = "syn-not-a-real-restricted-mega-session"
        const val CSID_PLACEHOLDER = "syn-not-a-real-mega-csid"
        const val TSID_PLACEHOLDER = "syn-not-a-real-mega-tsid"
        const val PRIVK_PLACEHOLDER = "syn-not-a-real-mega-privk"
        const val MASTER_KEY_PLACEHOLDER = "syn-not-a-real-mega-key"
        const val USER_HANDLE_PLACEHOLDER = "syn_not_a_real_mega_user_handle"
        const val DOWNLOAD_TOKEN_PLACEHOLDER = "syn-not-a-real-mega-download-token"
        const val ROOT_FOLDER_HANDLE = "syn-mega-folder-root-01"
        const val CHILD_FOLDER_HANDLE = "syn-mega-folder-child-01"
        const val EMPTY_FOLDER_HANDLE = "syn-mega-folder-empty-01"
        const val FILE_VIDEO_ONE_HANDLE = "syn-mega-file-001"
        const val FILE_VIDEO_TWO_HANDLE = "syn-mega-file-002"
        const val FILE_ZERO_BYTE_HANDLE = "syn-mega-file-003"
        const val FILE_PHOTO_HANDLE = "syn-mega-file-004"
        const val FILE_ARCHIVE_HANDLE = "syn-mega-file-005"
        const val RESTRICTED_FILE_HANDLE = "syn-mega-file-restricted-01"
        const val VIDEO_ONE_SIZE_BYTES = 1_048_576L
        const val VIDEO_TWO_SIZE_BYTES = 2_097_152L
        const val ZERO_BYTE_SIZE_BYTES = 0L
        const val PHOTO_SIZE_BYTES = 524_288L
        const val ARCHIVE_SIZE_BYTES = 1_572_864L
        const val ROOT_FOLDER_DIRECT_BYTES =
            VIDEO_ONE_SIZE_BYTES + VIDEO_TWO_SIZE_BYTES + ZERO_BYTE_SIZE_BYTES
        const val CHILD_FOLDER_BYTES = PHOTO_SIZE_BYTES + ARCHIVE_SIZE_BYTES
        const val ROOT_FOLDER_TOTAL_BYTES = ROOT_FOLDER_DIRECT_BYTES + CHILD_FOLDER_BYTES
        const val EMPTY_FOLDER_TOTAL_BYTES = 0L
        const val SYNTHETIC_DOWNLOAD_BODY = "SYNTHETIC-MEGA-MEDIA-BYTES-NOT-A-REAL-VIDEO"

        val fileDownloadUrl: String =
            "https://downloads.example.invalid/mega/$FILE_VIDEO_ONE_HANDLE?syn_token=syn-not-a-real-token-0003"

        val loginResponseJson: String = """
            [
              {
                "ok": 1,
                "sessid": "syn-not-a-real-mega-session-placeholder",
                "csid": "syn-not-a-real-mega-csid",
                "tsid": "syn-not-a-real-mega-tsid",
                "privk": "syn-not-a-real-mega-privk",
                "k": "syn-not-a-real-mega-key",
                "u": "syn_not_a_real_mega_user_handle"
              }
            ]
        """.trimIndent()

        private fun folderNode(handle: String, parent: String, name: String): String =
            "{\"h\": \"$handle\", \"p\": \"$parent\", \"t\": 1, \"a\": {\"n\": \"$name\"}, \"ts\": 1767225600}"

        private fun fileNode(handle: String, parent: String, name: String, size: Long): String =
            "{\"h\": \"$handle\", \"p\": \"$parent\", \"t\": 0, \"a\": {\"n\": \"$name\", \"s\": $size}, \"ts\": 1767225600}"

        val rootFolderNodeJson: String = folderNode(ROOT_FOLDER_HANDLE, "", "Synthetic Folder")
        val childFolderNodeJson: String = folderNode(CHILD_FOLDER_HANDLE, ROOT_FOLDER_HANDLE, "Synthetic Subfolder")
        val emptyFolderNodeJson: String = folderNode(EMPTY_FOLDER_HANDLE, ROOT_FOLDER_HANDLE, "Synthetic Empty Folder")
        val videoOneNodeJson: String =
            fileNode(FILE_VIDEO_ONE_HANDLE, ROOT_FOLDER_HANDLE, "Synthetic Video One.mp4", VIDEO_ONE_SIZE_BYTES)
        val videoTwoNodeJson: String =
            fileNode(FILE_VIDEO_TWO_HANDLE, ROOT_FOLDER_HANDLE, "Synthetic Video Two.mp4", VIDEO_TWO_SIZE_BYTES)
        val zeroByteNodeJson: String =
            fileNode(FILE_ZERO_BYTE_HANDLE, ROOT_FOLDER_HANDLE, "Synthetic Zero Byte File.txt", ZERO_BYTE_SIZE_BYTES)
        val photoNodeJson: String =
            fileNode(FILE_PHOTO_HANDLE, CHILD_FOLDER_HANDLE, "Synthetic Photo.jpg", PHOTO_SIZE_BYTES)
        val archiveNodeJson: String =
            fileNode(FILE_ARCHIVE_HANDLE, CHILD_FOLDER_HANDLE, "Synthetic Archive.zip", ARCHIVE_SIZE_BYTES)

        private fun fetchNodesResponseJson(nodes: List<String>): String = buildString {
            append("[{\"f\": [\n")
            nodes.forEachIndexed { index, node ->
                append(node.prependIndent("  "))
                if (index != nodes.lastIndex) append(",")
                append("\n")
            }
            append("]}]\n")
        }

        /** Node listing for the synthetic folder tree (root folder, subfolder, empty folder, five files). */
        val fetchNodesResponseJson: String = fetchNodesResponseJson(
            listOf(
                rootFolderNodeJson,
                childFolderNodeJson,
                emptyFolderNodeJson,
                videoOneNodeJson,
                videoTwoNodeJson,
                zeroByteNodeJson,
                photoNodeJson,
                archiveNodeJson,
            ),
        )

        val emptyNodesResponseJson: String = "[{\"f\": []}]\n"

        val fileDownloadLinkResponseJson: String = """
            [
              {
                "g": "https://downloads.example.invalid/mega/syn-mega-file-001?syn_token=syn-not-a-real-token-0003",
                "s": 1048576,
                "at": "syn-not-a-real-mega-download-token"
              }
            ]
        """.trimIndent()

        /** MEGA error codes are negative integers inside a JSON array (`[{"e": -8}]`). */
        val errorBadRequestJson: String = """[{"e": -2}]"""

        /** `-8` (EEXPIRED): expired session/account. */
        val errorExpiredJson: String = """[{"e": -8}]"""

        /** `-9` (EBLOCKED): blocked/restricted account or content. */
        val errorRestrictedJson: String = """[{"e": -9}]"""

        /** `-11` (EKEY): missing/wrong decryption key for restricted shared content. */
        val errorDecryptionKeyJson: String = """[{"e": -11}]"""

        /**
         * `-5` (EFAILED) with HTTP 404. Synthetic approximation: MEGA's public error enum has no
         * dedicated ENOENT code, so the 404 fixture reuses the generic failure code.
         */
        val errorNotFoundJson: String = """[{"e": -5}]"""

        /** `-4` (ERATELIMIT): rate limited. */
        val errorRateLimitJson: String = """[{"e": -4}]"""

        /** `-1` (EINTERNAL): server error. */
        val errorInternalJson: String = """[{"e": -1}]"""

        /** `-14` (ETEMPUNAVAIL): temporarily unavailable. */
        val errorServiceUnavailableJson: String = """[{"e": -14}]"""

        val malformedJson: String = "[{\"f\": [{\"h\": \"syn-mega-file-truncated\""

        val errorBadRequest: CloudMockResponse = CloudMockResponse(400, errorBadRequestJson)
        val errorExpired: CloudMockResponse = CloudMockResponse(401, errorExpiredJson)
        val errorRestricted: CloudMockResponse = CloudMockResponse(403, errorRestrictedJson)
        val errorDecryptionKey: CloudMockResponse = CloudMockResponse(403, errorDecryptionKeyJson)
        val errorNotFound: CloudMockResponse = CloudMockResponse(404, errorNotFoundJson)
        val errorRateLimit: CloudMockResponse = CloudMockResponse(
            status = 429,
            body = errorRateLimitJson,
            headers = mapOf("Retry-After" to "30"),
        )
        val errorInternal: CloudMockResponse = CloudMockResponse(500, errorInternalJson)
        val errorServiceUnavailable: CloudMockResponse = CloudMockResponse(503, errorServiceUnavailableJson)

        val errorFixtures: List<CloudErrorFixture> = listOf(
            CloudErrorFixture(CloudProvider.MEGA, "bad_request", errorBadRequest),
            CloudErrorFixture(CloudProvider.MEGA, "expired", errorExpired),
            CloudErrorFixture(CloudProvider.MEGA, "restricted", errorRestricted),
            CloudErrorFixture(CloudProvider.MEGA, "decryption_key", errorDecryptionKey),
            CloudErrorFixture(CloudProvider.MEGA, "not_found", errorNotFound),
            CloudErrorFixture(CloudProvider.MEGA, "rate_limit", errorRateLimit),
            CloudErrorFixture(CloudProvider.MEGA, "internal", errorInternal),
            CloudErrorFixture(CloudProvider.MEGA, "service_unavailable", errorServiceUnavailable),
        )

        val mediaDownloadResponse: CloudMockResponse = CloudMockResponse(
            status = 200,
            body = SYNTHETIC_DOWNLOAD_BODY,
            contentType = "video/mp4",
        )

        val jsonFixtures: Map<String, String> = linkedMapOf(
            "loginResponseJson" to loginResponseJson,
            "rootFolderNodeJson" to rootFolderNodeJson,
            "childFolderNodeJson" to childFolderNodeJson,
            "emptyFolderNodeJson" to emptyFolderNodeJson,
            "videoOneNodeJson" to videoOneNodeJson,
            "videoTwoNodeJson" to videoTwoNodeJson,
            "zeroByteNodeJson" to zeroByteNodeJson,
            "photoNodeJson" to photoNodeJson,
            "archiveNodeJson" to archiveNodeJson,
            "fetchNodesResponseJson" to fetchNodesResponseJson,
            "emptyNodesResponseJson" to emptyNodesResponseJson,
            "fileDownloadLinkResponseJson" to fileDownloadLinkResponseJson,
            "errorBadRequestJson" to errorBadRequestJson,
            "errorExpiredJson" to errorExpiredJson,
            "errorRestrictedJson" to errorRestrictedJson,
            "errorDecryptionKeyJson" to errorDecryptionKeyJson,
            "errorNotFoundJson" to errorNotFoundJson,
            "errorRateLimitJson" to errorRateLimitJson,
            "errorInternalJson" to errorInternalJson,
            "errorServiceUnavailableJson" to errorServiceUnavailableJson,
        )

        val malformedFixtures: Map<String, String> = linkedMapOf("malformedJson" to malformedJson)

        val routes: List<CloudMockRoute> = listOf(
            // Session errors are matched through the synthetic `sid` query parameter.
            CloudMockRoute(
                name = "mega_expired_session",
                provider = CloudProvider.MEGA,
                method = "POST",
                path = "/cs",
                queryContains = mapOf("sid" to EXPIRED_SESSION_PLACEHOLDER),
                response = errorExpired,
            ),
            CloudMockRoute(
                name = "mega_restricted_session",
                provider = CloudProvider.MEGA,
                method = "POST",
                path = "/cs",
                queryContains = mapOf("sid" to RESTRICTED_SESSION_PLACEHOLDER),
                response = errorRestricted,
            ),

            // Login variants (synthetic account markers) precede the successful login route.
            CloudMockRoute(
                name = "mega_expired_login",
                provider = CloudProvider.MEGA,
                method = "POST",
                path = "/cs",
                bodyAction = "us",
                bodyContains = EXPIRED_ACCOUNT_EMAIL,
                response = errorExpired,
            ),
            CloudMockRoute(
                name = "mega_restricted_login",
                provider = CloudProvider.MEGA,
                method = "POST",
                path = "/cs",
                bodyAction = "us",
                bodyContains = RESTRICTED_ACCOUNT_EMAIL,
                response = errorRestricted,
            ),
            CloudMockRoute(
                name = "mega_login",
                provider = CloudProvider.MEGA,
                method = "POST",
                path = "/cs",
                bodyAction = "us",
                response = CloudMockResponse(200, loginResponseJson),
            ),

            // Node listing, download-link request and media download.
            CloudMockRoute(
                name = "mega_fetch_nodes",
                provider = CloudProvider.MEGA,
                method = "POST",
                path = "/cs",
                bodyAction = "f",
                response = CloudMockResponse(200, fetchNodesResponseJson),
            ),
            CloudMockRoute(
                name = "mega_get_restricted_download_link",
                provider = CloudProvider.MEGA,
                method = "POST",
                path = "/cs",
                bodyAction = "g",
                bodyContains = RESTRICTED_FILE_HANDLE,
                response = errorDecryptionKey,
            ),
            CloudMockRoute(
                name = "mega_get_download_link",
                provider = CloudProvider.MEGA,
                method = "POST",
                path = "/cs",
                bodyAction = "g",
                response = CloudMockResponse(200, fileDownloadLinkResponseJson),
            ),
            CloudMockRoute(
                name = "mega_media_download",
                provider = CloudProvider.MEGA,
                method = "GET",
                path = "/mega/$FILE_VIDEO_ONE_HANDLE",
                host = "downloads.example.invalid",
                response = mediaDownloadResponse,
            ),
        )
    }

    val defaultRoutes: List<CloudMockRoute> = Drive.routes + Dropbox.routes + Mega.routes

    val allErrorFixtures: List<CloudErrorFixture> =
        Drive.errorFixtures + Dropbox.errorFixtures + Mega.errorFixtures

    /** Every provider's parseable JSON fixtures, keyed by provider and fixture name. */
    val allJsonFixtures: Map<CloudProvider, Map<String, String>> = mapOf(
        CloudProvider.GOOGLE_DRIVE to Drive.jsonFixtures,
        CloudProvider.DROPBOX to Dropbox.jsonFixtures,
        CloudProvider.MEGA to Mega.jsonFixtures,
    )

    /** Every provider's deliberately malformed fixtures used to exercise parse-error paths. */
    val allMalformedFixtures: Map<CloudProvider, Map<String, String>> = mapOf(
        CloudProvider.GOOGLE_DRIVE to Drive.malformedFixtures,
        CloudProvider.DROPBOX to Dropbox.malformedFixtures,
        CloudProvider.MEGA to Mega.malformedFixtures,
    )
}



/** One synthetic request as seen by [CloudMockRouter]. */
data class CloudMockRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
) {
    private val parsedUrl = url.toHttpUrl()

    val host: String get() = parsedUrl.host
    val path: String get() = parsedUrl.encodedPath

    fun queryParam(name: String): String? = parsedUrl.queryParameter(name)

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/** A canned response served by [CloudMockRouter]. */
class CloudMockResponse(
    val status: Int,
    val body: String,
    val contentType: String? = CloudMockFixtures.JSON_CONTENT_TYPE,
    val headers: Map<String, String> = emptyMap(),
    rawBody: ByteArray? = null,
) {
    private val rawBytes: ByteArray? = rawBody?.copyOf()

    val bodyBytes: ByteArray get() = rawBytes?.copyOf() ?: body.toByteArray(Charsets.UTF_8)

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    override fun toString(): String =
        "CloudMockResponse(status=$status, contentType=$contentType, bodyBytes=${bodyBytes.size})"
}

/** A synthetic cloud error payload tagged with its provider, status and synthetic meaning. */
data class CloudErrorFixture(
    val provider: CloudProvider,
    val reason: String,
    val response: CloudMockResponse,
) {
    val status: Int get() = response.status
    val body: String get() = response.body
}

/** Route matching a synthetic request to a canned response. */
data class CloudMockRoute(
    val name: String,
    val provider: CloudProvider,
    val method: String,
    val path: String,
    val response: CloudMockResponse,
    val host: String? = null,
    val queryContains: Map<String, String> = emptyMap(),
    val queryExcludes: Map<String, String> = emptyMap(),
    val headerContains: Map<String, String> = emptyMap(),
    val bodyContains: String? = null,
    val bodyAction: String? = null,
) {
    fun matches(request: CloudMockRequest): Boolean {
        if (!request.method.equals(method, ignoreCase = true)) return false
        if (host != null && !request.host.equals(host, ignoreCase = true)) return false
        if (request.path != path) return false
        queryContains.forEach { (name, expected) ->
            if (request.queryParam(name)?.contains(expected) != true) return false
        }
        queryExcludes.forEach { (name, forbidden) ->
            if (request.queryParam(name)?.contains(forbidden) == true) return false
        }
        headerContains.forEach { (name, expected) ->
            if (request.header(name)?.contains(expected, ignoreCase = true) != true) return false
        }
        if (bodyContains != null && !request.body.orEmpty().contains(bodyContains)) return false
        if (bodyAction != null) {
            val actionPattern = Regex("\"a\"\\s*:\\s*\"" + Regex.escape(bodyAction) + "\"")
            if (!actionPattern.containsMatchIn(request.body.orEmpty())) return false
        }
        return true
    }
}

/**
 * Deterministic in-memory HTTP router for the synthetic cloud fixtures.
 *
 * [handle] records every request; unmatched requests receive a provider-shaped synthetic 404 and
 * are also recorded in [unmatchedRequests] so tests can assert no unexpected call was made.
 */
class CloudMockRouter(
    routes: List<CloudMockRoute> = CloudMockFixtures.defaultRoutes,
) {
    private val routeList: List<CloudMockRoute> = routes.toList()
    private val recordedRequests = Collections.synchronizedList(mutableListOf<CloudMockRequest>())
    private val recordedUnmatched = Collections.synchronizedList(mutableListOf<CloudMockRequest>())

    val requests: List<CloudMockRequest> get() = synchronized(recordedRequests) { recordedRequests.toList() }
    val unmatchedRequests: List<CloudMockRequest> get() = synchronized(recordedUnmatched) { recordedUnmatched.toList() }

    fun findRoute(request: CloudMockRequest): CloudMockRoute? = routeList.firstOrNull { it.matches(request) }

    /** Returns the matched response or null, without recording the request. */
    fun responseFor(request: CloudMockRequest): CloudMockResponse? = findRoute(request)?.response

    fun handle(request: CloudMockRequest): CloudMockResponse {
        recordedRequests += request
        val matched = responseFor(request)
        if (matched != null) return matched
        recordedUnmatched += request
        return CloudMockFixtures.fallbackNotFound(request)
    }

    fun clearRecords() {
        recordedRequests.clear()
        recordedUnmatched.clear()
    }

    /** Canned OkHttp client for resolver tests: pass into `HttpClient(...)` or use directly. */
    fun okHttpClient(): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val mock = handle(request.toCloudMockRequest())
        buildOkHttpResponse(request, mock)
    }.build()

    private fun Request.toCloudMockRequest(): CloudMockRequest {
        val requestBody = body
        val bodyText = when {
            requestBody == null -> null
            requestBody.isDuplex() || requestBody.isOneShot() -> null
            else -> Buffer().also { buffer -> requestBody.writeTo(buffer) }.readUtf8()
        }
        val headerMap = LinkedHashMap<String, String>()
        headers.forEach { (name, value) -> headerMap[name] = value }
        return CloudMockRequest(method = method, url = url.toString(), headers = headerMap, body = bodyText)
    }

    private fun buildOkHttpResponse(request: Request, mock: CloudMockResponse): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(mock.status)
            .message("Synthetic ${mock.status}")
        mock.headers.forEach { (name, value) -> builder.header(name, value) }
        val contentType = mock.contentType
        if (contentType != null && mock.header("Content-Type") == null) {
            builder.header("Content-Type", contentType)
        }
        return builder
            .body(mock.bodyBytes.toResponseBody(contentType?.toMediaTypeOrNull()))
            .build()
    }
}
