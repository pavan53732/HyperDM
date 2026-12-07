package com.hyperdm.storage.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ByteStreamCopyTest {

    @Test
    fun `copies bytes exactly and returns the count`() {
        val source = ByteArray(200_000) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        val copied = ByteStreamCopy.copy(ByteArrayInputStream(source), output)
        assertThat(copied).isEqualTo(source.size.toLong())
        assertThat(output.toByteArray()).isEqualTo(source)
    }

    @Test
    fun `empty input copies zero bytes`() {
        val output = ByteArrayOutputStream()
        val copied = ByteStreamCopy.copy(ByteArrayInputStream(ByteArray(0)), output)
        assertThat(copied).isEqualTo(0L)
        assertThat(output.size()).isEqualTo(0)
    }

    @Test
    fun `small buffer sizes still copy everything`() {
        val source = "hello world, byte-identical copy".toByteArray()
        val output = ByteArrayOutputStream()
        assertThat(ByteStreamCopy.copy(ByteArrayInputStream(source), output, bufferSize = 1))
            .isEqualTo(source.size.toLong())
        assertThat(output.toByteArray()).isEqualTo(source)
    }

    @Test
    fun `checkpoint hook runs during the copy`() {
        var checkpoints = 0
        val output = ByteArrayOutputStream()
        ByteStreamCopy.copy(ByteArrayInputStream(ByteArray(100)), output, onCheckpoint = { checkpoints++ })
        assertThat(checkpoints).isGreaterThan(0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `non-positive buffer size is rejected`() {
        ByteStreamCopy.copy(ByteArrayInputStream(ByteArray(1)), ByteArrayOutputStream(), bufferSize = 0)
    }
}
