package com.hyperdm.app.settings.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.ui.UiText
import com.hyperdm.core.preferences.AiRankingConfig
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.core.preferences.CredentialFingerprinter
import com.hyperdm.core.preferences.CredentialUpdate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The exact combination (Base URL + Model ID + credential fingerprint) a test result refers to. */
data class AiRankingRevision(
    val baseUrl: String,
    val modelId: String,
    val credentialFingerprint: String,
)

/** Draft state of the API-key field. The real key never appears in the UI unless being typed. */
sealed interface ApiKeyDraft {
    /** Keep the saved key (masked placeholder shown). */
    data object Saved : ApiKeyDraft

    /** No key; endpoint requests will be unauthenticated. */
    data object None : ApiKeyDraft

    /** A new value being typed. */
    data class Typed(val value: String) : ApiKeyDraft
}

sealed interface TestStatus {
    data object Idle : TestStatus

    /** The saved combination has no matching successful test. */
    data object NotTested : TestStatus

    data class Failed(val message: UiText) : TestStatus

    data class Verified(val revision: AiRankingRevision) : TestStatus
}

data class AiRankingUiState(
    val saved: AiRankingConfig? = null,
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val modelId: String = "",
    val credentialDraft: ApiKeyDraft = ApiKeyDraft.None,
    val testStatus: TestStatus = TestStatus.Idle,
    val isTesting: Boolean = false,
    val isSaving: Boolean = false,
)

/**
 * State for the AI ranking settings screen.
 *
 * Draft edits (Base URL / Model ID / API key) immediately reset the displayed test result and
 * invalidate completions from older drafts; only a fresh test of the exact current combination can
 * restore Verified. Save applies the configuration without requiring a successful test, and the
 * previous saved configuration stays active until Save.
 */
@HiltViewModel
class AiRankingViewModel @Inject constructor(
    private val provider: AiRankingPreferencesProvider,
    private val fingerprinter: CredentialFingerprinter,
    private val tester: AiRankingTester,
) : ViewModel() {

    private val _ui = MutableStateFlow(AiRankingUiState())
    val ui: StateFlow<AiRankingUiState> = _ui.asStateFlow()

    private var testJob: Job? = null
    private var attemptCounter = 0
    private var lastVerifiedRevision: AiRankingRevision? = null
    private var savedCredential: String? = null

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val saved = provider.current()
        savedCredential = saved.credential
        val verified = saved.config.verifiedFingerprint != null && provider.savedIsVerified()
        val verifiedRevision = if (verified) {
            AiRankingRevision(saved.config.baseUrl, saved.config.modelId, saved.config.verifiedFingerprint!!)
        } else null
        lastVerifiedRevision = verifiedRevision
        _ui.value = AiRankingUiState(
            saved = saved.config,
            enabled = saved.config.enabled,
            baseUrl = saved.config.baseUrl,
            modelId = saved.config.modelId,
            credentialDraft = if (saved.config.hasApiKey) ApiKeyDraft.Saved else ApiKeyDraft.None,
            testStatus = if (verifiedRevision != null) TestStatus.Verified(verifiedRevision) else TestStatus.NotTested,
        )
    }

    fun onEnabledChange(enabled: Boolean) {
        // The enable flag is not part of the tested combination; toggling it does not clear
        // verification (see project plan acceptance "Really AI endpoints or models").
        _ui.update { it.copy(enabled = enabled) }
    }

    fun onBaseUrlChange(value: String) = editField { it.copy(baseUrl = value) }

    fun onModelIdChange(value: String) = editField { it.copy(modelId = value) }

    fun onApiKeyTyped(value: String) = editField { it.copy(credentialDraft = ApiKeyDraft.Typed(value)) }

    /** Removes the API key from the draft entirely. */
    fun removeApiKey() = editField { it.copy(credentialDraft = ApiKeyDraft.None) }

    /** Switches the masked saved key to an editable field starting empty. */
    fun replaceApiKey() = editField { it.copy(credentialDraft = ApiKeyDraft.Typed("")) }

    private fun editField(update: (AiRankingUiState) -> AiRankingUiState) {
        testJob?.cancel()
        attemptCounter++
        lastVerifiedRevision = null
        _ui.update { update(it).copy(testStatus = TestStatus.Idle, isTesting = false) }
    }

    fun testConnection() {
        val state = _ui.value
        val baseUrl = state.baseUrl.trim()
        val modelId = state.modelId.trim()
        val credential = state.credentialDraft.credential().trim()
        val attempt = ++attemptCounter

        testJob?.cancel()
        testJob = viewModelScope.launch {
            _ui.update { it.copy(isTesting = true, testStatus = TestStatus.Idle) }
            val revision = AiRankingRevision(baseUrl, modelId, fingerprinter.fingerprint(credential))
            val outcome = tester.test(baseUrl, modelId, credential)
            // Drop completions from a test that started before the draft changed.
            if (attempt != attemptCounter) {
                _ui.update { it.copy(isTesting = false) }
                return@launch
            }
            lastVerifiedRevision = if (outcome is AiRankingTestOutcome.Verified) revision else null
            _ui.update {
                it.copy(
                    isTesting = false,
                    testStatus = when (outcome) {
                        is AiRankingTestOutcome.Verified -> TestStatus.Verified(revision)
                        is AiRankingTestOutcome.Failed -> TestStatus.Failed(outcome.message)
                    },
                )
            }
        }
    }

    fun save() {
        if (_ui.value.isTesting || _ui.value.isSaving) return
        val state = _ui.value
        val baseUrl = state.baseUrl.trim()
        val modelId = state.modelId.trim()
        val credential = state.credentialDraft.credential().trim()
        val config = AiRankingConfig(
            enabled = state.enabled,
            baseUrl = baseUrl,
            modelId = modelId,
            hasApiKey = state.credentialDraft.persistsKey(),
            verifiedFingerprint = null,
        )
        val update = when (val key = state.credentialDraft) {
            ApiKeyDraft.Saved -> CredentialUpdate.Keep
            ApiKeyDraft.None -> CredentialUpdate.Clear
            is ApiKeyDraft.Typed ->
                if (key.value.isBlank()) CredentialUpdate.Clear else CredentialUpdate.Set(key.value.trim())
        }
        viewModelScope.launch {
            _ui.update { it.copy(isSaving = true) }
            try {
                val fingerprint = fingerprinter.fingerprint(credential)
                val verifiedFingerprint = lastVerifiedRevision?.takeIf { revision ->
                    revision.baseUrl == baseUrl && revision.modelId == modelId &&
                        revision.credentialFingerprint == fingerprint
                }?.credentialFingerprint
                provider.save(config.copy(verifiedFingerprint = verifiedFingerprint), update)
                load()
            } finally {
                _ui.update { it.copy(isSaving = false) }
            }
        }
    }

    private fun ApiKeyDraft.credential(): String = when (this) {
        ApiKeyDraft.Saved -> savedCredential ?: ""
        ApiKeyDraft.None -> ""
        is ApiKeyDraft.Typed -> value
    }

    private fun ApiKeyDraft.persistsKey(): Boolean = when (this) {
        ApiKeyDraft.Saved -> _ui.value.saved?.hasApiKey ?: false
        ApiKeyDraft.None -> false
        is ApiKeyDraft.Typed -> value.isNotBlank()
    }
}
