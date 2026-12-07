package com.hyperdm.storage.preferences

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class HmacCredentialFingerprinterTest {

    private val marker = ByteArray(32) { it.toByte() }
    private val fingerprinter = HmacCredentialFingerprinter { marker }

    @Test
    fun `fingerprint is deterministic for the same credential`() = runTest {
        val first = fingerprinter.fingerprint("sk-test-123")
        val second = fingerprinter.fingerprint("sk-test-123")
        assertThat(first).isEqualTo(second)
        assertThat(first).hasLength(64)
    }

    @Test
    fun `different credentials produce different fingerprints`() = runTest {
        assertThat(fingerprinter.fingerprint("secret-a"))
            .isNotEqualTo(fingerprinter.fingerprint("secret-b"))
    }

    @Test
    fun `blank credential has a stable fingerprint`() = runTest {
        assertThat(fingerprinter.fingerprint("")).isEqualTo(fingerprinter.fingerprint(""))
    }

    @Test
    fun `fingerprint differs across marker keys`() = runTest {
        val other = HmacCredentialFingerprinter { ByteArray(32) { (it + 1).toByte() } }
        assertThat(fingerprinter.fingerprint("same")).isNotEqualTo(other.fingerprint("same"))
    }
}
