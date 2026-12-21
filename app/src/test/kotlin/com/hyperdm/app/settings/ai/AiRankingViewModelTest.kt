package com.hyperdm.app.settings.ai

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.core.preferences.AiRankingConfig
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.core.preferences.CredentialUpdate
import com.hyperdm.core.preferences.SavedAiRanking
import com.hyperdm.storage.preferences.HmacCredentialFingerprinter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AiRankingViewModelTest {

    private val fingerprinter = HmacCredentialFingerprinter { ByteArray(32) { it.toByte() } }

    private class FakeProvider(
        initial: SavedAiRanking = SavedAiRanking(AiRankingConfig()),
    ) : AiRankingPreferencesProvider {
        val state = MutableStateFlow(initial)
        var lastSave: Pair<AiRankingConfig, CredentialUpdate>? = null

        override val flow: Flow<SavedAiRanking> = state

        override suspend fun current(): SavedAiRanking = state.value

        override suspend fun save(
            config: AiRankingConfig,
            credential: CredentialUpdate,
        ): SavedAiRanking {
            lastSave = config to credential
            val newCredential = when (credential) {
                CredentialUpdate.Keep -> state.value.credential
                CredentialUpdate.Clear -> null
                is CredentialUpdate.Set -> credential.credential
            }
            val hasKey = when (credential) {
                CredentialUpdate.Keep -> config.hasApiKey
                CredentialUpdate.Clear -> false
                is CredentialUpdate.Set -> true
            }
            val updated = config.copy(hasApiKey = hasKey)
            state.value = SavedAiRanking(updated, newCredential)
            return state.value
        }

        override suspend fun savedIsVerified(): Boolean {
            val saved = state.value
            val expected = saved.config.verifiedFingerprint ?: return false
            val actual = HmacCredentialFingerprinter { ByteArray(32) { it.toByte() } }
                .fingerprint(saved.credential.orEmpty())
            return actual == expected
        }
    }

    private class FakeTester : AiRankingTester {
        var handler: suspend (String, String, String) -> AiRankingTestOutcome =
            { _, _, _ -> AiRankingTestOutcome.Verified(listOf("c1", "c2", "c3")) }
        val calls = mutableListOf<Triple<String, String, String>>()

        override suspend fun test(baseUrl: String, modelId: String, credential: String): AiRankingTestOutcome {
            calls += Triple(baseUrl, modelId, credential)
            return handler(baseUrl, modelId, credential)
        }
    }

    private suspend fun TestScope.withMain(block: suspend TestScope.() -> Unit) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun viewModel(
        provider: FakeProvider = FakeProvider(),
        tester: FakeTester = FakeTester(),
    ) = AiRankingViewModel(provider, fingerprinter, tester)
    @Test
    fun `init shows NotTested when nothing saved`() = runTest {
        withMain {
            val vm = viewModel()
            advanceUntilIdle()
            assertThat(vm.ui.value.testStatus).isEqualTo(TestStatus.NotTested)
            assertThat(vm.ui.value.enabled).isFalse()
            assertThat(vm.ui.value.credentialDraft).isEqualTo(ApiKeyDraft.None)
        }
    }

    @Test
    fun `saved verified combination shows Verified`() = runTest {
        withMain {
            val fp = fingerprinter.fingerprint("sk-1")
            val saved = SavedAiRanking(
                AiRankingConfig(
                    enabled = true,
                    baseUrl = "https://api.example.com/v1",
                    modelId = "m",
                    hasApiKey = true,
                    verifiedFingerprint = fp,
                ),
                "sk-1",
            )
            val vm = viewModel(FakeProvider(saved))
            advanceUntilIdle()
            assertThat(vm.ui.value.testStatus).isInstanceOf(TestStatus.Verified::class.java)
            assertThat(vm.ui.value.enabled).isTrue()
            assertThat(vm.ui.value.credentialDraft).isEqualTo(ApiKeyDraft.Saved)
        }
    }

    @Test
    fun `field edit resets a displayed result`() = runTest {
        withMain {
            val vm = viewModel()
            advanceUntilIdle()
            vm.onBaseUrlChange("https://a.example/v1")
            vm.onModelIdChange("m")
            vm.testConnection()
            advanceUntilIdle()
            assertThat(vm.ui.value.testStatus).isInstanceOf(TestStatus.Verified::class.java)
            vm.onModelIdChange("m2")
            assertThat(vm.ui.value.testStatus).isEqualTo(TestStatus.Idle)
            assertThat(vm.ui.value.isTesting).isFalse()
        }
    }

    @Test
    fun `stale test completion is discarded after an edit`() = runTest {
        withMain {
            val vm = viewModel()
            advanceUntilIdle()
            vm.onBaseUrlChange("https://a.example/v1")
            vm.onModelIdChange("m")
            vm.testConnection()
            // Edit before the launched test coroutine has run.
            vm.onBaseUrlChange("https://b.example/v1")
            advanceUntilIdle()
            assertThat(vm.ui.value.testStatus).isEqualTo(TestStatus.Idle)
            assertThat(vm.ui.value.isTesting).isFalse()
        }
    }

    @Test
    fun `test failure surfaces its message`() = runTest {
        withMain {
            val tester = FakeTester()
            val failure = UiText.of(R.string.ai_error_http_code, 500)
            tester.handler = { _, _, _ -> AiRankingTestOutcome.Failed(failure) }
            val vm = viewModel(tester = tester)
            advanceUntilIdle()
            vm.onBaseUrlChange("https://a.example/v1")
            vm.onModelIdChange("m")
            vm.testConnection()
            advanceUntilIdle()
            assertThat(vm.ui.value.testStatus).isEqualTo(TestStatus.Failed(failure))
        }
    }

    @Test
    fun `save without test persists a not-tested configuration`() = runTest {
        withMain {
            val provider = FakeProvider()
            val vm = viewModel(provider)
            advanceUntilIdle()
            vm.onEnabledChange(true)
            vm.onBaseUrlChange("https://a.example/v1")
            vm.onModelIdChange("m")
            vm.save()
            advanceUntilIdle()
            val (config, _) = provider.lastSave!!
            assertThat(config.enabled).isTrue()
            assertThat(config.verifiedFingerprint).isNull()
            assertThat(vm.ui.value.testStatus).isEqualTo(TestStatus.NotTested)
        }
    }

    @Test
    fun `save carries verification only when the tested draft is unchanged`() = runTest {
        withMain {
            val provider = FakeProvider()
            val vm = viewModel(provider)
            advanceUntilIdle()
            vm.onBaseUrlChange("https://a.example/v1")
            vm.onModelIdChange("m")
            vm.onApiKeyTyped("sk-9")
            vm.testConnection()
            advanceUntilIdle()
            assertThat(vm.ui.value.testStatus).isInstanceOf(TestStatus.Verified::class.java)
            vm.save()
            advanceUntilIdle()
            val (config, update) = provider.lastSave!!
            assertThat(config.verifiedFingerprint).isEqualTo(fingerprinter.fingerprint("sk-9"))
            assertThat(update).isEqualTo(CredentialUpdate.Set("sk-9"))
            assertThat(vm.ui.value.testStatus).isInstanceOf(TestStatus.Verified::class.java)
        }
    }

    @Test
    fun `edited-then-reverted draft does not carry verification`() = runTest {
        withMain {
            val provider = FakeProvider()
            val vm = viewModel(provider)
            advanceUntilIdle()
            vm.onBaseUrlChange("https://a.example/v1")
            vm.onModelIdChange("m")
            vm.onApiKeyTyped("sk-9")
            vm.testConnection()
            advanceUntilIdle()
            vm.onModelIdChange("other")
            vm.onModelIdChange("m") // reverts, but the completion was already invalidated
            vm.save()
            advanceUntilIdle()
            assertThat(provider.lastSave!!.first.verifiedFingerprint).isNull()
        }
    }

    @Test
    fun `removing the key clears the stored credential`() = runTest {
        withMain {
            val fp = fingerprinter.fingerprint("sk-1")
            val provider = FakeProvider(
                SavedAiRanking(
                    AiRankingConfig(
                        baseUrl = "https://a.example/v1",
                        modelId = "m",
                        hasApiKey = true,
                        verifiedFingerprint = fp,
                    ),
                    "sk-1",
                ),
            )
            val vm = viewModel(provider)
            advanceUntilIdle()
            vm.removeApiKey()
            vm.save()
            advanceUntilIdle()
            assertThat(provider.lastSave!!.second).isEqualTo(CredentialUpdate.Clear)
            assertThat(provider.lastSave!!.first.hasApiKey).isFalse()
            assertThat(provider.state.value.config.hasApiKey).isFalse()
            assertThat(provider.state.value.credential).isNull()
        }
    }

    @Test
    fun `untouched saved key is kept on save`() = runTest {
        withMain {
            val provider = FakeProvider(
                SavedAiRanking(
                    AiRankingConfig(
                        baseUrl = "https://a.example/v1",
                        modelId = "m",
                        hasApiKey = true,
                    ),
                    "sk-1",
                ),
            )
            val vm = viewModel(provider)
            advanceUntilIdle()
            vm.onBaseUrlChange("https://b.example/v1")
            vm.save()
            advanceUntilIdle()
            assertThat(provider.lastSave!!.second).isEqualTo(CredentialUpdate.Keep)
            assertThat(provider.state.value.config.hasApiKey).isTrue()
            assertThat(provider.state.value.credential).isEqualTo("sk-1")
        }
    }

    @Test
    fun `replace then type then save stores the new credential`() = runTest {
        withMain {
            val provider = FakeProvider(
                SavedAiRanking(
                    AiRankingConfig(baseUrl = "https://a.example/v1", modelId = "m", hasApiKey = true),
                    "old-key",
                ),
            )
            val vm = viewModel(provider)
            advanceUntilIdle()
            vm.replaceApiKey()
            vm.onApiKeyTyped("new-key")
            vm.save()
            advanceUntilIdle()
            assertThat(provider.lastSave!!.second).isEqualTo(CredentialUpdate.Set("new-key"))
            assertThat(provider.state.value.credential).isEqualTo("new-key")
        }
    }

    @Test
    fun `enable toggle does not reset verification`() = runTest {
        withMain {
            val fp = fingerprinter.fingerprint("sk-1")
            val provider = FakeProvider(
                SavedAiRanking(
                    AiRankingConfig(
                        enabled = false,
                        baseUrl = "https://a.example/v1",
                        modelId = "m",
                        hasApiKey = true,
                        verifiedFingerprint = fp,
                    ),
                    "sk-1",
                ),
            )
            val vm = viewModel(provider)
            advanceUntilIdle()
            assertThat(vm.ui.value.testStatus).isInstanceOf(TestStatus.Verified::class.java)
            vm.onEnabledChange(true)
            assertThat(vm.ui.value.testStatus).isInstanceOf(TestStatus.Verified::class.java)
        }
    }

    @Test
    fun `save while a test is in flight is ignored`() = runTest {
        withMain {
            val provider = FakeProvider()
            val tester = FakeTester()
            val gate = CompletableDeferred<Unit>()
            tester.handler = { _, _, _ ->
                gate.await()
                AiRankingTestOutcome.Verified(listOf("c1", "c2", "c3"))
            }
            val vm = viewModel(provider = provider, tester = tester)
            advanceUntilIdle()
            vm.onBaseUrlChange("https://a.example/v1")
            vm.onModelIdChange("m")
            vm.testConnection()
            advanceUntilIdle() // run until the test suspends on the gate
            assertThat(vm.ui.value.isTesting).isTrue()
            vm.save()
            assertThat(provider.lastSave).isNull()
            gate.complete(Unit)
            advanceUntilIdle()
            assertThat(provider.lastSave).isNull()
            assertThat(vm.ui.value.isTesting).isFalse()
        }
    }
}
