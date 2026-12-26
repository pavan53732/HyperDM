package com.hyperdm.app.features.scheduler

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class CompletionContentSafetyTest {
    @Test
    fun `exact copy requires the published byte count`() {
        val destination = ByteArrayOutputStream()
        val copied = copyPublishedBytes(ByteArrayInputStream(byteArrayOf(1, 2, 3)), destination, 3)
        assertThat(copied).isEqualTo(3)
        assertThat(destination.toByteArray()).isEqualTo(byteArrayOf(1, 2, 3))
        assertThrows(IOException::class.java) { copyPublishedBytes("abcd", expectedBytes = 5) }
        assertThrows(IOException::class.java) { copyPublishedBytes("abcdef", expectedBytes = 5) }
    }

    @Test
    fun `failed source read retains source and never succeeds with a short copy`() {
        val stream = object : InputStream() {
            override fun read(): Int = throw IOException("source unavailable")
        }
        assertThrows(IOException::class.java) {
            copyPublishedBytes(stream, ByteArrayOutputStream(), expectedBytes = 3)
        }
    }

    @Test
    fun `deletion is selected only after classifying the original provider`() {
        assertThat(sourceDeletion(scheme = "content", authority = "media", document = false))
            .isEqualTo(SourceDeletion.MediaStore)
        assertThat(sourceDeletion(scheme = "content", authority = "com.android.externalstorage.documents", document = true))
            .isEqualTo(SourceDeletion.Document)
        assertThat(sourceDeletion(scheme = "content", authority = "other.provider", document = false))
            .isEqualTo(SourceDeletion.Unsupported)
    }

    @Test
    fun `non MediaStore deletion is limited to the own provider or canonical private roots`() {
        val root = java.io.File("app-files").canonicalPath
        assertThat(sourceDeletion(scheme = "file", file = "$root/download.mp4", privateRoots = listOf(root)))
            .isEqualTo(SourceDeletion.AppPrivate)
        assertThat(sourceDeletion(scheme = "file", file = "$root/../other.mp4", privateRoots = listOf(root)))
            .isEqualTo(SourceDeletion.Unsupported)
        assertThat(sourceDeletion(scheme = "content", authority = "other.fileprovider", ownFileProvider = "app.fileprovider"))
            .isEqualTo(SourceDeletion.Unsupported)
        assertThat(sourceDeletion(scheme = "content", authority = "app.fileprovider", ownFileProvider = "app.fileprovider"))
            .isEqualTo(SourceDeletion.AppFileProvider)
    }
}

private fun copyPublishedBytes(content: String, expectedBytes: Long) = copyPublishedBytes(
    ByteArrayInputStream(content.toByteArray()), ByteArrayOutputStream(), expectedBytes,
)
