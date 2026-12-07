package com.hyperdm.core.preferences

import kotlinx.coroutines.flow.Flow

/**
 * Persistent AI-ranking configuration owned by `:core` (see ARCHITECTURE.md — "Configurable AI
 * endpoint"). The API key is never part of this model; it lives in `:storage` as ciphertext and is
 * referenced here only by presence ([hasApiKey]).
 *
 * [verifiedFingerprint] records which exact combination (Base URL + Model ID + credential)
 * previously passed a connection test. A null value means "Not tested" for the saved combination.
 */
data class AiRankingConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val modelId: String = "",
    val hasApiKey: Boolean = false,
    val verifiedFingerprint: String? = null,
)

/** How a save operation should treat the stored API-key ciphertext. */
sealed interface CredentialUpdate {
    /** Keep the currently stored ciphertext unchanged. */
    data object Keep : CredentialUpdate

    /** Remove any stored ciphertext (unauthenticated endpoint). */
    data object Clear : CredentialUpdate

    /** Encrypt and store this new credential. */
    data class Set(val credential: String) : CredentialUpdate
}

/** Snapshot of the saved configuration, including the decrypted credential when present. */
data class SavedAiRanking(
    val config: AiRankingConfig,
    val credential: String? = null,
)

/**
 * Contract implemented by `:storage`. Saving applies the configuration independently of any test
 * result; verification is carried forward only when the saved combination exactly matches the last
 * successfully tested draft.
 */
interface AiRankingPreferencesProvider {
    val flow: Flow<SavedAiRanking>

    suspend fun current(): SavedAiRanking

    suspend fun save(config: AiRankingConfig, credential: CredentialUpdate): SavedAiRanking

    /**
     * True when the currently saved combination matches the last successful test, i.e. the
     * fingerprint of the saved credential equals [AiRankingConfig.verifiedFingerprint].
     */
    suspend fun savedIsVerified(): Boolean
}

/** Deterministic per-install fingerprint of a credential, used to bind test results to a draft. */
fun interface CredentialFingerprinter {
    suspend fun fingerprint(credential: String): String
}
