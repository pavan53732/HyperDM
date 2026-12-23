package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class FailureClassifierTest {

    @Test
    fun `rate limit and server errors are transient`() {
        assertThat(FailureClassifier.classify(429)).isEqualTo(FailureClass.TRANSIENT)
        for (code in listOf(500, 502, 503, 504, 599)) {
            assertThat(FailureClassifier.classify(code)).isEqualTo(FailureClass.TRANSIENT)
        }
    }

    @Test
    fun `auth and expired-source responses require action`() {
        assertThat(FailureClassifier.classify(401)).isEqualTo(FailureClass.ACTION_REQUIRED)
        assertThat(FailureClassifier.classify(403)).isEqualTo(FailureClass.ACTION_REQUIRED)
        assertThat(FailureClassifier.classify(410)).isEqualTo(FailureClass.ACTION_REQUIRED)
    }

    @Test
    fun `other client errors are permanent`() {
        for (code in listOf(400, 404, 405, 413, 415, 451)) {
            assertThat(FailureClassifier.classify(code)).isEqualTo(FailureClass.PERMANENT)
        }
    }

    @Test
    fun `transport errors are transient`() {
        assertThat(FailureClassifier.classify(SocketTimeoutException())).isEqualTo(FailureClass.TRANSIENT)
        assertThat(FailureClassifier.classify(ConnectException())).isEqualTo(FailureClass.TRANSIENT)
        assertThat(FailureClassifier.classify(UnknownHostException())).isEqualTo(FailureClass.TRANSIENT)
        assertThat(FailureClassifier.classify(SSLException("tls"))).isEqualTo(FailureClass.TRANSIENT)
        assertThat(FailureClassifier.classify(IOException("reset"))).isEqualTo(FailureClass.TRANSIENT)
    }

    @Test
    fun `disk full io errors are permanent`() {
        assertThat(FailureClassifier.classify(IOException("ENOSPC: no space left on device"))).isEqualTo(FailureClass.PERMANENT)
        assertThat(FailureClassifier.classify(IOException("no space left on device"))).isEqualTo(FailureClass.PERMANENT)
        assertThat(FailureClassifier.classify(IOException("insufficient storage"))).isEqualTo(FailureClass.PERMANENT)
        assertThat(FailureClassifier.classify(IOException("disk full"))).isEqualTo(FailureClass.PERMANENT)
    }

    @Test
    fun `disk full detection is case insensitive`() {
        assertThat(FailureClassifier.classify(IOException("enospc"))).isEqualTo(FailureClass.PERMANENT)
        assertThat(FailureClassifier.classify(IOException("ENOSPC"))).isEqualTo(FailureClass.PERMANENT)
        assertThat(FailureClassifier.classify(IOException("No Space Left On Device"))).isEqualTo(FailureClass.PERMANENT)
        assertThat(FailureClassifier.classify(IOException("Insufficient Storage"))).isEqualTo(FailureClass.PERMANENT)
    }

    @Test
    fun `generic io errors remain transient`() {
        assertThat(FailureClassifier.classify(IOException("reset"))).isEqualTo(FailureClass.TRANSIENT)
        assertThat(FailureClassifier.classify(IOException("connection lost"))).isEqualTo(FailureClass.TRANSIENT)
        assertThat(FailureClassifier.classify(SocketTimeoutException())).isEqualTo(FailureClass.TRANSIENT)
    }

    @Test
    fun `unexpected errors are permanent`() {
        assertThat(FailureClassifier.classify(IllegalStateException())).isEqualTo(FailureClass.PERMANENT)
    }

    @Test
    fun `retry-after parses delta seconds only`() {
        assertThat(FailureClassifier.retryAfterSeconds(mapOf("Retry-After" to "7"))).isEqualTo(7L)
        assertThat(FailureClassifier.retryAfterSeconds(mapOf("retry-after" to "0"))).isEqualTo(0L)
        assertThat(FailureClassifier.retryAfterSeconds(mapOf("Retry-After" to "Sat, 01 Jan 2022 00:00:00 GMT"))).isNull()
        assertThat(FailureClassifier.retryAfterSeconds(mapOf("Retry-After" to "soon"))).isNull()
        assertThat(FailureClassifier.retryAfterSeconds(emptyMap())).isNull()
    }
}
