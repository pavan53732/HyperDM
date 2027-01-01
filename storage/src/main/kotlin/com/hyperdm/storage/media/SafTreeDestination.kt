package com.hyperdm.storage.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import com.hyperdm.downloads.DestinationUnavailableException
import com.hyperdm.downloads.DownloadConflict
import com.hyperdm.downloads.DownloadStoragePolicy
import com.hyperdm.downloads.DownloadVolumeKind
import com.hyperdm.downloads.DuplicateConflictAction
import com.hyperdm.downloads.FAT32_MAX_FILE_BYTES
import com.hyperdm.downloads.OversizeFileException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Storage Access Framework destination: a document tree the user selected with
 * `ACTION_OPEN_DOCUMENT_TREE`.
 *
 * Usage: after the picker returns the tree, call [persistPermission] so the grant
 * survives restarts, and verify with [hasPermission] before publishing. The user can
 * revoke the grant at any time; [hasPermission] then returns false and the app must
 * prompt for a new destination (see the architecture's "Storage destinations and
 * permissions" acceptance test).
 *
 * Publication creates a document with [DocumentsContract.createDocument], writes the
 * bytes, and closes the stream. A provider may expose the document to other apps while
 * the copy is in progress, so the job is only complete after the stream closes
 * successfully; on failure the partially written document is deleted when the provider
 * permits it.
 *
 * See https://developer.android.com/training/data-storage/shared/documents-files
 */
class SafTreeDestination(
    private val context: Context,
    private val treeUri: Uri,
) : StorageDestination {

    override val key: String
        get() = "saf:" + treeUri

    /** Persists the tree grant so it survives process and device restarts. */
    fun persistPermission() {
        context.contentResolver.takePersistableUriPermission(treeUri, GRANT_FLAGS)
    }

    /** True when the tree grant is still present with read+write access. */
    fun hasPermission(): Boolean =
        context.contentResolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission && it.isWritePermission
        }

    override suspend fun publish(
        source: File,
        request: PublicationRequest,
        stage: suspend (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        if (!hasPermission()) {
            throw DestinationUnavailableException(
                "Storage access was revoked; choose a new destination",
            )
        }
        val displayName = FilenameSanitizer.sanitize(request.fileName)
        oversizeReason(request.expectedBytes)?.let { throw OversizeFileException(it) }
        if (request.conflictAction == DuplicateConflictAction.OVERWRITE) {
            findConflicts(displayName).forEach { delete(context, Uri.parse(it.handle)) }
        }
        val mimeType = request.mimeType ?: MimeTypes.inferForName(displayName, null)
        // createDocument takes the tree's *document* URI; a bare tree URI is rejected by
        // the DocumentsProvider ("Invalid URI").
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val document = DocumentsContract.createDocument(context.contentResolver, parent, mimeType, displayName)
            ?: throw IOException("Could not create a document in the selected folder")
        try {
            stage(document.toString())
            copyBytes(source, document)
            if (request.expectedBytes >= 0 && source.length() != request.expectedBytes) {
                throw IOException("Source changed while publishing")
            }
        } catch (e: Throwable) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, document) }
            if (e is CancellationException) throw e
            throw e
        }
        document.toString()
    }

    suspend fun findConflicts(rawName: String): List<DownloadConflict> = withContext(Dispatchers.IO) {
        val name = FilenameSanitizer.sanitize(rawName)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val matches = mutableListOf<DownloadConflict>()
        runCatching {
            context.contentResolver.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (!name.equals(cursor.getString(1), ignoreCase = true)) continue
                    val id = cursor.getString(0)
                    val document = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    matches += DownloadConflict(name, cursor.getLong(2).coerceAtLeast(0L), document.toString())
                }
            }
        }
        matches
    }

    /** Rejects only a destination positively identified as FAT32/vfat; unknown volumes are not guessed. */
    fun oversizeReason(expectedBytes: Long): String? {
        if (expectedBytes <= FAT32_MAX_FILE_BYTES) return null
        val volumeId = runCatching {
            DocumentsContract.getTreeDocumentId(treeUri).substringBefore(':')
        }.getOrNull() ?: return null
        if (volumeId.equals("primary", ignoreCase = true)) return null
        val manager = context.getSystemService(StorageManager::class.java)
        val volume = manager?.storageVolumes?.firstOrNull { it.uuid.equals(volumeId, ignoreCase = true) }
        val directory = (
            if (Build.VERSION.SDK_INT >= 29) volume?.directory
            else sequenceOf(volumeId, volumeId.uppercase())
                .flatMap { id -> sequenceOf(File("/storage/$id"), File("/mnt/media_rw/$id")) }
                .firstOrNull { it.exists() }
            ) ?: File("/storage/$volumeId")
        val isVfat = runCatching {
            File("/proc/mounts").useLines { lines ->
                lines.any { line ->
                    val fields = line.split(' ')
                    fields.size >= 3 && fields[0] != "tmpfs" &&
                        (fields[1] == directory.absolutePath || directory.absolutePath.startsWith(fields[1] + "/") ||
                            fields[1].contains(volumeId, ignoreCase = true)) &&
                        fields[2].equals("vfat", ignoreCase = true)
                }
            }
        }.getOrDefault(false)
        return DownloadStoragePolicy.oversizeReason(
            if (isVfat) DownloadVolumeKind.FAT32 else DownloadVolumeKind.UNKNOWN,
            expectedBytes,
        )
    }

    override suspend fun recover(uri: String, expectedBytes: Long): Boolean =
        withContext(Dispatchers.IO) {
            val document = Uri.parse(uri)
            val size = runCatching {
                context.contentResolver.openFileDescriptor(document, "r")?.use { it.statSize }
            }.getOrNull() ?: return@withContext false
            // SAF exposes no pending flag, so the expected size is the only proof that the
            // copy finished. Without it, never claim completion.
            if (expectedBytes <= 0) return@withContext false
            if (size == expectedBytes) return@withContext true
            // Some providers report -1 for an unknown size. That is not proof of a truncated
            // copy, so leave the document alone and let the job retry instead of deleting it.
            if (size < 0L) return@withContext false
            // An interrupted publication left a truncated document: delete it so it never
            // looks like a finished download, and let the job fail so the user can retry.
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, document) }
            false
        }

    companion object {
        /** Flags to request and persist when the picker returns the tree. */
        const val GRANT_FLAGS: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

        fun delete(context: Context, uri: Uri): Boolean = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
    }

    private suspend fun copyBytes(source: File, document: Uri) {
        val coroutineContext = currentCoroutineContext()
        this.context.contentResolver.openOutputStream(document)?.use { output ->
            source.inputStream().use { input ->
                ByteStreamCopy.copy(input, output, onCheckpoint = { coroutineContext.ensureActive() })
            }
        } ?: throw IOException("Could not open the document for writing")
    }
}
