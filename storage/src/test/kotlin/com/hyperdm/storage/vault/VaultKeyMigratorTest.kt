package com.hyperdm.storage.vault

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.security.SecretCipher
import com.hyperdm.core.security.SecretKeyAuthRequiredException
import kotlinx.coroutines.test.runTest
import org.junit.Test

class VaultKeyMigratorTest {

    @Test
    fun rotateToAuthBound_reencryptsAllRowsAndInvokesOnComplete() = runTest {
        val oldCipher = PrefixCipher("old:")
        val newCipher = PrefixCipher("new:")
        val dao = FakeVaultDao(
            mutableListOf(
                VaultEntryEntity(
                    id = "1",
                    site = "https://example.com",
                    title = "Example",
                    usernameCipher = oldCipher.encrypt("alice"),
                    passwordCipher = oldCipher.encrypt("pw1"),
                    notesCipher = oldCipher.encrypt("note1"),
                    folderId = null,
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                    lastUsedAtEpochMillis = null,
                ),
            ),
        )
        var completed = false

        val result = VaultKeyMigrator.rotateToAuthBound(dao, oldCipher, newCipher) {
            completed = true
        }

        assertThat(result).isEqualTo(VaultKeyRotationResult.Migrated(1))
        assertThat(completed).isTrue()
        assertThat(newCipher.decrypt(dao.rows.single().passwordCipher)).isEqualTo("pw1")
        assertThat(newCipher.decrypt(dao.rows.single().usernameCipher)).isEqualTo("alice")
        assertThat(newCipher.decrypt(dao.rows.single().notesCipher)).isEqualTo("note1")
    }

    @Test
    fun rotateToAuthBound_leavesOldCiphertextUntouchedWhenNewCipherRequiresAuth() = runTest {
        val oldCipher = PrefixCipher("old:")
        val failingNewCipher = object : SecretCipher {
            override fun encrypt(plaintext: String): String = throw SecretKeyAuthRequiredException()
            override fun decrypt(ciphertext: String): String = throw SecretKeyAuthRequiredException()
        }
        val original = VaultEntryEntity(
            id = "1",
            site = "https://example.com",
            title = "Example",
            usernameCipher = oldCipher.encrypt("alice"),
            passwordCipher = oldCipher.encrypt("pw1"),
            notesCipher = oldCipher.encrypt("note1"),
            folderId = null,
            createdAtEpochMillis = 1L,
            updatedAtEpochMillis = 1L,
            lastUsedAtEpochMillis = null,
        )
        val dao = FakeVaultDao(mutableListOf(original))
        var completed = false

        val thrown = runCatching {
            VaultKeyMigrator.rotateToAuthBound(dao, oldCipher, failingNewCipher) {
                completed = true
            }
        }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(VaultCryptoException::class.java)
        assertThat((thrown as VaultCryptoException).reason).isEqualTo(VaultCryptoFailureReason.AUTH_REQUIRED)
        assertThat(completed).isFalse()
        assertThat(oldCipher.decrypt(dao.rows.single().passwordCipher)).isEqualTo("pw1")
    }

    private class PrefixCipher(private val prefix: String) : SecretCipher {
        override fun encrypt(plaintext: String): String = "$prefix$plaintext"
        override fun decrypt(ciphertext: String): String {
            require(ciphertext.startsWith(prefix)) { "Wrong key" }
            return ciphertext.removePrefix(prefix)
        }
    }

    private class FakeVaultDao(val rows: MutableList<VaultEntryEntity>) : VaultDao() {
        override fun observeEntries() = error("unused")
        override fun observeFolders() = error("unused")
        override fun observeEntry(entryId: String) = error("unused")
        override suspend fun getEntries(): List<VaultEntryEntity> = rows.toList()
        override suspend fun getEntry(entryId: String): VaultEntryEntity? = rows.firstOrNull { it.id == entryId }
        override suspend fun getExistingEntryIds(entryIds: List<String>): List<String> = emptyList()
        override suspend fun searchBySiteOrTitle(query: String): List<VaultEntryEntity> = emptyList()
        override suspend fun countEntries(): Int = rows.size
        override suspend fun countFolders(): Int = 0
        override suspend fun upsertEntry(entry: VaultEntryEntity) {
            rows.removeAll { it.id == entry.id }
            rows.add(entry)
        }
        override suspend fun deleteEntry(entryId: String): Int = 0
        override suspend fun deleteEntries(entryIds: List<String>): Int = 0
        override suspend fun updateLastUsed(entryId: String, usedAtEpochMillis: Long): Int = 0
        override suspend fun updateFolderForEntries(entryIds: List<String>, folderId: String?): Int = 0
        override suspend fun unfileEntriesInFolder(folderId: String): Int = 0
        override suspend fun getFolders(): List<VaultFolderEntity> = emptyList()
        override suspend fun getFolder(folderId: String): VaultFolderEntity? = null
        override suspend fun upsertFolder(folder: VaultFolderEntity) = Unit
        override suspend fun deleteFolderRow(folderId: String): Int = 0
        override suspend fun upsertEntries(entries: List<VaultEntryEntity>) {
            entries.forEach { upsertEntry(it) }
        }
        override suspend fun clearAllEntries(): Int {
            val count = rows.size
            rows.clear()
            return count
        }
    }
}
