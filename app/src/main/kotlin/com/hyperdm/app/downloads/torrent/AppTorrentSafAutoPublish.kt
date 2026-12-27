package com.hyperdm.app.downloads.torrent

import com.hyperdm.downloads.torrent.TorrentAutoSaveConflictPolicy
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentSafPublishPlan
import com.hyperdm.downloads.torrent.TorrentSafPublishResult
import com.hyperdm.downloads.torrent.TorrentSafPublisher
import com.hyperdm.downloads.torrent.TorrentSaveDirectoryResolver

/**
 * App-side hook that publishes a finished torrent job's payload into the SAF folder the user
 * picked as its save folder (W11-11 glue; the pure publisher lives in `:downloads`).
 *
 * [publishCompleted] returns null when the job's save folder is not a SAF tree (payload files
 * already live in app-private storage, so there is nothing to publish).
 */
fun interface TorrentSafAutoPublish {
    suspend fun publishCompleted(job: TorrentJobState): TorrentSafPublishResult?

    companion object {
        /** No-op used by unit tests and previews that construct the ViewModel directly. */
        val Disabled: TorrentSafAutoPublish = TorrentSafAutoPublish { null }
    }
}

/**
 * Real [TorrentSafAutoPublish] over [TorrentSafPublisher] and [AppTorrentSafDocuments].
 *
 * The engine writes payload files under the app-private staging folder resolved by
 * [TorrentSaveDirectoryResolver] for the job's save-folder identifier; a `content://` tree
 * identifier is then published into that user-picked tree once the job reports COMPLETED.
 * Nothing is logged, and document URIs never leave this class.
 */
class AppTorrentSafAutoPublish(
    private val directories: TorrentSaveDirectoryResolver,
    private val publisher: TorrentSafPublisher,
) : TorrentSafAutoPublish {
    override suspend fun publishCompleted(job: TorrentJobState): TorrentSafPublishResult? {
        val identifier = job.saveDirectory?.trim().orEmpty()
        if (!identifier.startsWith(SAF_SCHEME, ignoreCase = true)) return null
        val root = directories.resolve(identifier)?.toPath()
            ?: return TorrentSafPublishResult.Failed(
                TorrentError(
                    TorrentErrorCode.STORAGE_ERROR,
                    "The download folder could not be accessed.",
                    retryable = true,
                ),
                remaining = TorrentSafPublishPlan.publishableFiles(job),
            )
        return publisher.publish(
            TorrentSafPublishPlan.request(
                job = job,
                stagingRoot = root,
                treeUri = identifier,
                conflictPolicy = TorrentAutoSaveConflictPolicy.KEEP_BOTH,
            ),
        )
    }

    private companion object {
        const val SAF_SCHEME = "content://"
    }
}
