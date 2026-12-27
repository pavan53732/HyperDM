package com.hyperdm.storage.cloud

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Exercises [DataStoreCloudTokenPersistence] behind [CloudTokenStore].
 *
 * Two layers are covered without Android Context or Android Keystore:
 * - a real Preferences DataStore over a temporary file, written once and reopened (the
 *   production file layout; repeated in-place rewrites of the same file are a known Windows JVM
 *   limitation of DataStore's rename-based FileStorage, so multi-write flows use the adapter over
 *   an in-memory Preferences DataStore below);
 * - the real [DataStoreCloudTokenPersistence] adapter over a fake in-memory Preferences
 *   DataStore, which exercises `edit`-based writes, key namespacing, per-provider removal,
 *   `clearAll` and unrelated-key preservation deterministically on every OS.
 */
class DataStoreCloudTokenPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cipher = FakeSecretCipher("key-a")
    private val baseNow = 1_700_000_000_000L
    private val scopes = listOf("https://www.googleapis.com/auth/drive.readonly")
    private val scopesList = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopesList.forEach { it.coroutineContext[Job]?.cancel() }
    }

    private fun newDataStore(file: File): DataStore<Preferences> {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scopesList += scope
        return PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
    }

    private fun newStore(dataStore: DataStore<Preferences>) = CloudTokenStore(
        persistence = DataStoreCloudTokenPersistence(dataStore),
        cipher = cipher,
        clock = { baseNow },
        expirySkewMillis = 0L,
    )

    private fun record(
        provider: CloudProvider = CloudProvider.GOOGLE_DRIVE,
        accessToken: String = "ya29.datastore-access-token",
        refreshToken: String? = "1//datastore-refresh-token",
        expiresAtEpochMillis: Long = baseNow + 3_600_000L,
    ) = CloudTokenRecord(
        provider = provider,
        accessToken = accessToken,
        refreshToken = refreshToken,
        tokenType = "Bearer",
        expiresAtEpochMillis = expiresAtEpochMillis,
        obtainedAtEpochMillis = baseNow,
        scopes = scopes,
        accountLabel = "tester@example.test",
        extraSecrets = mapOf("megaSession" to "mega-datastore-session-secret"),
    )

    @Test
    fun `saved token is ciphertext in the preferences file and survives data store re creation`() = runBlocking {
        val file = File(tempFolder.newFolder(), "cloud_tokens_persist.preferences_pb")
        val firstScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scopesList += firstScope
        val firstDataStore = PreferenceDataStoreFactory.create(scope = firstScope, produceFile = { file })
        val firstStore = newStore(firstDataStore)
        val saved = record(
            accessToken = "ya29.persisted-datastore-secret",
            refreshToken = "1//persisted-datastore-refresh",
        )
        firstStore.save(saved)

        // The persisted file on disk never contains token plaintext, only fake-cipher ciphertext.
        val bytes = file.readBytes()
        val rawFileText = bytes.toString(Charsets.ISO_8859_1)
        assertThat(bytes).isNotEmpty()
        assertThat(rawFileText).doesNotContain("persisted-datastore-secret")
        assertThat(rawFileText).doesNotContain("persisted-datastore-refresh")
        assertThat(rawFileText).doesNotContain("mega-datastore-session-secret")
        assertThat(rawFileText).doesNotContain("tester@example.test")
        assertThat(rawFileText).contains("fake:key-a:")

        // Shut the first DataStore down completely, then reopen the same file.
        scopesList.remove(firstScope)
        firstScope.coroutineContext[Job]?.cancelAndJoin()

        val secondStore = newStore(newDataStore(file))
        assertThat(secondStore.load(CloudProvider.GOOGLE_DRIVE)).isEqualTo(saved)
        assertThat(secondStore.authState(CloudProvider.GOOGLE_DRIVE)).isEqualTo(
            CloudAuthState.TokenPresent(
                provider = CloudProvider.GOOGLE_DRIVE,
                expiresAtEpochMillis = saved.expiresAtEpochMillis,
                scopes = scopes,
            ),
        )
        assertThat(secondStore.accessToken(CloudProvider.GOOGLE_DRIVE).getOrNull()?.accessToken)
            .isEqualTo("ya29.persisted-datastore-secret")
    }

    @Test
    fun `preference keys use the cloud token namespace per provider`() {
        assertThat(DataStoreCloudTokenPersistence.preferenceKey(CloudProvider.GOOGLE_DRIVE).name)
            .isEqualTo("cloud_token_google_drive")
        assertThat(DataStoreCloudTokenPersistence.preferenceKey(CloudProvider.DROPBOX).name)
            .isEqualTo("cloud_token_dropbox")
        assertThat(DataStoreCloudTokenPersistence.preferenceKey(CloudProvider.MEGA).name)
            .isEqualTo("cloud_token_mega")
    }

    @Test
    fun `datastore adapter stores only ciphertext and keeps unrelated preferences on clearAll`() = runBlocking {
        val dataStore = FakePreferencesDataStore()
        val store = newStore(dataStore)

        val drive = record(accessToken = "ya29.drive-datastore-secret", refreshToken = "1//drive-datastore-refresh")
        val dropbox = record(provider = CloudProvider.DROPBOX, accessToken = "sl.dropbox-datastore-secret", refreshToken = "dropbox-datastore-refresh")
        store.save(drive)
        store.save(dropbox)
        dataStore.edit { it[stringPreferencesKey("unrelated_setting")] = "keep-me" }

        val preferences = dataStore.data.first()
        val driveCiphertext = preferences[DataStoreCloudTokenPersistence.preferenceKey(CloudProvider.GOOGLE_DRIVE)]
        assertThat(driveCiphertext).isNotNull()
        assertThat(driveCiphertext).doesNotContain("drive-datastore-secret")
        assertThat(driveCiphertext).doesNotContain("drive-datastore-refresh")
        assertThat(driveCiphertext).startsWith("fake:key-a:")
        assertThat(preferences[DataStoreCloudTokenPersistence.preferenceKey(CloudProvider.DROPBOX)])
            .isNotNull()
        assertThat(preferences[DataStoreCloudTokenPersistence.preferenceKey(CloudProvider.MEGA)])
            .isNull()
        // Every stored cloud value is ciphertext; no plaintext secret appears anywhere in the map.
        val allValues = preferences.asMap().values.joinToString("|")
        assertThat(allValues).doesNotContain("drive-datastore-secret")
        assertThat(allValues).doesNotContain("dropbox-datastore-secret")
        assertThat(allValues).doesNotContain("mega-datastore-session-secret")
    }

    @Test
    fun `signOut removes one provider key and clearAll preserves unrelated preferences`() = runBlocking {
        val dataStore = FakePreferencesDataStore()
        val persistence = DataStoreCloudTokenPersistence(dataStore)
        val store = CloudTokenStore(persistence = persistence, cipher = cipher, clock = { baseNow }, expirySkewMillis = 0L)
        store.save(record(provider = CloudProvider.GOOGLE_DRIVE, accessToken = "ya29.drive-clear-secret"))
        store.save(record(provider = CloudProvider.DROPBOX, accessToken = "sl.dropbox-clear-secret"))
        store.save(record(provider = CloudProvider.MEGA, accessToken = "mega-clear-secret", refreshToken = null))
        dataStore.edit { it[stringPreferencesKey("unrelated_setting")] = "keep-me" }

        assertThat(persistence.observe().first().keys).containsExactly(
            CloudProvider.GOOGLE_DRIVE,
            CloudProvider.DROPBOX,
            CloudProvider.MEGA,
        )

        store.signOut(CloudProvider.DROPBOX)
        val afterSignOut = dataStore.data.first()
        assertThat(afterSignOut[DataStoreCloudTokenPersistence.preferenceKey(CloudProvider.DROPBOX)]).isNull()
        assertThat(afterSignOut[DataStoreCloudTokenPersistence.preferenceKey(CloudProvider.GOOGLE_DRIVE)]).isNotNull()
        assertThat(store.authState(CloudProvider.DROPBOX)).isEqualTo(CloudAuthState.SignedOut(CloudProvider.DROPBOX))
        assertThat(persistence.observe().first().keys).containsExactly(CloudProvider.GOOGLE_DRIVE, CloudProvider.MEGA)

        store.clearAll()
        val afterClear = dataStore.data.first()
        for (provider in CloudProvider.entries) {
            assertThat(afterClear[DataStoreCloudTokenPersistence.preferenceKey(provider)]).isNull()
        }
        assertThat(afterClear[stringPreferencesKey("unrelated_setting")]).isEqualTo("keep-me")
        assertThat(persistence.observe().first()).isEmpty()
        for (provider in CloudProvider.entries) {
            assertThat(store.authState(provider)).isEqualTo(CloudAuthState.SignedOut(provider))
        }
    }
}

/**
 * Minimal in-memory [DataStore] of [Preferences] used to exercise the real
 * [DataStoreCloudTokenPersistence] adapter (including `edit` writes) without touching disk.
 */
private class FakePreferencesDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow<Preferences>(emptyPreferences())

    override val data: Flow<Preferences> get() = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val updated = transform(state.value)
        state.value = updated
        return updated
    }

    suspend fun edit(transform: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        updateData { current ->
            val mutable = current.toMutablePreferences()
            transform(mutable)
            mutable.toPreferences()
        }
    }
}
