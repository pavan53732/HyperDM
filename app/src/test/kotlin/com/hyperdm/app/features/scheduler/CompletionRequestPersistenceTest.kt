package com.hyperdm.app.features.scheduler

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CompletionRequestPersistenceTest {
    @Test
    fun `pending request and returned rename or move URI survive codec reconstruction`() {
        val request = PendingCompletionRequest(
            "stable-id", CompletionAutomationOptions("safe.mp4", "content://destination", true),
            CompletionProgress(CompletionProgress.Stage.Renamed, "content://source/new-id"),
        )
        val restored = CompletionRequestCodec.decode(CompletionRequestCodec.encode(request))
        assertThat(restored).isEqualTo(request)
    }

    @Test
    fun `malformed state cannot be mistaken for completed automation`() {
        assertThat(CompletionRequestCodec.decode("missing-fields|file")).isNull()
        assertThat(CompletionRequestCodec.decode("id|name|dest|not-boolean|Waiting|")).isNull()
        assertThat(CompletionRequestCodec.decode("id|name|dest|true|Moved|")).isNull()
    }
}
