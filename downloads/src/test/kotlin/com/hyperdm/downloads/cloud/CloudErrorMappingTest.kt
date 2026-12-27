package com.hyperdm.downloads.cloud

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CloudErrorMappingTest {

    private fun map(
        provider: CloudProvider?,
        status: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
        auth: CloudAuthState? = null,
    ): CloudError = CloudErrorMapping.map(
        CloudErrorInput(
            provider = provider,
            statusCode = status,
            body = body,
            headers = headers,
            authState = auth,
        ),
    )

    private val driveOwnerDisabledBody = """
        {
          "error": {
            "errors": [
              {
                "domain": "global",
                "reason": "fileOwnerDisabled",
                "message": "File owner has disabled downloading of their files"
              }
            ],
            "code": 403,
            "message": "The user does not have sufficient permissions for this file."
          }
        }
    """.trimIndent()

    // region owner-disabled is never a sign-in prompt

    @Test
    fun `drive fileOwnerDisabled maps to an honest owner-disabled error`() {
        val error = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = driveOwnerDisabledBody,
            auth = CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE),
        )
        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(error.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(error.httpStatus).isEqualTo(403)
        assertThat(error.providerCode).isEqualTo("fileOwnerDisabled")
        assertThat(error.isOwnerDisabled).isTrue()
        assertThat(error.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(error.isAuthenticationProblem).isFalse()
        assertThat(error.retryable).isFalse()
        assertThat(error.message).doesNotContain("Sign in")
    }

    @Test
    fun `owner-disabled payload wins over a 401 status and over every auth state`() {
        val authStates = listOf(
            null,
            CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE),
            CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE),
            CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true),
            CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = false),
        )
        for (auth in authStates) {
            for (status in listOf(401, 403)) {
                val error = map(
                    provider = CloudProvider.GOOGLE_DRIVE,
                    status = status,
                    body = driveOwnerDisabledBody,
                    auth = auth,
                )
                assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
                assertThat(error.promptsSignIn).isFalse()
                assertThat(error.providerCode).isEqualTo("fileOwnerDisabled")
            }
        }
    }

    @Test
    fun `owner-disabled error page without json still maps honestly`() {
        val body = "<html><body><p>Sorry, the owner of this file has disabled downloading.</p></body></html>"
        val error = map(provider = CloudProvider.GOOGLE_DRIVE, status = 403, body = body)
        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.providerCode).isNull()
        assertThat(error.promptsSignIn).isFalse()
    }

    @Test
    fun `owner-disabled message field alone also maps honestly`() {
        val body = """{"error":{"message":"downloadsDisabledByOwner"}}"""
        val error = map(provider = CloudProvider.GOOGLE_DRIVE, status = 403, body = body)
        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.promptsSignIn).isFalse()
    }

    // endregion

    // region Drive payload mapping

    @Test
    fun `restricted and abusive drive files map to restricted file errors`() {
        val abusive = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = """{"error":{"errors":[{"reason":"cannotDownloadAbusiveFile"}],"code":403}}""",
        )
        assertThat(abusive).isInstanceOf(CloudError.RestrictedFile::class.java)
        assertThat(abusive.restriction).isEqualTo(CloudRestrictionReason.RESTRICTED_FILE)
        assertThat(abusive.providerCode).isEqualTo("cannotDownloadAbusiveFile")
        assertThat(abusive.promptsSignIn).isFalse()
        assertThat(abusive.userAction).isEqualTo(CloudUserAction.REQUEST_ACCESS)

        val notDownloadable = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = """{"error":{"errors":[{"reason":"fileNotDownloadable"}],"code":403}}""",
        )
        assertThat(notDownloadable).isInstanceOf(CloudError.RestrictedFile::class.java)
        assertThat(notDownloadable.providerCode).isEqualTo("fileNotDownloadable")
    }

    @Test
    fun `drive permission errors map to access denied without prompting sign-in`() {
        val insufficient = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = """{"error":{"errors":[{"reason":"insufficientFilePermissions"}],"code":403}}""",
        )
        assertThat(insufficient).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(insufficient.restriction).isEqualTo(CloudRestrictionReason.ACCESS_DENIED)
        assertThat(insufficient.providerCode).isEqualTo("insufficientFilePermissions")
        assertThat(insufficient.promptsSignIn).isFalse()

        val notAuthorized = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = """{"error":{"errors":[{"reason":"appNotAuthorizedToFile"}],"code":403}}""",
        )
        assertThat(notAuthorized).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(notAuthorized.providerCode).isEqualTo("appNotAuthorizedToFile")
    }

    @Test
    fun `drive rate limits and download quota are distinct and retryable`() {
        val rate = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = """{"error":{"errors":[{"reason":"userRateLimitExceeded"}],"code":403}}""",
        )
        assertThat(rate).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(rate.restriction).isEqualTo(CloudRestrictionReason.RATE_LIMITED)
        assertThat(rate.providerCode).isEqualTo("userRateLimitExceeded")
        assertThat(rate.retryable).isTrue()
        assertThat(rate.httpStatus).isEqualTo(403)

        val quota = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = """{"error":{"errors":[{"reason":"downloadQuotaExceeded"}],"code":403}}""",
        )
        assertThat(quota).isInstanceOf(CloudError.QuotaExceeded::class.java)
        assertThat(quota.restriction).isEqualTo(CloudRestrictionReason.QUOTA_EXCEEDED)
        assertThat(quota.providerCode).isEqualTo("downloadQuotaExceeded")
        assertThat(quota.retryable).isTrue()
        assertThat(quota).isNotEqualTo(rate)
    }

    @Test
    fun `drive not found backend error and unknown reason are typed`() {
        val notFound = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 404,
            body = """{"error":{"errors":[{"reason":"notFound"}],"code":404}}""",
        )
        assertThat(notFound).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(notFound.restriction).isEqualTo(CloudRestrictionReason.NOT_FOUND)
        assertThat(notFound.providerCode).isEqualTo("notFound")

        val backend = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 500,
            body = """{"error":{"errors":[{"reason":"backendError"}],"code":500}}""",
        )
        assertThat(backend).isInstanceOf(CloudError.TransientFailure::class.java)
        assertThat(backend.restriction).isEqualTo(CloudRestrictionReason.TRANSIENT_FAILURE)
        assertThat(backend.providerCode).isEqualTo("backendError")
        assertThat(backend.retryable).isTrue()

        val unknown = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 400,
            body = """{"error":"someFutureReason"}""",
        )
        assertThat(unknown).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(unknown.providerCode).isEqualTo("someFutureReason")
        assertThat(unknown.restriction).isEqualTo(CloudRestrictionReason.UNKNOWN)
    }

    // endregion

    // region token and session errors

    @Test
    fun `drive invalid_token maps to refresh-required session expired`() {
        val body = """{"error":"invalid_token","error_description":"Invalid Value"}"""
        val withToken = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 401,
            body = body,
            auth = CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE),
        )
        assertThat(withToken).isInstanceOf(CloudError.SessionExpired::class.java)
        val expired = withToken as CloudError.SessionExpired
        assertThat(expired.restriction).isEqualTo(CloudRestrictionReason.SESSION_EXPIRED)
        assertThat(expired.httpStatus).isEqualTo(401)
        assertThat(expired.requiresRefresh).isTrue()
        assertThat(expired.signInFallbackRequired).isFalse()
        assertThat(expired.userAction).isEqualTo(CloudUserAction.REFRESH_SESSION)
        assertThat(expired.providerCode).isEqualTo("invalid_token")

        val noAuth = map(provider = CloudProvider.GOOGLE_DRIVE, status = 401, body = body)
        assertThat(noAuth).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat((noAuth as CloudError.SessionExpired).requiresRefresh).isTrue()

        val expiredState = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 401,
            auth = CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true),
        )
        assertThat(expiredState).isInstanceOf(CloudError.SessionExpired::class.java)

        val unrefreshable = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 401,
            auth = CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = false),
        )
        assertThat(unrefreshable).isInstanceOf(CloudError.SignInRequired::class.java)

        val signedOut = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 401,
            auth = CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE),
        )
        assertThat(signedOut).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(signedOut.promptsSignIn).isTrue()
        assertThat(signedOut.userAction).isEqualTo(CloudUserAction.SIGN_IN)
    }

    @Test
    fun `oauth invalid_grant requires sign-in instead of a doomed refresh`() {
        val body = """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}"""
        val error = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 400,
            body = body,
            auth = CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE),
        )
        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(error.providerCode).isEqualTo("invalid_grant")
        assertThat(error.promptsSignIn).isTrue()
        assertThat(error.userAction).isEqualTo(CloudUserAction.SIGN_IN)

        val invalidClient = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 401,
            body = """{"error":"invalid_client"}""",
        )
        assertThat(invalidClient).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(invalidClient.providerCode).isEqualTo("invalid_client")
    }

    @Test
    fun `dropbox token and shared link errors map to typed errors`() {
        val expiredToken = map(
            provider = CloudProvider.DROPBOX,
            status = 401,
            body = """{"error_summary":"expired_access_token/","error":{".tag":"expired_access_token"}}""",
            auth = CloudAuthState.TokenPresent(CloudProvider.DROPBOX),
        )
        assertThat(expiredToken).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat(expiredToken.providerCode).isEqualTo("expired_access_token")
        assertThat((expiredToken as CloudError.SessionExpired).requiresRefresh).isTrue()

        val notFound = map(
            provider = CloudProvider.DROPBOX,
            status = 404,
            body = """{"error_summary":"shared_link_not_found/","error":{".tag":"not_found"}}""",
        )
        assertThat(notFound).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(notFound.providerCode).isEqualTo("shared_link_not_found")
        assertThat(notFound.restriction).isEqualTo(CloudRestrictionReason.NOT_FOUND)

        val accessDenied = map(
            provider = CloudProvider.DROPBOX,
            status = 403,
            body = """{"error_summary":"shared_link_access_denied/","error":{".tag":"access_denied"}}""",
        )
        assertThat(accessDenied).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(accessDenied.providerCode).isEqualTo("shared_link_access_denied")

        val restricted = map(
            provider = CloudProvider.DROPBOX,
            status = 403,
            body = """{"error_summary":"restricted_content/","error":{".tag":"restricted_content"}}""",
        )
        assertThat(restricted).isInstanceOf(CloudError.RestrictedFile::class.java)
        assertThat(restricted.providerCode).isEqualTo("restricted_content")
        assertThat(restricted.promptsSignIn).isFalse()
    }

    @Test
    fun `dropbox rate limit honors retry-after header`() {
        val error = map(
            provider = CloudProvider.DROPBOX,
            status = 429,
            body = """{"error_summary":"too_many_requests/","error":{".tag":"too_many_requests"}}""",
            headers = mapOf("retry-after" to "30"),
        )
        assertThat(error).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(error.retryAfterSeconds).isEqualTo(30L)
        assertThat(error.providerCode).isEqualTo("too_many_requests")
        assertThat(error.retryable).isTrue()
    }

    // endregion

    // region MEGA numeric error codes

    @Test
    fun `mega blocked account is not confused with owner-disabled or sign-in`() {
        val blocked = map(provider = CloudProvider.MEGA, status = 200, body = """{"e":-16}""")
        assertThat(blocked).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(blocked.restriction).isEqualTo(CloudRestrictionReason.ACCOUNT_BLOCKED)
        assertThat(blocked.providerCode).isEqualTo("mega:-16")
        assertThat(blocked.promptsSignIn).isFalse()
        assertThat(blocked.isOwnerDisabled).isFalse()

        val businessPastDue = map(provider = CloudProvider.MEGA, status = 200, body = """{"e":-28}""")
        assertThat(businessPastDue).isInstanceOf(CloudError.AccountBlocked::class.java)

        val ownerDisabled = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = driveOwnerDisabledBody,
        )
        assertThat(ownerDisabled).isNotEqualTo(blocked)
    }

    @Test
    fun `mega api error codes map to the right typed errors`() {
        assertThat(map(CloudProvider.MEGA, 200, """{"e":-4}""")).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(map(CloudProvider.MEGA, 200, """{"e":-6}""")).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(map(CloudProvider.MEGA, 200, """{"e":-19}""")).isInstanceOf(CloudError.RateLimited::class.java)

        assertThat(map(CloudProvider.MEGA, 200, """{"e":-8}""")).isInstanceOf(CloudError.LinkExpired::class.java)
        assertThat(map(CloudProvider.MEGA, 200, """{"e":-9}""")).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(map(CloudProvider.MEGA, 200, """{"e":-11}""")).isInstanceOf(CloudError.AccessDenied::class.java)

        val key = map(CloudProvider.MEGA, 200, """{"e":-14}""")
        assertThat(key).isInstanceOf(CloudError.InvalidShareKey::class.java)
        assertThat(key.restriction).isEqualTo(CloudRestrictionReason.INVALID_SHARE_KEY)
        assertThat(key.providerCode).isEqualTo("mega:-14")

        val quota = map(
            CloudProvider.MEGA,
            200,
            """{"e":-17}""",
            headers = mapOf("Retry-After" to "120"),
        )
        assertThat(quota).isInstanceOf(CloudError.QuotaExceeded::class.java)
        assertThat(quota.retryAfterSeconds).isEqualTo(120L)
        assertThat(quota.providerCode).isEqualTo("mega:-17")
        assertThat(map(CloudProvider.MEGA, 200, """{"e":-24}""")).isInstanceOf(CloudError.QuotaExceeded::class.java)
        assertThat(map(CloudProvider.MEGA, 200, """{"e":-29}""")).isInstanceOf(CloudError.QuotaExceeded::class.java)

        for (code in listOf(-3, -5, -18, -23)) {
            assertThat(map(CloudProvider.MEGA, 200, """{"e":$code}"""))
                .isInstanceOf(CloudError.TransientFailure::class.java)
        }

        val appKey = map(CloudProvider.MEGA, 200, """{"e":-22}""")
        assertThat(appKey).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(appKey.providerCode).isEqualTo("mega:-22")
    }

    @Test
    fun `mega bad session id is a token problem and depends on the auth state`() {
        val withToken = map(
            provider = CloudProvider.MEGA,
            status = 200,
            body = """{"e":-15}""",
            auth = CloudAuthState.TokenPresent(CloudProvider.MEGA),
        )
        assertThat(withToken).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat(withToken.providerCode).isEqualTo("mega:-15")
        assertThat((withToken as CloudError.SessionExpired).requiresRefresh).isTrue()

        val signedOut = map(
            provider = CloudProvider.MEGA,
            status = 200,
            body = """{"e":-15}""",
            auth = CloudAuthState.SignedOut(CloudProvider.MEGA),
        )
        assertThat(signedOut).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(signedOut.providerCode).isEqualTo("mega:-15")

        val bareCode = map(
            provider = CloudProvider.MEGA,
            status = 200,
            body = "-16",
            auth = CloudAuthState.TokenPresent(CloudProvider.MEGA),
        )
        assertThat(bareCode).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(bareCode.providerCode).isEqualTo("mega:-16")
    }

    // endregion

    // region status fallbacks

    @Test
    fun `status fallbacks are honest for 401 403 404 410 429 and 5xx`() {
        assertThat(map(null, 401)).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat(map(null, 403)).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(map(null, 404)).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(map(null, 410)).isInstanceOf(CloudError.LinkExpired::class.java)
        assertThat(map(null, 429)).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(map(null, 408)).isInstanceOf(CloudError.TransientFailure::class.java)
        assertThat(map(null, 425)).isInstanceOf(CloudError.TransientFailure::class.java)
        for (status in listOf(500, 502, 503, 504, 599)) {
            assertThat(map(CloudProvider.GOOGLE_DRIVE, status)).isInstanceOf(CloudError.TransientFailure::class.java)
        }
        assertThat(map(null, 400)).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(map(null, 418)).isInstanceOf(CloudError.Unknown::class.java)
    }

    @Test
    fun `status 403 respects the auth state only when the payload is not decisive`() {
        val signedOut = map(
            CloudProvider.DROPBOX,
            403,
            auth = CloudAuthState.SignedOut(CloudProvider.DROPBOX),
        )
        assertThat(signedOut).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(signedOut.promptsSignIn).isFalse()

        val refreshable = map(
            CloudProvider.DROPBOX,
            403,
            auth = CloudAuthState.Expired(CloudProvider.DROPBOX, canRefresh = true),
        )
        assertThat(refreshable).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat(refreshable.providerCode).isNull()

        val blocked = map(
            CloudProvider.DROPBOX,
            403,
            auth = CloudAuthState.Blocked(CloudProvider.DROPBOX),
        )
        assertThat(blocked).isInstanceOf(CloudError.AccountBlocked::class.java)
    }

    @Test
    fun `status 200 empty or garbage bodies are malformed responses`() {
        assertThat(map(CloudProvider.GOOGLE_DRIVE, 200, "")).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(map(CloudProvider.GOOGLE_DRIVE, 200, "<html>oops</html>"))
            .isInstanceOf(CloudError.MalformedResponse::class.java)
        val unknownCode = map(CloudProvider.GOOGLE_DRIVE, 200, """{"error":"new_code"}""")
        assertThat(unknownCode).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(unknownCode.providerCode).isEqualTo("new_code")
        assertThat(unknownCode.httpStatus).isEqualTo(200)
    }

    @Test
    fun `convenience overload matches the input object overload`() {
        val direct = CloudErrorMapping.map(
            provider = CloudProvider.GOOGLE_DRIVE,
            statusCode = 403,
            body = driveOwnerDisabledBody,
        )
        val viaInput = CloudErrorMapping.map(
            CloudErrorInput(
                provider = CloudProvider.GOOGLE_DRIVE,
                statusCode = 403,
                body = driveOwnerDisabledBody,
            ),
        )
        assertThat(direct).isEqualTo(viaInput)
    }

    // endregion

    // region payload parsing and privacy

    @Test
    fun `payload parser extracts provider codes and messages without a json library`() {
        val drive = CloudErrorMapping.parsePayload(driveOwnerDisabledBody)
        assertThat(drive.errorCodes).contains("fileOwnerDisabled")
        assertThat(drive.messages).contains("File owner has disabled downloading of their files")
        assertThat(drive.megaErrorCode).isNull()

        val dropbox = CloudErrorMapping.parsePayload(
            """{"error_summary":"shared_link_not_found/","error":{".tag":"not_found"}}""",
        )
        assertThat(dropbox.errorCodes).containsAtLeast("shared_link_not_found/", "not_found")

        val huge = CloudErrorMapping.parsePayload("""{"e":-17}""")
        assertThat(huge.megaErrorCode).isEqualTo(-17)

        assertThat(CloudErrorMapping.parsePayload("")).isEqualTo(CloudErrorPayload())
        assertThat(CloudErrorMapping.parsePayload("   ").isEmpty).isTrue()

        // Truncated/garbage JSON is scanned safely and never throws.
        val truncated = CloudErrorMapping.parsePayload("""{"error": "invalid_token", "error_description": """)
        assertThat(truncated.errorCodes).contains("invalid_token")

        val escaped = CloudErrorMapping.parsePayload("""{"error":"invalid\"token"}""")
        assertThat(escaped.errorCodes).contains("invalid\"token")
    }

    @Test
    fun `retry-after parsing accepts delta seconds only`() {
        assertThat(CloudErrorMapping.retryAfterSeconds(mapOf("Retry-After" to "45"))).isEqualTo(45L)
        assertThat(CloudErrorMapping.retryAfterSeconds(mapOf("retry-after" to "0"))).isEqualTo(0L)
        assertThat(CloudErrorMapping.retryAfterSeconds(mapOf("Retry-After" to "Wed, 21 Oct 2015 07:28:00 GMT"))).isNull()
        assertThat(CloudErrorMapping.retryAfterSeconds(mapOf("Retry-After" to "-5"))).isNull()
        assertThat(CloudErrorMapping.retryAfterSeconds(mapOf("Retry-After" to "abc"))).isNull()
        assertThat(CloudErrorMapping.retryAfterSeconds(emptyMap())).isNull()
    }

    @Test
    fun `provider codes are short sanitized tokens and bodies are never dumped`() {
        val longSecret = "secret" + "x".repeat(300)
        val error = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 400,
            body = """{"error":"$longSecret"}""",
        )
        assertThat(error).isInstanceOf(CloudError.Unknown::class.java)
        val code = error.providerCode
        assertThat(code).isNotNull()
        assertThat(code!!.length).isAtMost(64)
        assertThat(code).isNotEqualTo(longSecret)
        assertThat(error.message).isEqualTo("The cloud provider request failed.")
        assertThat(error.message).doesNotContain("secret")

        val spaced = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 400,
            body = """{"error":"bad code with spaces and <html>"}""",
        )
        val spacedCode = spaced.providerCode!!
        assertThat(spacedCode).doesNotContain(" ")
        assertThat(spacedCode).doesNotContain("<")
        assertThat(spacedCode).isEqualTo("badcodewithspacesandhtml")
    }

    @Test
    fun `owner-disabled is not produced by a plain access denied payload`() {
        val denied = map(
            provider = CloudProvider.GOOGLE_DRIVE,
            status = 403,
            body = """{"error":{"errors":[{"reason":"forbidden"}],"code":403}}""",
        )
        assertThat(denied).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(denied.isOwnerDisabled).isFalse()
        assertThat(denied.promptsSignIn).isFalse()
    }

    // endregion
}
