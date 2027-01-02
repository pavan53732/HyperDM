package com.hyperdm.app.features.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.manage.BookmarkPersistence
import com.hyperdm.browser.manage.BookmarkStore
import com.hyperdm.browser.manage.CookiesPolicy
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.HistoryPersistence
import com.hyperdm.browser.manage.JavascriptPolicy
import com.hyperdm.browser.manage.NotificationsPolicy
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.security.SitePermissionDecision
import com.hyperdm.browser.security.SitePermissionDefaults
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.storage.backup.BackupBuildResult
import com.hyperdm.storage.backup.BackupCategory
import com.hyperdm.storage.backup.BackupCrypto
import com.hyperdm.storage.backup.BackupEngine
import com.hyperdm.storage.backup.BackupPayload
import com.hyperdm.storage.backup.BookmarkFolderRecord
import com.hyperdm.storage.backup.BookmarkRecord
import com.hyperdm.storage.backup.HistoryRecord
import com.hyperdm.storage.backup.LocalDirectoryBackupDestination
import com.hyperdm.storage.backup.PopupExceptionRecord
import com.hyperdm.storage.backup.RestHttpBackupDestination
import com.hyperdm.storage.backup.SavedPageRecord
import com.hyperdm.storage.backup.SavedPageSource
import com.hyperdm.storage.backup.SettingsBackupStore
import com.hyperdm.storage.backup.SiteSettingRecord
import com.hyperdm.storage.database.HyperDatabase
import com.hyperdm.storage.database.wave8.BookmarkFolderEntity
import com.hyperdm.storage.database.wave8.BookmarkPlacementEntity
import com.hyperdm.storage.savedpages.RoomSavedPageStore
import com.hyperdm.storage.savedpages.SavedPage
import com.hyperdm.storage.savedpages.SavedPageFilenamePolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64
import javax.inject.Inject

enum class BackupDestinationMode { LOCAL_SAF_FILE, APP_FOLDER, CUSTOM_REST }

enum class BackupErrorKind {
    WRONG_PASSWORD_OR_CORRUPT,
    PASSWORD_REQUIRED,
    UNSUPPORTED_FILE,
    IO_FAILED,
    INVALID_REST_URL,
    EMPTY_SELECTION,
}

sealed interface BackupUiStatus {
    data class BackupComplete(val location: String? = null) : BackupUiStatus
    data class BackupIncomplete(val skippedFiles: List<String>, val location: String? = null) : BackupUiStatus
    data class RestoreComplete(val totalItems: Int) : BackupUiStatus
    data class RestoreIncomplete(val failedItems: Int, val skippedFiles: Int) : BackupUiStatus
    data class Error(val kind: BackupErrorKind) : BackupUiStatus
}

data class RestorePreviewSummary(
    val createdAtEpochMs: Long,
    val categories: Set<BackupCategory>,
    val itemCounts: Map<BackupCategory, Int>,
    val incomplete: Boolean,
    val skippedFiles: List<String>,
)

data class BackupUiState(
    val selectedCategories: Set<BackupCategory> = BackupCategory.entries.toSet(),
    val overwriteAuto: Boolean = true,
    val destinationMode: BackupDestinationMode = BackupDestinationMode.LOCAL_SAF_FILE,
    val busy: Boolean = false,
    val status: BackupUiStatus? = null,
    val needsRestorePassword: Boolean = false,
    val restorePreview: RestorePreviewSummary? = null,
    val restoreCategories: Set<BackupCategory> = emptySet(),
)

@HiltViewModel
class BackupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: HyperDatabase,
    private val bookmarkPersistence: BookmarkPersistence,
    private val bookmarkStore: BookmarkStore,
    private val historyPersistence: HistoryPersistence,
    private val siteControlStore: SiteControlStore,
) : ViewModel() {

    private val prefs = context.getSharedPreferences("wave8_prefs", Context.MODE_PRIVATE)
    private val settingsBackup = SettingsBackupStore(context)
    private val savedPageStore = RoomSavedPageStore(db.savedPageDao())
    private val _ui = MutableStateFlow(
        BackupUiState(overwriteAuto = prefs.getBoolean(KEY_OVERWRITE_AUTO, true)),
    )
    val ui: StateFlow<BackupUiState> = _ui.asStateFlow()

    // Decrypted restore payload held only in memory until user confirms restore or leaves screen.
    private var pendingRestorePayload: BackupPayload? = null
    private var pendingEncryptedBytes: ByteArray? = null

    fun consumeStatus() {
        _ui.value = _ui.value.copy(status = null)
    }

    fun setDestinationMode(mode: BackupDestinationMode) {
        _ui.value = _ui.value.copy(destinationMode = mode)
    }

    fun toggleCategory(category: BackupCategory) {
        val next = _ui.value.selectedCategories.toMutableSet()
        if (!next.add(category)) next.remove(category)
        _ui.value = _ui.value.copy(selectedCategories = next)
    }

    fun setAllCategories(selected: Boolean) {
        _ui.value = _ui.value.copy(
            selectedCategories = if (selected) BackupCategory.entries.toSet() else emptySet(),
        )
    }

    fun toggleRestoreCategory(category: BackupCategory) {
        val next = _ui.value.restoreCategories.toMutableSet()
        if (!next.add(category)) next.remove(category)
        _ui.value = _ui.value.copy(restoreCategories = next)
    }

    fun setAllRestoreCategories(selected: Boolean) {
        val all = _ui.value.restorePreview?.categories ?: emptySet()
        _ui.value = _ui.value.copy(restoreCategories = if (selected) all else emptySet())
    }

    fun setOverwriteAuto(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OVERWRITE_AUTO, enabled).apply()
        _ui.value = _ui.value.copy(overwriteAuto = enabled)
    }

    fun dismissRestorePreview() {
        pendingRestorePayload = null
        pendingEncryptedBytes = null
        _ui.value = _ui.value.copy(restorePreview = null, needsRestorePassword = false)
    }

    private suspend fun buildBackupBytes(password: String?): BackupBuildResult = withContext(Dispatchers.IO) {
        val categories = _ui.value.selectedCategories
        val bookmarks = if (BackupCategory.BOOKMARKS in categories) {
            runCatching { bookmarkPersistence.loadAllSuspend() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val placements = if (BackupCategory.BOOKMARKS in categories) {
            runCatching { db.wave8BookmarkDao().placements() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val folderById = placements.associate { it.bookmarkId to it.folderId }

        val bookmarkRecords = bookmarks.map { b ->
            BookmarkRecord(
                id = b.id,
                tabId = b.tabId,
                title = b.title,
                url = b.sourceUrl,
                urlLabel = b.urlLabel,
                savedAtEpochMs = b.savedAtEpochMs,
                folderId = folderById[b.id],
            )
        }
        val folderRecords = if (BackupCategory.BOOKMARKS in categories) {
            db.wave8BookmarkDao().folders().map {
                BookmarkFolderRecord(id = it.id, parentId = it.parentId, name = it.name, position = it.position)
            }
        } else {
            emptyList()
        }
        val historyRecords = if (BackupCategory.HISTORY in categories) {
            runCatching { historyPersistence.loadAllSuspend() }.getOrDefault(emptyList()).map { h ->
                HistoryRecord(
                    id = h.id, tabId = h.tabId, title = h.title, url = h.sourceUrl,
                    urlLabel = h.urlLabel, visitedAtEpochMs = h.visitedAtEpochMs,
                )
            }
        } else {
            emptyList()
        }
        val siteRecords: List<SiteSettingRecord>
        val popupRecords: List<PopupExceptionRecord>
        if (BackupCategory.SITE_SETTINGS in categories) {
            siteRecords = siteControlStore.snapshotAll().map { s ->
                SiteSettingRecord(
                    site = s.site.value,
                    values = mapOf(
                        "protectionLevel" to s.protectionLevel.name,
                        "networkFilteringEnabled" to s.networkFilteringEnabled,
                        "cosmeticRulesEnabled" to s.cosmeticRulesEnabled,
                        "overlayNeutralizationEnabled" to s.overlayNeutralizationEnabled,
                        "javascript" to s.javascript.name,
                        "cookies" to s.cookies.name,
                        "notifications" to s.notifications.name,
                        "saveDataEnabled" to s.saveDataEnabled,
                        "webRtcBlocked" to s.webRtcBlocked,
                        "cameraPermission" to s.permissionDefaults?.camera?.name,
                        "microphonePermission" to s.permissionDefaults?.microphone?.name,
                        "locationPermission" to s.permissionDefaults?.location?.name,
                        "externalAppsPermission" to s.permissionDefaults?.externalApps?.name,
                    ),
                )
            }
            popupRecords = siteControlStore.savedPopupExceptions().map {
                PopupExceptionRecord(sourceSite = it.sourceSite.value, destinationOrigin = it.destinationOrigin)
            }
        } else {
            siteRecords = emptyList()
            popupRecords = emptyList()
        }

        val settings = if (BackupCategory.SETTINGS in categories) {
            runCatching { settingsBackup.snapshot() }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        val savedSources = if (BackupCategory.SAVED_PAGES in categories) {
            runCatching { savedPageStore.all() }.getOrDefault(emptyList()).map { p ->
                SavedPageSource(
                    record = SavedPageRecord(
                        id = p.id, title = p.title, fileName = p.fileName, urlLabel = p.urlLabel,
                        sourceUrl = p.sourceUrl, mimeType = p.mimeType, savedAtEpochMs = p.savedAtEpochMs,
                        sizeBytes = p.sizeBytes, readerMode = p.readerMode,
                    ),
                    readBytes = { readLocationBytes(p.locationUri) },
                )
            }
        } else {
            emptyList()
        }

        BackupEngine.build(
            categories = categories,
            createdAtEpochMs = System.currentTimeMillis(),
            bookmarks = bookmarkRecords,
            folders = folderRecords,
            history = historyRecords,
            siteSettings = siteRecords,
            popupExceptions = popupRecords,
            settings = settings,
            savedPages = savedSources,
            password = password,
        )
    }

    fun backupToLocalUri(uri: Uri, password: String?) {
        runWithBusy {
            if (_ui.value.selectedCategories.isEmpty()) {
                _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.EMPTY_SELECTION))
                return@runWithBusy
            }
            val result = buildBackupBytes(password)
            writeToUri(uri, result.bytes)
            setBackupResultStatus(result, uri.toString())
        }
    }

    fun backupToAppFolder(password: String?, isAutomatic: Boolean = false) {
        runWithBusy {
            if (_ui.value.selectedCategories.isEmpty()) {
                _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.EMPTY_SELECTION))
                return@runWithBusy
            }
            val dir = File(context.filesDir, "backups")
            val dest = LocalDirectoryBackupDestination(dir, overwriteAuto = _ui.value.overwriteAuto)
            val result = buildBackupBytes(password)
            val fileName = if (isAutomatic) {
                LocalDirectoryBackupDestination.AUTO_BACKUP_NAME
            } else {
                LocalDirectoryBackupDestination.timestampedFileName(System.currentTimeMillis())
            }
            val location = dest.write(fileName, result.bytes, isAutomatic = isAutomatic)
            setBackupResultStatus(result, location)
        }
    }

    fun backupToRest(baseUrl: String, token: String?, password: String?) {
        runWithBusy {
            if (_ui.value.selectedCategories.isEmpty()) {
                _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.EMPTY_SELECTION))
                return@runWithBusy
            }
            val dest = try {
                RestHttpBackupDestination(baseUrl.trim(), token?.takeIf { it.isNotBlank() })
            } catch (_: IllegalArgumentException) {
                _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.INVALID_REST_URL))
                return@runWithBusy
            }
            val result = buildBackupBytes(password)
            val fileName = LocalDirectoryBackupDestination.timestampedFileName(System.currentTimeMillis())
            try {
                val location = dest.write(fileName, result.bytes, isAutomatic = false)
                setBackupResultStatus(result, location)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.IO_FAILED))
            }
        }
    }

    private fun setBackupResultStatus(result: BackupBuildResult, location: String) {
        _ui.value = _ui.value.copy(
            status = if (result.incomplete) {
                BackupUiStatus.BackupIncomplete(result.skippedFiles, location)
            } else {
                BackupUiStatus.BackupComplete(location)
            },
        )
    }

    fun loadRestoreFileFromUri(uri: Uri) {
        runWithBusy {
            val bytes = runCatching { readUriBytes(uri) }.getOrNull()
            if (bytes == null || bytes.size > BackupCrypto.MAX_BACKUP_BYTES) {
                _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.IO_FAILED))
                return@runWithBusy
            }
            prepareRestore(bytes, password = null)
        }
    }

    /** Restores the newest backup written to the app-private backup folder (APP_FOLDER mode). */
    fun loadRestoreFromAppFolder() {
        runWithBusy {
            val dir = File(context.filesDir, "backups")
            val latest = dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".hdm8") }
                ?.maxByOrNull { it.lastModified() }
            val bytes = latest?.takeIf { it.length() <= BackupCrypto.MAX_BACKUP_BYTES }
                ?.let { runCatching { it.readBytes() }.getOrNull() }
            if (bytes == null) {
                _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.IO_FAILED))
                return@runWithBusy
            }
            prepareRestore(bytes, password = null)
        }
    }

    fun unlockPendingRestore(password: String) {
        runWithBusy {
            val encrypted = pendingEncryptedBytes
            if (encrypted != null) {
                prepareRestore(encrypted, password)
            }
        }
    }

    private suspend fun prepareRestore(bytes: ByteArray, password: String?) {
        try {
            val payload = BackupEngine.read(bytes, password)
            pendingRestorePayload = payload
            pendingEncryptedBytes = null
            _ui.value = _ui.value.copy(
                needsRestorePassword = false,
                restorePreview = RestorePreviewSummary(
                    createdAtEpochMs = payload.createdAtEpochMs,
                    categories = payload.categories,
                    itemCounts = payload.itemCounts(),
                    incomplete = payload.incomplete,
                    skippedFiles = payload.skippedFiles,
                ),
                restoreCategories = payload.categories,
                status = null,
            )
        } catch (e: BackupCrypto.BackupCryptoException) {
            when (e.reason) {
                BackupCrypto.FailureReason.PASSWORD_REQUIRED -> {
                    pendingEncryptedBytes = bytes
                    _ui.value = _ui.value.copy(
                        needsRestorePassword = true,
                        restorePreview = null,
                        status = BackupUiStatus.Error(BackupErrorKind.PASSWORD_REQUIRED),
                    )
                }
                BackupCrypto.FailureReason.WRONG_PASSWORD_OR_CORRUPT -> {
                    _ui.value = _ui.value.copy(
                        needsRestorePassword = pendingEncryptedBytes != null,
                        status = BackupUiStatus.Error(BackupErrorKind.WRONG_PASSWORD_OR_CORRUPT),
                    )
                }
                else -> {
                    _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.UNSUPPORTED_FILE))
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.UNSUPPORTED_FILE))
        }
    }

    /** Restores selected categories immediately into live stores (no app restart required). */
    fun restoreConfirmed() {
        val source = pendingRestorePayload ?: return
        runWithBusy {
            val filtered = BackupEngine.forRestore(source, _ui.value.restoreCategories)
            val restoredCounts = LinkedHashMap<BackupCategory, Int>()
            var failed = 0

            if (BackupCategory.BOOKMARKS in filtered.categories) {
                var count = 0
                try {
                    val dao = db.wave8BookmarkDao()
                    dao.clearPlacements()
                    dao.clearFolders()
                    // Replace bookmarks through BookmarkStore so both in-memory state and Room
                    // update immediately without requiring a restart.
                    bookmarkStore.clear()
                    val folderIds = filtered.folders.map { it.id }.toSet()
                    for (folder in filtered.folders) {
                        dao.upsertFolder(
                            BookmarkFolderEntity(folder.id, folder.parentId, folder.name, folder.position),
                        )
                    }
                    val idMap = HashMap<String, String>()
                    for (rec in filtered.bookmarks) {
                        val created = runCatching { bookmarkStore.add(rec.tabId, rec.url, rec.title) }.getOrNull()
                        if (created != null) {
                            idMap[rec.id] = created.id
                            count++
                        } else {
                            failed++
                        }
                    }
                    var position = 0
                    for (rec in filtered.bookmarks) {
                        val newBookmarkId = idMap[rec.id] ?: continue
                        val folderId = rec.folderId?.takeIf { it in folderIds }
                        if (folderId != null) {
                            dao.upsertPlacement(BookmarkPlacementEntity(newBookmarkId, folderId, position++))
                        }
                    }
                } catch (_: Exception) {
                    failed++
                }
                restoredCounts[BackupCategory.BOOKMARKS] = count
            }

            if (BackupCategory.HISTORY in filtered.categories) {
                var count = 0
                for (rec in filtered.history) {
                    val ok = runCatching {
                        historyPersistence.insert(
                            HistoryEntry(
                                id = rec.id,
                                tabId = rec.tabId.ifBlank { "restored" },
                                urlLabel = rec.urlLabel.ifBlank { UrlRedaction.hostLabel(rec.url) },
                                title = rec.title,
                                visitedAtEpochMs = rec.visitedAtEpochMs,
                                sourceUrl = rec.url,
                            ),
                        )
                    }.isSuccess
                    if (ok) count++ else failed++
                }
                restoredCounts[BackupCategory.HISTORY] = count
            }

            if (BackupCategory.SITE_SETTINGS in filtered.categories) {
                var count = 0
                for (rec in filtered.siteSettings) {
                    val ok = runCatching {
                        siteControlStore.update(SiteKey(rec.site)) { current -> applySiteValues(current, rec.values) }
                    }.isSuccess
                    if (ok) count++ else failed++
                }
                for (popup in filtered.popupExceptions) {
                    val saved = runCatching {
                        siteControlStore.savePopupException(SiteKey(popup.sourceSite), popup.destinationOrigin)
                    }.getOrNull()
                    if (saved != null) count++ else failed++
                }
                restoredCounts[BackupCategory.SITE_SETTINGS] = count
            }

            if (BackupCategory.SETTINGS in filtered.categories) {
                val restored = runCatching { settingsBackup.restore(filtered.settings) }
                val n = restored.getOrDefault(0)
                failed += (filtered.settings.size - n).coerceAtLeast(0)
                restoredCounts[BackupCategory.SETTINGS] = n
            }

            if (BackupCategory.SAVED_PAGES in filtered.categories) {
                var count = 0
                for (rec in filtered.savedPages) {
                    val bytes = BackupEngine.decodeSavedContent(rec)
                    val ok = bytes != null && restoreSavedPage(rec, bytes)
                    if (ok) count++ else failed++
                }
                restoredCounts[BackupCategory.SAVED_PAGES] = count
            }

            val evaluation = BackupEngine.evaluateRestore(source, restoredCounts, failed)
            pendingRestorePayload = null
            _ui.value = _ui.value.copy(
                restorePreview = null,
                status = if (evaluation.isFullSuccess) {
                    BackupUiStatus.RestoreComplete(evaluation.restoredCounts.values.sum())
                } else {
                    BackupUiStatus.RestoreIncomplete(evaluation.failedItems, evaluation.skippedFileCount)
                },
            )
        }
    }

    private suspend fun restoreSavedPage(rec: SavedPageRecord, bytes: ByteArray): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val ext = if (rec.mimeType.equals("application/pdf", ignoreCase = true)) "pdf" else "html"
                val taken = savedPageStore.all().map { it.fileName }
                val fileName = SavedPageFilenamePolicy.filename(rec.title, ext, taken)
                val treeString = prefs.getString("saved_pages_tree_uri", null)
                var writtenLocation: String? = null
                if (treeString != null) {
                    writtenLocation = runCatching {
                        val treeUri = Uri.parse(treeString)
                        val parentDoc = DocumentsContract.buildDocumentUriUsingTree(
                            treeUri, DocumentsContract.getTreeDocumentId(treeUri),
                        )
                        val docUri = DocumentsContract.createDocument(context.contentResolver, parentDoc, rec.mimeType, fileName)
                        if (docUri != null) {
                            context.contentResolver.openOutputStream(docUri, "w")?.use { it.write(bytes) } ?: return@runCatching null
                            docUri.toString()
                        } else {
                            null
                        }
                    }.getOrNull()
                }
                val location = writtenLocation ?: run {
                    val dir = File(context.filesDir, "completed_downloads/saved_pages").apply { mkdirs() }
                    val file = File(dir, fileName)
                    file.writeBytes(bytes)
                    Uri.fromFile(file).toString()
                }
                savedPageStore.save(
                    SavedPage(
                        id = rec.id.ifBlank { java.util.UUID.randomUUID().toString() },
                        title = rec.title, fileName = fileName, locationUri = location,
                        urlLabel = rec.urlLabel, mimeType = rec.mimeType, savedAtEpochMs = rec.savedAtEpochMs,
                        sizeBytes = bytes.size.toLong(), readerMode = rec.readerMode, sourceUrl = rec.sourceUrl,
                    ),
                )
                true
            }.getOrDefault(false)
        }

    private fun applySiteValues(
        current: com.hyperdm.browser.manage.SiteControlState,
        values: Map<String, Any?>,
    ): com.hyperdm.browser.manage.SiteControlState {
        val perms = SitePermissionDefaults(
            camera = enumOr(SitePermissionDecision.ASK, values["cameraPermission"]),
            microphone = enumOr(SitePermissionDecision.ASK, values["microphonePermission"]),
            location = enumOr(SitePermissionDecision.ASK, values["locationPermission"]),
            externalApps = enumOr(SitePermissionDecision.ASK, values["externalAppsPermission"]),
        )
        val hasAnyPermissionValue = listOf(
            "cameraPermission", "microphonePermission", "locationPermission", "externalAppsPermission",
        ).any { values[it] is String }
        return current.copy(
            protectionLevel = enumOr(current.protectionLevel, values["protectionLevel"]),
            networkFilteringEnabled = values["networkFilteringEnabled"] as? Boolean ?: current.networkFilteringEnabled,
            cosmeticRulesEnabled = values["cosmeticRulesEnabled"] as? Boolean ?: current.cosmeticRulesEnabled,
            overlayNeutralizationEnabled = values["overlayNeutralizationEnabled"] as? Boolean ?: current.overlayNeutralizationEnabled,
            javascript = enumOr(current.javascript, values["javascript"]),
            cookies = enumOr(current.cookies, values["cookies"]),
            notifications = enumOr(current.notifications, values["notifications"]),
            saveDataEnabled = values["saveDataEnabled"] as? Boolean ?: current.saveDataEnabled,
            webRtcBlocked = values["webRtcBlocked"] as? Boolean ?: current.webRtcBlocked,
            permissionDefaults = if (hasAnyPermissionValue) perms else current.permissionDefaults,
        )
    }

    private inline fun <reified T : Enum<T>> enumOr(fallback: T, raw: Any?): T =
        (raw as? String)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: fallback

    private fun readLocationBytes(locationUri: String): ByteArray? {
        return if (locationUri.startsWith("content://")) {
            context.contentResolver.openInputStream(Uri.parse(locationUri))?.use { it.readBytes() }
        } else {
            val path = if (locationUri.startsWith("file://")) Uri.parse(locationUri).path.orEmpty() else locationUri
            val file = File(path)
            if (file.isFile && file.canRead()) file.readBytes() else null
        }
    }

    private fun readUriBytes(uri: Uri): ByteArray? =
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }

    private fun writeToUri(uri: Uri, bytes: ByteArray) {
        val out = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: context.contentResolver.openOutputStream(uri, "w")
            ?: throw java.io.IOException("Unable to open backup output")
        out.use { stream -> stream.write(bytes) }
    }

    private fun runWithBusy(block: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.value = _ui.value.copy(busy = true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                _ui.value = _ui.value.copy(status = BackupUiStatus.Error(BackupErrorKind.IO_FAILED))
            } finally {
                _ui.value = _ui.value.copy(busy = false)
            }
        }
    }

    companion object {
        private const val KEY_OVERWRITE_AUTO = "overwrite_auto_backup"
    }
}
