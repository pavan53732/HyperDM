package com.hyperdm.storage.backup

import java.nio.charset.StandardCharsets
import java.util.Base64

/** Input for one saved page during backup: metadata plus a lazy byte reader from disk/SAF. */
data class SavedPageSource(
    val record: SavedPageRecord,
    val readBytes: () -> ByteArray?,
)

data class BackupBuildResult(
    val bytes: ByteArray,
    val encrypted: Boolean,
    val createdAtEpochMs: Long,
    val incomplete: Boolean,
    val skippedFiles: List<String>,
    val itemCounts: Map<BackupCategory, Int>,
) {
    /** An incomplete backup is never reported as a full success (2.18.7, 2.18.12). */
    val isFullSuccess: Boolean get() = !incomplete
}

data class RestoreEvaluation(
    val restoredCounts: Map<BackupCategory, Int>,
    val incomplete: Boolean,
    val failedItems: Int,
    val skippedFileCount: Int,
) {
    val isFullSuccess: Boolean get() = !incomplete && failedItems == 0
}

/**
 * Pure-JVM backup orchestrator (2.18, 2.25.6). Collects selected categories, skips unreadable
 * saved pages/icons while recording them for the incomplete warning, encrypts with AES-GCM when
 * a password is supplied, and verifies/filter payloads on restore.
 */
object BackupEngine {

    private const val MAX_SINGLE_SAVED_FILE_BYTES = 16 * 1024 * 1024
    private const val MAX_TOTAL_SAVED_BYTES = 48L * 1024 * 1024

    fun build(
        categories: Set<BackupCategory>,
        createdAtEpochMs: Long,
        bookmarks: List<BookmarkRecord> = emptyList(),
        folders: List<BookmarkFolderRecord> = emptyList(),
        history: List<HistoryRecord> = emptyList(),
        siteSettings: List<SiteSettingRecord> = emptyList(),
        popupExceptions: List<PopupExceptionRecord> = emptyList(),
        settings: Map<String, String> = emptyMap(),
        savedPages: List<SavedPageSource> = emptyList(),
        password: String? = null,
        iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
    ): BackupBuildResult {
        require(categories.isNotEmpty()) { "At least one backup category must be selected" }
        val skipped = mutableListOf<String>()
        val savedRecords = ArrayList<SavedPageRecord>()
        var savedBytesTotal = 0L
        var incomplete = false

        if (BackupCategory.SAVED_PAGES in categories) {
            for (source in savedPages) {
                val content = runCatching { source.readBytes() }.getOrNull()
                if (content == null || content.size > MAX_SINGLE_SAVED_FILE_BYTES ||
                    savedBytesTotal + content.size > MAX_TOTAL_SAVED_BYTES
                ) {
                    skipped += source.record.fileName
                    incomplete = true
                    continue
                }
                savedBytesTotal += content.size
                savedRecords += source.record.copy(
                    sizeBytes = content.size.toLong(),
                    contentBase64 = Base64.getEncoder().encodeToString(content),
                )
            }
        }

        val payload = BackupPayload(
            createdAtEpochMs = createdAtEpochMs,
            categories = categories.toSet(),
            bookmarks = if (BackupCategory.BOOKMARKS in categories) bookmarks else emptyList(),
            folders = if (BackupCategory.BOOKMARKS in categories) folders else emptyList(),
            history = if (BackupCategory.HISTORY in categories) history else emptyList(),
            siteSettings = if (BackupCategory.SITE_SETTINGS in categories) siteSettings else emptyList(),
            popupExceptions = if (BackupCategory.SITE_SETTINGS in categories) popupExceptions else emptyList(),
            settings = if (BackupCategory.SETTINGS in categories) settings else emptyMap(),
            savedPages = savedRecords,
            incomplete = incomplete,
            skippedFiles = skipped.toList(),
        )
        val bytes = BackupCrypto.encode(
            payload.toJsonString().toByteArray(StandardCharsets.UTF_8),
            password,
            iterations,
        )
        return BackupBuildResult(
            bytes = bytes,
            encrypted = !password.isNullOrEmpty(),
            createdAtEpochMs = createdAtEpochMs,
            incomplete = incomplete,
            skippedFiles = skipped.toList(),
            itemCounts = payload.itemCounts(),
        )
    }

    fun read(bytes: ByteArray, password: String?): BackupPayload {
        val plain = BackupCrypto.decode(bytes, password)
        val json = try {
            String(plain, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            throw BackupPayload.FormatException("Backup payload is not UTF-8")
        }
        return BackupPayload.parse(json)
    }

    /** Filters [payload] to the categories the user checked on the restore checklist. */
    fun forRestore(payload: BackupPayload, selected: Set<BackupCategory>): BackupPayload {
        val active = selected intersect payload.categories
        return payload.copy(
            categories = active,
            bookmarks = if (BackupCategory.BOOKMARKS in active) payload.bookmarks else emptyList(),
            folders = if (BackupCategory.BOOKMARKS in active) payload.folders else emptyList(),
            history = if (BackupCategory.HISTORY in active) payload.history else emptyList(),
            siteSettings = if (BackupCategory.SITE_SETTINGS in active) payload.siteSettings else emptyList(),
            popupExceptions = if (BackupCategory.SITE_SETTINGS in active) payload.popupExceptions else emptyList(),
            settings = if (BackupCategory.SETTINGS in active) payload.settings else emptyMap(),
            savedPages = if (BackupCategory.SAVED_PAGES in active) payload.savedPages else emptyList(),
        )
    }

    /** Combines source-backup incompleteness with live restore failures. */
    fun evaluateRestore(
        source: BackupPayload,
        restoredCounts: Map<BackupCategory, Int>,
        failedItems: Int,
        skippedFileCount: Int = 0,
    ): RestoreEvaluation = RestoreEvaluation(
        restoredCounts = restoredCounts,
        incomplete = source.incomplete || failedItems > 0 || skippedFileCount > 0,
        failedItems = failedItems,
        skippedFileCount = source.skippedFiles.size + skippedFileCount,
    )

    /** Decodes one saved-page entry safely; returns null (never throws) on corrupt Base64. */
    fun decodeSavedContent(record: SavedPageRecord): ByteArray? {
        val encoded = record.contentBase64 ?: return null
        return runCatching {
            val bytes = Base64.getMimeDecoder().decode(encoded)
            if (bytes.size <= MAX_SINGLE_SAVED_FILE_BYTES) bytes else null
        }.getOrNull()
    }
}
