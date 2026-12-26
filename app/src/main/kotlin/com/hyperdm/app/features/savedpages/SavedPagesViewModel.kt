package com.hyperdm.app.features.savedpages

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.features.pdf.PdfExporter
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.storage.database.HyperDatabase
import com.hyperdm.storage.savedpages.HtmlEntities
import com.hyperdm.storage.savedpages.HtmlTextExtractor
import com.hyperdm.storage.savedpages.RoomSavedPageStore
import com.hyperdm.storage.savedpages.SavedPage
import com.hyperdm.storage.savedpages.SavedPageArchive
import com.hyperdm.storage.savedpages.SavedPageFilenamePolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject

data class ReaderContent(val title: String, val text: String)

data class SavedPageNotice(val kind: Kind, val count: Int = 0) {
    enum class Kind { SAVED_HTML, SAVED_PDF, FAILED, DELETED, IMPORTED }
}

data class SavedPagesUiState(
    val pages: List<SavedPage> = emptyList(),
    val loading: Boolean = true,
    val locationTreeUri: String? = null,
    val reader: ReaderContent? = null,
    val busy: Boolean = false,
    val notice: SavedPageNotice? = null,
)

@HiltViewModel
class SavedPagesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    db: HyperDatabase,
) : ViewModel() {

    private val store = RoomSavedPageStore(db.savedPageDao())
    private val prefs = context.getSharedPreferences("wave8_prefs", Context.MODE_PRIVATE)
    private val _ui = MutableStateFlow(
        SavedPagesUiState(locationTreeUri = prefs.getString(KEY_TREE_URI, null)),
    )
    val ui: StateFlow<SavedPagesUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) { reloadInternal() }
    }

    suspend fun reload() = withContext(Dispatchers.IO) { reloadInternal() }

    private suspend fun reloadInternal() {
        val pages = runCatching { store.all() }.getOrDefault(emptyList())
        _ui.value = _ui.value.copy(
            pages = pages,
            loading = false,
            locationTreeUri = prefs.getString(KEY_TREE_URI, null),
        )
    }

    fun consumeNotice() {
        _ui.value = _ui.value.copy(notice = null)
    }

    fun closeReader() {
        _ui.value = _ui.value.copy(reader = null)
    }

    /** Sets a custom SAF folder for saved pages (2.18.14, 2.25.2). */
    fun setLocationTree(uri: Uri?) {
        val resolver = context.contentResolver
        if (uri != null) {
            runCatching {
                resolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            prefs.edit().putString(KEY_TREE_URI, uri.toString()).apply()
        } else {
            prefs.edit().remove(KEY_TREE_URI).apply()
        }
        _ui.value = _ui.value.copy(locationTreeUri = uri?.toString())
    }

    /** Saves raw page HTML (or a reader snapshot) under a title-based sanitized filename. */
    fun saveHtml(title: String, sourceUrl: String, bodyHtml: String, readerMode: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val urlLabel = UrlRedaction.hostLabel(sourceUrl)
                val document = SavedPageArchive.wrapDocument(title.ifBlank { urlLabel }, bodyHtml, urlLabel)
                val bytes = document.toByteArray(Charsets.UTF_8)
                val mime = "text/html"
                val fileName = SavedPageFilenamePolicy.htmlFilename(title, store.all().map { it.fileName })
                val target = writeNewFile(fileName, mime, bytes)
                    ?: error("Unable to write saved page")
                store.save(
                    SavedPage(
                        id = UUID.randomUUID().toString(),
                        title = title.ifBlank { urlLabel },
                        fileName = target.first,
                        locationUri = target.second,
                        urlLabel = urlLabel,
                        mimeType = mime,
                        savedAtEpochMs = System.currentTimeMillis(),
                        sizeBytes = bytes.size.toLong(),
                        readerMode = readerMode,
                        sourceUrl = sourceUrl,
                    ),
                )
            }.isSuccess
            withContext(Dispatchers.Main) {
                _ui.value = _ui.value.copy(
                    notice = SavedPageNotice(if (ok) SavedPageNotice.Kind.SAVED_HTML else SavedPageNotice.Kind.FAILED),
                )
            }
            reloadInternal()
        }
    }

    /** Exports text content to PDF under a title-based sanitized filename (2.18.13, 2.25.5). */
    fun savePdf(title: String, sourceUrl: String, textContent: String) {
        viewModelScope.launch(Dispatchers.IO) { savePdfInternal(title, sourceUrl, textContent) }
    }

    private suspend fun savePdfInternal(title: String, sourceUrl: String, textContent: String): Boolean {
        val result = runCatching {
            val urlLabel = UrlRedaction.hostLabel(sourceUrl)
            val fileName = SavedPageFilenamePolicy.pdfFilename(title, store.all().map { it.fileName })
            val buffer = java.io.ByteArrayOutputStream()
            PdfExporter.writePdf(buffer, title.ifBlank { urlLabel }, textContent)
            val bytes = buffer.toByteArray()
            val mime = "application/pdf"
            val target = writeNewFile(fileName, mime, bytes) ?: error("Unable to write PDF")
            store.save(
                SavedPage(
                    id = UUID.randomUUID().toString(),
                    title = title.ifBlank { urlLabel },
                    fileName = target.first,
                    locationUri = target.second,
                    urlLabel = urlLabel,
                    mimeType = mime,
                    savedAtEpochMs = System.currentTimeMillis(),
                    sizeBytes = bytes.size.toLong(),
                    readerMode = false,
                    sourceUrl = sourceUrl,
                ),
            )
            true
        }.getOrDefault(false)
        withContext(Dispatchers.Main) {
            _ui.value = _ui.value.copy(
                notice = SavedPageNotice(if (result) SavedPageNotice.Kind.SAVED_PDF else SavedPageNotice.Kind.FAILED),
            )
        }
        reloadInternal()
        return result
    }

    /** Converts a saved HTML page to a PDF sibling and opens nothing automatically. */
    fun exportSavedPageAsPdf(page: SavedPage) {
        viewModelScope.launch(Dispatchers.IO) {
            val html = runCatching { readLocation(page.locationUri).bufferedReader().use { it.readText() } }.getOrNull()
            if (html == null) {
                withContext(Dispatchers.Main) {
                    _ui.value = _ui.value.copy(notice = SavedPageNotice(SavedPageNotice.Kind.FAILED))
                }
                return@launch
            }
            savePdfInternal(page.title, page.sourceUrl, HtmlTextExtractor.plainText(html))
        }
    }

    /** Imports an HTML file picked from SAF into the saved pages list. */
    fun importFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.use { input ->
                    val bytes = input.readBytes()
                    require(bytes.size <= MAX_HTML_BYTES) { "File too large" }
                    bytes.toString(Charsets.UTF_8)
                } ?: error("Unreadable HTML")
                val displayName = queryDisplayName(uri) ?: "saved-page"
                val title = TITLE_TAG.find(raw)?.groupValues?.get(1)?.let { HtmlEntities.decode(it).trim() }
                    ?.takeIf { it.isNotBlank() }
                    ?: displayName.substringBeforeLast('.').ifBlank { displayName }
                saveHtml(title, "", raw, readerMode = false)
                true
            }.getOrDefault(false)
            if (!ok) {
                withContext(Dispatchers.Main) {
                    _ui.value = _ui.value.copy(notice = SavedPageNotice(SavedPageNotice.Kind.FAILED))
                }
            }
        }
    }

    fun openReader(page: SavedPage) {
        viewModelScope.launch(Dispatchers.IO) {
            val text = runCatching {
                readLocation(page.locationUri).bufferedReader().use { input ->
                    val raw = input.readText()
                    if (page.mimeType.equals("application/pdf", ignoreCase = true)) {
                        raw.take(MAX_READER_CHARS)
                    } else {
                        HtmlTextExtractor.plainText(raw).take(MAX_READER_CHARS)
                    }
                }
            }.getOrNull()
            withContext(Dispatchers.Main) {
                if (text != null) {
                    _ui.value = _ui.value.copy(reader = ReaderContent(page.title, text))
                } else {
                    _ui.value = _ui.value.copy(notice = SavedPageNotice(SavedPageNotice.Kind.FAILED))
                }
            }
        }
    }

    fun deleteSelected(ids: List<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val targets = store.all().filter { it.id in ids.toSet() }
            targets.forEach { deleteLocation(it.locationUri) }
            store.delete(ids)
            withContext(Dispatchers.Main) {
                _ui.value = _ui.value.copy(notice = SavedPageNotice(SavedPageNotice.Kind.DELETED, targets.size))
            }
            reloadInternal()
        }
    }

    /** Opens a fresh input stream for a content://, file://, or plain file-path location. */
    fun readLocation(locationUri: String): InputStream {
        return if (locationUri.startsWith("content://")) {
            context.contentResolver.openInputStream(Uri.parse(locationUri))
                ?: throw java.io.IOException("Cannot open saved page")
        } else {
            val path = if (locationUri.startsWith("file://")) {
                Uri.parse(locationUri).path.orEmpty()
            } else {
                locationUri
            }
            FileInputStream(File(path))
        }
    }

    private fun writeNewFile(fileName: String, mimeType: String, bytes: ByteArray): Pair<String, String>? {
        val treeString = prefs.getString(KEY_TREE_URI, null)
        if (treeString != null) {
            val treeUri = Uri.parse(treeString)
            val written = runCatching {
                val parentDoc = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri,
                    DocumentsContract.getTreeDocumentId(treeUri),
                )
                val docUri = DocumentsContract.createDocument(context.contentResolver, parentDoc, mimeType, fileName)
                    ?: return@runCatching null
                openOutput(docUri)?.use { out -> out.write(bytes) } ?: return@runCatching null
                fileName to docUri.toString()
            }.getOrNull()
            if (written != null) return written
            // Fall through to app-internal storage if the persisted tree grant was revoked.
        }
        val dir = defaultDirectory()
        dir.mkdirs()
        val file = File(dir, fileName)
        return runCatching {
            file.writeBytes(bytes)
            fileName to Uri.fromFile(file).toString()
        }.getOrNull()
    }

    private fun openOutput(uri: Uri): OutputStream? {
        return runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: runCatching { context.contentResolver.openOutputStream(uri, "w") }.getOrNull()
    }

    private fun deleteLocation(locationUri: String) {
        runCatching {
            if (locationUri.startsWith("content://")) {
                val uri = Uri.parse(locationUri)
                if (!DocumentsContract.deleteDocument(context.contentResolver, uri)) {
                    context.contentResolver.delete(uri, null, null)
                }
            } else {
                val path = if (locationUri.startsWith("file://")) {
                    Uri.parse(locationUri).path.orEmpty()
                } else {
                    locationUri
                }
                File(path).delete()
            }
        }
    }

    private fun defaultDirectory(): File =
        File(context.filesDir, "completed_downloads/saved_pages")

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf("_display_name"), null, null, null)?.use { c ->
            val idx = c.getColumnIndex("_display_name")
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull()

    companion object {
        private const val KEY_TREE_URI = "saved_pages_tree_uri"
        private const val MAX_HTML_BYTES = 16 * 1024 * 1024
        private const val MAX_READER_CHARS = 500_000
        private val TITLE_TAG = Regex("<title\\b[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
    }
}
