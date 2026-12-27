@file:OptIn(ExperimentalCoroutinesApi::class)

package com.hyperdm.app.features.cloud

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64

class DriveAuthHelperTest {

    // region Fixtures

    private class FakeTransport(
        var handler: (DriveHttpRequest) -> DriveHttpResponse = { tokenHttpResponse() },
    ) : DriveAuthTransport {
        val requests = mutableListOf<DriveHttpRequest>()
        var failure: Throwable? = null

        override suspend fun execute(request: DriveHttpRequest): DriveHttpResponse {
            requests.add(request)
            failure?.let { throw it }
            return handler(request)
        }
    }

    private class FakeTokenStore(
        var stored: DriveStoredTokens? = null,
    ) : DriveTokenStore {
        var loadCalls = 0
        var saveCalls = 0
        var clearCalls = 0
        var failLoad = false
        var failSave = false
        var failClear = false

        override suspend fun load(): DriveStoredTokens? {
            loadCalls++
            if (failLoad) throw IOException("sentinel storage load failure")
            return stored
        }

        override suspend fun save(tokens: DriveStoredTokens) {
            if (failSave) throw IOException("sentinel storage save failure")
            saveCalls++
            stored = tokens
        }

        override suspend fun clear() {
            if (failClear) throw IOException("sentinel storage clear failure")
            clearCalls++
            stored = null
        }
    }

    private class MutableClock(var now: Long = BASE_TIME) : () -> Long {
        override fun invoke(): Long = now
    }

    private class AuthorizationSession(
        val deferred: Deferred<DriveAuthOutcome>,
        val launchedUrl: String,
        val authorizing: DriveAuthState.Authorizing,
    )

    private fun config() = DriveAuthConfig(
        clientId = TEST_CLIENT_ID,
        redirectUri = TEST_REDIRECT_URI,
    )

    private fun helper(
        transport: DriveAuthTransport,
        store: DriveTokenStore,
        clock: () -> Long = MutableClock(),
        expirySkewMillis: Long = DriveAuthHelper.DEFAULT_EXPIRY_SKEW_MILLIS,
    ): DriveAuthHelper = DriveAuthHelper(
        config = config(),
        transport = transport,
        tokenStore = store,
        clock = clock,
        expirySkewMillis = expirySkewMillis,
        randomBytes = ::fixedRandomBytes,
    )

    private suspend fun TestScope.startAuthorization(helper: DriveAuthHelper): AuthorizationSession {
        var launched = ""
        var captured: DriveAuthState.Authorizing? = null
        val deferred = async {
            helper.authorize { url ->
                launched = url
                captured = helper.state.value as? DriveAuthState.Authorizing
            }
        }
        runCurrent()
        val authorizing = captured ?: error("openBrowser was not invoked while Authorizing")
        assertThat(helper.state.value).isInstanceOf(DriveAuthState.AwaitingCallback::class.java)
        return AuthorizationSession(deferred, launched, authorizing)
    }

    private fun callbackUri(
        code: String? = AUTH_CODE,
        state: String? = FIXED_STATE,
        error: String? = null,
        extra: List<Pair<String, String>> = emptyList(),
    ): String {
        val params = buildList {
            if (code != null) add("code" to code)
            if (state != null) add("state" to state)
            if (error != null) add("error" to error)
            addAll(extra)
        }
        val query = params.joinToString("&") { (name, value) ->
            URLEncoder.encode(name, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8")
        }
        return TEST_REDIRECT_URI + "?" + query
    }

    private fun queryParams(url: String): Map<String, String> {
        // Accepts a full URL (uses the query after '?') or a bare form-encoded body.
        val query = if ('?' in url) url.substringAfter('?') else url
        if (query.isEmpty()) return emptyMap()
        return query.split('&').associate { part ->
            val name = part.substringBefore('=')
            val value = part.substringAfter('=', missingDelimiterValue = "")
            URLDecoder.decode(name, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
    }

    // endregion

    // region Happy path / PKCE

    @Test
    fun happyPath_buildsPkceAuthorizationUrl_exchangesCodeAndStoresTokens() = runTest {
        val transport = FakeTransport { tokenHttpResponse() }
        val store = FakeTokenStore()
        val clock = MutableClock()
        val helper = helper(transport, store, clock)

        val session = startAuthorization(helper)
        val authorizing = session.authorizing
        assertThat(authorizing.stateNonce).isEqualTo(FIXED_STATE)
        assertThat(authorizing.codeVerifier).isEqualTo(FIXED_VERIFIER)
        assertThat(authorizing.codeChallenge).isEqualTo(FIXED_CHALLENGE)
        assertThat(authorizing.stateNonce).isNotEqualTo(authorizing.codeVerifier)

        // Authorization URL: fixed endpoint, fixed scope, PKCE S256, offline consent.
        assertThat(session.launchedUrl).startsWith(DriveOAuthEndpoints.AUTHORIZATION_ENDPOINT + "?")
        val params = queryParams(session.launchedUrl)
        assertThat(params["client_id"]).isEqualTo(TEST_CLIENT_ID)
        assertThat(params["redirect_uri"]).isEqualTo(TEST_REDIRECT_URI)
        assertThat(params["response_type"]).isEqualTo("code")
        assertThat(params["scope"]).isEqualTo(REQUIRED_SCOPE)
        assertThat(params["state"]).isEqualTo(FIXED_STATE)
        assertThat(params["code_challenge"]).isEqualTo(FIXED_CHALLENGE)
        assertThat(params["code_challenge_method"]).isEqualTo("S256")
        assertThat(params["access_type"]).isEqualTo("offline")
        assertThat(params["prompt"]).isEqualTo("consent")
        assertThat(params.keys).doesNotContain("client_secret")
        assertThat(DriveAuthHelper.REQUIRED_SCOPES).containsExactly(REQUIRED_SCOPE)

        assertThat(helper.handleRedirectUri(callbackUri())).isTrue()
        val outcome = session.deferred.await()

        assertThat(outcome).isEqualTo(
            DriveAuthOutcome.Authorized(
                expiresAtEpochMillis = BASE_TIME + 3_600_000L,
                scopes = listOf(REQUIRED_SCOPE),
                hasRefreshToken = true,
                accountLabel = null,
                refreshed = false,
            ),
        )
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Authorized(
                expiresAtEpochMillis = BASE_TIME + 3_600_000L,
                scopes = listOf(REQUIRED_SCOPE),
                hasRefreshToken = true,
                accountLabel = null,
            ),
        )

        // Token exchange request is a form POST to the fixed token endpoint with PKCE verifier.
        assertThat(transport.requests).hasSize(1)
        val request = transport.requests.single()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.url).isEqualTo(DriveOAuthEndpoints.TOKEN_ENDPOINT)
        assertThat(request.headers["Content-Type"]).isEqualTo("application/x-www-form-urlencoded")
        assertThat(request.headers.keys).doesNotContain("Authorization")
        val form = queryParams(request.body.orEmpty())
        assertThat(form["grant_type"]).isEqualTo("authorization_code")
        assertThat(form["code"]).isEqualTo(AUTH_CODE)
        assertThat(form["code_verifier"]).isEqualTo(FIXED_VERIFIER)
        assertThat(form["client_id"]).isEqualTo(TEST_CLIENT_ID)
        assertThat(form["redirect_uri"]).isEqualTo(TEST_REDIRECT_URI)
        assertThat(form.keys).doesNotContain("client_secret")
        assertThat(form.keys).doesNotContain("refresh_token")

        // Tokens persisted only through the port, with absolute expiry from injected clock.
        val stored = requireNotNull(store.stored)
        assertThat(store.saveCalls).isEqualTo(1)
        assertThat(stored.accessToken).isEqualTo(ACCESS_TOKEN)
        assertThat(stored.refreshToken).isEqualTo(REFRESH_TOKEN)
        assertThat(stored.tokenType).isEqualTo("Bearer")
        assertThat(stored.expiresAtEpochMillis).isEqualTo(BASE_TIME + 3_600_000L)
        assertThat(stored.obtainedAtEpochMillis).isEqualTo(BASE_TIME)
        assertThat(stored.scopes).containsExactly(REQUIRED_SCOPE)
        assertThat(stored.blockedReason).isNull()
    }

    @Test
    fun exchange_preservesExistingRefreshTokenWhenResponseOmitsIt() = runTest {
        val store = FakeTokenStore(
            DriveStoredTokens(
                accessToken = "old-access",
                refreshToken = REFRESH_TOKEN,
                expiresAtEpochMillis = BASE_TIME - 1_000L,
                obtainedAtEpochMillis = BASE_TIME - 10_000L,
                scopes = listOf(REQUIRED_SCOPE),
                accountLabel = "person@example.com",
            ),
        )
        val transport = FakeTransport { tokenHttpResponse(refreshToken = null) }
        val helper = helper(transport, store, MutableClock())

        val session = startAuthorization(helper)
        helper.handleRedirectUri(callbackUri(state = session.authorizing.stateNonce))
        val outcome = session.deferred.await()

        assertThat(outcome).isInstanceOf(DriveAuthOutcome.Authorized::class.java)
        val stored = requireNotNull(store.stored)
        assertThat(stored.accessToken).isEqualTo(ACCESS_TOKEN)
        assertThat(stored.refreshToken).isEqualTo(REFRESH_TOKEN)
        assertThat(stored.accountLabel).isEqualTo("person@example.com")
    }

    // endregion

    // region Callback validation

    @Test
    fun stateMismatch_failsTypedWithoutCallingTokenEndpointOrSaving() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        val consumed = helper.handleRedirectUri(callbackUri(state = "wrong-state-nonce"))

        assertThat(consumed).isTrue()
        assertThat(session.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.STATE_MISMATCH),
        )
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(
                reason = DriveAuthFailure.STATE_MISMATCH,
                retryable = true,
                promptsSignIn = false,
            ),
        )
        assertThat(transport.requests).isEmpty()
        assertThat(store.stored).isNull()
        assertThat(store.saveCalls).isEqualTo(0)
    }

    @Test
    fun missingStateInCallback_failsStateMismatch() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        assertThat(helper.handleRedirectUri(callbackUri(state = null))).isTrue()
        assertThat(session.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.STATE_MISMATCH),
        )
        assertThat(transport.requests).isEmpty()
    }

    @Test
    fun accessDeniedCallback_mapsToTypedDeniedWithoutExchange() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        assertThat(
            helper.handleRedirectUri(
                callbackUri(
                    code = null,
                    state = session.authorizing.stateNonce,
                    error = "access_denied",
                    extra = listOf("error_description" to ERROR_DESCRIPTION_SENTINEL),
                ),
            ),
        ).isTrue()
        val outcome = session.deferred.await()

        assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.ACCESS_DENIED))
        assertThat(outcome.retryable).isTrue()
        assertThat(outcome.promptsSignIn).isTrue()
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(
                reason = DriveAuthFailure.ACCESS_DENIED,
                retryable = true,
                promptsSignIn = true,
            ),
        )
        assertThat(outcome.toString()).doesNotContain(ERROR_DESCRIPTION_SENTINEL)
        assertThat(transport.requests).isEmpty()
        assertThat(store.stored).isNull()
    }

    @Test
    fun missingCodeCallback_failsTypedMissingCodeWithoutExchange() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        assertThat(
            helper.handleRedirectUri(callbackUri(code = null, state = session.authorizing.stateNonce)),
        ).isTrue()
        assertThat(session.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.MISSING_CODE),
        )
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.MISSING_CODE, retryable = true, promptsSignIn = false),
        )
        assertThat(transport.requests).isEmpty()
    }

    @Test
    fun blankCodeAndErrorWithValidState_errorTakesPrecedence() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        helper.handleRedirectUri(
            callbackUri(
                code = "   ",
                state = session.authorizing.stateNonce,
                error = "access_denied",
            ),
        )
        assertThat(session.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.ACCESS_DENIED),
        )
        assertThat(transport.requests).isEmpty()
    }

    @Test
    fun callbackQueryIsPercentDecoded_andFirstDuplicateStateWins() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)
        val nonce = session.authorizing.stateNonce

        // Percent-encoded state (valid) plus a duplicate bogus state that must be ignored.
        val uri = TEST_REDIRECT_URI +
            "?code=" + URLEncoder.encode("code%2Bwith%2Fchars", "UTF-8") +
            "&state=" + URLEncoder.encode(nonce, "UTF-8") +
            "&state=attacker-state"
        assertThat(helper.handleRedirectUri(uri)).isTrue()
        assertThat(session.deferred.await()).isInstanceOf(DriveAuthOutcome.Authorized::class.java)
        val form = queryParams(transport.requests.single().body.orEmpty())
        // URLEncoder encoded '%' as %25, so the server receives the literal text as sent.
        assertThat(form["code"]).isEqualTo("code%2Bwith%2Fchars")
    }

    @Test
    fun unrelatedRedirectUri_isNotConsumedAndLeavesStateUntouched() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)

        assertThat(helper.handleRedirectUri("https://example.test/other?code=x&state=y")).isFalse()
        assertThat(helper.handleRedirectUri(null)).isFalse()
        assertThat(helper.handleRedirectUri("")).isFalse()
        assertThat(helper.handleRedirectUri(TEST_REDIRECT_URI + "Extra?code=x")).isFalse()
        assertThat(helper.state.value).isEqualTo(DriveAuthState.Idle)
        assertThat(transport.requests).isEmpty()
    }

    @Test
    fun malformedCallbacks_failTypedInvalidResponse() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)

        // Fragment on an implicit-style callback is rejected.
        var session = startAuthorization(helper)
        assertThat(
            helper.handleRedirectUri(
                TEST_REDIRECT_URI + "?code=$AUTH_CODE&state=${session.authorizing.stateNonce}#frag",
            ),
        ).isTrue()
        assertThat(session.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.INVALID_RESPONSE),
        )

        // Invalid percent-encoding is rejected without crashing.
        session = startAuthorization(helper)
        assertThat(
            helper.handleRedirectUri(
                TEST_REDIRECT_URI + "?code=%ZZ&state=${session.authorizing.stateNonce}",
            ),
        ).isTrue()
        assertThat(session.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.INVALID_RESPONSE),
        )
        assertThat(transport.requests).isEmpty()
    }

    @Test
    fun staleCallbackWithoutPendingAuthorization_neverClobbersActiveSession() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)

        // Idle: stale callback surfaces a typed mismatch.
        assertThat(helper.handleRedirectUri(callbackUri())).isTrue()
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.STATE_MISMATCH, retryable = true, promptsSignIn = false),
        )

        // Authorized: stale callback is consumed but leaves the session state intact.
        val session = startAuthorization(helper)
        helper.handleRedirectUri(callbackUri(state = session.authorizing.stateNonce))
        session.deferred.await()
        val authorized = helper.state.value
        assertThat(authorized).isInstanceOf(DriveAuthState.Authorized::class.java)
        assertThat(helper.handleRedirectUri(callbackUri(state = FIXED_STATE))).isTrue()
        assertThat(helper.state.value).isEqualTo(authorized)
        assertThat(store.stored).isNotNull()
    }

    // endregion

    // region Token response validation

    @Test
    fun malformedTokenResponse_mapsToTypedInvalidResponse() = runTest {
        val bodies = listOf(
            "{not valid json",
            "[]",
            "{}",
            "{\"access_token\":\"\"}",
            "{\"access_token\":\"only-access\"}",
            "{\"access_token\":\"a\",\"expires_in\":0}",
            "{\"access_token\":\"a\",\"expires_in\":-5}",
            "{\"access_token\":\"a\",\"expires_in\":\"3600\"}",
            "{\"access_token\":\"a\",\"expires_in\":3600,\"token_type\":\"   \"}",
            "{\"access_token\":\"a\",\"expires_in\":3600,\"scope\":42}",
            "{\"access_token\":\"a\",\"expires_in\":3600,\"refresh_token\":7}",
        )
        for (body in bodies) {
            val transport = FakeTransport { DriveHttpResponse(200, body) }
            val store = FakeTokenStore()
            val helper = helper(transport, store)
            val session = startAuthorization(helper)

            assertThat(helper.handleRedirectUri(callbackUri(state = session.authorizing.stateNonce))).isTrue()
            val outcome = session.deferred.await()
            assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.INVALID_RESPONSE))
            assertThat(helper.state.value).isEqualTo(
                DriveAuthState.Failed(DriveAuthFailure.INVALID_RESPONSE, retryable = true, promptsSignIn = false),
            )
            assertThat(store.stored).isNull()
            assertThat(store.saveCalls).isEqualTo(0)
        }
    }

    @Test
    fun tokenResponseDefaultsOmittedScopeAndTokenTypeToRequestedDefaults() = runTest {
        val transport = FakeTransport {
            DriveHttpResponse(200, "{\"access_token\":\"$ACCESS_TOKEN\",\"expires_in\":3599}")
        }
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        helper.handleRedirectUri(callbackUri(state = session.authorizing.stateNonce))
        val outcome = session.deferred.await()

        assertThat(outcome).isInstanceOf(DriveAuthOutcome.Authorized::class.java)
        val stored = requireNotNull(store.stored)
        assertThat(stored.tokenType).isEqualTo("Bearer")
        assertThat(stored.scopes).containsExactly(REQUIRED_SCOPE)
        assertThat(stored.expiresAtEpochMillis).isEqualTo(BASE_TIME + 3_599_000L)
    }

    @Test
    fun tokenEndpointTypedErrors_mapHonestly() = runTest {
        data class Case(val response: DriveHttpResponse, val expected: DriveAuthFailure)

        val cases = listOf(
            Case(DriveHttpResponse(500, "<html>oops</html>"), DriveAuthFailure.SERVER_ERROR),
            Case(DriveHttpResponse(503, "{\"error\":\"temporarily_unavailable\"}"), DriveAuthFailure.SERVER_ERROR),
            Case(DriveHttpResponse(429, ""), DriveAuthFailure.RATE_LIMITED),
            Case(DriveHttpResponse(400, "{\"error\":\"userRateLimitExceeded\"}"), DriveAuthFailure.RATE_LIMITED),
            Case(DriveHttpResponse(401, ""), DriveAuthFailure.INVALID_CLIENT),
            Case(DriveHttpResponse(400, "{\"error\":\"invalid_client\"}"), DriveAuthFailure.INVALID_CLIENT),
            Case(DriveHttpResponse(400, "{\"error\":\"invalid_scope\"}"), DriveAuthFailure.INVALID_SCOPE),
            Case(DriveHttpResponse(400, "{\"error\":\"invalid_request\"}"), DriveAuthFailure.TOKEN_REJECTED),
            Case(DriveHttpResponse(400, "{\"error\":\"invalid_grant\"}"), DriveAuthFailure.INVALID_GRANT),
            Case(DriveHttpResponse(403, "{\"error\":\"insufficientPermissions\"}"), DriveAuthFailure.INSUFFICIENT_SCOPE),
            Case(DriveHttpResponse(403, "{\"error\":\"fileOwnerDisabled\"}"), DriveAuthFailure.OWNER_DISABLED),
            Case(DriveHttpResponse(403, "{\"error\":\"downloadQuotaExceeded\"}"), DriveAuthFailure.QUOTA_EXCEEDED),
            Case(DriveHttpResponse(403, "{\"error\":\"account_blocked\"}"), DriveAuthFailure.ACCOUNT_BLOCKED),
            Case(DriveHttpResponse(400, "{\"error\":\"access_denied\"}"), DriveAuthFailure.ACCESS_DENIED),
            Case(DriveHttpResponse(404, "nope"), DriveAuthFailure.TOKEN_REJECTED),
        )
        for (case in cases) {
            val transport = FakeTransport { case.response }
            val store = FakeTokenStore()
            val helper = helper(transport, store)
            val session = startAuthorization(helper)

            helper.handleRedirectUri(callbackUri(state = session.authorizing.stateNonce))
            val outcome = session.deferred.await()
            assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(case.expected))
            assertThat(outcome.retryable).isEqualTo(case.expected.retryable)
            assertThat(outcome.promptsSignIn).isEqualTo(case.expected.promptsSignIn)
            assertThat(helper.state.value).isEqualTo(
                DriveAuthState.Failed(
                    case.expected,
                    retryable = case.expected.retryable,
                    promptsSignIn = case.expected.promptsSignIn,
                ),
            )
            assertThat(store.stored).isNull()
        }
    }

    @Test
    fun insufficientScope_grantsAreRejectedWithoutSavingTokens() = runTest {
        val transport = FakeTransport {
            tokenHttpResponse(scope = "https://www.googleapis.com/auth/drive.file")
        }
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        helper.handleRedirectUri(callbackUri(state = session.authorizing.stateNonce))
        val outcome = session.deferred.await()

        assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.INSUFFICIENT_SCOPE))
        assertThat(outcome.retryable).isFalse()
        assertThat(outcome.promptsSignIn).isTrue()
        assertThat(store.stored).isNull()
        assertThat(store.saveCalls).isEqualTo(0)
    }

    @Test
    fun ownerDisabledQuotaAndBlocked_neverPromptSignIn() = runTest {
        // The callback error, exchange error and refresh error paths all preserve the honesty flags.
        val callbackReason = startAuthorizationFailureForCallback(error = "owner_disabled")
        assertThat(callbackReason).isEqualTo(DriveAuthFailure.OWNER_DISABLED)
        assertThat(callbackReason.promptsSignIn).isFalse()

        val quotaCallback = startAuthorizationFailureForCallback(error = "quota_exceeded")
        assertThat(quotaCallback).isEqualTo(DriveAuthFailure.QUOTA_EXCEEDED)
        assertThat(quotaCallback.promptsSignIn).isFalse()
        assertThat(quotaCallback.retryable).isTrue()

        val blockedCallback = startAuthorizationFailureForCallback(error = "account_blocked")
        assertThat(blockedCallback).isEqualTo(DriveAuthFailure.ACCOUNT_BLOCKED)
        assertThat(blockedCallback.promptsSignIn).isFalse()

        // Refresh path: owner-disabled and quota errors from the token endpoint.
        for ((errorCode, expected) in listOf(
            "fileOwnerDisabled" to DriveAuthFailure.OWNER_DISABLED,
            "downloadQuotaExceeded" to DriveAuthFailure.QUOTA_EXCEEDED,
            "account_blocked" to DriveAuthFailure.ACCOUNT_BLOCKED,
        )) {
            val store = FakeTokenStore(expiredStoredTokens())
            val transport = FakeTransport {
                DriveHttpResponse(403, "{\"error\":\"$errorCode\"}")
            }
            val helper = helper(transport, store)
            val outcome = helper.refreshSession()
            assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(expected))
            assertThat(outcome.promptsSignIn).isFalse()
            assertThat(helper.state.value).isEqualTo(
                DriveAuthState.Failed(expected, retryable = expected.retryable, promptsSignIn = false),
            )
            assertThat(store.stored).isNotNull() // tokens retained; this is not a revoked session
        }
    }

    private suspend fun TestScope.startAuthorizationFailureForCallback(error: String): DriveAuthFailure {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)
        helper.handleRedirectUri(
            callbackUri(
                code = null,
                state = session.authorizing.stateNonce,
                error = error,
                extra = listOf("error_description" to ERROR_DESCRIPTION_SENTINEL),
            ),
        )
        val outcome = session.deferred.await()
        assertThat(outcome).isInstanceOf(DriveAuthOutcome.Failed::class.java)
        assertThat(helper.state.value.toString()).doesNotContain(ERROR_DESCRIPTION_SENTINEL)
        return (outcome as DriveAuthOutcome.Failed).reason
    }

    // endregion

    // region Refresh

    @Test
    fun refreshSuccess_updatesAccessToken_preservesOmittedRefreshTokenAndLabel() = runTest {
        val initial = DriveStoredTokens(
            accessToken = "old-access",
            refreshToken = REFRESH_TOKEN,
            expiresAtEpochMillis = BASE_TIME - 1_000L,
            obtainedAtEpochMillis = BASE_TIME - 120_000L,
            scopes = listOf(REQUIRED_SCOPE),
            accountLabel = "person@example.com",
        )
        val store = FakeTokenStore(initial)
        val clock = MutableClock(BASE_TIME + 50_000L)
        val transport = FakeTransport {
            tokenHttpResponse(accessToken = NEW_ACCESS_TOKEN, refreshToken = null, expiresIn = 1800)
        }
        val helper = helper(transport, store, clock)

        val outcome = helper.refreshSession()

        assertThat(outcome).isEqualTo(
            DriveAuthOutcome.Authorized(
                expiresAtEpochMillis = BASE_TIME + 50_000L + 1_800_000L,
                scopes = listOf(REQUIRED_SCOPE),
                hasRefreshToken = true,
                accountLabel = "person@example.com",
                refreshed = true,
            ),
        )
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Authorized(
                expiresAtEpochMillis = BASE_TIME + 50_000L + 1_800_000L,
                scopes = listOf(REQUIRED_SCOPE),
                hasRefreshToken = true,
                accountLabel = "person@example.com",
            ),
        )
        val stored = requireNotNull(store.stored)
        assertThat(stored.accessToken).isEqualTo(NEW_ACCESS_TOKEN)
        assertThat(stored.refreshToken).isEqualTo(REFRESH_TOKEN)
        assertThat(stored.obtainedAtEpochMillis).isEqualTo(BASE_TIME + 50_000L)
        assertThat(stored.expiresAtEpochMillis).isEqualTo(BASE_TIME + 50_000L + 1_800_000L)
        assertThat(stored.accountLabel).isEqualTo("person@example.com")

        val request = transport.requests.single()
        assertThat(request.url).isEqualTo(DriveOAuthEndpoints.TOKEN_ENDPOINT)
        val form = queryParams(request.body.orEmpty())
        assertThat(form["grant_type"]).isEqualTo("refresh_token")
        assertThat(form["refresh_token"]).isEqualTo(REFRESH_TOKEN)
        assertThat(form["client_id"]).isEqualTo(TEST_CLIENT_ID)
        assertThat(form.keys).doesNotContain("code_verifier")
        assertThat(form.keys).doesNotContain("code")
    }

    @Test
    fun refreshSuccess_replacesRotatedRefreshToken() = runTest {
        val store = FakeTokenStore(expiredStoredTokens())
        val transport = FakeTransport {
            tokenHttpResponse(
                accessToken = NEW_ACCESS_TOKEN,
                refreshToken = NEW_REFRESH_TOKEN,
                expiresIn = 3600,
            )
        }
        val helper = helper(transport, store)

        val outcome = helper.refreshSession()

        assertThat(outcome).isInstanceOf(DriveAuthOutcome.Authorized::class.java)
        val stored = requireNotNull(store.stored)
        assertThat(stored.accessToken).isEqualTo(NEW_ACCESS_TOKEN)
        assertThat(stored.refreshToken).isEqualTo(NEW_REFRESH_TOKEN)
    }

    @Test
    fun refreshWithRevokedToken_invalidGrant_clearsStoreAndEntersRevoked() = runTest {
        val store = FakeTokenStore(expiredStoredTokens())
        val transport = FakeTransport {
            DriveHttpResponse(
                400,
                "{\"error\":\"invalid_grant\",\"error_description\":\"$ERROR_DESCRIPTION_SENTINEL\"}",
            )
        }
        val helper = helper(transport, store)

        val outcome = helper.refreshSession()

        assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.REVOKED))
        assertThat(outcome.retryable).isFalse()
        assertThat(outcome.promptsSignIn).isTrue()
        assertThat(helper.state.value).isEqualTo(DriveAuthState.Revoked)
        assertThat(store.stored).isNull()
        assertThat(store.clearCalls).isEqualTo(1)
        assertThat(outcome.toString()).doesNotContain(ERROR_DESCRIPTION_SENTINEL)
        assertThat(helper.state.value.toString()).doesNotContain(ERROR_DESCRIPTION_SENTINEL)
    }

    @Test
    fun refreshWithInsufficientReturnedScope_clearsTokensAndFailsHonestly() = runTest {
        val store = FakeTokenStore(expiredStoredTokens())
        val transport = FakeTransport {
            tokenHttpResponse(accessToken = NEW_ACCESS_TOKEN, scope = "https://www.googleapis.com/auth/drive.file")
        }
        val helper = helper(transport, store)

        val outcome = helper.refreshSession()

        assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.INSUFFICIENT_SCOPE))
        assertThat(outcome.promptsSignIn).isTrue()
        assertThat(store.stored).isNull()
        assertThat(store.clearCalls).isEqualTo(1)
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.INSUFFICIENT_SCOPE, retryable = false, promptsSignIn = true),
        )
    }

    @Test
    fun refreshWithoutSessionOrRefreshToken_returnsSignInRequired() = runTest {
        val emptyStore = FakeTokenStore()
        val emptyHelper = helper(FakeTransport(), emptyStore)
        val noSession = emptyHelper.refreshSession()
        assertThat(noSession).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.SIGN_IN_REQUIRED))
        assertThat(emptyHelper.state.value).isEqualTo(DriveAuthState.Idle)
        assertThat(emptyStore.saveCalls).isEqualTo(0)

        val noRefreshStore = FakeTokenStore(
            expiredStoredTokens().copy(refreshToken = null),
        )
        val transport = FakeTransport()
        val noRefreshHelper = helper(transport, noRefreshStore)
        val noRefresh = noRefreshHelper.refreshSession()
        assertThat(noRefresh).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.SIGN_IN_REQUIRED))
        assertThat(noRefreshHelper.state.value).isEqualTo(DriveAuthState.Expired(canRefresh = false))
        assertThat(transport.requests).isEmpty()
    }

    @Test
    fun refreshNetworkFailure_keepsTokensAndAllowsRetry() = runTest {
        val store = FakeTokenStore(expiredStoredTokens())
        val transport = FakeTransport {
            tokenHttpResponse(accessToken = NEW_ACCESS_TOKEN, refreshToken = null, expiresIn = 1800)
        }
        transport.failure = IOException("sentinel socket failure")
        val helper = helper(transport, store)

        val failed = helper.refreshSession()
        assertThat(failed).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.NETWORK_ERROR))
        assertThat(failed.retryable).isTrue()
        assertThat(failed.promptsSignIn).isFalse()
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.NETWORK_ERROR, retryable = true, promptsSignIn = false),
        )
        assertThat(store.stored?.refreshToken).isEqualTo(REFRESH_TOKEN)
        assertThat(store.stored?.accessToken).isEqualTo("old-access")

        transport.failure = null
        val retried = helper.refreshSession()
        assertThat(retried).isInstanceOf(DriveAuthOutcome.Authorized::class.java)
        assertThat(store.stored?.accessToken).isEqualTo(NEW_ACCESS_TOKEN)
        assertThat(helper.state.value).isInstanceOf(DriveAuthState.Authorized::class.java)
    }

    @Test
    fun refreshStorageFailure_returnsTypedSecureStorageError() = runTest {
        val store = FakeTokenStore(expiredStoredTokens())
        store.failSave = true
        val transport = FakeTransport { tokenHttpResponse(accessToken = NEW_ACCESS_TOKEN) }
        val helper = helper(transport, store)

        val outcome = helper.refreshSession()

        assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR))
        assertThat(outcome.retryable).isTrue()
        assertThat(outcome.promptsSignIn).isFalse()
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR, retryable = true, promptsSignIn = false),
        )
        assertThat(store.stored?.accessToken).isEqualTo("old-access")
    }

    @Test
    fun exchangeStorageFailure_returnsTypedSecureStorageErrorWithoutSaving() = runTest {
        val store = FakeTokenStore()
        store.failSave = true
        val transport = FakeTransport()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        helper.handleRedirectUri(callbackUri(state = session.authorizing.stateNonce))
        val outcome = session.deferred.await()

        assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR))
        assertThat(store.stored).isNull()
        assertThat(store.saveCalls).isEqualTo(0)
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR, retryable = true, promptsSignIn = false),
        )
    }

    @Test
    fun exchangeNetworkFailure_returnsTypedNetworkErrorWithoutSaving() = runTest {
        val store = FakeTokenStore()
        val transport = FakeTransport()
        transport.failure = IOException("sentinel connection refused")
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        helper.handleRedirectUri(callbackUri(state = session.authorizing.stateNonce))
        val outcome = session.deferred.await()

        assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.NETWORK_ERROR))
        assertThat(outcome.retryable).isTrue()
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.NETWORK_ERROR, retryable = true, promptsSignIn = false),
        )
        assertThat(store.stored).isNull()
    }

    // endregion

    // region Expiry, restore, sign-out, cancel

    @Test
    fun expiryBoundary_defaultSkew_usesInjectedClock() = runTest {
        val expiresAt = BASE_TIME + 600_000L
        val stored = validStoredTokens().copy(expiresAtEpochMillis = expiresAt)
        val clock = MutableClock(expiresAt - DriveAuthHelper.DEFAULT_EXPIRY_SKEW_MILLIS - 1L)
        val helper = helper(FakeTransport(), FakeTokenStore(stored), clock)

        // 1 ms before the skew boundary: still usable.
        assertThat(helper.restore()).isEqualTo(
            DriveAuthState.Authorized(
                expiresAtEpochMillis = expiresAt,
                scopes = listOf(REQUIRED_SCOPE),
                hasRefreshToken = true,
                accountLabel = null,
            ),
        )

        // Exactly at deadline - skew: expired.
        clock.now = expiresAt - DriveAuthHelper.DEFAULT_EXPIRY_SKEW_MILLIS
        assertThat(helper.restore()).isEqualTo(DriveAuthState.Expired(canRefresh = true))

        // After the real deadline: still expired.
        clock.now = expiresAt
        assertThat(helper.restore()).isEqualTo(DriveAuthState.Expired(canRefresh = true))
    }

    @Test
    fun expiryBoundary_zeroSkew_isExactDeadline() = runTest {
        val expiresAt = BASE_TIME + 60_000L
        val stored = validStoredTokens().copy(expiresAtEpochMillis = expiresAt)
        val clock = MutableClock(expiresAt - 1L)
        val helper = helper(
            transport = FakeTransport(),
            store = FakeTokenStore(stored),
            clock = clock,
            expirySkewMillis = 0L,
        )

        assertThat(helper.restore()).isInstanceOf(DriveAuthState.Authorized::class.java)
        clock.now = expiresAt
        assertThat(helper.restore()).isEqualTo(DriveAuthState.Expired(canRefresh = true))
    }

    @Test
    fun expiredWithoutRefreshToken_setsCanRefreshFalse_andNonPositiveExpiryIsAlwaysExpired() = runTest {
        val noRefresh = validStoredTokens().copy(
            refreshToken = null,
            expiresAtEpochMillis = BASE_TIME - 1L,
        )
        assertThat(helper(FakeTransport(), FakeTokenStore(noRefresh)).restore())
            .isEqualTo(DriveAuthState.Expired(canRefresh = false))

        val blankRefresh = validStoredTokens().copy(
            refreshToken = "   ",
            expiresAtEpochMillis = BASE_TIME - 1L,
        )
        assertThat(helper(FakeTransport(), FakeTokenStore(blankRefresh)).restore())
            .isEqualTo(DriveAuthState.Expired(canRefresh = false))

        for (badExpiry in listOf(0L, -1L)) {
            val zeroExpiry = validStoredTokens().copy(expiresAtEpochMillis = badExpiry)
            val clock = MutableClock(0L)
            assertThat(helper(FakeTransport(), FakeTokenStore(zeroExpiry), clock).restore())
                .isEqualTo(DriveAuthState.Expired(canRefresh = true))
        }
    }

    @Test
    fun restore_mapsStoredRecordHonestly() = runTest {
        // No record -> Idle.
        assertThat(helper(FakeTransport(), FakeTokenStore()).restore()).isEqualTo(DriveAuthState.Idle)

        // Blocked record -> Failed ACCOUNT_BLOCKED, never a sign-in prompt.
        val blocked = validStoredTokens().copy(blockedReason = "account_disabled")
        val blockedHelper = helper(FakeTransport(), FakeTokenStore(blocked))
        val blockedState = blockedHelper.restore()
        assertThat(blockedState).isEqualTo(
            DriveAuthState.Failed(
                DriveAuthFailure.ACCOUNT_BLOCKED,
                retryable = false,
                promptsSignIn = false,
            ),
        )
        val refreshOutcome = blockedHelper.refreshSession()
        assertThat(refreshOutcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.ACCOUNT_BLOCKED))
        assertThat(refreshOutcome.promptsSignIn).isFalse()

        // Stored scopes missing the fixed Drive scope -> Failed INSUFFICIENT_SCOPE.
        val wrongScope = validStoredTokens().copy(scopes = listOf("https://www.googleapis.com/auth/drive.file"))
        assertThat(helper(FakeTransport(), FakeTokenStore(wrongScope)).restore()).isEqualTo(
            DriveAuthState.Failed(
                DriveAuthFailure.INSUFFICIENT_SCOPE,
                retryable = false,
                promptsSignIn = true,
            ),
        )

        // Storage load failure -> typed secure storage error.
        val failingStore = FakeTokenStore(validStoredTokens())
        failingStore.failLoad = true
        assertThat(helper(FakeTransport(), failingStore).restore()).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR, retryable = true, promptsSignIn = false),
        )
    }

    @Test
    fun authorize_rejectsUnsafeConfig() {
        val badConfigs = listOf(
            Pair("", TEST_REDIRECT_URI),
            Pair("   ", TEST_REDIRECT_URI),
            Pair("client id with space", TEST_REDIRECT_URI),
            Pair(TEST_CLIENT_ID, ""),
            Pair(TEST_CLIENT_ID, "http://example.test/callback"),
            Pair(TEST_CLIENT_ID, "com.hyperdm.test:/oauth2redirect?x=1"),
            Pair(TEST_CLIENT_ID, "com.hyperdm.test:/oauth2redirect#frag"),
            Pair(TEST_CLIENT_ID, "nodotscheme:/oauth2redirect"),
            Pair(TEST_CLIENT_ID, "com.hyperdm.test:/oauth2redirect with space"),
            Pair(TEST_CLIENT_ID, "javascript:alert(1)"),
        )
        for ((clientId, redirectUri) in badConfigs) {
            var threw = false
            try {
                DriveAuthConfig(clientId, redirectUri)
            } catch (e: IllegalArgumentException) {
                threw = true
            }
            assertThat(threw).isTrue()
        }
        // Valid custom-scheme and https redirect URIs are accepted.
        DriveAuthConfig(TEST_CLIENT_ID, "com.hyperdm.app:/oauth2redirect")
        DriveAuthConfig(TEST_CLIENT_ID, "https://auth.hyperdm.example/oauth2redirect")
    }

    @Test
    fun authorize_browserLaunchFailure_returnsTypedBrowserUnavailable() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)

        val outcome = helper.authorize { throw IllegalStateException("no browser") }

        assertThat(outcome).isEqualTo(DriveAuthOutcome.Failed(DriveAuthFailure.BROWSER_UNAVAILABLE))
        assertThat(outcome.retryable).isTrue()
        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.BROWSER_UNAVAILABLE, retryable = true, promptsSignIn = false),
        )
        assertThat(transport.requests).isEmpty()
        assertThat(store.stored).isNull()
    }

    @Test
    fun cancelAuthorization_completesPendingWithCancelledAndReturnsIdle() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore()
        val helper = helper(transport, store)
        val session = startAuthorization(helper)

        helper.cancelAuthorization()

        assertThat(session.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.CANCELLED),
        )
        assertThat(helper.state.value).isEqualTo(DriveAuthState.Idle)
        // Cancelling again is a no-op.
        helper.cancelAuthorization()
        assertThat(helper.state.value).isEqualTo(DriveAuthState.Idle)
        assertThat(transport.requests).isEmpty()
    }

    @Test
    fun secondAuthorize_supersedesFirstWithCancelled_andSignOutClearsSession() = runTest {
        val transport = FakeTransport()
        val store = FakeTokenStore(validStoredTokens())
        val helper = helper(transport, store)

        val first = startAuthorization(helper)
        val second = startAuthorization(helper)
        assertThat(first.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.CANCELLED),
        )
        assertThat(helper.state.value).isInstanceOf(DriveAuthState.AwaitingCallback::class.java)

        helper.handleRedirectUri(callbackUri(state = second.authorizing.stateNonce))
        assertThat(second.deferred.await()).isInstanceOf(DriveAuthOutcome.Authorized::class.java)
        assertThat(store.stored).isNotNull()

        helper.signOut()
        assertThat(helper.state.value).isEqualTo(DriveAuthState.Idle)
        assertThat(store.stored).isNull()
        assertThat(store.clearCalls).isEqualTo(1)

        // signOut while a different authorization is pending also cancels it.
        val third = startAuthorization(helper)
        helper.signOut()
        assertThat(third.deferred.await()).isEqualTo(
            DriveAuthOutcome.Failed(DriveAuthFailure.CANCELLED),
        )
        assertThat(helper.state.value).isEqualTo(DriveAuthState.Idle)
    }

    @Test
    fun signOut_storageFailure_surfacesTypedSecureStorageError() = runTest {
        val store = FakeTokenStore(validStoredTokens())
        store.failClear = true
        val helper = helper(FakeTransport(), store)

        helper.signOut()

        assertThat(helper.state.value).isEqualTo(
            DriveAuthState.Failed(DriveAuthFailure.SECURE_STORAGE_ERROR, retryable = true, promptsSignIn = false),
        )
    }

    // endregion

    // region No-token-in-log verification

    @Test
    fun noTokensOrUrlsAppearInAnyStateOutcomeConfigRequestOrResponseToString() = runTest {
        val secrets = listOf(
            ACCESS_TOKEN,
            REFRESH_TOKEN,
            AUTH_CODE,
            NEW_ACCESS_TOKEN,
            NEW_REFRESH_TOKEN,
            FIXED_VERIFIER,
            FIXED_STATE,
            ERROR_DESCRIPTION_SENTINEL,
            TEST_CLIENT_ID,
            TEST_REDIRECT_URI,
            "accounts.google.com",
            "oauth2.googleapis.com",
            "person@example.com",
        )
        val observedTexts = mutableListOf<String>()

        fun record(vararg values: Any?) {
            values.filterNotNull().forEach { observedTexts.add(it.toString()) }
        }

        record(config())
        record(
            DriveStoredTokens(
                accessToken = ACCESS_TOKEN,
                refreshToken = REFRESH_TOKEN,
                expiresAtEpochMillis = BASE_TIME,
                obtainedAtEpochMillis = BASE_TIME,
                scopes = listOf(REQUIRED_SCOPE),
                accountLabel = "person@example.com",
            ),
        )

        val transport = FakeTransport { request ->
            if (request.body.orEmpty().contains("grant_type=refresh_token")) {
                tokenHttpResponse(
                    accessToken = NEW_ACCESS_TOKEN,
                    refreshToken = NEW_REFRESH_TOKEN,
                    expiresIn = 1800,
                )
            } else {
                tokenHttpResponse()
            }
        }
        val store = FakeTokenStore(
            DriveStoredTokens(
                accessToken = "old-access",
                refreshToken = REFRESH_TOKEN,
                expiresAtEpochMillis = BASE_TIME - 1_000L,
                obtainedAtEpochMillis = BASE_TIME - 60_000L,
                scopes = listOf(REQUIRED_SCOPE),
                accountLabel = "person@example.com",
            ),
        )
        val helper = helper(transport, store, MutableClock())

        // Authorization: capture Authorizing (inside openBrowser) and AwaitingCallback.
        var launched = ""
        var authorizingState: DriveAuthState? = null
        var awaitingState: DriveAuthState? = null
        val deferred = async {
            helper.authorize { url ->
                launched = url
                authorizingState = helper.state.value
            }
        }
        runCurrent()
        awaitingState = helper.state.value
        record(authorizingState, awaitingState)

        helper.handleRedirectUri(
            callbackUri(state = (authorizingState as DriveAuthState.Authorizing).stateNonce),
        )
        val exchangeOutcome = deferred.await()
        record(exchangeOutcome, helper.state.value, store.stored)

        // Refresh path (also exercises another request/response pair).
        val refreshOutcome = helper.refreshSession()
        record(refreshOutcome, helper.state.value, store.stored)

        // Failure paths: access_denied callback carries an error_description sentinel.
        val failedSession = startAuthorization(helper)
        helper.handleRedirectUri(
            callbackUri(
                code = null,
                state = failedSession.authorizing.stateNonce,
                error = "access_denied",
                extra = listOf("error_description" to ERROR_DESCRIPTION_SENTINEL),
            ),
        )
        record(failedSession.deferred.await(), helper.state.value)

        // Revoked refresh path.
        val revokedStore = FakeTokenStore(expiredStoredTokens())
        val revokedTransport = FakeTransport {
            DriveHttpResponse(
                400,
                "{\"error\":\"invalid_grant\",\"error_description\":\"$ERROR_DESCRIPTION_SENTINEL\"}",
            )
        }
        val revokedHelper = helper(revokedTransport, revokedStore)
        record(revokedHelper.refreshSession(), revokedHelper.state.value)

        // Requests and responses hold form bodies/JSON with secrets by construction; toString redacts.
        record(*transport.requests.toTypedArray())
        record(*revokedTransport.requests.toTypedArray())
        record(
            DriveHttpResponse(200, "{\"access_token\":\"$ACCESS_TOKEN\",\"refresh_token\":\"$REFRESH_TOKEN\"}"),
        )
        record(
            DriveHttpRequest(
                method = "POST",
                url = DriveOAuthEndpoints.TOKEN_ENDPOINT,
                headers = mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                body = "code=$AUTH_CODE&code_verifier=$FIXED_VERIFIER&refresh_token=$REFRESH_TOKEN",
            ),
        )
        record(*DriveAuthFailure.entries.toTypedArray())

        // Sanity: the raw URL/body objects do contain the secrets (only toString is redacted).
        assertThat(launched).contains(FIXED_STATE)
        assertThat(transport.requests.first().body.orEmpty()).contains(FIXED_VERIFIER)

        for (text in observedTexts) {
            for (secret in secrets) {
                assertThat(text).doesNotContain(secret)
            }
        }
        // The redactions are explicit markers, not silent empty strings.
        assertThat(config().toString()).contains("<redacted>")
        assertThat(store.stored!!.toString()).contains("<redacted>")
        assertThat(DriveHttpResponse(200, ACCESS_TOKEN).toString()).contains("<redacted>")
    }

    // endregion

    // region Helpers

    private fun expiredStoredTokens(): DriveStoredTokens = DriveStoredTokens(
        accessToken = "old-access",
        refreshToken = REFRESH_TOKEN,
        expiresAtEpochMillis = BASE_TIME - 10_000L,
        obtainedAtEpochMillis = BASE_TIME - 3_700_000L,
        scopes = listOf(REQUIRED_SCOPE),
        accountLabel = null,
    )

    private fun validStoredTokens(): DriveStoredTokens = DriveStoredTokens(
        accessToken = "old-access",
        refreshToken = REFRESH_TOKEN,
        expiresAtEpochMillis = BASE_TIME + 3_600_000L,
        obtainedAtEpochMillis = BASE_TIME,
        scopes = listOf(REQUIRED_SCOPE),
        accountLabel = null,
    )

    private companion object {
        const val BASE_TIME = 1_800_000_000_000L
        const val TEST_CLIENT_ID = "1234567890-testclient.apps.googleusercontent.com"
        const val TEST_REDIRECT_URI = "com.hyperdm.test:/oauth2redirect"
        const val REQUIRED_SCOPE = "https://www.googleapis.com/auth/drive.readonly"
        const val ACCESS_TOKEN = "ya29.SENTINEL_ACCESS_TOKEN_NEVER_LOG"
        const val REFRESH_TOKEN = "1//SENTINEL_REFRESH_TOKEN_NEVER_LOG"
        const val NEW_ACCESS_TOKEN = "ya29.SENTINEL_REFRESHED_ACCESS_NEVER_LOG"
        const val NEW_REFRESH_TOKEN = "1//SENTINEL_ROTATED_REFRESH_NEVER_LOG"
        const val AUTH_CODE = "test-auth-code-SENTINEL_NEVER_LOG"
        const val ERROR_DESCRIPTION_SENTINEL = "SENTINEL_ERROR_DESCRIPTION_NEVER_LOG"

        fun fixedRandomBytes(size: Int): ByteArray = ByteArray(size) { (it + 1).toByte() }

        fun tokenHttpResponse(
            status: Int = 200,
            accessToken: String = ACCESS_TOKEN,
            refreshToken: String? = REFRESH_TOKEN,
            tokenType: String? = "Bearer",
            expiresIn: Long = 3600L,
            scope: String? = REQUIRED_SCOPE,
        ): DriveHttpResponse {
            val fields = buildList {
                add("\"access_token\":\"$accessToken\"")
                if (tokenType != null) add("\"token_type\":\"$tokenType\"")
                add("\"expires_in\":$expiresIn")
                if (refreshToken != null) add("\"refresh_token\":\"$refreshToken\"")
                if (scope != null) add("\"scope\":\"$scope\"")
            }
            return DriveHttpResponse(status, "{" + fields.joinToString(",") + "}")
        }

        val FIXED_VERIFIER: String = base64Url(fixedRandomBytes(32))
        val FIXED_STATE: String = base64Url(fixedRandomBytes(16))
        val FIXED_CHALLENGE: String = base64Url(
            MessageDigest.getInstance("SHA-256").digest(FIXED_VERIFIER.toByteArray(Charsets.UTF_8)),
        )

        fun base64Url(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    // endregion
}
