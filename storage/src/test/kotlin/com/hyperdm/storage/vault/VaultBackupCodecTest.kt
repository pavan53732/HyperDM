package com.hyperdm.storage.vault

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultSnapshot
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Tests for [VaultBackupCodec] (catalog 2.13.4 encrypted vault export/import).
 *
 * Covers round-trip fidelity, deterministic/randomized export, password policy, typed failures
 * for wrong password / tampering / truncation / garbage, envelope and payload format rules,
 * validation and size limits, secret leakage checks, and `toString()` redaction.
 */
class VaultBackupCodecTest {

    private val defaultPassword = "Correct-Horse-Battery-9"

    // --- Round-trip -------------------------------------------------------------------------

    @Test
    fun roundTrip_emptySnapshot() {
        val codec = newCodec()
        val snapshot = VaultSnapshot()
        val bytes = exportOk(codec, snapshot, defaultPassword)
        val backup = importOk(codec, bytes, defaultPassword)
        assertThat(backup.snapshot).isEqualTo(snapshot)
        assertThat(backup.snapshot.entries).isEmpty()
        assertThat(backup.snapshot.folders).isEmpty()
        assertThat(backup.exportedAtEpochMillis).isEqualTo(FIXED_NOW)
        assertThat(backup.version).isEqualTo(VaultBackupCodec.FORMAT_VERSION)
    }

    @Test
    fun roundTrip_singleEntryPreservesAllFields() {
        val codec = newCodec()
        val folder = VaultFolder("f1", "Work", createdAtEpochMillis = 100L, updatedAtEpochMillis = 200L)
        val entry = VaultEntry(
            id = "e1",
            site = "https://example.com/login",
            title = "Example Login",
            username = "alice@example.com",
            password = "s3cr3t-\"quoted\"-\\slash",
            notes = "memorable note",
            folderId = "f1",
            createdAtEpochMillis = 11L,
            updatedAtEpochMillis = 22L,
            lastUsedAtEpochMillis = 33L,
        )
        val snapshot = VaultSnapshot(entries = listOf(entry), folders = listOf(folder))
        val backup = importOk(codec, exportOk(codec, snapshot, defaultPassword), defaultPassword)
        assertThat(backup.snapshot).isEqualTo(snapshot)
        assertThat(backup.snapshot.entries.single()).isEqualTo(entry)
        assertThat(backup.snapshot.folders.single()).isEqualTo(folder)
        assertThat(backup.snapshot.entries.single().password).isEqualTo(entry.password)
        assertThat(backup.snapshot.entries.single().notes).isEqualTo(entry.notes)
    }

    @Test
    fun roundTrip_manyEntriesAndFoldersPreservesExactValuesAndOrder() {
        val codec = newCodec()
        val longNotes = "long-notes-" + "n".repeat(20_000) + "-end"
        val entries = listOf(
            VaultEntry(
                id = "e-3",
                site = "https://\u4F8B\u3048.\u30C6\u30B9\u30C8/path?q=1",
                title = "Zebra \"quoted\" \\ slash",
                username = "\u00FCser\tname",
                password = "p\u00E4\$\$w0rd\r\nline2",
                notes = "$longNotes\u0000\u0001\u001f",
                folderId = "f-2",
                createdAtEpochMillis = 300L,
                updatedAtEpochMillis = 301L,
                lastUsedAtEpochMillis = 302L,
            ),
            VaultEntry(
                id = "e-1",
                site = "accounts.example.com",
                title = "Emoji \uD83D\uDE00\uD83D\uDD10 and lone \uD83D surrogate",
                username = "user\u0001one",
                password = "pw\u0002two",
                notes = "line1\nline2\r\nline3\ttabbed",
                folderId = null,
                createdAtEpochMillis = 400L,
                updatedAtEpochMillis = 401L,
                lastUsedAtEpochMillis = null,
            ),
            VaultEntry(
                id = "e-2",
                site = "example.com",
                title = "",
                username = "",
                password = "",
                notes = "",
                folderId = "f-1",
                createdAtEpochMillis = 0L,
                updatedAtEpochMillis = 0L,
                lastUsedAtEpochMillis = 0L,
            ),
            VaultEntry(
                id = "e-4",
                site = "example.com",
                title = "Second account on same site",
                username = "bob",
                password = "bob-password",
                notes = "multi-account",
                folderId = "f-1",
                createdAtEpochMillis = 500L,
                updatedAtEpochMillis = 501L,
                lastUsedAtEpochMillis = 502L,
            ),
        )
        val folders = listOf(
            VaultFolder("f-2", "Empty folder \u2713", createdAtEpochMillis = 20L, updatedAtEpochMillis = 21L),
            VaultFolder("f-1", "Personal / \"Private\" \u0001", createdAtEpochMillis = 10L, updatedAtEpochMillis = 11L),
            VaultFolder("f-3", "Unused \uD83D\uDCC1", createdAtEpochMillis = 30L, updatedAtEpochMillis = 30L),
        )
        val snapshot = VaultSnapshot(entries = entries, folders = folders)

        val bytes = exportOk(codec, snapshot, defaultPassword)
        val backup = importOk(codec, bytes, defaultPassword)

        assertThat(backup.snapshot).isEqualTo(snapshot)
        assertThat(backup.snapshot.entries.map { it.id }).containsExactly("e-3", "e-1", "e-2", "e-4").inOrder()
        assertThat(backup.snapshot.folders.map { it.id }).containsExactly("f-2", "f-1", "f-3").inOrder()
        assertThat(backup.snapshot.entries[0].notes).isEqualTo(longNotes + "\u0000\u0001\u001f")
        assertThat(backup.snapshot.entries[1].title).isEqualTo("Emoji \uD83D\uDE00\uD83D\uDD10 and lone \uD83D surrogate")
        // Folder without entries and entries with/without folderId survive verbatim.
        assertThat(backup.snapshot.folders[2].name).isEqualTo("Unused \uD83D\uDCC1")
        assertThat(backup.snapshot.entries[1].folderId).isNull()
        assertThat(backup.snapshot.entries[0].folderId).isEqualTo("f-2")
    }

    @Test
    fun duplicateIdsAndDanglingFolderId_arePreservedOnRoundTrip() {
        val codec = newCodec()
        val snapshot = VaultSnapshot(
            entries = listOf(
                VaultEntry("same-id", "one.example", "One", "u1", "p1", folderId = "missing-folder"),
                VaultEntry("same-id", "two.example", "Two", "u2", "p2", folderId = null),
            ),
            folders = listOf(VaultFolder("unused", "No entries")),
        )
        val backup = importOk(codec, exportOk(codec, snapshot, defaultPassword), defaultPassword)
        assertThat(backup.snapshot).isEqualTo(snapshot)
    }

    // --- Randomized / deterministic export --------------------------------------------------

    @Test
    fun duplicateExport_producesDifferentSaltIvAndCiphertext() {
        val codec = newCodec()
        val snapshot = sampleSnapshot()
        val first = exportOk(codec, snapshot, defaultPassword)
        val second = exportOk(codec, snapshot, defaultPassword)

        assertThat(first.toList()).isNotEqualTo(second.toList())
        assertThat(first.copyOfRange(12, 28).toList()).isNotEqualTo(second.copyOfRange(12, 28).toList())
        assertThat(first.copyOfRange(28, 40).toList()).isNotEqualTo(second.copyOfRange(28, 40).toList())
        assertThat(first.copyOfRange(40, first.size).toList())
            .isNotEqualTo(second.copyOfRange(40, second.size).toList())

        val firstBackup = importOk(codec, first, defaultPassword)
        val secondBackup = importOk(codec, second, defaultPassword)
        assertThat(firstBackup.snapshot).isEqualTo(snapshot)
        assertThat(secondBackup.snapshot).isEqualTo(snapshot)
    }

    @Test
    fun deterministicRandomAndClock_produceIdenticalEnvelopes() {
        val snapshot = sampleSnapshot()
        val a = exportOk(newCodec(seed = 99L, now = 1234L), snapshot, defaultPassword)
        val b = exportOk(newCodec(seed = 99L, now = 1234L), snapshot, defaultPassword)
        assertThat(a.toList()).isEqualTo(b.toList())

        val c = exportOk(newCodec(seed = 100L, now = 1234L), snapshot, defaultPassword)
        assertThat(a.toList()).isNotEqualTo(c.toList())

        val d = exportOk(newCodec(seed = 99L, now = 1235L), snapshot, defaultPassword)
        assertThat(a.toList()).isNotEqualTo(d.toList())
    }

    @Test
    fun fixedClockIsReportedOnImport() {
        val codec = newCodec(now = 123_456_789_0123L)
        val backup = importOk(codec, exportOk(codec, sampleSnapshot(), defaultPassword), defaultPassword)
        assertThat(backup.exportedAtEpochMillis).isEqualTo(123_456_789_0123L)
        assertThat(backup.version).isEqualTo(VaultBackupCodec.FORMAT_VERSION)
    }

    @Test
    fun defaultCodec_usesDefaultIterationsAndSystemClock() {
        val codec = VaultBackupCodec()
        val snapshot = sampleSnapshot()
        val before = System.currentTimeMillis()
        val export = codec.export(snapshot, defaultPassword)
        val after = System.currentTimeMillis()
        assertThat(export).isInstanceOf(VaultBackupExportResult.Success::class.java)
        val bytes = (export as VaultBackupExportResult.Success).bytes
        assertThat(readBigEndianInt(bytes, 8)).isEqualTo(VaultBackupCodec.DEFAULT_ITERATIONS)
        val backup = importOk(codec, bytes, defaultPassword)
        assertThat(backup.snapshot).isEqualTo(snapshot)
        assertThat(backup.exportedAtEpochMillis).isAtLeast(before)
        assertThat(backup.exportedAtEpochMillis).isAtMost(after)
    }

    // --- Password policy and wrong password -------------------------------------------------

    @Test
    fun wrongPassword_returnsWrongPasswordOrCorrupt() {
        val codec = newCodec()
        val bytes = exportOk(codec, sampleSnapshot(), defaultPassword)
        assertThat(importError(codec, bytes, "Wrong-Password-123")).isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
        assertThat(importError(codec, bytes, defaultPassword.lowercase()))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
        assertThat(importError(codec, bytes, defaultPassword + " ")).isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
    }

    @Test
    fun wrongPasswordAndTamperedCiphertext_areIndistinguishable() {
        val codec = newCodec()
        val bytes = exportOk(codec, sampleSnapshot(), defaultPassword)
        val tampered = bytes.copyOf()
        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 0x01).toByte()
        val wrongPasswordError = importError(codec, bytes, "Another-Password-1")
        val tamperedError = importError(codec, tampered, defaultPassword)
        assertThat(wrongPasswordError).isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
        assertThat(tamperedError).isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
        assertThat(tamperedError).isEqualTo(wrongPasswordError)
    }

    @Test
    fun passwordIsNotTrimmedOrNormalized() {
        val codec = newCodec()
        val spacedPassword = "  Passphrase With Spaces 99  "
        val bytes = exportOk(codec, sampleSnapshot(), spacedPassword)
        assertThat(importOk(codec, bytes, spacedPassword).snapshot).isEqualTo(sampleSnapshot())
        assertThat(importError(codec, bytes, "Passphrase With Spaces 99"))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
        assertThat(importError(codec, bytes, spacedPassword.trim()))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
    }

    @Test
    fun exportRejectsBlankAndWeakPasswords() {
        val codec = newCodec()
        val snapshot = sampleSnapshot()
        assertThat(exportError(codec, snapshot, "")).isEqualTo(VaultBackupError.PasswordRequired)
        assertThat(exportError(codec, snapshot, "        ")).isEqualTo(VaultBackupError.PasswordRequired)
        assertThat(exportError(codec, snapshot, "\t\n")).isEqualTo(VaultBackupError.PasswordRequired)
        assertThat(exportError(codec, snapshot, "short")).isEqualTo(VaultBackupError.WeakPassword(8))
        assertThat(exportError(codec, snapshot, "1234567")).isEqualTo(VaultBackupError.WeakPassword(8))
        assertThat(codec.export(snapshot, "12345678")).isInstanceOf(VaultBackupExportResult.Success::class.java)
    }

    @Test
    fun importRejectsBlankPassword() {
        val codec = newCodec()
        val bytes = exportOk(codec, sampleSnapshot(), defaultPassword)
        assertThat(importError(codec, bytes, "")).isEqualTo(VaultBackupError.PasswordRequired)
        assertThat(importError(codec, bytes, "   ")).isEqualTo(VaultBackupError.PasswordRequired)
        // A non-blank short password is simply a wrong password; import does not apply the
        // export-side length policy.
        assertThat(importError(codec, bytes, "abc")).isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
    }

    // --- Version, flags, magic, iterations --------------------------------------------------

    @Test
    fun versionByteBump_returnsUnsupportedVersion() {
        val codec = newCodec()
        val bytes = exportOk(codec, sampleSnapshot(), defaultPassword)

        val v2 = bytes.copyOf()
        v2[6] = 2
        assertThat(importError(codec, v2, defaultPassword)).isEqualTo(VaultBackupError.UnsupportedVersion(2L))

        val v255 = bytes.copyOf()
        v255[6] = 0xFF.toByte()
        assertThat(importError(codec, v255, defaultPassword)).isEqualTo(VaultBackupError.UnsupportedVersion(255L))

        val v0 = bytes.copyOf()
        v0[6] = 0
        assertThat(importError(codec, v0, defaultPassword)).isEqualTo(VaultBackupError.UnsupportedVersion(0L))

        // Version is checked before flags.
        val v2Flags0 = bytes.copyOf()
        v2Flags0[6] = 2
        v2Flags0[7] = 0
        assertThat(importError(codec, v2Flags0, defaultPassword))
            .isEqualTo(VaultBackupError.UnsupportedVersion(2L))
    }

    @Test
    fun invalidMagicOrFlags_returnsMalformedEnvelope() {
        val codec = newCodec()
        val bytes = exportOk(codec, sampleSnapshot(), defaultPassword)

        val badMagic = bytes.copyOf()
        badMagic[0] = (badMagic[0].toInt() xor 0x01).toByte()
        assertThat(importError(codec, badMagic, defaultPassword))
            .isEqualTo(VaultBackupError.MalformedEnvelope("invalid_magic"))

        for (badFlags in listOf(0, 2, 0xFF)) {
            val mut = bytes.copyOf()
            mut[7] = badFlags.toByte()
            assertThat(importError(codec, mut, defaultPassword))
                .isEqualTo(VaultBackupError.MalformedEnvelope("unsupported_flags"))
        }

        // Random 80-byte garbage that does not begin with the magic.
        assertThat(importError(codec, ByteArray(80) { 0x5A }, defaultPassword))
            .isEqualTo(VaultBackupError.MalformedEnvelope("invalid_magic"))
    }

    @Test
    fun exportRejectsOutOfRangeIterations() {
        val codec = newCodec()
        val snapshot = sampleSnapshot()
        assertThat(exportError(codec, snapshot, defaultPassword, iterations = 0))
            .isEqualTo(VaultBackupError.InvalidIterations(0L))
        assertThat(exportError(codec, snapshot, defaultPassword, iterations = 9_999))
            .isEqualTo(VaultBackupError.InvalidIterations(9_999L))
        assertThat(exportError(codec, snapshot, defaultPassword, iterations = 2_000_001))
            .isEqualTo(VaultBackupError.InvalidIterations(2_000_001L))
        assertThat(exportError(codec, snapshot, defaultPassword, iterations = -1))
            .isEqualTo(VaultBackupError.InvalidIterations(-1L))
        assertThat(exportError(codec, snapshot, defaultPassword, iterations = Int.MIN_VALUE))
            .isEqualTo(VaultBackupError.InvalidIterations(Int.MIN_VALUE.toLong()))
    }

    @Test
    fun importRejectsOutOfRangeIterationsBeforeKeyDerivation() {
        val codec = newCodec()
        val cases = listOf(
            0L to 0L,
            9_999L to 9_999L,
            2_000_001L to 2_000_001L,
            0x80000000L to 0x80000000L,
            0xFFFFFFFFL to 0xFFFFFFFFL,
        )
        for ((iterationValue, expected) in cases) {
            val envelope = rawEnvelope(iterations = iterationValue)
            assertThat(importError(codec, envelope, defaultPassword))
                .isEqualTo(VaultBackupError.InvalidIterations(expected))
        }
        // A valid iteration count in a header-only envelope proceeds to GCM and fails the tag.
        assertThat(importError(codec, rawEnvelope(iterations = 10_000L), defaultPassword))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
    }

    // --- Tampering, truncation, fuzz --------------------------------------------------------

    @Test
    fun tamperedRegions_eachFailWithTypedError() {
        val codec = newCodec()
        val bytes = exportOk(codec, sampleSnapshot(), defaultPassword)

        val magic = bytes.copyOf()
        magic[5] = (magic[5].toInt() xor 0x01).toByte()
        assertThat(importError(codec, magic, defaultPassword))
            .isEqualTo(VaultBackupError.MalformedEnvelope("invalid_magic"))

        val version = bytes.copyOf()
        version[6] = 3
        assertThat(importError(codec, version, defaultPassword))
            .isEqualTo(VaultBackupError.UnsupportedVersion(3L))

        val flags = bytes.copyOf()
        flags[7] = 3
        assertThat(importError(codec, flags, defaultPassword))
            .isEqualTo(VaultBackupError.MalformedEnvelope("unsupported_flags"))

        val iterationsInRange = bytes.copyOf()
        iterationsInRange[11] = (iterationsInRange[11].toInt() xor 0x01).toByte()
        assertThat(importError(codec, iterationsInRange, defaultPassword))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)

        val iterationsOutOfRange = rawEnvelope(iterations = 9_999L)
        assertThat(importError(codec, iterationsOutOfRange, defaultPassword))
            .isEqualTo(VaultBackupError.InvalidIterations(9_999L))

        val salt = bytes.copyOf()
        salt[12] = (salt[12].toInt() xor 0x01).toByte()
        assertThat(importError(codec, salt, defaultPassword))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)

        val iv = bytes.copyOf()
        iv[28] = (iv[28].toInt() xor 0x01).toByte()
        assertThat(importError(codec, iv, defaultPassword))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)

        val ciphertext = bytes.copyOf()
        ciphertext[VaultBackupCodec.HEADER_SIZE] =
            (ciphertext[VaultBackupCodec.HEADER_SIZE].toInt() xor 0x01).toByte()
        assertThat(importError(codec, ciphertext, defaultPassword))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)

        val tag = bytes.copyOf()
        tag[tag.size - 16] = (tag[tag.size - 16].toInt() xor 0x01).toByte()
        assertThat(importError(codec, tag, defaultPassword))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)

        val lastTagByte = bytes.copyOf()
        lastTagByte[lastTagByte.size - 1] = (lastTagByte[lastTagByte.size - 1].toInt() xor 0x01).toByte()
        assertThat(importError(codec, lastTagByte, defaultPassword))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
    }

    @Test
    fun bitFlipAtEveryEnvelopeByte_failsTypedWithoutCrashing() {
        val codec = newCodec()
        val bytes = exportOk(codec, sampleSnapshot(), defaultPassword)
        for (index in bytes.indices) {
            val tampered = bytes.copyOf()
            tampered[index] = (tampered[index].toInt() xor 0x01).toByte()
            val outcome = codec.import(tampered, defaultPassword)
            if (outcome !is VaultBackupOutcome.Failure) {
                throw AssertionError("Bit flip at byte $index unexpectedly succeeded")
            }
            assertThat(outcome.error).isNotNull()
        }
    }

    @Test
    fun truncatedAtEveryPrefixLength_failsTyped() {
        val codec = newCodec()
        val bytes = exportOk(codec, sampleSnapshot(), defaultPassword)
        for (length in 0 until bytes.size) {
            val outcome = codec.import(bytes.copyOf(length), defaultPassword)
            if (outcome !is VaultBackupOutcome.Failure) {
                throw AssertionError("Truncated prefix of $length bytes unexpectedly succeeded")
            }
            val expected = if (length < VaultBackupCodec.MIN_ENVELOPE_BYTES) {
                VaultBackupError.Truncated
            } else {
                VaultBackupError.WrongPasswordOrCorrupt
            }
            assertThat(outcome.error).isEqualTo(expected)
        }
    }

    @Test
    fun minimumEnvelopeBoundary_isHeaderPlusTag() {
        val codec = newCodec()
        assertThat(VaultBackupCodec.MIN_ENVELOPE_BYTES).isEqualTo(56)
        assertThat(VaultBackupCodec.HEADER_SIZE).isEqualTo(40)
        val exactMinimum = rawEnvelope(iterations = 10_000L, size = VaultBackupCodec.MIN_ENVELOPE_BYTES)
        assertThat(importError(codec, exactMinimum, defaultPassword))
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)
        val oneShort = rawEnvelope(iterations = 10_000L, size = VaultBackupCodec.MIN_ENVELOPE_BYTES - 1)
        assertThat(importError(codec, oneShort, defaultPassword)).isEqualTo(VaultBackupError.Truncated)
    }

    @Test
    fun randomGarbage_neverSucceedsOrThrows() {
        val codec = newCodec()
        val random = java.util.Random(20261227L)
        val lengths = intArrayOf(0, 1, 2, 5, 6, 7, 20, 39, 40, 55, 56, 57, 64, 100, 255, 1024)
        for (length in lengths) {
            val garbage = ByteArray(length).also { random.nextBytes(it) }
            val outcome = codec.import(garbage, defaultPassword)
            if (outcome !is VaultBackupOutcome.Failure) {
                throw AssertionError("Garbage of $length bytes unexpectedly succeeded")
            }
        }
        // Correct magic followed by garbage, long enough to pass the truncation guard.
        val magic = VaultBackupCodec.MAGIC.toByteArray(StandardCharsets.US_ASCII)
        val prefixed = ByteArray(200).also { random.nextBytes(it) }
        System.arraycopy(magic, 0, prefixed, 0, magic.size)
        val outcome = codec.import(prefixed, defaultPassword)
        assertThat(outcome).isInstanceOf(VaultBackupOutcome.Failure::class.java)
    }

    // --- Envelope format compatibility ------------------------------------------------------

    @Test
    fun envelopeMatchesDocumentedLayout() {
        val bytes = exportOk(newCodec(seed = 5L, now = 111L), sampleSnapshot(), defaultPassword)
        assertThat(String(bytes, 0, 6, StandardCharsets.US_ASCII)).isEqualTo(VaultBackupCodec.MAGIC)
        assertThat(bytes[6].toInt() and 0xFF).isEqualTo(VaultBackupCodec.FORMAT_VERSION)
        assertThat(bytes[7].toInt() and 0xFF).isEqualTo(1)
        assertThat(readBigEndianInt(bytes, 8)).isEqualTo(10_000)
        assertThat(bytes.size).isAtLeast(VaultBackupCodec.MIN_ENVELOPE_BYTES)
        assertThat(bytes.copyOfRange(12, 28).any { it.toInt() != 0 }).isTrue()
        assertThat(bytes.copyOfRange(28, 40).any { it.toInt() != 0 }).isTrue()
    }

    @Test
    fun manuallyBuiltEnvelope_roundTripsDocumentedPayloadAndEscapes() {
        val json = "{\"formatVersion\":1,\"exportedAtEpochMillis\":42," +
            "\"folders\":[{\"id\":\"f1\",\"name\":\"Work\\/Ops\",\"createdAtEpochMillis\":3,\"updatedAtEpochMillis\":4}]," +
            "\"entries\":[{\"id\":\"e1\",\"site\":\"example.com\",\"title\":\"A\\u0042C \\uD83D\\uDE00\"," +
            "\"username\":\"user\\u005fname\",\"password\":\"p\\\"a\\\\s\\n\\t\\b\\f\\r\\/s\"," +
            "\"notes\":\"line1\\nline2\\u0001end\",\"folderId\":\"f1\",\"createdAtEpochMillis\":5," +
            "\"updatedAtEpochMillis\":6,\"lastUsedAtEpochMillis\":7}]}"
        val envelope = TestEnvelope.build(json.toByteArray(StandardCharsets.UTF_8), defaultPassword)
        val backup = importOk(newCodec(), envelope, defaultPassword)

        val expected = VaultBackup(
            snapshot = VaultSnapshot(
                entries = listOf(
                    VaultEntry(
                        id = "e1",
                        site = "example.com",
                        title = "ABC \uD83D\uDE00",
                        username = "user_name",
                        password = "p\"a\\s\n\t\b\u000C\r/s",
                        notes = "line1\nline2\u0001end",
                        folderId = "f1",
                        createdAtEpochMillis = 5L,
                        updatedAtEpochMillis = 6L,
                        lastUsedAtEpochMillis = 7L,
                    ),
                ),
                folders = listOf(VaultFolder("f1", "Work/Ops", 3L, 4L)),
            ),
            exportedAtEpochMillis = 42L,
            version = 1,
        )
        assertThat(backup).isEqualTo(expected)
    }

    @Test
    fun looksLikeVaultBackupChecksMagicPrefixOnly() {
        val bytes = exportOk(newCodec(), sampleSnapshot(), defaultPassword)
        assertThat(VaultBackupCodec.looksLikeVaultBackup(bytes)).isTrue()
        assertThat(VaultBackupCodec.looksLikeVaultBackup(VaultBackupCodec.MAGIC.toByteArray(StandardCharsets.US_ASCII)))
            .isTrue()
        assertThat(VaultBackupCodec.looksLikeVaultBackup("HDMVB".toByteArray(StandardCharsets.US_ASCII)))
            .isFalse()
        assertThat(VaultBackupCodec.looksLikeVaultBackup(ByteArray(56))).isFalse()
    }

    // --- Base64 helpers ---------------------------------------------------------------------

    @Test
    fun base64ExportImport_roundTrips() {
        val codec = newCodec()
        val snapshot = sampleSnapshot()
        val result = codec.exportToBase64(snapshot, defaultPassword)
        assertThat(result).isInstanceOf(VaultBackupBase64ExportResult.Success::class.java)
        val text = (result as VaultBackupBase64ExportResult.Success).text
        assertThat(text).matches("^[A-Za-z0-9+/]+={0,2}$")
        assertThat(text).doesNotContain("\n")
        val decoded = Base64.getDecoder().decode(text)
        assertThat(VaultBackupCodec.looksLikeVaultBackup(decoded)).isTrue()
        assertThat((codec.import(decoded, defaultPassword) as VaultBackupOutcome.Success).backup.snapshot)
            .isEqualTo(snapshot)
        val backup = (codec.importFromBase64(text, defaultPassword) as VaultBackupOutcome.Success).backup
        assertThat(backup.snapshot).isEqualTo(snapshot)
        assertThat(backup.exportedAtEpochMillis).isEqualTo(FIXED_NOW)
    }

    @Test
    fun base64InvalidInput_returnsTypedFailure() {
        val codec = newCodec()
        val validText = (codec.exportToBase64(sampleSnapshot(), defaultPassword)
            as VaultBackupBase64ExportResult.Success).text

        assertThat((codec.importFromBase64("!!!not-base64!!!", defaultPassword)
            as VaultBackupOutcome.Failure).error)
            .isEqualTo(VaultBackupError.MalformedEnvelope("invalid_base64"))
        assertThat((codec.importFromBase64("a", defaultPassword)
            as VaultBackupOutcome.Failure).error)
            .isEqualTo(VaultBackupError.MalformedEnvelope("invalid_base64"))
        assertThat((codec.importFromBase64(validText.take(10) + "\n" + validText.drop(10), defaultPassword)
            as VaultBackupOutcome.Failure).error)
            .isEqualTo(VaultBackupError.MalformedEnvelope("invalid_base64"))
        assertThat((codec.importFromBase64("", defaultPassword)
            as VaultBackupOutcome.Failure).error)
            .isEqualTo(VaultBackupError.Truncated)
        assertThat((codec.importFromBase64("not a base64 payload", defaultPassword)
            as VaultBackupOutcome.Failure).error)
            .isEqualTo(VaultBackupError.MalformedEnvelope("invalid_base64"))

        val tampered = Base64.getDecoder().decode(validText).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertThat((codec.importFromBase64(Base64.getEncoder().encodeToString(tampered), defaultPassword)
            as VaultBackupOutcome.Failure).error)
            .isEqualTo(VaultBackupError.WrongPasswordOrCorrupt)

        assertThat((codec.exportToBase64(sampleSnapshot(), "short")
            as VaultBackupBase64ExportResult.Failure).error)
            .isEqualTo(VaultBackupError.WeakPassword(8))
        assertThat((codec.exportToBase64(sampleSnapshot(), "")
            as VaultBackupBase64ExportResult.Failure).error)
            .isEqualTo(VaultBackupError.PasswordRequired)
    }

    // --- Payload strictness, validation and limits -----------------------------------------

    @Test
    fun payloadRootAndVersionValidation() {
        assertMalformedPayload("[]", "root_not_object")
        assertMalformedPayload("\"hello\"", "root_not_object")
        assertMalformedPayload(payloadJson(omitRoot = "entries"), "missing_root_field")
        assertMalformedPayload(payloadJson(extraRootField = "\"extra\":1"), "unknown_root_field")
        assertMalformedPayload(payloadJson(formatVersion = "\"1\""), "format_version_type")
        assertMalformedPayload(payloadJson(exportedAt = "\"42\""), "exported_at_type")
        assertMalformedPayload(payloadJson(folders = "{}"), "folders_type")
        assertMalformedPayload(payloadJson(entries = "{}"), "entries_type")

        assertThat(importCrafted(payloadJson(formatVersion = "2", entries = "[]")))
            .isEqualTo(VaultBackupOutcome.Failure(VaultBackupError.UnsupportedVersion(2L)))
        assertThat(importCrafted(payloadJson(formatVersion = "9999999999", entries = "[]")))
            .isEqualTo(VaultBackupOutcome.Failure(VaultBackupError.UnsupportedVersion(9_999_999_999L)))
    }

    @Test
    fun payloadMalformedJson_rejectedWithFixedReasons() {
        assertMalformedPayload("", "empty_payload")
        assertMalformedPayload("{", "expected_object_key")
        assertMalformedPayload(payloadJson() + " 1", "trailing_data")
        assertMalformedPayload(
            "{\"formatVersion\":1,\"formatVersion\":1,\"exportedAtEpochMillis\":1,\"folders\":[],\"entries\":[]}",
            "duplicate_key",
        )
        assertMalformedPayload(
            payloadJson(entries = "[${entryJson(extraField = "\"id\":\"e2\"")}]"),
            "duplicate_key",
        )
        assertMalformedPayload(payloadJson(exportedAt = "1.5"), "invalid_number")
        assertMalformedPayload(payloadJson(exportedAt = "1e3"), "invalid_number")
        assertMalformedPayload(payloadJson(exportedAt = "01"), "invalid_number")
        assertMalformedPayload(payloadJson(exportedAt = "99999999999999999999999999"), "number_out_of_range")
        assertMalformedPayload(payloadJson(exportedAt = "true"), "unexpected_token")
        assertMalformedPayload(payloadJson(entries = "[\"\\x\"]"), "invalid_escape")
        assertMalformedPayload(payloadJson(entries = "[\"\\u12G4\"]"), "invalid_unicode_escape")
        assertMalformedPayload(payloadJson(entries = "[\"\\u12\"]"), "invalid_unicode_escape")
        assertMalformedPayload(payloadJson(entries = "[\"line\u0001break\"]"), "control_character_in_string")
        assertMalformedPayload(payloadJson(entries = "[{\"id\":\"unterminated"), "unterminated_string")
        assertMalformedPayload("[".repeat(9) + "1" + "]".repeat(9), "nesting_too_deep")
        assertMalformedPayload(payloadJson(entries = "[1,]"), "unexpected_token")
        assertMalformedPayload(payloadJson(entries = "[1 2]"), "expected_comma_or_array_end")
    }

    @Test
    fun payloadEntryValidation_reportsTypedInvalidEntry() {
        assertEntryError(entryJson(omit = "password"), 0, "missing_field")
        assertEntryError(entryJson(extraField = "\"surprise\":1"), 0, "unknown_field")
        assertEntryError(entryJson(password = "123"), 0, "password_type")
        assertEntryError(entryJson(folderId = "5"), 0, "folder_id_type")
        assertEntryError(entryJson(lastUsedAt = "\"yesterday\""), 0, "last_used_at_type")
        assertEntryError(entryJson(notes = "null"), 0, "notes_type")
        assertEntryError(entryJson(createdAt = "\"1\""), 0, "created_at_type")
        assertEntryError(entryJson(updatedAt = "null"), 0, "updated_at_type")
        assertEntryError(entryJson(id = "\"   \""), 0, "blank_id")
        assertEntryError(entryJson(site = "\"\""), 0, "blank_site")
        assertEntryError(entryJson(site = "\" \\t \""), 0, "blank_site")
        assertEntryError(entryJson(username = "null"), 0, "username_type")
        assertEntryError(entryJson(title = "null"), 0, "title_type")
        assertEntryError(entryJson(id = "5"), 0, "id_type")
        assertEntryError("5", 0, "not_object")

        // Second entry fails; index is reported correctly.
        val twoEntries = "[${entryJson()},${entryJson(id = "\"e2\"", site = "\"   \"")}]"
        val outcome = importCrafted(payloadJson(entries = twoEntries))
        assertThat(outcome).isEqualTo(
            VaultBackupOutcome.Failure(VaultBackupError.InvalidEntry(1, "blank_site")),
        )

        // Entry field exceeding the per-field limit.
        val huge = "a".repeat(VaultBackupCodec.MAX_FIELD_CHARS + 1)
        val hugeJson = payloadJson(entries = "[${entryJson(password = "\"$huge\"")}]")
        assertThat(importCrafted(hugeJson)).isEqualTo(
            VaultBackupOutcome.Failure(
                VaultBackupError.PayloadTooLarge(VaultBackupCodec.MAX_FIELD_CHARS, VaultBackupLimit.FIELD_LENGTH),
            ),
        )
    }

    @Test
    fun payloadFolderValidation_reportsTypedInvalidFolder() {
        assertFolderError(folderJson(omit = "name"), 0, "missing_field")
        assertFolderError(folderJson(extraField = "\"surprise\":1"), 0, "unknown_field")
        assertFolderError(folderJson(name = "\"  \""), 0, "blank_name")
        assertFolderError(folderJson(id = "\"\""), 0, "blank_id")
        assertFolderError(folderJson(id = "5"), 0, "id_type")
        assertFolderError(folderJson(name = "null"), 0, "name_type")
        assertFolderError(folderJson(createdAt = "\"1\""), 0, "created_at_type")
        assertFolderError(folderJson(updatedAt = "null"), 0, "updated_at_type")
        assertFolderError("42", 0, "not_object")

        val twoFolders = "[${folderJson()},${folderJson(id = "\"f2\"", name = "\" \"")}]"
        val outcome = importCrafted(payloadJson(folders = twoFolders))
        assertThat(outcome).isEqualTo(
            VaultBackupOutcome.Failure(VaultBackupError.InvalidFolder(1, "blank_name")),
        )
    }

    @Test
    fun invalidUtf8Payload_returnsMalformedPayload() {
        val envelope = TestEnvelope.build(byteArrayOf(0xC3.toByte(), 0x28), defaultPassword)
        assertThat(newCodec().import(envelope, defaultPassword)).isEqualTo(
            VaultBackupOutcome.Failure(VaultBackupError.MalformedPayload("invalid_utf8")),
        )
    }

    @Test
    fun exportRejectsOverlongFieldAndExcessiveCounts() {
        val codec = newCodec()
        val overlong = VaultEntry(
            id = "e1",
            site = "example.com",
            title = "t",
            username = "u",
            password = "a".repeat(VaultBackupCodec.MAX_FIELD_CHARS + 1),
        )
        assertThat(exportError(codec, VaultSnapshot(entries = listOf(overlong)), defaultPassword))
            .isEqualTo(
                VaultBackupError.PayloadTooLarge(VaultBackupCodec.MAX_FIELD_CHARS, VaultBackupLimit.FIELD_LENGTH),
            )

        val folderOverlong = VaultFolder("f1", "b".repeat(VaultBackupCodec.MAX_FIELD_CHARS + 1))
        assertThat(exportError(codec, VaultSnapshot(folders = listOf(folderOverlong)), defaultPassword))
            .isEqualTo(
                VaultBackupError.PayloadTooLarge(VaultBackupCodec.MAX_FIELD_CHARS, VaultBackupLimit.FIELD_LENGTH),
            )

        val baseEntry = VaultEntry("e", "example.com", "t", "u", "p")
        val tooManyEntries = List(VaultBackupCodec.MAX_ENTRIES + 1) { baseEntry }
        assertThat(exportError(codec, VaultSnapshot(entries = tooManyEntries), defaultPassword))
            .isEqualTo(VaultBackupError.PayloadTooLarge(VaultBackupCodec.MAX_ENTRIES, VaultBackupLimit.ENTRY_COUNT))

        val baseFolder = VaultFolder("f", "Folder")
        val tooManyFolders = List(VaultBackupCodec.MAX_FOLDERS + 1) { baseFolder }
        assertThat(exportError(codec, VaultSnapshot(folders = tooManyFolders), defaultPassword))
            .isEqualTo(VaultBackupError.PayloadTooLarge(VaultBackupCodec.MAX_FOLDERS, VaultBackupLimit.FOLDER_COUNT))
    }

    @Test
    fun importRejectsOversizedEnvelope() {
        val codec = newCodec()
        val oversized = ByteArray(VaultBackupCodec.MAX_ENVELOPE_BYTES + 1)
        assertThat(importError(codec, oversized, defaultPassword))
            .isEqualTo(
                VaultBackupError.PayloadTooLarge(VaultBackupCodec.MAX_ENVELOPE_BYTES, VaultBackupLimit.ENVELOPE_BYTES),
            )
    }

    // --- Secret hygiene ---------------------------------------------------------------------

    @Test
    fun envelopeAndBase64ContainNoPlaintextSecrets() {
        val codec = newCodec(seed = 123L)
        val exportPassword = "Export-Passphrase-7781"
        val entry = VaultEntry(
            id = "e1",
            site = "secret-site-1122.example",
            title = "Top Secret Title 9988",
            username = "secret-username-7788",
            password = "VaultEntrySecret-9942-XyZ",
            notes = "private-notes-4455",
            folderId = "f1",
        )
        val folder = VaultFolder("f1", "PrivateFolder-3344")
        val snapshot = VaultSnapshot(entries = listOf(entry), folders = listOf(folder))
        val secrets = listOf(
            exportPassword,
            entry.site,
            entry.title,
            entry.username,
            entry.password,
            entry.notes,
            folder.name,
        )

        val envelope = exportOk(codec, snapshot, exportPassword)
        val envelopeText = String(envelope, StandardCharsets.ISO_8859_1)
        for (secret in secrets) {
            assertThat(envelopeText).doesNotContain(secret)
        }

        val base64Text = (codec.exportToBase64(snapshot, exportPassword)
            as VaultBackupBase64ExportResult.Success).text
        for (secret in secrets) {
            assertThat(base64Text).doesNotContain(secret)
        }
        val decodedText = String(Base64.getDecoder().decode(base64Text), StandardCharsets.ISO_8859_1)
        for (secret in secrets) {
            assertThat(decodedText).doesNotContain(secret)
        }
    }

    @Test
    fun toStringNeverRevealsSecrets() {
        val codec = newCodec()
        val entry = VaultEntry(
            id = "e1",
            site = "site.example",
            title = "Secret Title 5566",
            username = "secret-user-8877",
            password = "VerySecretPassword-9922",
            notes = "secret notes 3344",
        )
        val snapshot = VaultSnapshot(entries = listOf(entry), folders = listOf(VaultFolder("f1", "FolderName-1155")))
        val bytes = exportOk(codec, snapshot, defaultPassword)
        val backup = importOk(codec, bytes, defaultPassword)
        val forbidden = listOf(
            defaultPassword,
            entry.title,
            entry.username,
            entry.password,
            entry.notes,
            "FolderName-1155",
        )

        val redactedStrings = listOf(
            backup.toString(),
            VaultBackupOutcome.Success(backup).toString(),
            VaultBackupOutcome.Failure(VaultBackupError.WrongPasswordOrCorrupt).toString(),
            VaultBackupExportResult.Success(bytes).toString(),
            VaultBackupExportResult.Failure(VaultBackupError.PasswordRequired).toString(),
            VaultBackupBase64ExportResult.Success("QUJD").toString(),
            VaultBackupBase64ExportResult.Failure(VaultBackupError.WeakPassword(8)).toString(),
            VaultBackupError.WeakPassword().toString(),
            VaultBackupError.InvalidEntry(2, "blank_site").toString(),
            VaultBackupError.InvalidFolder(1, "blank_name").toString(),
            VaultBackupError.MalformedPayload("duplicate_key").toString(),
            VaultBackupError.MalformedEnvelope("invalid_magic").toString(),
            VaultBackupError.UnsupportedVersion(2L).toString(),
            VaultBackupError.InvalidIterations(9999L).toString(),
            VaultBackupError.PayloadTooLarge(64, VaultBackupLimit.ENVELOPE_BYTES).toString(),
            codec.toString(),
        )
        for (text in redactedStrings) {
            for (secret in forbidden) {
                assertThat(text).doesNotContain(secret)
            }
        }
        assertThat(backup.toString()).contains("entries=1")
        assertThat(backup.toString()).contains("folders=1")
        assertThat(VaultBackupExportResult.Success(bytes).toString()).isEqualTo("Success(bytes=${bytes.size})")
        assertThat(VaultBackupBase64ExportResult.Success("QUJD").toString()).isEqualTo("Success(textLength=4)")
        assertThat(VaultBackupOutcome.Failure(VaultBackupError.WrongPasswordOrCorrupt).toString())
            .isEqualTo("Failure(WrongPasswordOrCorrupt)")
    }

    // --- Fixtures / helpers -----------------------------------------------------------------

    private fun newCodec(
        seed: Long = 7L,
        now: Long = FIXED_NOW,
        iterations: Int = TEST_ITERATIONS,
    ): VaultBackupCodec = VaultBackupCodec(
        secureRandom = DeterministicRandom(seed),
        clock = { now },
        defaultIterations = iterations,
    )

    private fun sampleSnapshot(): VaultSnapshot = VaultSnapshot(
        entries = listOf(
            VaultEntry(
                id = "e1",
                site = "example.com",
                title = "Example",
                username = "alice",
                password = "alice-password",
                notes = "",
                folderId = "f1",
                createdAtEpochMillis = 10L,
                updatedAtEpochMillis = 20L,
                lastUsedAtEpochMillis = null,
            ),
            VaultEntry(
                id = "e2",
                site = "https://mail.example.com",
                title = "Mail",
                username = "alice@example.com",
                password = "mail-password",
                notes = "line one\nline two",
                folderId = null,
                createdAtEpochMillis = 30L,
                updatedAtEpochMillis = 40L,
                lastUsedAtEpochMillis = 50L,
            ),
        ),
        folders = listOf(
            VaultFolder("f1", "Personal", createdAtEpochMillis = 1L, updatedAtEpochMillis = 2L),
            VaultFolder("f2", "Unused", createdAtEpochMillis = 3L, updatedAtEpochMillis = 4L),
        ),
    )

    private fun exportOk(
        codec: VaultBackupCodec = newCodec(),
        snapshot: VaultSnapshot = sampleSnapshot(),
        password: String = defaultPassword,
        iterations: Int = TEST_ITERATIONS,
    ): ByteArray {
        val result = codec.export(snapshot, password, iterations)
        if (result !is VaultBackupExportResult.Success) {
            throw AssertionError("Expected export success, got failure")
        }
        return result.bytes
    }

    private fun exportError(
        codec: VaultBackupCodec,
        snapshot: VaultSnapshot,
        password: String,
        iterations: Int = TEST_ITERATIONS,
    ): VaultBackupError {
        val result = codec.export(snapshot, password, iterations)
        if (result !is VaultBackupExportResult.Failure) {
            throw AssertionError("Expected export failure")
        }
        return result.error
    }

    private fun importOk(codec: VaultBackupCodec, bytes: ByteArray, password: String): VaultBackup {
        val outcome = codec.import(bytes, password)
        if (outcome !is VaultBackupOutcome.Success) {
            throw AssertionError("Expected import success, got failure: ${(outcome as VaultBackupOutcome.Failure).error}")
        }
        return outcome.backup
    }

    private fun importError(codec: VaultBackupCodec, bytes: ByteArray, password: String): VaultBackupError {
        val outcome = codec.import(bytes, password)
        if (outcome !is VaultBackupOutcome.Failure) {
            throw AssertionError("Expected import failure")
        }
        return outcome.error
    }

    private fun importCrafted(
        json: String,
        codec: VaultBackupCodec = newCodec(),
        password: String = defaultPassword,
    ): VaultBackupOutcome {
        val envelope = TestEnvelope.build(json.toByteArray(StandardCharsets.UTF_8), password)
        return codec.import(envelope, password)
    }

    private fun assertMalformedPayload(json: String, expectedReason: String) {
        val outcome = importCrafted(json)
        assertThat(outcome).isEqualTo(
            VaultBackupOutcome.Failure(VaultBackupError.MalformedPayload(expectedReason)),
        )
    }

    private fun assertEntryError(entry: String, index: Int, reason: String) {
        val outcome = importCrafted(payloadJson(entries = "[$entry]"))
        assertThat(outcome).isEqualTo(
            VaultBackupOutcome.Failure(VaultBackupError.InvalidEntry(index, reason)),
        )
    }

    private fun assertFolderError(folder: String, index: Int, reason: String) {
        val outcome = importCrafted(payloadJson(folders = "[$folder]"))
        assertThat(outcome).isEqualTo(
            VaultBackupOutcome.Failure(VaultBackupError.InvalidFolder(index, reason)),
        )
    }

    private fun payloadJson(
        formatVersion: String = "1",
        exportedAt: String = "42",
        folders: String = "[]",
        entries: String = "[]",
        extraRootField: String? = null,
        omitRoot: String? = null,
    ): String {
        val fields = listOf(
            "formatVersion" to formatVersion,
            "exportedAtEpochMillis" to exportedAt,
            "folders" to folders,
            "entries" to entries,
        )
        val parts = ArrayList<String>()
        for ((key, raw) in fields) {
            if (key != omitRoot) parts.add("\"$key\":$raw")
        }
        if (extraRootField != null) parts.add(extraRootField)
        return "{" + parts.joinToString(",") + "}"
    }

    private fun entryJson(
        id: String = "\"e1\"",
        site: String = "\"example.com\"",
        title: String = "\"Title\"",
        username: String = "\"user\"",
        password: String = "\"pass\"",
        notes: String = "\"\"",
        folderId: String = "null",
        createdAt: String = "1",
        updatedAt: String = "2",
        lastUsedAt: String = "null",
        omit: String? = null,
        extraField: String? = null,
    ): String {
        val fields = listOf(
            "id" to id,
            "site" to site,
            "title" to title,
            "username" to username,
            "password" to password,
            "notes" to notes,
            "folderId" to folderId,
            "createdAtEpochMillis" to createdAt,
            "updatedAtEpochMillis" to updatedAt,
            "lastUsedAtEpochMillis" to lastUsedAt,
        )
        val parts = ArrayList<String>()
        for ((key, raw) in fields) {
            if (key != omit) parts.add("\"$key\":$raw")
        }
        if (extraField != null) parts.add(extraField)
        return "{" + parts.joinToString(",") + "}"
    }

    private fun folderJson(
        id: String = "\"f1\"",
        name: String = "\"Folder\"",
        createdAt: String = "1",
        updatedAt: String = "2",
        omit: String? = null,
        extraField: String? = null,
    ): String {
        val fields = listOf(
            "id" to id,
            "name" to name,
            "createdAtEpochMillis" to createdAt,
            "updatedAtEpochMillis" to updatedAt,
        )
        val parts = ArrayList<String>()
        for ((key, raw) in fields) {
            if (key != omit) parts.add("\"$key\":$raw")
        }
        if (extraField != null) parts.add(extraField)
        return "{" + parts.joinToString(",") + "}"
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    /**
     * Builds a minimally populated envelope header (valid magic/version/flags/iterations, zero
     * salt/IV/ciphertext/tag) of [size] bytes for header-validation tests that must not run
     * PBKDF2.
     */
    private fun rawEnvelope(
        iterations: Long,
        version: Int = 1,
        flags: Int = 1,
        magic: String = VaultBackupCodec.MAGIC,
        size: Int = VaultBackupCodec.MIN_ENVELOPE_BYTES,
    ): ByteArray {
        val out = ByteArray(size)
        val magicBytes = magic.toByteArray(StandardCharsets.US_ASCII)
        for (i in 0 until minOf(6, magicBytes.size, size)) out[i] = magicBytes[i]
        if (size > 6) out[6] = version.toByte()
        if (size > 7) out[7] = flags.toByte()
        if (size > 11) {
            out[8] = ((iterations ushr 24) and 0xFF).toByte()
            out[9] = ((iterations ushr 16) and 0xFF).toByte()
            out[10] = ((iterations ushr 8) and 0xFF).toByte()
            out[11] = (iterations and 0xFF).toByte()
        }
        return out
    }

    /** Deterministic [SecureRandom] for reproducible exports in tests. */
    private class DeterministicRandom(seed: Long) : SecureRandom() {
        private val delegate = java.util.Random(seed)

        override fun nextBytes(bytes: ByteArray) {
            val buffer = ByteArray(bytes.size)
            delegate.nextBytes(buffer)
            System.arraycopy(buffer, 0, bytes, 0, bytes.size)
        }
    }

    /**
     * Independent reference encoder written from the documented envelope spec (PBKDF2-HMAC-
     * SHA256 + AES-256-GCM with the 40-byte header as AAD) used to inject crafted payloads.
     */
    private object TestEnvelope {
        private const val ITERATIONS = 10_000
        private val SALT = ByteArray(16) { (0x10 + it).toByte() }
        private val IV = ByteArray(12) { (0x20 + it).toByte() }

        fun build(
            payload: ByteArray,
            password: String,
            iterations: Int = ITERATIONS,
        ): ByteArray {
            val header = ByteArray(40)
            val magic = VaultBackupCodec.MAGIC.toByteArray(StandardCharsets.US_ASCII)
            System.arraycopy(magic, 0, header, 0, magic.size)
            header[6] = 1
            header[7] = 1
            header[8] = ((iterations ushr 24) and 0xFF).toByte()
            header[9] = ((iterations ushr 16) and 0xFF).toByte()
            header[10] = ((iterations ushr 8) and 0xFF).toByte()
            header[11] = (iterations and 0xFF).toByte()
            System.arraycopy(SALT, 0, header, 12, SALT.size)
            System.arraycopy(IV, 0, header, 28, IV.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, SALT, iterations), GCMParameterSpec(128, IV))
            cipher.updateAAD(header)
            val encrypted = cipher.doFinal(payload)
            return header + encrypted
        }

        private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
            val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
            try {
                val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
            } finally {
                spec.clearPassword()
            }
        }
    }

    private companion object {
        const val FIXED_NOW = 1_700_000_000_000L
        const val TEST_ITERATIONS = 10_000
    }
}
