package com.hyperdm.storage.backup

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.charset.StandardCharsets

class BackupCryptoAndEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val sampleBookmarks = listOf(
        BookmarkRecord("b1", "t1", "Title", "https://example.com/a", "example.com/…", 123L, null),
    )

    @Test
    fun encryptedBackup_roundTripsAndRejectsWrongOrMissingPassword() {
        val plainJson = BackupPayload(
            createdAtEpochMs = 42L,
            categories = setOf(BackupCategory.BOOKMARKS),
            bookmarks = sampleBookmarks,
        ).toJsonString().toByteArray(StandardCharsets.UTF_8)

        val encoded = BackupCrypto.encode(plainJson, "correct horse battery staple", iterations = 10_000)
        assertThat(BackupCrypto.isEncrypted(encoded)).isTrue()
        val decoded = BackupCrypto.decode(encoded, "correct horse battery staple")
        assertThat(String(decoded, StandardCharsets.UTF_8)).isEqualTo(String(plainJson, StandardCharsets.UTF_8))

        val wrong = runCatching { BackupCrypto.decode(encoded, "wrong-password") }.exceptionOrNull()
        assertThat(wrong).isInstanceOf(BackupCrypto.BackupCryptoException::class.java)
        assertThat((wrong as BackupCrypto.BackupCryptoException).reason)
            .isEqualTo(BackupCrypto.FailureReason.WRONG_PASSWORD_OR_CORRUPT)

        val missing = runCatching { BackupCrypto.decode(encoded, null) }.exceptionOrNull()
            as BackupCrypto.BackupCryptoException
        assertThat(missing.reason).isEqualTo(BackupCrypto.FailureReason.PASSWORD_REQUIRED)
    }

    @Test
    fun encryptedBackup_detectsTamperingViaGcmTag() {
        val bytes = BackupCrypto.encode("hello backup".toByteArray(), "pass-123", iterations = 10_000)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x01).toByte()
        val error = runCatching { BackupCrypto.decode(bytes, "pass-123") }.exceptionOrNull()
        assertThat(error).isInstanceOf(BackupCrypto.BackupCryptoException::class.java)
    }

    @Test
    fun unencryptedBackup_needsNoPassword() {
        val result = BackupEngine.build(
            categories = setOf(BackupCategory.BOOKMARKS),
            createdAtEpochMs = 100L,
            bookmarks = sampleBookmarks,
            password = null,
        )
        assertThat(result.encrypted).isFalse()
        assertThat(result.isFullSuccess).isTrue()
        val restored = BackupEngine.read(result.bytes, null)
        assertThat(restored.bookmarks).containsExactlyElementsIn(sampleBookmarks)
    }

    @Test
    fun unreadableSavedPages_skipFilesAndFlagBackupAsIncomplete() {
        val sources = listOf(
            SavedPageSource(
                record = SavedPageRecord("1", "Good", "good.html", "a/…", "", "text/html", 1L, 0L, false),
                readBytes = { "<p>hello</p>".toByteArray() },
            ),
            SavedPageSource(
                record = SavedPageRecord("2", "Missing", "missing.html", "b/…", "", "text/html", 2L, 0L, false),
                readBytes = { null },
            ),
            SavedPageSource(
                record = SavedPageRecord("3", "Denied", "denied.html", "c/…", "", "text/html", 3L, 0L, false),
                readBytes = { throw IOException("Permission denied") },
            ),
        )
        val result = BackupEngine.build(
            categories = setOf(BackupCategory.SAVED_PAGES),
            createdAtEpochMs = 999L,
            savedPages = sources,
            password = "pw",
            iterations = 10_000,
        )

        assertThat(result.incomplete).isTrue()
        assertThat(result.isFullSuccess).isFalse()
        assertThat(result.skippedFiles).containsExactly("missing.html", "denied.html")

        val decoded = BackupEngine.read(result.bytes, "pw")
        assertThat(decoded.incomplete).isTrue()
        assertThat(decoded.savedPages).hasSize(1)
        assertThat(decoded.savedPages[0].fileName).isEqualTo("good.html")

        val eval = BackupEngine.evaluateRestore(decoded, mapOf(BackupCategory.SAVED_PAGES to 1), failedItems = 0)
        assertThat(eval.isFullSuccess).isFalse()
    }

    @Test
    fun categoryChecklist_filtersBothBuildAndRestoreSelection() {
        val built = BackupEngine.build(
            categories = setOf(BackupCategory.BOOKMARKS, BackupCategory.SETTINGS),
            createdAtEpochMs = 5L,
            bookmarks = sampleBookmarks,
            history = listOf(HistoryRecord("h1", "t1", "T", "https://h.example", "h.example/…", 2L)),
            settings = mapOf("datastore:theme" to "s:dark"),
        )
        val payload = BackupEngine.read(built.bytes, null)
        assertThat(payload.bookmarks).hasSize(1)
        assertThat(payload.settings).containsEntry("datastore:theme", "s:dark")
        assertThat(payload.history).isEmpty()

        val selected = BackupEngine.forRestore(payload, setOf(BackupCategory.SETTINGS))
        assertThat(selected.bookmarks).isEmpty()
        assertThat(selected.settings).containsEntry("datastore:theme", "s:dark")
    }

    @Test
    fun overwriteAutoToggle_replacesOnlyAutomaticBackups() = runBlocking {
        val dir = tempFolder.newFolder("backups")
        val autoDest = LocalDirectoryBackupDestination(dir, overwriteAuto = true)

        val auto1 = autoDest.write("ignored-name.hdm8", byteArrayOf(1), isAutomatic = true)
        val auto2 = autoDest.write("ignored-name.hdm8", byteArrayOf(2), isAutomatic = true)
        assertThat(auto1).isEqualTo(auto2)
        assertThat(autoDest.read(auto2)).isEqualTo(byteArrayOf(2))

        val manual = autoDest.write("my-manual.hdm8", byteArrayOf(9), isAutomatic = false)
        autoDest.write("auto.hdm8", byteArrayOf(3), isAutomatic = true)
        assertThat(autoDest.read(manual)).isEqualTo(byteArrayOf(9))

        // With overwrite-auto disabled, each automatic run creates a separate file.
        val keepOld = LocalDirectoryBackupDestination(dir, overwriteAuto = false)
        keepOld.write("x.hdm8", byteArrayOf(4), isAutomatic = true)
        keepOld.write("x.hdm8", byteArrayOf(5), isAutomatic = true)
        assertThat(keepOld.list().count { it.name.startsWith("hyperdm-auto-backup") }).isAtLeast(3)
        Unit
    }
}
