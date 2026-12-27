package com.hyperdm.storage.cloud

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.security.SecretCipher
import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudTokenProvider
import com.hyperdm.downloads.cloud.errorOrNull
import com.hyperdm.downloads.cloud.getOrNull
import com.hyperdm.downloads.cloud.isSignedIn
import com.hyperdm.downloads.cloud.requiresRefresh
import com.hyperdm.downloads.cloud.requiresSignIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.Base64

class CloudTokenStoreTest {

    private val baseNow = 1_700_000_000_000L
    private var now = baseNow
    private val cipher = FakeSecretCipher("key-a")
    private val persistence = FakeCloudTokenPersistence()

    private fun newStore(
        backing: CloudTokenPersistence = persistence,
        storeCipher: SecretCipher = cipher,
        skewMillis: Long = CloudTokenStore.DEFAULT_EXPIRY_SKEW_MILLIS,
    ) = CloudTokenStore(
        persistence = backing,
        cipher = storeCipher,
        clock = { now },
        expirySkewMillis = skewMillis,
    )

    private val store by lazy { newStore() }

    private fun record(
        provider: CloudProvider = CloudProvider.GOOGLE_DRIVE,
        accessToken: String = "ya29.test-access-token-secret",
        refreshToken: String? = "1//test-refresh-token-secret",
        tokenType: String = "Bearer",
        expiresAtEpochMillis: Long = baseNow + 3_600_000L,
        obtainedAtEpochMillis: Long = baseNow,
        scopes: List<String> = listOf("https://www.googleapis.com/auth/drive.readonly"),
        accountLabel: String? = "tester@example.test",
        blockedReason: String? = null,
        extraSecrets: Map<String, String> = emptyMap(),
    ) = CloudTokenRecord(
        provider = provider,
        accessToken = accessToken,
        refreshToken = refreshToken,
        tokenType = tokenType,
        expiresAtEpochMillis = expiresAtEpochMillis,
        obtainedAtEpochMillis = obtainedAtEpochMillis,
        scopes = scopes,
        accountLabel = accountLabel,
        blockedReason = blockedReason,
        extraSecrets = extraSecrets,
    )

    // region Encryption & persistence

    @Test
    fun `save encrypts and round trips through a new store over the same backing`() = runTest {
        val saved = record()
        store.save(saved)

        val rawCiphertext = persistence.raw.getValue(CloudProvider.GOOGLE_DRIVE)
        assertThat(rawCiphertext).isNotEmpty()
        assertThat(rawCiphertext).doesNotContain(saved.accessToken)
        assertThat(rawCiphertext).doesNotContain("test-access-token-secret")
        assertThat(rawCiphertext).doesNotContain("test-refresh-token-secret")
        assertThat(rawCiphertext).isNotEqualTo(saved.accessToken)

        // A new store instance over the same persisted backing models a process restart.
        val restarted = newStore()
        assertThat(restarted.load(CloudProvider.GOOGLE_DRIVE)).isEqualTo(saved)
        assertThat(restarted.authState(CloudProvider.GOOGLE_DRIVE)).isEqualTo(
            CloudAuthState.TokenPresent(
                provider = CloudProvider.GOOGLE_DRIVE,
                expiresAtEpochMillis = saved.expiresAtEpochMillis,
                scopes = saved.scopes,
            ),
        )
        val metadata = restarted.metadata(CloudProvider.GOOGLE_DRIVE)
        assertThat(metadata).isNotNull()
        assertThat(metadata!!.accountLabel).isEqualTo("tester@example.test")
        assertThat(metadata.expiresAtEpochMillis).isEqualTo(saved.expiresAtEpochMillis)
        assertThat(metadata.obtainedAtEpochMillis).isEqualTo(saved.obtainedAtEpochMillis)
        assertThat(metadata.scopes).isEqualTo(saved.scopes)
        assertThat(metadata.tokenType).isEqualTo("Bearer")
        assertThat(metadata.hasRefreshToken).isTrue()
        assertThat(metadata.blockedReason).isNull()
    }

    @Test
    fun `secrets are absent from stored representation and redacted from toString`() = runTest {
        val access = "ya29.super-secret-access-value"
        val refresh = "1//super-secret-refresh-value"
        val megaSession = "mega-session-secret-value"
        val saved = record(
            accessToken = access,
            refreshToken = refresh,
            extraSecrets = mapOf("megaSession" to megaSession),
        )
        store.save(saved)

        val raw = persistence.raw.values.joinToString("\n")
        assertThat(raw).doesNotContain(access)
        assertThat(raw).doesNotContain(refresh)
        assertThat(raw).doesNotContain(megaSession)

        assertThat(saved.toString()).doesNotContain(access)
        assertThat(saved.toString()).doesNotContain(refresh)
        assertThat(saved.toString()).doesNotContain(megaSession)
        assertThat(saved.toString()).contains("<redacted>")
        assertThat(saved.toString()).doesNotContain("tester@example.test")

        val accessResult = store.accessToken(CloudProvider.GOOGLE_DRIVE)
        assertThat(accessResult.getOrNull()!!.accessToken).isEqualTo(access)
        assertThat(accessResult.getOrNull()!!.toString()).doesNotContain(access)
        assertThat(accessResult.getOrNull()!!.toString()).contains("<redacted>")

        val refreshResult = store.refreshToken(CloudProvider.GOOGLE_DRIVE)
        assertThat(refreshResult.getOrNull()!!.refreshToken).isEqualTo(refresh)
        assertThat(refreshResult.getOrNull()!!.toString()).doesNotContain(refresh)
        assertThat(refreshResult.getOrNull()!!.toString()).contains("<redacted>")

        val secretResult = store.providerSecret(CloudProvider.GOOGLE_DRIVE, "megaSession")
        assertThat(secretResult.getOrNull()!!.value).isEqualTo(megaSession)
        assertThat(secretResult.getOrNull()!!.toString()).doesNotContain(megaSession)
        assertThat(secretResult.getOrNull()!!.toString()).contains("<redacted>")

        val metadata = store.metadata(CloudProvider.GOOGLE_DRIVE)!!
        assertThat(metadata.toString()).doesNotContain(access)
        assertThat(metadata.toString()).doesNotContain(refresh)
        assertThat(metadata.toString()).doesNotContain(megaSession)
    }

    @Test
    fun `save replaces the whole record for a provider`() = runTest {
        val first = record(accessToken = "ya29.first-token-value", scopes = listOf("scope.one"))
        store.save(first)
        now += 10_000L
        val second = record(
            accessToken = "ya29.second-token-value",
            refreshToken = null,
            scopes = listOf("scope.two"),
            accountLabel = "second@example.test",
            expiresAtEpochMillis = baseNow + 7_200_000L,
            obtainedAtEpochMillis = now,
        )
        store.save(second)

        assertThat(store.load(CloudProvider.GOOGLE_DRIVE)).isEqualTo(second)
        val raw = persistence.raw.getValue(CloudProvider.GOOGLE_DRIVE)
        assertThat(raw).doesNotContain("first-token-value")
        assertThat(raw).doesNotContain("second-token-value")
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isEqualTo(
            CloudAuthState.TokenPresent(
                provider = CloudProvider.GOOGLE_DRIVE,
                expiresAtEpochMillis = second.expiresAtEpochMillis,
                scopes = listOf("scope.two"),
            ),
        )
    }

    @Test
    fun `update merges fields and removes the entry when the transform returns null`() = runTest {
        val original = record(extraSecrets = mapOf("megaSession" to "mega-session-one"))
        store.save(original)

        val rotated = store.update(CloudProvider.GOOGLE_DRIVE) { current ->
            current!!.copy(accessToken = "ya29.rotated-token-value", expiresAtEpochMillis = baseNow + 9_000_000L)
        }
        assertThat(rotated).isNotNull()
        val loaded = store.load(CloudProvider.GOOGLE_DRIVE)!!
        assertThat(loaded.accessToken).isEqualTo("ya29.rotated-token-value")
        assertThat(loaded.refreshToken).isEqualTo(original.refreshToken)
        assertThat(loaded.scopes).isEqualTo(original.scopes)
        assertThat(loaded.accountLabel).isEqualTo(original.accountLabel)
        assertThat(loaded.extraSecrets).isEqualTo(original.extraSecrets)
        assertThat(loaded.expiresAtEpochMillis).isEqualTo(baseNow + 9_000_000L)

        val removed = store.update(CloudProvider.GOOGLE_DRIVE) { null }
        assertThat(removed).isNull()
        assertThat(persistence.raw).isEmpty()
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isEqualTo(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))
    }

    @Test
    fun `update rejects a record for a different provider`() = runTest {
        store.save(record())
        val failure = runCatching {
            store.update(CloudProvider.GOOGLE_DRIVE) { record(provider = CloudProvider.DROPBOX) }
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
        // The original record is untouched.
        assertThat(store.load(CloudProvider.GOOGLE_DRIVE)?.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
    }

    @Test
    fun `record validation rejects blank secrets without leaking values`() {
        val failure = runCatching {
            CloudTokenRecord(
                provider = CloudProvider.GOOGLE_DRIVE,
                accessToken = " ",
                expiresAtEpochMillis = baseNow + 1_000L,
                obtainedAtEpochMillis = baseNow,
            )
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(failure!!.message).isEqualTo("Cloud access token must not be blank")
    }

    // endregion

    // region Clearing

    @Test
    fun `signOut removes the ciphertext and the token cannot be recovered`() = runTest {
        store.save(record(accessToken = "ya29.to-be-removed", extraSecrets = mapOf("megaSession" to "mega-secret")))
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isInstanceOf(CloudAuthState.TokenPresent::class.java)

        store.signOut(CloudProvider.GOOGLE_DRIVE)

        assertThat(persistence.raw).isEmpty()
        assertThat(store.load(CloudProvider.GOOGLE_DRIVE)).isNull()
        assertThat(store.metadata(CloudProvider.GOOGLE_DRIVE)).isNull()
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isEqualTo(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))
        assertThat(store.accessToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
        assertThat(store.refreshToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
        assertThat(store.providerSecret(CloudProvider.GOOGLE_DRIVE, "megaSession").errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
    }

    @Test
    fun `remove deletes one provider and clearAll deletes every provider`() = runTest {
        store.save(record(provider = CloudProvider.GOOGLE_DRIVE, accessToken = "ya29.drive-token"))
        store.save(record(provider = CloudProvider.DROPBOX, accessToken = "sl.dropbox-token"))
        store.save(record(provider = CloudProvider.MEGA, accessToken = "mega-access-token"))

        store.remove(CloudProvider.DROPBOX)
        assertThat(persistence.raw.keys).containsExactly(CloudProvider.GOOGLE_DRIVE, CloudProvider.MEGA)
        assertThat(store.authState(CloudProvider.DROPBOX)).isEqualTo(CloudAuthState.SignedOut(CloudProvider.DROPBOX))
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isInstanceOf(CloudAuthState.TokenPresent::class.java)
        assertThat(store.authState(CloudProvider.MEGA)).isInstanceOf(CloudAuthState.TokenPresent::class.java)

        store.clearAll()
        assertThat(persistence.raw).isEmpty()
        for (provider in CloudProvider.entries) {
            assertThat(store.authState(provider)).isEqualTo(CloudAuthState.SignedOut(provider))
            assertThat(store.load(provider)).isNull()
        }
    }

    @Test
    fun `providers are stored independently`() = runTest {
        val drive = record(provider = CloudProvider.GOOGLE_DRIVE, accessToken = "ya29.drive-token")
        val dropbox = record(provider = CloudProvider.DROPBOX, accessToken = "sl.dropbox-token", refreshToken = "dropbox-refresh")
        val mega = record(provider = CloudProvider.MEGA, accessToken = "mega-access-token", refreshToken = null)
        store.save(drive)
        store.save(dropbox)
        store.save(mega)

        assertThat(persistence.raw.keys).containsExactly(
            CloudProvider.GOOGLE_DRIVE,
            CloudProvider.DROPBOX,
            CloudProvider.MEGA,
        )
        assertThat(store.load(CloudProvider.GOOGLE_DRIVE)).isEqualTo(drive)
        assertThat(store.load(CloudProvider.DROPBOX)).isEqualTo(dropbox)
        assertThat(store.load(CloudProvider.MEGA)).isEqualTo(mega)
        assertThat(store.accessToken(CloudProvider.GOOGLE_DRIVE).getOrNull()?.accessToken).isEqualTo("ya29.drive-token")
        assertThat(store.accessToken(CloudProvider.DROPBOX).getOrNull()?.accessToken).isEqualTo("sl.dropbox-token")
        assertThat(store.accessToken(CloudProvider.MEGA).getOrNull()?.accessToken).isEqualTo("mega-access-token")
    }

    // endregion

    // region Expiry & auth state

    @Test
    fun `valid token reports TokenPresent and returns access token`() = runTest {
        now = baseNow
        store.save(record(expiresAtEpochMillis = baseNow + 60_000L, scopes = listOf("scope.a", "scope.b")))

        val state = store.authState(CloudProvider.GOOGLE_DRIVE)
        assertThat(state).isEqualTo(
            CloudAuthState.TokenPresent(
                provider = CloudProvider.GOOGLE_DRIVE,
                expiresAtEpochMillis = baseNow + 60_000L,
                scopes = listOf("scope.a", "scope.b"),
            ),
        )
        assertThat(state.isSignedIn).isTrue()
        assertThat(state.requiresRefresh).isFalse()
        assertThat(state.requiresSignIn).isFalse()

        val result = store.accessToken(CloudProvider.GOOGLE_DRIVE)
        assertThat(result).isInstanceOf(CloudResult.Success::class.java)
        val token = result.getOrNull()!!
        assertThat(token.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(token.accessToken).isEqualTo("ya29.test-access-token-secret")
        assertThat(token.tokenType).isEqualTo("Bearer")
        assertThat(token.expiresAtEpochMillis).isEqualTo(baseNow + 60_000L)
    }

    @Test
    fun `token inside the expiry skew is expired and can refresh when a refresh token exists`() = runTest {
        val expiry = baseNow + 3_600_000L
        store.save(record(expiresAtEpochMillis = expiry))
        val skew = CloudTokenStore.DEFAULT_EXPIRY_SKEW_MILLIS

        now = expiry - skew - 1L
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isInstanceOf(CloudAuthState.TokenPresent::class.java)

        now = expiry - skew
        val state = store.authState(CloudProvider.GOOGLE_DRIVE)
        assertThat(state).isEqualTo(CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true))
        assertThat(state.requiresRefresh).isTrue()
        assertThat(store.accessToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SessionExpired(provider = CloudProvider.GOOGLE_DRIVE, refreshAvailable = true))

        now = expiry
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true))
    }

    @Test
    fun `zero skew keeps the token valid until the exact deadline`() = runTest {
        val expiry = baseNow + 1_000L
        val zeroSkewStore = newStore(skewMillis = 0L)
        zeroSkewStore.save(record(expiresAtEpochMillis = expiry))

        now = expiry - 1L
        assertThat(zeroSkewStore.authState(CloudProvider.GOOGLE_DRIVE))
            .isInstanceOf(CloudAuthState.TokenPresent::class.java)

        now = expiry
        assertThat(zeroSkewStore.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true))
        assertThat(zeroSkewStore.accessToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SessionExpired(provider = CloudProvider.GOOGLE_DRIVE, refreshAvailable = true))
    }

    @Test
    fun `expired token without refresh reports cannot refresh and requires sign in`() = runTest {
        store.save(record(refreshToken = null, expiresAtEpochMillis = baseNow + 1_000L))
        now = baseNow + 10_000L

        val state = store.authState(CloudProvider.GOOGLE_DRIVE)
        assertThat(state).isEqualTo(CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = false))
        assertThat(state.requiresSignIn).isTrue()
        assertThat(state.requiresRefresh).isFalse()
        assertThat(store.accessToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
        assertThat(store.refreshToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
    }

    @Test
    fun `blank refresh token is not considered refreshable`() = runTest {
        store.save(record(refreshToken = "   ", expiresAtEpochMillis = baseNow + 1_000L))
        now = baseNow + 10_000L

        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = false))
        assertThat(store.accessToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
    }

    @Test
    fun `zero or negative expiry is always expired never forever valid`() = runTest {
        now = 0L
        store.save(record(provider = CloudProvider.GOOGLE_DRIVE, expiresAtEpochMillis = 0L))
        store.save(record(provider = CloudProvider.MEGA, refreshToken = null, expiresAtEpochMillis = -1L))

        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true))
        assertThat(store.authState(CloudProvider.MEGA))
            .isEqualTo(CloudAuthState.Expired(CloudProvider.MEGA, canRefresh = false))
        assertThat(store.accessToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat(store.accessToken(CloudProvider.MEGA).errorOrNull())
            .isInstanceOf(CloudError.SignInRequired::class.java)
    }

    @Test
    fun `blocked record reports Blocked and denies token access`() = runTest {
        store.save(record(blockedReason = "mega:-16", extraSecrets = mapOf("megaSession" to "mega-session-secret")))

        val state = store.authState(CloudProvider.GOOGLE_DRIVE)
        assertThat(state).isEqualTo(CloudAuthState.Blocked(CloudProvider.GOOGLE_DRIVE))
        assertThat(store.metadata(CloudProvider.GOOGLE_DRIVE)?.blockedReason).isEqualTo("mega:-16")
        assertThat(store.accessToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.AccountBlocked(provider = CloudProvider.GOOGLE_DRIVE))
        assertThat(store.refreshToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.AccountBlocked(provider = CloudProvider.GOOGLE_DRIVE))
        assertThat(store.providerSecret(CloudProvider.GOOGLE_DRIVE, "megaSession").errorOrNull())
            .isEqualTo(CloudError.AccountBlocked(provider = CloudProvider.GOOGLE_DRIVE))
    }

    @Test
    fun `markBlocked flags an existing record and save clears the block`() = runTest {
        assertThat(store.markBlocked(CloudProvider.GOOGLE_DRIVE, "mega:-16")).isFalse()
        assertThat(persistence.raw).isEmpty()

        val original = record()
        store.save(original)
        assertThat(store.markBlocked(CloudProvider.GOOGLE_DRIVE, "mega:-16")).isTrue()

        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isEqualTo(CloudAuthState.Blocked(CloudProvider.GOOGLE_DRIVE))
        val blocked = store.load(CloudProvider.GOOGLE_DRIVE)!!
        assertThat(blocked.blockedReason).isEqualTo("mega:-16")
        assertThat(blocked.accessToken).isEqualTo(original.accessToken)
        assertThat(blocked.refreshToken).isEqualTo(original.refreshToken)

        // A fresh save replaces the record and clears the block.
        store.save(original)
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isInstanceOf(CloudAuthState.TokenPresent::class.java)
        assertThat(store.load(CloudProvider.GOOGLE_DRIVE)?.blockedReason).isNull()
    }

    @Test
    fun `markBlocked rejects a blank reason`() = runTest {
        store.save(record())
        val failure = runCatching { store.markBlocked(CloudProvider.GOOGLE_DRIVE, " ") }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(store.authState(CloudProvider.GOOGLE_DRIVE)).isInstanceOf(CloudAuthState.TokenPresent::class.java)
    }

    // endregion

    // region Corruption

    @Test
    fun `decrypt failure is treated as signed out and never crashes`() = runTest {
        store.save(record(accessToken = "ya29.encrypted-with-key-a"))
        val corruptCiphertext = persistence.raw.getValue(CloudProvider.GOOGLE_DRIVE)

        val wrongKeyStore = newStore(storeCipher = FakeSecretCipher("key-b"))
        assertThat(wrongKeyStore.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))
        assertThat(wrongKeyStore.load(CloudProvider.GOOGLE_DRIVE)).isNull()
        assertThat(wrongKeyStore.metadata(CloudProvider.GOOGLE_DRIVE)).isNull()
        assertThat(wrongKeyStore.accessToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
        assertThat(wrongKeyStore.refreshToken(CloudProvider.GOOGLE_DRIVE).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
        assertThat(wrongKeyStore.providerSecret(CloudProvider.GOOGLE_DRIVE, "megaSession").errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
        assertThat(wrongKeyStore.authStateFlow(CloudProvider.GOOGLE_DRIVE).first())
            .isEqualTo(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))
        // Non-destructive corruption policy: the unreadable ciphertext stays until overwritten.
        assertThat(persistence.raw.getValue(CloudProvider.GOOGLE_DRIVE)).isEqualTo(corruptCiphertext)
        // A later sign-in overwrites it and recovers.
        wrongKeyStore.save(record(accessToken = "ya29.new-key-b-token"))
        assertThat(wrongKeyStore.authState(CloudProvider.GOOGLE_DRIVE)).isInstanceOf(CloudAuthState.TokenPresent::class.java)
    }

    @Test
    fun `malformed and mismatched payloads are treated as signed out`() = runTest {
        val tampered = FakeCloudTokenPersistence(
            mapOf(
                CloudProvider.GOOGLE_DRIVE to cipher.encrypt("not-a-cloud-token-payload"),
                CloudProvider.MEGA to "not-even-ciphertext",
            ),
        )
        val tamperedStore = newStore(backing = tampered)

        for (provider in listOf(CloudProvider.GOOGLE_DRIVE, CloudProvider.MEGA)) {
            assertThat(tamperedStore.authState(provider)).isEqualTo(CloudAuthState.SignedOut(provider))
            assertThat(tamperedStore.load(provider)).isNull()
            assertThat(tamperedStore.accessToken(provider).errorOrNull())
                .isEqualTo(CloudError.SignInRequired(provider = provider))
        }
    }

    @Test
    fun `corruption is isolated per provider`() = runTest {
        val drive = record(provider = CloudProvider.GOOGLE_DRIVE, accessToken = "ya29.drive-secret")
        val dropbox = record(provider = CloudProvider.DROPBOX, accessToken = "sl.dropbox-secret")
        store.save(drive)
        store.save(dropbox)

        // Copy the Dropbox ciphertext under Drive's key as well, and corrupt Dropbox's entry.
        val backing = FakeCloudTokenPersistence(
            mapOf(
                CloudProvider.GOOGLE_DRIVE to cipher.encrypt("garbage"),
                CloudProvider.DROPBOX to persistence.raw.getValue(CloudProvider.DROPBOX),
                CloudProvider.MEGA to persistence.raw.getValue(CloudProvider.DROPBOX),
            ),
        )
        val isolated = newStore(backing = backing)

        assertThat(isolated.authState(CloudProvider.GOOGLE_DRIVE)).isEqualTo(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))
        assertThat(isolated.authState(CloudProvider.DROPBOX)).isInstanceOf(CloudAuthState.TokenPresent::class.java)
        // A payload whose record provider does not match its storage slot is rejected.
        assertThat(isolated.authState(CloudProvider.MEGA)).isEqualTo(CloudAuthState.SignedOut(CloudProvider.MEGA))
        assertThat(isolated.load(CloudProvider.MEGA)).isNull()
    }

    // endregion

    // region Token access & provider contract

    @Test
    fun `token access maps absent expired blocked and success results to W12-01 types`() = runTest {
        // Absent
        assertThat(store.accessToken(CloudProvider.DROPBOX).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.DROPBOX))

        // Valid
        store.save(record(provider = CloudProvider.DROPBOX, accessToken = "sl.valid-token"))
        assertThat(store.accessToken(CloudProvider.DROPBOX).getOrNull()?.accessToken).isEqualTo("sl.valid-token")

        // Expired, refreshable
        now = baseNow + 10_000_000L
        val expiredError = store.accessToken(CloudProvider.DROPBOX).errorOrNull()
        assertThat(expiredError).isEqualTo(CloudError.SessionExpired(provider = CloudProvider.DROPBOX, refreshAvailable = true))
        assertThat((expiredError as CloudError.SessionExpired).requiresRefresh).isTrue()
        assertThat(store.refreshToken(CloudProvider.DROPBOX).getOrNull()?.refreshToken).isEqualTo("1//test-refresh-token-secret")

        // Expired, unrefreshable
        store.save(record(provider = CloudProvider.DROPBOX, refreshToken = null, expiresAtEpochMillis = baseNow + 1_000L))
        assertThat(store.accessToken(CloudProvider.DROPBOX).errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.DROPBOX))

        // Blocked
        store.save(record(provider = CloudProvider.DROPBOX, blockedReason = "provider:-16"))
        assertThat(store.accessToken(CloudProvider.DROPBOX).errorOrNull())
            .isEqualTo(CloudError.AccountBlocked(provider = CloudProvider.DROPBOX))
    }

    @Test
    fun `provider secret requires a usable session and an existing key`() = runTest {
        store.save(record(extraSecrets = mapOf("megaSession" to "mega-session-secret-value")))

        assertThat(store.providerSecret(CloudProvider.GOOGLE_DRIVE, "megaSession").getOrNull()?.value)
            .isEqualTo("mega-session-secret-value")
        assertThat(store.providerSecret(CloudProvider.GOOGLE_DRIVE, "missingKey").errorOrNull())
            .isEqualTo(CloudError.NotFound(provider = CloudProvider.GOOGLE_DRIVE))

        now = baseNow + 10_000_000L
        assertThat(store.providerSecret(CloudProvider.GOOGLE_DRIVE, "megaSession").errorOrNull())
            .isEqualTo(CloudError.SessionExpired(provider = CloudProvider.GOOGLE_DRIVE, refreshAvailable = true))

        store.save(record(extraSecrets = mapOf("megaSession" to "mega-session-secret-value"), refreshToken = null, expiresAtEpochMillis = baseNow + 1L))
        assertThat(store.providerSecret(CloudProvider.GOOGLE_DRIVE, "megaSession").errorOrNull())
            .isEqualTo(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
    }

    @Test
    fun `CloudTokenProvider contract returns honest auth state for every state`() = runTest {
        val provider: CloudTokenProvider = store
        now = baseNow
        assertThat(provider.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))

        store.save(record(expiresAtEpochMillis = baseNow + 60_000L))
        assertThat(provider.authState(CloudProvider.GOOGLE_DRIVE)).isEqualTo(
            CloudAuthState.TokenPresent(
                provider = CloudProvider.GOOGLE_DRIVE,
                expiresAtEpochMillis = baseNow + 60_000L,
                scopes = record().scopes,
            ),
        )

        now = baseNow + 60_000L
        assertThat(provider.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true))

        store.save(record(blockedReason = "provider:-16"))
        assertThat(provider.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.Blocked(CloudProvider.GOOGLE_DRIVE))

        store.clearAll()
        assertThat(provider.authState(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))
    }

    @Test
    fun `authStateFlow and metadataFlow reflect persisted changes`() = runTest {
        now = baseNow
        assertThat(store.authStateFlow(CloudProvider.MEGA).first())
            .isEqualTo(CloudAuthState.SignedOut(CloudProvider.MEGA))
        assertThat(store.metadataFlow(CloudProvider.MEGA).first()).isNull()

        store.save(record(provider = CloudProvider.MEGA, accessToken = "mega-session-token", refreshToken = null))
        assertThat(store.authStateFlow(CloudProvider.MEGA).first()).isEqualTo(
            CloudAuthState.TokenPresent(
                provider = CloudProvider.MEGA,
                expiresAtEpochMillis = baseNow + 3_600_000L,
                scopes = record().scopes,
            ),
        )
        val metadata = store.metadataFlow(CloudProvider.MEGA).first()
        assertThat(metadata).isNotNull()
        assertThat(metadata!!.accountLabel).isEqualTo("tester@example.test")
        assertThat(metadata.hasRefreshToken).isFalse()

        store.signOut(CloudProvider.MEGA)
        assertThat(store.authStateFlow(CloudProvider.MEGA).first())
            .isEqualTo(CloudAuthState.SignedOut(CloudProvider.MEGA))
        assertThat(store.metadataFlow(CloudProvider.MEGA).first()).isNull()
    }

    @Test
    fun `negative expiry skew is rejected at construction`() {
        val failure = runCatching { newStore(skewMillis = -1L) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    // endregion
}

/**
 * In-memory [CloudTokenPersistence] over a [MutableStateFlow], modelling a persistent store.
 * Re-instantiating [CloudTokenStore] over the same fake proves the record lives in the backing
 * store rather than inside the store instance.
 */
private class FakeCloudTokenPersistence(
    initial: Map<CloudProvider, String> = emptyMap(),
) : CloudTokenPersistence {
    private val state = MutableStateFlow(initial)
    private val mutex = Mutex()

    val raw: Map<CloudProvider, String> get() = state.value

    override suspend fun readAll(): Map<CloudProvider, String> = state.value

    override suspend fun write(provider: CloudProvider, ciphertext: String) {
        mutex.withLock {
            state.value = state.value + (provider to ciphertext)
        }
    }

    override suspend fun remove(provider: CloudProvider) {
        mutex.withLock {
            state.value = state.value - provider
        }
    }

    override suspend fun clearAll() {
        mutex.withLock {
            state.value = emptyMap()
        }
    }

    override fun observe(): Flow<Map<CloudProvider, String>> = state
}

/**
 * JVM fake for [SecretCipher]: XOR-obfuscates plaintext and wraps it in a key-tagged envelope so
 * ciphertext never contains the plaintext. A different [key] makes decryption fail like a
 * wrong/invalidated Keystore key. No Android Keystore is touched.
 */
internal class FakeSecretCipher(private val key: String = "key-a") : SecretCipher {
    override fun encrypt(plaintext: String): String {
        val bytes = plaintext.toByteArray(Charsets.UTF_8)
        for (index in bytes.indices) {
            bytes[index] = (bytes[index].toInt() xor 0x5A).toByte()
        }
        return "fake:$key:" + Base64.getEncoder().encodeToString(bytes)
    }

    override fun decrypt(ciphertext: String): String {
        val parts = ciphertext.split(':', limit = 3)
        require(parts.size == 3 && parts[0] == "fake" && parts[1] == key) { "Fake cipher decryption failed" }
        val bytes = Base64.getDecoder().decode(parts[2])
        for (index in bytes.indices) {
            bytes[index] = (bytes[index].toInt() xor 0x5A).toByte()
        }
        return String(bytes, Charsets.UTF_8)
    }
}
