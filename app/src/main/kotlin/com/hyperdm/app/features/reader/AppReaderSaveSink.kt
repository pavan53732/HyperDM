package com.hyperdm.app.features.reader

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.hyperdm.browser.reader.ReaderSaveOutcome
import com.hyperdm.browser.reader.ReaderSaveRequest
import com.hyperdm.browser.reader.ReaderSaveSink
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.storage.savedpages.SavedPage
import com.hyperdm.storage.savedpages.SavedPageArchive
import com.hyperdm.storage.savedpages.SavedPageFilenamePolicy
import com.hyperdm.storage.savedpages.SavedPageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.UUID

/**
 * Reader "save to library" app adapter (W14-08/W14-11 glue): persists a sanitized Reader document
 * into the same saved-pages store and folder used by the Saved Pages screen.
 *
 * The file is written into the user's saved-pages SAF folder (`wave8_prefs` key
 * `saved_pages_tree_uri`) when one is set and the persisted grant still works, otherwise into
 * app-private `filesDir/completed_downloads/saved_pages`. Only the redacted host label is kept as
 * metadata; the raw source URL is stored on the record for opening, never logged.
 */
class AppReaderSaveSink(
    context: Context,
    private val store: SavedPageStore,
) : ReaderSaveSink {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override suspend fun save(request: ReaderSaveRequest): ReaderSaveOutcome = withContext(Dispatchers.IO) {
        try {
            val existing = store.all()
            val sourceUrl = request.sourceUrl.orEmpty()
            if (sourceUrl.isNotBlank() &&
                existing.any { it.readerMode && it.sourceUrl == sourceUrl }
            ) {
                return@withContext ReaderSaveOutcome.AlreadySaved
            }
            val urlLabel = UrlRedaction.hostLabel(sourceUrl)
            val title = request.title.ifBlank { urlLabel.ifBlank { DEFAULT_TITLE } }
            val document = SavedPageArchive.wrapDocument(title, request.sanitizedHtml, urlLabel)
            val bytes = document.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_HTML_BYTES) {
                return@withContext ReaderSaveOutcome.Failed("too-large")
            }
            val fileName = SavedPageFilenamePolicy.htmlFilename(title, existing.map { it.fileName })
            val target = writeNewFile(fileName, MIME_HTML, bytes)
                ?: return@withContext ReaderSaveOutcome.Failed("write-failed")
            store.save(
                SavedPage(
                    id = UUID.randomUUID().toString(),
                    title = title,
                    fileName = target.first,
                    locationUri = target.second,
                    urlLabel = urlLabel,
                    mimeType = MIME_HTML,
                    savedAtEpochMs = request.savedAtMillis,
                    sizeBytes = bytes.size.toLong(),
                    readerMode = true,
                    sourceUrl = sourceUrl,
                ),
            )
            ReaderSaveOutcome.Saved
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: RuntimeException) {
            ReaderSaveOutcome.Failed("write-failed")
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
                val docUri = DocumentsContract.createDocument(
                    appContext.contentResolver,
                    parentDoc,
                    mimeType,
                    fileName,
                ) ?: return@runCatching null
                openOutput(docUri)?.use { out -> out.write(bytes) } ?: return@runCatching null
                fileName to docUri.toString()
            }.getOrNull()
            if (written != null) return written
            // Fall through to app-private storage if the persisted tree grant was revoked.
        }
        val dir = File(appContext.filesDir, DEFAULT_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val file = File(dir, fileName)
        return runCatching {
            file.writeBytes(bytes)
            fileName to Uri.fromFile(file).toString()
        }.getOrNull()
    }

    private fun openOutput(uri: Uri): OutputStream? =
        runCatching { appContext.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: runCatching { appContext.contentResolver.openOutputStream(uri, "w") }.getOrNull()

    private companion object {
        const val PREFS_NAME = "wave8_prefs"
        const val KEY_TREE_URI = "saved_pages_tree_uri"
        const val MIME_HTML = "text/html"
        const val DEFAULT_TITLE = "Saved page"
        const val DEFAULT_DIR = "completed_downloads/saved_pages"
        const val MAX_HTML_BYTES = 16 * 1024 * 1024
    }
}
