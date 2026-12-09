package com.hyperdm.storage.files

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.storage.media.PublicationRequest
import com.hyperdm.storage.media.SafTreeDestination
import java.io.File

/**
 * Publishes each job into the destination it snapshotted.
 *
 * A job whose [DownloadJob.destination] starts with [SAF_PREFIX] is written into that
 * user-granted SAF tree (the grant is re-checked at publish time, so a revoked permission
 * fails the job with a clear reason instead of losing bytes); every other job keeps the
 * default [MediaStorePublisher] behavior.
 */
class RoutingOutputPublisher(
    private val context: Context,
    private val default: OutputPublisher = MediaStorePublisher(context),
) : OutputPublisher {

    override suspend fun publish(
        tempFile: File,
        job: DownloadJob,
        stage: suspend (String) -> Unit,
    ): String {
        // The picker hands back the raw tree URI; accept the `saf:`-prefixed form too so the
        // persisted key and the destination key stay interchangeable.
        val treeUri = job.destination?.let { raw ->
            when {
                raw.startsWith(SAF_PREFIX) -> raw.removePrefix(SAF_PREFIX)
                raw.startsWith("content://") -> raw
                else -> null
            }
        }
        if (treeUri != null) {
            val request = PublicationRequest(
                fileName = job.fileName,
                expectedBytes = job.totalBytes.takeIf { it > 0 } ?: -1L,
            )
            return SafTreeDestination(context, Uri.parse(treeUri)).publish(tempFile, request, stage)
        }
        return default.publish(tempFile, job, stage)
    }

    override suspend fun recover(uri: String): Boolean {
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return false
        val authority = parsed.authority
        return if (authority == MediaStore.AUTHORITY || authority == "${context.packageName}.fileprovider") {
            default.recover(uri)
        } else {
            // A SAF document from any provider: the document URI alone is enough to recover.
            SafTreeDestination(context, parsed).recover(uri)
        }
    }

    companion object {
        /** Prefix of a persisted SAF tree key, matching [SafTreeDestination.key]. */
        const val SAF_PREFIX = "saf:"
    }
}
