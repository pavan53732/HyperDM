package com.hyperdm.core.vault

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Redaction and invariant tests for vault models. Secrets must never appear in `toString()`
 * so accidental logging or crash reports cannot leak credentials.
 */
class VaultModelsTest {

    private val secretUser = "alice-secret-user@example.com"
    private val secretPassword = "S3cret!Passw0rd-Unique-987"
    private val secretNotes = "recovery codes: ALPHA-BRAVO-CHARLIE"
    private val entry = VaultEntry(
        id = "entry-1",
        site = "https://www.example.com/login",
        title = "Example Bank",
        username = secretUser,
        password = secretPassword,
        notes = secretNotes,
        folderId = "folder-1",
    )

    @Test
    fun `entry toString keeps identifiers but redacts username password and notes`() {
        val text = entry.toString()
        assertThat(text).contains("entry-1")
        assertThat(text).contains("https://www.example.com/login")
        assertThat(text).contains("Example Bank")
        assertThat(text).contains("folder-1")
        assertThat(text).doesNotContain(secretUser)
        assertThat(text).doesNotContain(secretPassword)
        assertThat(text).doesNotContain(secretNotes)
        assertThat(text).doesNotContain("ALPHA-BRAVO-CHARLIE")
        assertThat(text).contains("<redacted>")
    }

    @Test
    fun `entry without notes reports empty notes without leaking other fields`() {
        val noNotes = entry.copy(notes = "")
        assertThat(noNotes.toString()).contains("notes=<empty>")
        assertThat(noNotes.toString()).doesNotContain(secretPassword)
        assertThat(noNotes.hasNotes).isFalse()
        assertThat(entry.hasNotes).isTrue()
    }

    @Test
    fun `collections of entries never leak secrets through toString`() {
        val snapshot = VaultSnapshot(entries = listOf(entry), folders = listOf(VaultFolder("folder-1", "Work")))
        val snapshotText = snapshot.toString()
        assertThat(snapshotText).doesNotContain(secretPassword)
        assertThat(snapshotText).doesNotContain(secretUser)
        assertThat(snapshotText).doesNotContain(secretNotes)

        val match = VaultSiteMatch(entry, VaultMatchKind.EXACT_HOST)
        assertThat(match.toString()).doesNotContain(secretPassword)
        assertThat(match.toString()).doesNotContain(secretUser)
        assertThat(match.toString()).doesNotContain(secretNotes)

        val searchQuery = VaultSearchQuery(text = secretPassword, siteKey = "example.com")
        val result = VaultSearchResult(searchQuery, listOf(entry))
        val resultText = result.toString()
        assertThat(resultText).doesNotContain(secretPassword)
        assertThat(resultText).doesNotContain(secretUser)
        assertThat(resultText).doesNotContain(secretNotes)
    }

    @Test
    fun `search query redacts typed text even when it looks like a password fragment`() {
        val query = VaultSearchQuery(text = "bank password hint 123")
        assertThat(query.toString()).doesNotContain("bank password hint")
        assertThat(query.toString()).contains("<redacted>")
        // Equality still uses the actual query text.
        assertThat(query).isEqualTo(VaultSearchQuery(text = "bank password hint 123"))
        assertThat(query).isNotEqualTo(VaultSearchQuery(text = "other"))
    }

    @Test
    fun `generated password and validation result never expose the password in toString`() {
        val generated = PasswordGenerator.generate(PasswordGeneratorConfig(length = 24))
        val generatedText = generated.toString()
        assertThat(generatedText).doesNotContain(generated.value)
        assertThat(generated.value).isNotEmpty()

        val validation = PasswordStrength.validate(secretPassword)
        assertThat(validation.toString()).doesNotContain(secretPassword)
    }

    @Test
    fun `model invariants reject blank identifiers`() {
        assertThrows(IllegalArgumentException::class.java) { entry.copy(id = " ") }
        assertThrows(IllegalArgumentException::class.java) { entry.copy(site = "") }
        assertThrows(IllegalArgumentException::class.java) { VaultFolder(" ", "Work") }
        assertThrows(IllegalArgumentException::class.java) { VaultFolder("f1", "") }
        assertThrows(IllegalArgumentException::class.java) {
            VaultBulkAction.MoveToFolder("  ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            VaultBulkResult(
                action = VaultBulkAction.Delete,
                succeededIds = setOf("e1"),
                missingIds = setOf("e1"),
            )
        }
    }

    @Test
    fun `entry equality and copy include secret fields without rendering them`() {
        val copy = entry.copy(title = "Renamed")
        assertThat(copy).isNotEqualTo(entry)
        assertThat(copy.password).isEqualTo(secretPassword)
        assertThat(copy.copy(title = entry.title)).isEqualTo(entry)
        assertThat(copy.toString()).doesNotContain(secretPassword)
    }

    @Test
    fun `bulk result reports counts and completeness`() {
        val partial = VaultBulkResult(
            action = VaultBulkAction.Delete,
            succeededIds = setOf("e1", "e2"),
            missingIds = setOf("e9"),
        )
        assertThat(partial.succeededCount).isEqualTo(2)
        assertThat(partial.missingCount).isEqualTo(1)
        assertThat(partial.isComplete).isFalse()
        assertThat(partial.toString()).doesNotContain(secretPassword)

        val complete = VaultBulkResult(action = VaultBulkAction.MoveToFolder(null), succeededIds = setOf("e1"))
        assertThat(complete.isComplete).isTrue()
        assertThat(complete.missingCount).isEqualTo(0)

        val empty = VaultBulkResult(action = VaultBulkAction.Delete)
        assertThat(empty.isComplete).isTrue()
        assertThat(empty.succeededCount).isEqualTo(0)
    }
}
