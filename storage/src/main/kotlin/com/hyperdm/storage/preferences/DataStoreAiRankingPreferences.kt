package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hyperdm.core.preferences.AiRankingConfig
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.core.preferences.CredentialUpdate
import com.hyperdm.core.preferences.SavedAiRanking
import com.hyperdm.core.security.SecretCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.security.SecureRandom
import java.util.Base64

private val Context.dataStore by preferencesDataStore(name = "hyperdm_prefs")

/**
 * DataStore-backed persistence for the AI ranking configuration. Non-secret fields live in
 * DataStore; the API key is stored as AES-GCM ciphertext in `noBackupFilesDir`, which Android
 * excludes from auto-backup. Credential material is never logged or exported.
 */
class DataStoreAiRankingPreferences(
    private val context: Context,
    private val cipher: SecretCipher,
) : AiRankingPreferencesProvider {

    private val keyFile = File(context.noBackupFilesDir, KEY_FILE_NAME)

    /** Per-install HMAC marker provider; [fingerprinter] is shared with the app for draft binding. */
    val fingerprinter = HmacCredentialFingerprinter { markerKey() }

    override val flow = context.dataStore.data.map { prefs ->
        val credential = readCredential()
        SavedAiRanking(
            config = AiRankingConfig(
                enabled = prefs[ENABLED_KEY] ?: false,
                baseUrl = prefs[BASE_URL_KEY] ?: "",
                modelId = prefs[MODEL_ID_KEY] ?: "",
                hasApiKey = credential != null,
                verifiedFingerprint = prefs[VERIFIED_FINGERPRINT_KEY],
            ),
            credential = credential,
        )
    }

    override suspend fun current(): SavedAiRanking = flow.first()

    override suspend fun save(config: AiRankingConfig, credential: CredentialUpdate): SavedAiRanking {
        when (credential) {
            CredentialUpdate.Keep -> Unit
            CredentialUpdate.Clear -> withContext(Dispatchers.IO) { keyFile.delete() }
            is CredentialUpdate.Set -> withContext(Dispatchers.IO) {
                require(credential.credential.isNotEmpty()) {
                    "Empty credentials must use CredentialUpdate.Clear"
                }
                keyFile.writeText(cipher.encrypt(credential.credential))
            }
        }
        context.dataStore.edit { prefs ->
            prefs[ENABLED_KEY] = config.enabled
            prefs[BASE_URL_KEY] = config.baseUrl
            prefs[MODEL_ID_KEY] = config.modelId
            val fingerprint = config.verifiedFingerprint
            if (fingerprint == null) {
                prefs.remove(VERIFIED_FINGERPRINT_KEY)
            } else {
                prefs[VERIFIED_FINGERPRINT_KEY] = fingerprint
            }
        }
        return current()
    }

    override suspend fun savedIsVerified(): Boolean {
        val saved = current()
        val expected = saved.config.verifiedFingerprint ?: return false
        val credential = saved.credential ?: ""
        return runCatching { fingerprinter.fingerprint(credential) == expected }.getOrDefault(false)
    }

    private fun readCredential(): String? {
        if (!keyFile.exists()) return null
        return runCatching { cipher.decrypt(keyFile.readText().trim()) }.getOrNull()
    }

    private suspend fun markerKey(): ByteArray {
        val existing = context.dataStore.data.first()[MARKER_KEY]
        if (existing != null) return Base64.getDecoder().decode(existing)
        val fresh = ByteArray(MARKER_KEY_BYTES).also { SecureRandom().nextBytes(it) }
        context.dataStore.edit { it[MARKER_KEY] = Base64.getEncoder().encodeToString(fresh) }
        return fresh
    }

    private companion object {
        val ENABLED_KEY = booleanPreferencesKey("ai_ranking_enabled")
        val BASE_URL_KEY = stringPreferencesKey("ai_ranking_base_url")
        val MODEL_ID_KEY = stringPreferencesKey("ai_ranking_model_id")
        val VERIFIED_FINGERPRINT_KEY = stringPreferencesKey("ai_ranking_verified_fingerprint")
        val MARKER_KEY = stringPreferencesKey("ai_ranking_fingerprint_marker")
        const val KEY_FILE_NAME = "ai_ranking_key.bin"
        const val MARKER_KEY_BYTES = 32
    }
}
