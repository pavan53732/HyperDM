package com.hyperdm.core.vault

/**
 * Domain models for HyperDM's local password vault (catalog 2.13.1 / 2.13.2).
 *
 * These types are pure Kotlin and Android-independent. Encryption, Keystore access and Room
 * persistence live behind [PasswordVaultRepository] in `:storage`; this package never sees
 * ciphertext or key material.
 *
 * Secret-bearing models override `toString()` so accidental logging or crash reporting never
 * renders passwords, usernames, or free-form notes.
 */

/** A folder used to group vault entries. Folder names are not secret. */
data class VaultFolder(
    val id: String,
    val name: String,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = createdAtEpochMillis,
) {
    init {
        require(id.isNotBlank()) { "Vault folder id must not be blank." }
        require(name.isNotBlank()) { "Vault folder name must not be blank." }
    }
}

/**
 * A single saved login. Multiple accounts for the same site are separate entries that share a
 * [site] (see [VaultDomainMatcher.matchEntries] and [groupEntriesBySite]).
 *
 * [site] is whatever the user or an importer supplied: a bare host (`example.com`), a full
 * `http(s)://` URL, or a host with a port/path. Matching always reduces it through
 * [VaultDomainMatcher]; nothing here performs I/O.
 */
data class VaultEntry(
    val id: String,
    val site: String,
    val title: String,
    val username: String,
    val password: String,
    val notes: String = "",
    val folderId: String? = null,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = createdAtEpochMillis,
    val lastUsedAtEpochMillis: Long? = null,
) {
    init {
        require(id.isNotBlank()) { "Vault entry id must not be blank." }
        require(site.isNotBlank()) { "Vault entry site must not be blank." }
    }

    /** True when free-form notes are present. Convenience for UI badges only, never logged. */
    val hasNotes: Boolean get() = notes.isNotBlank()

    /**
     * Deliberately redacted: renders identifiers and non-secret labels only. Username, password
     * and notes are replaced by placeholders so `toString()` is safe to include in logs, crash
     * reports and test failure messages.
     */
    override fun toString(): String = buildString {
        append("VaultEntry(id=").append(id)
        append(", site=").append(site)
        append(", title=").append(title)
        append(", folderId=").append(folderId)
        append(", username=<redacted>")
        append(", password=<redacted>")
        append(", notes=")
        append(if (notes.isEmpty()) "<empty>" else "<redacted>")
        append(')')
    }
}

/** Consistent read of the whole vault, used by export, backup and diagnostics-free tooling. */
data class VaultSnapshot(
    val entries: List<VaultEntry> = emptyList(),
    val folders: List<VaultFolder> = emptyList(),
)

/** Bulk operations offered by the vault list screen (catalog 2.13.2). */
sealed interface VaultBulkAction {
    /** Permanently removes the selected entries. */
    data object Delete : VaultBulkAction

    /**
     * Moves selected entries into [folderId], or unfiles them when [folderId] is `null`.
     */
    data class MoveToFolder(val folderId: String?) : VaultBulkAction {
        init {
            require(folderId == null || folderId.isNotBlank()) {
                "Target folder id must not be blank."
            }
        }
    }
}

/**
 * Outcome of [PasswordVaultRepository.applyBulk]. Every requested id ends up in exactly one of
 * [succeededIds] or [missingIds]; no partial failure state is modelled.
 */
data class VaultBulkResult(
    val action: VaultBulkAction,
    val succeededIds: Set<String> = emptySet(),
    val missingIds: Set<String> = emptySet(),
) {
    init {
        require(succeededIds.intersect(missingIds).isEmpty()) {
            "An entry id cannot be both succeeded and missing."
        }
    }

    val succeededCount: Int get() = succeededIds.size
    val missingCount: Int get() = missingIds.size

    /** True when every requested entry existed and was updated. */
    val isComplete: Boolean get() = missingIds.isEmpty()
}
