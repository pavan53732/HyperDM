package com.hyperdm.storage.media

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.hyperdm.storage.media.DestinationSelector.MediaStoreCollection.DOWNLOADS
import com.hyperdm.storage.media.DestinationSelector.MediaStoreCollection.VIDEOS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * MediaStore-backed destination (API 29+).
 *
 * Publication follows the official pending-item pattern: insert a row with
 * `IS_PENDING=1` (invisible to other apps, exclusive to us), write the bytes through
 * `openOutputStream`, then clear `IS_PENDING` to make the file visible. The copy is
 * byte-identical and the byte count is verified against [PublicationRequest.expectedBytes].
 *
 * Interruption safety: if the copy fails or is cancelled, the pending row is deleted and
 * the exception is rethrown, so no partial file is ever published. [recover] reconciles a
 * row left pending by a process death: a pending row is deleted (abandoned staging), a
 * visible row is reported as complete.
 *
 * See https://developer.android.com/training/data-storage/shared/media (pending status,
 * RELATIVE_PATH) and https://developer.android.com/reference/android/provider/MediaStore.Downloads
 * (collection available since API 29).
 */
class MediaStoreDestination(
    private val context: Context,
    private val collection: DestinationSelector.MediaStoreCollection = DOWNLOADS,
) : StorageDestination {

    override val key: String
        get() = "mediastore:" + when (collection) {
            DOWNLOADS -> "downloads"
            VIDEOS -> "videos"
        }

    override suspend fun publish(
        source: File,
        request: PublicationRequest,
        stage: suspend (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        requireApiOrThrow()
        val resolver = context.contentResolver
        val displayName = FilenameSanitizer.sanitize(request.fileName)
        val mimeType = request.mimeType ?: MimeTypes.inferForName(displayName, platformMimeLookup())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath(request.subdirectory))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collectionUri(), values)
            ?: throw IOException("Could not create a MediaStore row for $displayName")
        try {
            stage(uri.toString())
            copyBytes(source, resolver, uri)
            if (request.expectedBytes >= 0 && source.length() != request.expectedBytes) {
                throw IOException("Source changed while publishing")
            }
            clearPending(resolver, uri)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            if (e is CancellationException) throw e
            throw e
        }
        uri.toString()
    }

    override suspend fun recover(uri: String, expectedBytes: Long): Boolean =
        withContext(Dispatchers.IO) {
            requireApiOrThrow()
            val resolver = context.contentResolver
            val destination = Uri.parse(uri)
            val row = runCatching {
                resolver.query(
                    destination,
                    arrayOf(MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) to cursor.getLong(1) else null
                }
            }.getOrNull()
            when {
                row == null -> false // row gone; nothing to clean up
                row.first == 0 -> expectedBytes <= 0 || row.second == expectedBytes // visible
                else -> {
                    resolver.delete(destination, null, null)
                    false
                }
            }
        }

    private suspend fun copyBytes(source: File, resolver: ContentResolver, uri: Uri) {
        val context = currentCoroutineContext()
        resolver.openOutputStream(uri)?.use { output ->
            source.inputStream().use { input ->
                ByteStreamCopy.copy(input, output, onCheckpoint = { context.ensureActive() })
            }
        } ?: throw IOException("Could not open the MediaStore destination stream")
    }

    private fun clearPending(resolver: ContentResolver, uri: Uri) {
        val visible = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (resolver.update(uri, visible, null, null) != 1) {
            throw IOException("Could not make the download visible")
        }
    }

    private fun collectionUri(): Uri = when (collection) {
        DOWNLOADS -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
        VIDEOS -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    }

    private fun relativePath(subdirectory: String?): String {
        val base = when (collection) {
            DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
            VIDEOS -> Environment.DIRECTORY_MOVIES
        }
        val sub = subdirectory
            ?.split('/')
            ?.filter { it.isNotBlank() }
            ?.joinToString("/") { FilenameSanitizer.sanitize(it) }
            ?.takeIf { it.isNotBlank() }
        return if (sub == null) "$base/HyperDM" else "$base/HyperDM/$sub"
    }

    private fun requireApiOrThrow() {
        check(Build.VERSION.SDK_INT >= DestinationSelector.API_MEDIASTORE_DOWNLOADS) {
            "MediaStoreDestination requires API 29+; use DestinationSelector for lower APIs"
        }
    }

    private fun platformMimeLookup(): (String) -> String? = { extension ->
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
    }
}
