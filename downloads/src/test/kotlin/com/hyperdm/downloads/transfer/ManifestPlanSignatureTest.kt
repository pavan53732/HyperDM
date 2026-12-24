package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ManifestPlanSignatureTest {
    private val init = ManifestPlanIdentity("init", "https://media.example/init.mp4", "all", "aes:key:iv-1")
    private val media = ManifestPlanIdentity("media", "https://media.example/part.m4s", "100-199", "aes:key:iv-2")

    @Test
    fun `ordering is stable but key or IV changes invalidate a completed part`() {
        val first = manifestPlanSignature(listOf(media, init))
        assertThat(manifestPlanSignature(listOf(init, media))).isEqualTo(first)
        assertThat(manifestPlanSignature(listOf(init.copy(encryption = "aes:key:iv-new"), media))).isNotEqualTo(first)
        assertThat(manifestPlanSignature(listOf(init.copy(encryption = "aes:new-key:iv-1"), media))).isNotEqualTo(first)
    }

    @Test
    fun `empty and plaintext plans are distinct`() {
        assertThat(manifestPlanSignature(listOf(init.copy(encryption = null)))).isNotEqualTo(
            manifestPlanSignature(emptyList()),
        )
    }
}
