package com.hyperdm.storage.files

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.OutputPublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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
        val displayName = job.fileName.substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() }
            .takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "video.mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishMediaStore(displayName, tempFile, stage)
        } else {
            publishPrivate(displayName, tempFile, job.id, stage)
        }
    }

    override suspend fun recover(uri: String): Boolean = withContext(Dispatchers.IO) {
        val destination = Uri.parse(uri)
        val resolver = context.contentResolver
        if (destination.authority == providerAuthority) {
            return@withContext try {
                resolver.openFileDescriptor(destination, "r")?.use { it.statSize > 0 } ?: false
            } catch (_: java.io.FileNotFoundException) {
                false
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || destination.authority != MediaStore.AUTHORITY) {
            return@withContext false
        }
        val pending = resolver.query(destination, arrayOf(MediaStore.Downloads.IS_PENDING), null, null, null)
            ?.use { if (it.moveToFirst()) it.getInt(0) else null }
            ?: return@withContext false
        if (pending == 0) return@withContext true
        resolver.delete(destination, null, null)
        false
    }

    private suspend fun publishMediaStore(
        name: String,
        file: File,
        stage: suspend (String) -> Unit,
    ): String {
        val resolver = context.contentResolver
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
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { it.copyTo(output) }
            } ?: throw IOException("Could not open download destination")
            val visible = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            if (resolver.update(uri, visible, null, null) != 1) throw IOException("Could not publish download")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri.toString()
    }

    private suspend fun publishPrivate(
        name: String,
        file: File,
        jobId: String,
        stage: suspend (String) -> Unit,
    ): String {
        val directory = File(context.filesDir, "completed_downloads/$jobId")
        directory.mkdirs()
        val output = File(directory, name)
        val uri = FileProvider.getUriForFile(context, providerAuthority, output).toString()
        stage(uri)
        Files.move(file.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE)
        return uri
    }

    private val providerAuthority: String get() = "${context.packageName}.fileprovider"

    private fun mimeType(name: String): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            name.substringAfterLast('.', "").lowercase(Locale.ROOT),
        ) ?: "application/octet-stream"
}
