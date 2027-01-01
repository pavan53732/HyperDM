package com.hyperdm.storage.files

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.hyperdm.downloads.DownloadConflict
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DuplicateConflictAction
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.storage.media.FilenameSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/** Publishes finished downloads using a pending MediaStore row or an app-private file. */
class MediaStorePublisher(private val context: Context) : OutputPublisher {

    override suspend fun publish(
        tempFile: File,
        job: DownloadJob,
        stage: suspend (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val displayName = publishName(job.fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishMediaStore(job, displayName, tempFile, stage)
        } else {
            publishPrivate(job, displayName, tempFile, stage)
        }
    }

    override suspend fun recover(uri: String, expectedBytes: Long): Boolean =
        withContext(Dispatchers.IO) {
            val destination = Uri.parse(uri)
            val resolver = context.contentResolver
            if (destination.authority == providerAuthority) {
                // The private path publishes with an atomic move, so an existing file is
                // complete; still cross-check the size when the job knows it.
                return@withContext try {
                    resolver.openFileDescriptor(destination, "r")?.use { descriptor ->
                        descriptor.statSize > 0 &&
                            (expectedBytes <= 0 || descriptor.statSize == expectedBytes)
                    } ?: false
                } catch (_: java.io.FileNotFoundException) {
                    false
                }
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                destination.authority != MediaStore.AUTHORITY
            ) {
                return@withContext false
            }
            val row = resolver.query(
                destination,
                arrayOf(MediaStore.Downloads.IS_PENDING, MediaStore.Downloads.SIZE),
                null,
                null,
                null,
            )?.use {
                if (it.moveToFirst()) it.getInt(0) to it.getLong(1) else null
            } ?: return@withContext false
            val (pending, size) = row
            if (pending == 0) {
                return@withContext expectedBytes <= 0 || size == expectedBytes
            }
            // An unpublished staging row is abandoned: remove it rather than expose it.
            resolver.delete(destination, null, null)
            false
        }

    override suspend fun findConflicts(job: DownloadJob): List<DownloadConflict> = withContext(Dispatchers.IO) {
        val name = publishName(job.fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val found = mutableListOf<DownloadConflict>()
            val resolver = context.contentResolver
            runCatching {
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE),
                    "${MediaStore.Downloads.RELATIVE_PATH}=?",
                    arrayOf("${Environment.DIRECTORY_DOWNLOADS}/HyperDM/"),
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        if (!name.equals(cursor.getString(1), ignoreCase = true)) continue
                        val id = cursor.getLong(0)
                        found += DownloadConflict(
                            fileName = cursor.getString(1) ?: name,
                            sizeBytes = cursor.getLong(2).coerceAtLeast(0L),
                            handle = android.content.ContentUris.withAppendedId(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI, id,
                            ).toString(),
                        )
                    }
                }
            }
            found
        } else {
            val file = File(privateDirectory(), name)
            if (file.isFile) {
                val uri = FileProvider.getUriForFile(context, providerAuthority, file).toString()
                listOf(DownloadConflict(name, file.length(), uri))
            } else {
                emptyList()
            }
        }
    }

    override suspend fun delete(uri: String): Boolean = withContext(Dispatchers.IO) {
        val parsed = Uri.parse(uri)
        when (parsed.authority) {
            MediaStore.AUTHORITY -> context.contentResolver.delete(parsed, null, null) > 0
            providerAuthority -> File(privateDirectory(), parsed.lastPathSegment ?: return@withContext false).delete()
            else -> false
        }
    }

    private suspend fun publishMediaStore(
        job: DownloadJob,
        name: String,
        file: File,
        stage: suspend (String) -> Unit,
    ): String {
        val resolver = context.contentResolver
        reconcileStalePending(resolver, name)
        if (job.options.conflictAction == DuplicateConflictAction.OVERWRITE) {
            findConflicts(job).forEach { runCatching { context.contentResolver.delete(Uri.parse(it.handle), null, null) } }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType(name))
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/HyperDM")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create download")
        try {
            stage(uri.toString())
            val written = resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("Could not open download destination")
            // A short write must never be published as a complete, visible download: throw so the
            // catch block deletes the pending row and the job fails instead.
            val expected = file.length()
            if (written != expected) {
                throw IOException("Incomplete download: wrote $written of $expected bytes")
            }
            val visible = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            if (resolver.update(uri, visible, null, null) != 1) throw IOException("Could not publish download")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri.toString()
    }

    /**
     * Deletes pending rows for [name] left behind by an earlier process death.
     *
     * A pending row is invisible to the user and holds no useful bytes once its owner is gone,
     * but its URI was never persisted, so it could never be reconciled by the job that created
     * it. Only rows older than [STALE_PENDING_SECONDS] (a week) go, and rows with no usable
     * timestamp are left alone, so a live publication of the same name is not mistaken for one.
     */
    private fun reconcileStalePending(resolver: android.content.ContentResolver, name: String) {
        val cutoff = System.currentTimeMillis() / 1000 - STALE_PENDING_SECONDS
        runCatching {
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DATE_ADDED),
                "${MediaStore.Downloads.IS_PENDING}=1 AND ${MediaStore.Downloads.DISPLAY_NAME}=?",
                arrayOf(name),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val addedAt = cursor.getLong(1)
                    if (addedAt <= 0 || addedAt >= cutoff) continue
                    val stale = android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        id,
                    )
                    resolver.delete(stale, null, null)
                }
            }
        }
    }

    private suspend fun publishPrivate(
        job: DownloadJob,
        name: String,
        file: File,
        stage: suspend (String) -> Unit,
    ): String {
        if (job.options.conflictAction == DuplicateConflictAction.OVERWRITE) {
            findConflicts(job).forEach { delete(it.handle) }
        }
        val directory = privateDirectory().apply { mkdirs() }
        val output = File(directory, name)
        val uri = FileProvider.getUriForFile(context, providerAuthority, output).toString()
        stage(uri)
        moveReplacing(file, output)
        return uri
    }

    /**
     * Moves [source] onto [output], replacing any previous file. The atomic rename is preferred so
     * a reader never sees a partial file; filesystems that cannot rename atomically fall back to a
     * plain replace, and a cross-filesystem move falls back to copy-then-delete.
     */
    private fun moveReplacing(source: File, output: File) {
        try {
            Files.move(
                source.toPath(),
                output.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall through to a non-atomic replace.
        } catch (_: IOException) {
            // Fall through to the copy fallback below.
        }
        try {
            Files.move(source.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            source.copyTo(output, overwrite = true)
            source.delete()
        }
    }

    private fun privateDirectory() = File(context.filesDir, "completed_downloads")

    private val providerAuthority: String get() = "${context.packageName}.fileprovider"

    /**
     * The display name for [raw], normalized by [FilenameSanitizer]: forbidden and control
     * characters, collapsed whitespace, dot edges and the 255-byte UTF-8 limit are all handled
     * there. Only the final path segment is used, and the fallback keeps the raw extension when
     * it is a plausible one so the published row still gets a useful MIME type.
     */
    private fun publishName(raw: String): String {
        val segment = raw.substringAfterLast('/').substringAfterLast('\\')
        val extension = segment.substringAfterLast('.', "").lowercase(Locale.ROOT)
            .takeIf { it.isNotEmpty() && it.length <= 16 && it.all(Char::isLetterOrDigit) }
        val fallback = if (extension == null) "download" else "download.$extension"
        return FilenameSanitizer.sanitize(segment, fallback)
    }

    private fun mimeType(name: String): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            name.substringAfterLast('.', "").lowercase(Locale.ROOT),
        ) ?: "application/octet-stream"

    private companion object {
        /**
         * A pending MediaStore row older than this belongs to a process that is gone. Far above
         * any live publication (the platform budgets dataSync to six hours per day), because
         * DATE_ADDED never moves while a row is being written.
         */
        const val STALE_PENDING_SECONDS = 7L * 24L * 60L * 60L
    }
}
