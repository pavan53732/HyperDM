package com.hyperdm.core.sdk

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SdkResultCodeTest {

    @Test
    fun `taxonomy has exactly 28 unique stable codes`() {
        assertThat(SdkResultCode.entries).hasSize(28)
        assertThat(SdkResultCode.entries.map { it.code }).containsNoDuplicates()
        assertThat(SdkResultCode.entries.map { it.name }).containsNoDuplicates()
    }

    @Test
    fun `exact code numbers stay stable for wire mapping`() {
        val expected = mapOf(
            "OK" to 0,
            "ACCEPTED" to 1,
            "CANCELLED" to 2,
            "INVALID_REQUEST" to 100,
            "INVALID_URL" to 101,
            "UNSUPPORTED_SCHEME" to 102,
            "YOUTUBE_NOT_SUPPORTED" to 103,
            "DRM_PROTECTED" to 104,
            "ENCRYPTED_STREAM_NOT_SUPPORTED" to 105,
            "UNSUPPORTED_CONTENT" to 106,
            "INVALID_DESTINATION" to 107,
            "PERMISSION_DENIED" to 108,
            "CALLER_NOT_AUTHORIZED" to 109,
            "NOT_FOUND" to 200,
            "DUPLICATE_REQUEST" to 201,
            "ALREADY_STARTED" to 202,
            "INVALID_STATE" to 203,
            "BUSY" to 204,
            "NOT_COMPLETED" to 205,
            "NETWORK_ERROR" to 300,
            "TIMEOUT" to 301,
            "STORAGE_UNAVAILABLE" to 302,
            "INSUFFICIENT_STORAGE" to 303,
            "IO_ERROR" to 304,
            "HTTP_ERROR" to 305,
            "AUTH_REQUIRED" to 306,
            "RATE_LIMITED" to 307,
            "INTERNAL_ERROR" to 399,
        )
        assertThat(SdkResultCode.entries.associate { it.name to it.code })
            .containsExactlyEntriesIn(expected)
    }

    @Test
    fun `categories match their numeric bands`() {
        SdkResultCode.entries.forEach { code ->
            val expectedCategory = when (code.code) {
                0, 1 -> SdkResultCategory.SUCCESS
                2 -> SdkResultCategory.CANCELLED
                in 100..199 -> SdkResultCategory.REQUEST_REJECTED
                in 200..299 -> SdkResultCategory.STATE_CONFLICT
                in 300..399 -> SdkResultCategory.RUNTIME_FAILURE
                else -> error("Unexpected code band for ${code.name}")
            }
            assertThat(code.category).isEqualTo(expectedCategory)
        }
    }

    @Test
    fun `success is only OK and ACCEPTED`() {
        assertThat(SdkResultCode.entries.filter { it.isSuccess })
            .containsExactly(SdkResultCode.OK, SdkResultCode.ACCEPTED)
        SdkResultCode.entries.forEach { code ->
            assertThat(code.isFailure).isEqualTo(!code.isSuccess)
        }
        assertThat(SdkResultCode.CANCELLED.isSuccess).isFalse()
        assertThat(SdkResultCode.CANCELLED.isFailure).isTrue()
    }

    @Test
    fun `retryable set is explicit and conservative`() {
        assertThat(SdkResultCode.entries.filter { it.isRetryable }).containsExactly(
            SdkResultCode.NETWORK_ERROR,
            SdkResultCode.TIMEOUT,
            SdkResultCode.BUSY,
            SdkResultCode.RATE_LIMITED,
        )
        assertThat(SdkResultCode.HTTP_ERROR.isRetryable).isFalse()
        assertThat(SdkResultCode.INSUFFICIENT_STORAGE.isRetryable).isFalse()
        assertThat(SdkResultCode.PERMISSION_DENIED.isRetryable).isFalse()
    }

    @Test
    fun `fromCode round-trips every code and returns null for unknown codes`() {
        SdkResultCode.entries.forEach { code ->
            assertThat(SdkResultCode.fromCode(code.code)).isEqualTo(code)
        }
        assertThat(SdkResultCode.fromCode(-1)).isNull()
        assertThat(SdkResultCode.fromCode(999)).isNull()
        assertThat(SdkResultCode.fromCode(3)).isNull()
    }
}
