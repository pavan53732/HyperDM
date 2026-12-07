package com.hyperdm.media.output

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaOutputValidatorTest {

    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun mp4Header(): ByteArray =
        bytesOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D)

    @Test
    fun `valid mp4 output with exact size validates`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(
                fileSize = 1_000L,
                headerBytes = mp4Header(),
                expectedSizeBytes = 1_000L,
                expectedDurationMs = 90_000L,
            ),
        )
        assertTrue(result is OutputValidationResult.Valid)
        val valid = result as OutputValidationResult.Valid
        assertEquals(ContainerKind.MP4, valid.container)
        assertEquals(true, valid.sizeMatch)
        assertEquals(90_000L, valid.durationExpectedMs)
        // Duration parity is a device-side demuxer check, never claimed here.
        assertEquals(false, valid.durationVerified)
        assertTrue(valid.notes.any { it.contains("on-device demuxer") })
    }

    @Test
    fun `exact size mismatch fails validation`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(
                fileSize = 999L,
                headerBytes = mp4Header(),
                expectedSizeBytes = 1_000L,
            ),
        )
        assertTrue(result is OutputValidationResult.Invalid)
        assertTrue((result as OutputValidationResult.Invalid).reason.contains("size mismatch"))
    }

    @Test
    fun `estimate mismatch is flagged but stays valid`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(
                fileSize = 840L,
                headerBytes = mp4Header(),
                expectedSizeBytes = 1_000L,
                expectedSizeIsEstimate = true,
            ),
        )
        assertTrue(result is OutputValidationResult.Valid)
        val valid = result as OutputValidationResult.Valid
        assertEquals(false, valid.sizeMatch)
        assertTrue(valid.notes.any { it.contains("estimate") })
    }

    @Test
    fun `empty file is invalid`() {
        val result = MediaOutputValidator.validate(OutputValidationInput(fileSize = 0L))
        assertTrue(result is OutputValidationResult.Invalid)
    }

    @Test
    fun `missing header reports container check as not verifiable`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(fileSize = 1_000L, headerBytes = null),
        )
        assertTrue(result is OutputValidationResult.NotVerifiable)
        assertEquals(
            setOf(ValidationCheck.CONTAINER),
            (result as OutputValidationResult.NotVerifiable).missing,
        )
    }

    @Test
    fun `empty header array reports container check as not verifiable`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(fileSize = 1_000L, headerBytes = ByteArray(0)),
        )
        assertEquals(
            setOf(ValidationCheck.CONTAINER),
            (result as OutputValidationResult.NotVerifiable).missing,
        )
    }

    @Test
    fun `unrecognized header is not verifiable rather than guessed`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(fileSize = 1_000L, headerBytes = "<html><body>".toByteArray()),
        )
        assertTrue(result is OutputValidationResult.NotVerifiable)
        assertEquals(setOf(ValidationCheck.CONTAINER), (result as OutputValidationResult.NotVerifiable).missing)
    }

    @Test
    fun `non-positive declared duration is invalid`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(
                fileSize = 1_000L,
                headerBytes = mp4Header(),
                expectedDurationMs = 0L,
            ),
        )
        assertTrue(result is OutputValidationResult.Invalid)
        assertTrue((result as OutputValidationResult.Invalid).reason.contains("not positive"))
    }

    @Test
    fun `unknown expected size leaves size unverified with a note`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(fileSize = 1_000L, headerBytes = mp4Header()),
        )
        assertTrue(result is OutputValidationResult.Valid)
        val valid = result as OutputValidationResult.Valid
        assertNull(valid.sizeMatch)
        assertTrue(valid.notes.any { it.contains("expected size unknown") })
    }

    @Test
    fun `short header adds a device-side deep verification note`() {
        val result = MediaOutputValidator.validate(
            OutputValidationInput(fileSize = 1_000L, headerBytes = mp4Header()),
        )
        assertTrue(result is OutputValidationResult.Valid)
        assertTrue((result as OutputValidationResult.Valid).notes.any { it.contains("device-side") })
    }
}
