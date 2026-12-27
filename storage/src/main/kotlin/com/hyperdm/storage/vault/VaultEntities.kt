package com.hyperdm.storage.vault

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Encrypted Room row for a saved vault login (HyperDatabase version 7, catalog 2.13.1).
 *
 * Only non-secret index columns are stored in clear: [id], [site], [title], [folderId] and the
 * timestamps. Every sensitive value of the W13-01 `VaultEntry` model — [usernameCipher],
 * [passwordCipher] and [notesCipher] — is produced by `SecretCipher.encrypt` before it reaches
 * Room, so the database never stores a plaintext username, password or note. The column names
 * carry the `Cipher` suffix to make the at-rest representation explicit.
 *
 * [toString] is redacted (W11-10 F-01 pattern): it never prints the cipher columns, so logging
 * or crash-reporting a row cannot leak vault material or ciphertext.
 */
@Entity(
    tableName = "vault_entries",
    indices = [
        Index(value = ["site"]),
        Index(value = ["folderId"]),
    ],
)
data class VaultEntryEntity(
    @PrimaryKey val id: String,
    val site: String,
    val title: String,
    val usernameCipher: String,
    val passwordCipher: String,
    val notesCipher: String,
    val folderId: String?,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val lastUsedAtEpochMillis: Long?,
) {
    override fun toString(): String = buildString {
        append("VaultEntryEntity(id=").append(id)
        append(", site=").append(site)
        append(", title=").append(title)
        append(", folderId=").append(folderId)
        append(", usernameCipher=<redacted>")
        append(", passwordCipher=<redacted>")
        append(", notesCipher=<redacted>")
        append(", createdAtEpochMillis=").append(createdAtEpochMillis)
        append(", updatedAtEpochMillis=").append(updatedAtEpochMillis)
        append(", lastUsedAtEpochMillis=").append(lastUsedAtEpochMillis)
        append(')')
    }
}

/**
 * Vault folder row (`vault_folders`). Folder names are non-secret per the W13-01 `VaultFolder`
 * model, so nothing in this table is encrypted.
 */
@Entity(tableName = "vault_folders")
data class VaultFolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
) {
    override fun toString(): String =
        "VaultFolderEntity(id=$id, name=$name, " +
            "createdAtEpochMillis=$createdAtEpochMillis, " +
            "updatedAtEpochMillis=$updatedAtEpochMillis)"
}
