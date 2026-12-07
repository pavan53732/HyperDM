package com.hyperdm.core.preferences

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AiRankingPreferencesTest {

    @Test
    fun `defaults match the project plan`() {
        val config = AiRankingConfig()
        assertThat(config.enabled).isFalse()
        assertThat(config.baseUrl).isEmpty()
        assertThat(config.modelId).isEmpty()
        assertThat(config.hasApiKey).isFalse()
        assertThat(config.verifiedFingerprint).isNull()
    }

    @Test
    fun `credential update variants are distinguishable`() {
        assertThat(CredentialUpdate.Keep).isNotEqualTo(CredentialUpdate.Clear)
        assertThat(CredentialUpdate.Set("k")).isNotEqualTo(CredentialUpdate.Set("other"))
        assertThat(CredentialUpdate.Set("k")).isEqualTo(CredentialUpdate.Set("k"))
    }
}
