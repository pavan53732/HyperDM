package com.hyperdm.storage.vault

import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.vault.VaultBulkAction
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultSearchQuery
import com.hyperdm.core.vault.VaultSnapshot
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

private const val USERNAME = "alice@example.com"
private const val PASSWORD = "P@ssw0rd-123!"
private const val NOTES = "recovery codes 1234"
private const val SECRET_MARKER = "enc:v1:"

private fun entry(
    id: String = "e1",
    site: String = "github.com",
    title: String = "GitHub",
    username: String = USERNAME,
    password: String = PASSWORD,
    notes: String = NOTES,
    folderId: String? = null,
    createdAt: Long = 1_000L,
    updatedAt: Long = 2_000L,
    lastUsed: Long? = null,
): VaultEntry = VaultEntry(
    id = id,
    site = site,
    title = title,
    username = username,
    password = password,
    notes = notes,
    folderId = folderId,
    createdAtEpochMillis = createdAt,
    updatedAtEpochMillis = updatedAt,
    lastUsedAtEpochMillis = lastUsed,
)

private suspend fun expectVaultCryptoFailure(block: suspend () -> Unit): VaultCryptoException {
    try {
        block()
    } catch (error: VaultCryptoException) {
        return error
    }
    throw AssertionError("Expected VaultCryptoException but the call succeeded.")
}

private suspend fun expectIllegalArgument(block: suspend () -> Unit): IllegalArgumentException {
    try {
        block()
    } catch (error: IllegalArgumentException) {
        return error
    }
    throw AssertionError("Expected IllegalArgumentException but the call succeeded.")
}

class VaultRepositoryTest {

    @Test
    fun `upsert and read round trip through encryption`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())

        assertThat(repository.upsertEntry(entry())).isEqualTo(entry())
        assertThat(repository.entry("e1")).isEqualTo(entry())
        assertThat(repository.entry("missing")).isNull()
        assertThat(repository.snapshot()).isEqualTo(VaultSnapshot(listOf(entry()), emptyList()))

        // REPLACE semantics: same id overwrites.
        val edited = entry(title = "GitHub Work", password = "N3w-Password!", updatedAt = 3_000L)
        repository.upsertEntry(edited)
        assertThat(repository.entry("e1")).isEqualTo(edited)
        assertThat(dao.countEntries()).isEqualTo(1)
    }

    @Test
    fun `secrets are ciphertext at rest while index columns stay clear`() = runTest {
        val dao = FakeVaultDao()
        val cipher = FakeSecretCipher()
        val repository = RoomPasswordVaultRepository(dao, cipher)
        repository.upsertEntry(entry())

        val row = dao.entriesById.getValue("e1")
        assertThat(row.site).isEqualTo("github.com")
        assertThat(row.title).isEqualTo("GitHub")
        assertThat(row.id).isEqualTo("e1")

        assertThat(row.usernameCipher).startsWith(SECRET_MARKER)
        assertThat(row.passwordCipher).startsWith(SECRET_MARKER)
        assertThat(row.notesCipher).startsWith(SECRET_MARKER)

        // The cipher columns decrypt to the real values, so the stored form is reversible
        // ciphertext, not the plaintext.
        assertThat(cipher.decrypt(row.usernameCipher)).isEqualTo(USERNAME)
        assertThat(cipher.decrypt(row.passwordCipher)).isEqualTo(PASSWORD)
        assertThat(cipher.decrypt(row.notesCipher)).isEqualTo(NOTES)

        for (column in listOf(row.usernameCipher, row.passwordCipher, row.notesCipher)) {
            assertThat(column).isNotEqualTo(USERNAME)
            assertThat(column).isNotEqualTo(PASSWORD)
            assertThat(column).isNotEqualTo(NOTES)
            assertThat(column).doesNotContain(USERNAME)
            assertThat(column).doesNotContain(PASSWORD)
            assertThat(column).doesNotContain("recovery codes")
        }
        // Clear columns never contain any secret.
        for (secret in listOf(USERNAME, PASSWORD, NOTES)) {
            assertThat(row.id).doesNotContain(secret)
            assertThat(row.site).doesNotContain(secret)
            assertThat(row.title).doesNotContain(secret)
        }
    }

    @Test
    fun `same plaintext yields distinct ciphertext per field and per write`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry(id = "e1"))
        val firstE1 = dao.entriesById.getValue("e1")
        repository.upsertEntry(entry(id = "e2"))
        val second = dao.entriesById.getValue("e2")
        repository.upsertEntry(entry(id = "e1"))
        val rewrittenE1 = dao.entriesById.getValue("e1")

        assertThat(firstE1.usernameCipher).isNotEqualTo(firstE1.passwordCipher)
        assertThat(firstE1.passwordCipher).isNotEqualTo(second.passwordCipher)
        assertThat(rewrittenE1.passwordCipher).isNotEqualTo(firstE1.passwordCipher)
    }

    @Test
    fun `multi-account entries for the same site coexist in deterministic order`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry(id = "e1", site = "b.example", title = "Zed"))
        repository.upsertEntry(entry(id = "e2", site = "A.example", title = "alpha", username = "work@example.com"))
        repository.upsertEntry(entry(id = "e3", site = "a.example", title = "Beta", username = "personal@example.com"))

        val listed = repository.entries.first()
        assertThat(listed.map { it.id }).containsExactly("e2", "e3", "e1").inOrder()
        assertThat(listed.map { it.username })
            .containsExactly("work@example.com", "personal@example.com", USERNAME).inOrder()
        assertThat(listed[0].site).isEqualTo("A.example")
        assertThat(listed[1].site).isEqualTo("a.example")
        assertThat(dao.countEntries()).isEqualTo(3)
    }

    @Test
    fun `observeEntry emits updates and null for missing ids`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        assertThat(repository.observeEntry("e1").first()).isNull()

        repository.upsertEntry(entry(id = "e1"))
        assertThat(repository.observeEntry("e1").first()).isEqualTo(entry(id = "e1"))
        assertThat(repository.entries.first()).hasSize(1)

        repository.markEntryUsed("e1", 9_000L)
        assertThat(repository.observeEntry("e1").first()?.lastUsedAtEpochMillis).isEqualTo(9_000L)
    }

    @Test
    fun `repository search matches decrypted username, notes and clear site`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry(id = "e1", site = "github.com", title = "GitHub", username = "alice@example.com"))
        repository.upsertEntry(
            entry(
                id = "e2",
                site = "gitlab.example",
                title = "GitLab",
                username = "bob@example.com",
                password = "other-password",
                notes = "",
            ),
        )

        assertThat(repository.search(VaultSearchQuery(text = "alice")).entries.map { it.id })
            .containsExactly("e1")
        assertThat(repository.search(VaultSearchQuery(text = "gitlab")).entries.map { it.id })
            .containsExactly("e2")
        assertThat(repository.search(VaultSearchQuery(text = "recovery")).entries.map { it.id })
            .containsExactly("e1")
        assertThat(repository.search(VaultSearchQuery(text = "recovery", includeNotes = false)).entries)
            .isEmpty()
        assertThat(repository.search(VaultSearchQuery.all()).count).isEqualTo(2)
    }

    @Test
    fun `dao clear-column search finds site or title but never encrypted fields`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry(id = "e1", site = "github.com", title = "GitHub"))
        repository.upsertEntry(entry(id = "e2", site = "gitlab.example", title = "GitLab"))

        assertThat(dao.searchBySiteOrTitle("GIT").map { it.id }).containsExactly("e1", "e2").inOrder()
        assertThat(dao.searchBySiteOrTitle("hub").map { it.id }).containsExactly("e1")
        assertThat(dao.searchBySiteOrTitle(USERNAME)).isEmpty()
        assertThat(dao.searchBySiteOrTitle("recovery")).isEmpty()
    }

    @Test
    fun `folders order deterministically and deleting a folder unfiles its entries`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertFolder(VaultFolder("f1", "Work", 10L, 10L))
        repository.upsertFolder(VaultFolder("f2", "Personal", 20L, 20L))
        assertThat(repository.folder("f1")).isEqualTo(VaultFolder("f1", "Work", 10L, 10L))
        assertThat(repository.folders.first().map { it.id }).containsExactly("f2", "f1").inOrder()

        repository.upsertEntry(entry(id = "e1", folderId = "f1"))
        repository.upsertEntry(entry(id = "e2", folderId = "f2"))
        // Entry row stores the folder id in clear for indexed lookup.
        assertThat(dao.entriesById.getValue("e1").folderId).isEqualTo("f1")

        assertThat(repository.deleteFolder("missing")).isFalse()
        assertThat(repository.deleteFolder("f1")).isTrue()
        assertThat(repository.folder("f1")).isNull()
        assertThat(repository.entry("e1")?.folderId).isNull()
        assertThat(repository.entry("e1")).isEqualTo(entry(id = "e1", folderId = null))
        assertThat(repository.entry("e2")?.folderId).isEqualTo("f2")
        assertThat(dao.countEntries()).isEqualTo(2)
        assertThat(dao.countFolders()).isEqualTo(1)
    }

    @Test
    fun `markEntryUsed and deleteEntry report missing ids`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry(id = "e1", updatedAt = 2_000L))

        assertThat(repository.markEntryUsed("e1", 5_000L)).isTrue()
        assertThat(repository.entry("e1")?.lastUsedAtEpochMillis).isEqualTo(5_000L)
        assertThat(repository.entry("e1")?.updatedAtEpochMillis).isEqualTo(2_000L)
        assertThat(repository.markEntryUsed("missing", 1L)).isFalse()

        assertThat(repository.deleteEntry("missing")).isFalse()
        assertThat(repository.deleteEntry("e1")).isTrue()
        assertThat(repository.entry("e1")).isNull()
        assertThat(dao.countEntries()).isEqualTo(0)
    }

    @Test
    fun `bulk delete partitions existing and missing ids`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry(id = "e1"))
        repository.upsertEntry(entry(id = "e2"))

        val result = repository.applyBulk(VaultBulkAction.Delete, listOf("e1", "e2", "ghost"))
        assertThat(result.action).isEqualTo(VaultBulkAction.Delete)
        assertThat(result.succeededIds).containsExactly("e1", "e2")
        assertThat(result.missingIds).containsExactly("ghost")
        assertThat(result.isComplete).isFalse()
        assertThat(dao.entriesById).isEmpty()

        val empty = repository.applyBulk(VaultBulkAction.Delete, emptyList())
        assertThat(empty.succeededIds).isEmpty()
        assertThat(empty.missingIds).isEmpty()
        assertThat(empty.isComplete).isTrue()
    }

    @Test
    fun `bulk move files and unfiles entries and validates the target folder first`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertFolder(VaultFolder("f1", "Work"))
        repository.upsertEntry(entry(id = "e1"))
        repository.upsertEntry(entry(id = "e2"))

        val moved = repository.applyBulk(VaultBulkAction.MoveToFolder("f1"), listOf("e1", "ghost"))
        assertThat(moved.succeededIds).containsExactly("e1")
        assertThat(moved.missingIds).containsExactly("ghost")
        assertThat(repository.entry("e1")?.folderId).isEqualTo("f1")
        assertThat(repository.entry("e1")?.updatedAtEpochMillis).isEqualTo(2_000L)
        assertThat(repository.entry("e2")?.folderId).isNull()

        val unfiled = repository.applyBulk(VaultBulkAction.MoveToFolder(null), listOf("e1"))
        assertThat(unfiled.succeededIds).containsExactly("e1")
        assertThat(repository.entry("e1")?.folderId).isNull()

        val before = dao.entriesById.toMap()
        val error = expectIllegalArgument {
            repository.applyBulk(VaultBulkAction.MoveToFolder("no-such-folder"), listOf("e1", "e2"))
        }
        assertThat(error.message).contains("no-such-folder")
        assertThat(dao.entriesById).isEqualTo(before)
    }

    @Test
    fun `encrypt failure is typed and writes nothing`() = runTest {
        val dao = FakeVaultDao()
        val cipher = FakeSecretCipher().apply { failEncrypt = { it == PASSWORD } }
        val repository = RoomPasswordVaultRepository(dao, cipher)

        val error = expectVaultCryptoFailure { repository.upsertEntry(entry()) }
        assertThat(error.reason).isEqualTo(VaultCryptoFailureReason.ENCRYPT_FAILED)
        assertThat(error.field).isEqualTo(VaultSecretField.PASSWORD)
        assertThat(error.entryId).isEqualTo("e1")
        assertThat(error.cause).isNull()
        assertThat(dao.entriesById).isEmpty()
        assertThat(dao.countEntries()).isEqualTo(0)

        for (text in listOf(error.message.orEmpty(), error.toString())) {
            assertThat(text).doesNotContain(PASSWORD)
            assertThat(text).doesNotContain(USERNAME)
            assertThat(text).doesNotContain("keystore")
            assertThat(text).contains("Vault")
        }
    }

    @Test
    fun `corrupt ciphertext maps to a typed decrypt failure without leaking or deleting`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry())
        val healthy = dao.entriesById.getValue("e1")
        val corruptCiphertext = "enc:v1:999:%%%%not-base64"
        dao.entriesById["e1"] = healthy.copy(passwordCipher = corruptCiphertext)

        val error = expectVaultCryptoFailure { repository.entry("e1") }
        assertThat(error.reason).isEqualTo(VaultCryptoFailureReason.DECRYPT_FAILED)
        assertThat(error.field).isEqualTo(VaultSecretField.PASSWORD)
        assertThat(error.entryId).isEqualTo("e1")
        assertThat(error.cause).isNull()
        for (text in listOf(error.message.orEmpty(), error.toString())) {
            assertThat(text).doesNotContain(PASSWORD)
            assertThat(text).doesNotContain(USERNAME)
            assertThat(text).doesNotContain(NOTES)
            assertThat(text).doesNotContain(corruptCiphertext)
            assertThat(text).doesNotContain("%%%%")
        }

        // Flows surface the same typed error instead of crashing with a cipher exception.
        val fromFlow = expectVaultCryptoFailure { repository.entries.first() }
        assertThat(fromFlow.reason).isEqualTo(VaultCryptoFailureReason.DECRYPT_FAILED)

        // The corrupt row is left intact (non-destructive) for the user to overwrite or delete.
        assertThat(dao.entriesById.getValue("e1").passwordCipher).isEqualTo(corruptCiphertext)
    }

    @Test
    fun `cipher decrypt failure on each secret field is typed`() = runTest {
        val dao = FakeVaultDao()
        val cipher = FakeSecretCipher()
        val repository = RoomPasswordVaultRepository(dao, cipher)
        repository.upsertEntry(entry())

        for ((field, column) in listOf(
            VaultSecretField.USERNAME to "usernameCipher",
            VaultSecretField.PASSWORD to "passwordCipher",
            VaultSecretField.NOTES to "notesCipher",
        )) {
            cipher.failDecrypt = { ciphertext ->
                val row = dao.entriesById.getValue("e1")
                when (column) {
                    "usernameCipher" -> ciphertext == row.usernameCipher
                    "passwordCipher" -> ciphertext == row.passwordCipher
                    else -> ciphertext == row.notesCipher
                }
            }
            val error = expectVaultCryptoFailure { repository.entry("e1") }
            assertThat(error.reason).isEqualTo(VaultCryptoFailureReason.DECRYPT_FAILED)
            assertThat(error.field).isEqualTo(field)
        }
    }

    @Test
    fun `malformed stored rows map to typed malformed record errors`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        dao.entriesById["e9"] = VaultEntryEntity(
            id = "e9",
            site = "   ",
            title = "Broken",
            usernameCipher = "x",
            passwordCipher = "y",
            notesCipher = "z",
            folderId = null,
            createdAtEpochMillis = 1L,
            updatedAtEpochMillis = 1L,
            lastUsedAtEpochMillis = null,
        )
        val entryError = expectVaultCryptoFailure { repository.entry("e9") }
        assertThat(entryError.reason).isEqualTo(VaultCryptoFailureReason.MALFORMED_RECORD)
        assertThat(entryError.entryId).isEqualTo("e9")
        assertThat(entryError.field).isNull()

        dao.foldersById["f9"] = VaultFolderEntity("f9", " ", 1L, 1L)
        val folderError = expectVaultCryptoFailure { repository.folder("f9") }
        assertThat(folderError.reason).isEqualTo(VaultCryptoFailureReason.MALFORMED_RECORD)
        assertThat(folderError.entryId).isEqualTo("f9")
        val folderFlowError = expectVaultCryptoFailure { repository.folders.first() }
        assertThat(folderFlowError.reason).isEqualTo(VaultCryptoFailureReason.MALFORMED_RECORD)
    }

    @Test
    fun `entity and exception toString are redacted`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry())
        val row = dao.entriesById.getValue("e1")

        val rowText = row.toString()
        assertThat(rowText).contains("VaultEntryEntity(id=e1")
        assertThat(rowText).contains("site=github.com")
        assertThat(rowText).contains("title=GitHub")
        assertThat(rowText).contains("usernameCipher=<redacted>")
        assertThat(rowText).contains("passwordCipher=<redacted>")
        assertThat(rowText).contains("notesCipher=<redacted>")
        for (secret in listOf(USERNAME, PASSWORD, NOTES, "recovery")) {
            assertThat(rowText).doesNotContain(secret)
        }
        for (ciphertext in listOf(row.usernameCipher, row.passwordCipher, row.notesCipher)) {
            assertThat(rowText).doesNotContain(ciphertext)
        }

        val folder = VaultFolderEntity("f1", "Work", 1L, 2L).toString()
        assertThat(folder).contains("VaultFolderEntity(id=f1, name=Work")

        val exception = VaultCryptoException(
            VaultCryptoFailureReason.DECRYPT_FAILED,
            entryId = "e1",
            field = VaultSecretField.PASSWORD,
        )
        assertThat(exception.toString())
            .isEqualTo("VaultCryptoException(reason=DECRYPT_FAILED, entryId=e1, field=PASSWORD)")
        assertThat(exception.message).contains("ciphertext could not be decrypted")
        assertThat(exception.message).contains("PASSWORD")
    }

    @Test
    fun `entries for url keeps W13-01 default matching over decrypted data`() = runTest {
        val dao = FakeVaultDao()
        val repository = RoomPasswordVaultRepository(dao, FakeSecretCipher())
        repository.upsertEntry(entry(id = "e1", site = "https://login.github.com/session"))
        repository.upsertEntry(entry(id = "e2", site = "gitlab.example"))

        val matches = repository.entriesForUrl("https://github.com/settings")
        assertThat(matches.map { it.entry.id }).containsExactly("e1")
        assertThat(repository.entriesForUrl("https://unrelated.example")).isEmpty()
    }
}

class VaultMigrationSqlTest {

    @Test
    fun `migration is versioned 7 to 8 with four additive statements`() {
        assertThat(VaultMigration.FROM_VERSION).isEqualTo(7)
        assertThat(VaultMigration.TO_VERSION).isEqualTo(8)
        assertThat(VaultMigration.MIGRATION_7_8.startVersion).isEqualTo(7)
        assertThat(VaultMigration.MIGRATION_7_8.endVersion).isEqualTo(8)
        assertThat(VaultMigration.MIGRATION_7_8_STATEMENTS).hasSize(4)
        assertThat(VaultMigration.MIGRATION_7_8_STATEMENTS[0])
            .isEqualTo(VaultMigration.CREATE_VAULT_ENTRIES_TABLE)
        assertThat(VaultMigration.MIGRATION_7_8_STATEMENTS[1])
            .isEqualTo(VaultMigration.CREATE_VAULT_FOLDERS_TABLE)
        assertThat(VaultMigration.MIGRATION_7_8_STATEMENTS[2])
            .isEqualTo(VaultMigration.CREATE_VAULT_ENTRIES_SITE_INDEX)
        assertThat(VaultMigration.MIGRATION_7_8_STATEMENTS[3])
            .isEqualTo(VaultMigration.CREATE_VAULT_ENTRIES_FOLDER_ID_INDEX)
        // No MIGRATION_6_7 symbol is exported from the vault package: that name belongs to the
        // integrated W14-04 userscript migration.
        assertThat(VaultMigration::class.java.declaredMethods.map { it.name })
            .doesNotContain("getMIGRATION_6_7")
    }

    @Test
    fun `create table statements declare exactly the entity columns`() {
        assertThat(sqlColumns(VaultMigration.CREATE_VAULT_ENTRIES_TABLE))
            .containsExactlyElementsIn(entityColumns(VaultEntryEntity::class.java))
        assertThat(sqlColumns(VaultMigration.CREATE_VAULT_FOLDERS_TABLE))
            .containsExactlyElementsIn(entityColumns(VaultFolderEntity::class.java))
    }

    @Test
    fun `secret-bearing columns are NOT NULL TEXT and optional columns stay nullable`() {
        val entries = VaultMigration.CREATE_VAULT_ENTRIES_TABLE
        for (column in listOf("usernameCipher", "passwordCipher", "notesCipher")) {
            assertThat(entries).contains("`$column` TEXT NOT NULL")
        }
        assertThat(entries).contains("`site` TEXT NOT NULL")
        assertThat(entries).contains("`title` TEXT NOT NULL")
        assertThat(entries).contains("`folderId` TEXT,")
        assertThat(entries).doesNotContain("`folderId` TEXT NOT NULL")
        assertThat(entries).contains("`lastUsedAtEpochMillis` INTEGER,")
        assertThat(entries).doesNotContain("`lastUsedAtEpochMillis` INTEGER NOT NULL")
        assertThat(entries).contains("PRIMARY KEY(`id`)")
        assertThat(entries).contains("CREATE TABLE IF NOT EXISTS `vault_entries`")

        val folders = VaultMigration.CREATE_VAULT_FOLDERS_TABLE
        assertThat(folders).contains("CREATE TABLE IF NOT EXISTS `vault_folders`")
        assertThat(folders).contains("`name` TEXT NOT NULL")
        assertThat(folders).contains("PRIMARY KEY(`id`)")
        // Folder names are not secret per VaultFolder; no cipher column exists there.
        assertThat(folders).doesNotContain("Cipher")
    }

    @Test
    fun `index statements follow Room naming and cover clear lookup columns`() {
        val expected = listOf(
            "CREATE INDEX IF NOT EXISTS `index_vault_entries_site` ON `vault_entries` (`site`)",
            "CREATE INDEX IF NOT EXISTS `index_vault_entries_folderId` ON `vault_entries` (`folderId`)",
        )
        assertThat(VaultMigration.MIGRATION_7_8_STATEMENTS.drop(2)).isEqualTo(expected)
        // Indices never cover an encrypted column.
        for (statement in VaultMigration.MIGRATION_7_8_STATEMENTS.drop(2)) {
            assertThat(statement).doesNotContain("Cipher")
        }
    }

    @Test
    fun `migration never drops alters or rewrites existing tables`() {
        for (statement in VaultMigration.MIGRATION_7_8_STATEMENTS) {
            val upper = statement.uppercase()
            assertThat(upper).doesNotContain("DROP ")
            assertThat(upper).doesNotContain("ALTER ")
            assertThat(upper).doesNotContain("DELETE ")
            assertThat(upper).doesNotContain("UPDATE ")
            assertThat(upper).doesNotContain("INSERT ")
            assertThat(upper).doesNotContain("TRUNCATE")
            for (existing in listOf(
                "download_jobs", "bookmarks", "history_entries", "site_controls",
                "popup_exceptions", "bm_folders", "bm_placements", "saved_pages",
                "torrents", "torrent_files", "torrent_trackers",
            )) {
                assertThat(statement).doesNotContain(existing)
            }
            // Every statement is idempotent.
            assertThat(upper).contains("IF NOT EXISTS")
        }
    }

    @Test
    fun `migrate executes the four statements in order against the database`() {
        val executed = mutableListOf<String>()
        val database = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "execSQL" -> {
                    executed += args[0] as String
                    null
                }
                "toString" -> "RecordingSupportSQLiteDatabase"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args[0]
                else -> throw UnsupportedOperationException("Unexpected call: ${method.name}")
            }
        } as SupportSQLiteDatabase

        VaultMigration.MIGRATION_7_8.migrate(database)

        assertThat(executed).isEqualTo(VaultMigration.MIGRATION_7_8_STATEMENTS)
        assertThat(executed).hasSize(4)
    }

    private fun entityColumns(type: Class<*>): Set<String> = type.declaredFields
        .filter { field -> !field.isSynthetic && !Modifier.isStatic(field.modifiers) }
        .map { field -> field.name }
        .toSet()

    private fun sqlColumns(createTableSql: String): List<String> =
        COLUMN_PATTERN.findAll(createTableSql).map { match -> match.groupValues[1] }.toList()

    private companion object {
        val COLUMN_PATTERN = Regex("`([A-Za-z0-9_]+)`\\s+(TEXT|INTEGER|REAL|BLOB)")
    }
}
