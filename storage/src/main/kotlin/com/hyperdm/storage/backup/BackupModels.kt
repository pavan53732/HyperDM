package com.hyperdm.storage.backup

enum class BackupCategory {
    BOOKMARKS,
    HISTORY,
    SITE_SETTINGS,
    SETTINGS,
    SAVED_PAGES,
}

data class BookmarkFolderRecord(
    val id: String,
    val parentId: String?,
    val name: String,
    val position: Int,
)

data class BookmarkRecord(
    val id: String,
    val tabId: String?,
    val title: String,
    val url: String,
    val urlLabel: String,
    val savedAtEpochMs: Long,
    val folderId: String?,
)

data class HistoryRecord(
    val id: String,
    val tabId: String,
    val title: String,
    val url: String,
    val urlLabel: String,
    val visitedAtEpochMs: Long,
)

data class SiteSettingRecord(
    val site: String,
    val values: Map<String, Any?>,
)

data class PopupExceptionRecord(
    val sourceSite: String,
    val destinationOrigin: String,
)

data class SavedPageRecord(
    val id: String,
    val title: String,
    val fileName: String,
    val urlLabel: String,
    val sourceUrl: String,
    val mimeType: String,
    val savedAtEpochMs: Long,
    val sizeBytes: Long,
    val readerMode: Boolean,
    val contentBase64: String? = null,
)

/** Versioned backup payload. Category filtering guarantees excluded categories stay empty. */
data class BackupPayload(
    val formatVersion: Int = FORMAT_VERSION,
    val createdAtEpochMs: Long,
    val categories: Set<BackupCategory>,
    val bookmarks: List<BookmarkRecord> = emptyList(),
    val folders: List<BookmarkFolderRecord> = emptyList(),
    val history: List<HistoryRecord> = emptyList(),
    val siteSettings: List<SiteSettingRecord> = emptyList(),
    val popupExceptions: List<PopupExceptionRecord> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
    val savedPages: List<SavedPageRecord> = emptyList(),
    val incomplete: Boolean = false,
    val skippedFiles: List<String> = emptyList(),
) {

    class FormatException(message: String) : IllegalArgumentException(message)

    fun itemCounts(): Map<BackupCategory, Int> = mapOf(
        BackupCategory.BOOKMARKS to bookmarks.size,
        BackupCategory.HISTORY to history.size,
        BackupCategory.SITE_SETTINGS to (siteSettings.size + popupExceptions.size),
        BackupCategory.SETTINGS to settings.size,
        BackupCategory.SAVED_PAGES to savedPages.size,
    )

    fun toJsonString(): String = BackupJson.stringify(toJsonMap())

    private fun toJsonMap(): Map<String, Any?> = mapOf(
        "formatVersion" to formatVersion,
        "createdAtEpochMs" to createdAtEpochMs,
        "categories" to categories.map { it.name }.sorted(),
        "bookmarks" to bookmarks.map { b ->
            mapOf(
                "id" to b.id, "tabId" to b.tabId, "title" to b.title, "url" to b.url,
                "urlLabel" to b.urlLabel, "savedAtEpochMs" to b.savedAtEpochMs, "folderId" to b.folderId,
            )
        },
        "folders" to folders.map { f ->
            mapOf("id" to f.id, "parentId" to f.parentId, "name" to f.name, "position" to f.position)
        },
        "history" to history.map { h ->
            mapOf(
                "id" to h.id, "tabId" to h.tabId, "title" to h.title, "url" to h.url,
                "urlLabel" to h.urlLabel, "visitedAtEpochMs" to h.visitedAtEpochMs,
            )
        },
        "siteSettings" to siteSettings.map { s -> mapOf("site" to s.site, "values" to s.values) },
        "popupExceptions" to popupExceptions.map { p ->
            mapOf("sourceSite" to p.sourceSite, "destinationOrigin" to p.destinationOrigin)
        },
        "settings" to settings,
        "savedPages" to savedPages.map { s ->
            mapOf(
                "id" to s.id, "title" to s.title, "fileName" to s.fileName, "urlLabel" to s.urlLabel,
                "sourceUrl" to s.sourceUrl, "mimeType" to s.mimeType, "savedAtEpochMs" to s.savedAtEpochMs,
                "sizeBytes" to s.sizeBytes, "readerMode" to s.readerMode, "contentBase64" to s.contentBase64,
            )
        },
        "incomplete" to incomplete,
        "skippedFiles" to skippedFiles,
    )

    companion object {
        const val FORMAT_VERSION = 1

        fun parse(json: String): BackupPayload {
            val root = try {
                BackupJson.parse(json)
            } catch (e: BackupJson.ParseException) {
                throw FormatException("Invalid backup JSON")
            } as? Map<String, Any?> ?: throw FormatException("Backup root must be an object")
            val version = (root["formatVersion"] as? Number)?.toInt()
                ?: throw FormatException("Missing formatVersion")
            if (version != FORMAT_VERSION) throw FormatException("Unsupported backup version $version")
            val createdAt = (root["createdAtEpochMs"] as? Number)?.toLong()
                ?: throw FormatException("Missing createdAtEpochMs")
            val categories = stringList(root["categories"]).mapNotNull { name ->
                runCatching { BackupCategory.valueOf(name) }.getOrNull()
            }.toSet()

            return BackupPayload(
                formatVersion = version,
                createdAtEpochMs = createdAt,
                categories = categories,
                bookmarks = mapList(root["bookmarks"]).mapNotNull { m ->
                    val id = m.str("id") ?: return@mapNotNull null
                    val url = m.str("url") ?: return@mapNotNull null
                    BookmarkRecord(
                        id = id,
                        tabId = m.str("tabId"),
                        title = m.str("title").orEmpty(),
                        url = url,
                        urlLabel = m.str("urlLabel").orEmpty(),
                        savedAtEpochMs = m.long("savedAtEpochMs"),
                        folderId = m.str("folderId"),
                    )
                },
                folders = mapList(root["folders"]).mapNotNull { m ->
                    BookmarkFolderRecord(
                        id = m.str("id") ?: return@mapNotNull null,
                        parentId = m.str("parentId"),
                        name = m.str("name") ?: return@mapNotNull null,
                        position = (m["position"] as? Number)?.toInt() ?: 0,
                    )
                },
                history = mapList(root["history"]).mapNotNull { m ->
                    HistoryRecord(
                        id = m.str("id") ?: return@mapNotNull null,
                        tabId = m.str("tabId").orEmpty(),
                        title = m.str("title").orEmpty(),
                        url = m.str("url") ?: return@mapNotNull null,
                        urlLabel = m.str("urlLabel").orEmpty(),
                        visitedAtEpochMs = m.long("visitedAtEpochMs"),
                    )
                },
                siteSettings = mapList(root["siteSettings"]).mapNotNull { m ->
                    val site = m.str("site") ?: return@mapNotNull null
                    val values = (m["values"] as? Map<*, *>)?.entries
                        ?.filter { it.key is String }
                        ?.associate { (it.key as String) to it.value } ?: emptyMap()
                    SiteSettingRecord(site, values)
                },
                popupExceptions = mapList(root["popupExceptions"]).mapNotNull { m ->
                    PopupExceptionRecord(
                        sourceSite = m.str("sourceSite") ?: return@mapNotNull null,
                        destinationOrigin = m.str("destinationOrigin") ?: return@mapNotNull null,
                    )
                },
                settings = (root["settings"] as? Map<*, *>)?.entries
                    ?.filter { it.key is String && it.value is String }
                    ?.associate { (it.key as String) to (it.value as String) } ?: emptyMap(),
                savedPages = mapList(root["savedPages"]).mapNotNull { m ->
                    SavedPageRecord(
                        id = m.str("id") ?: return@mapNotNull null,
                        title = m.str("title").orEmpty(),
                        fileName = m.str("fileName") ?: return@mapNotNull null,
                        urlLabel = m.str("urlLabel").orEmpty(),
                        sourceUrl = m.str("sourceUrl").orEmpty(),
                        mimeType = m.str("mimeType") ?: "text/html",
                        savedAtEpochMs = m.long("savedAtEpochMs"),
                        sizeBytes = m.long("sizeBytes"),
                        readerMode = m["readerMode"] as? Boolean ?: false,
                        contentBase64 = m.str("contentBase64"),
                    )
                },
                incomplete = root["incomplete"] as? Boolean ?: false,
                skippedFiles = stringList(root["skippedFiles"]),
            )
        }

        private fun stringList(value: Any?): List<String> =
            (value as? List<*>)?.mapNotNull { it as? String } ?: emptyList()

        private fun mapList(value: Any?): List<Map<String, Any?>> =
            (value as? List<*>)?.mapNotNull { item ->
                (item as? Map<*, *>)?.entries
                    ?.filter { it.key is String }
                    ?.associate { (it.key as String) to it.value }
            } ?: emptyList()

        private fun Map<String, Any?>.str(key: String): String? = this[key] as? String
        private fun Map<String, Any?>.long(key: String): Long = (this[key] as? Number)?.toLong() ?: 0L
    }
}
