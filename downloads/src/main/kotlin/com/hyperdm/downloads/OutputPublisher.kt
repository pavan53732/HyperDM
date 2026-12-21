package com.hyperdm.downloads

import java.io.File
import java.io.IOException

/**
 * The job's destination can no longer be written, for example after the user revoked a SAF
 * folder grant. The queue keeps the job and asks for a new destination instead of retrying.
 */
class DestinationUnavailableException(message: String) : IOException(message)

/** Publication port. `:downloads` owns the lifecycle; `:storage` implements the destination. */
interface OutputPublisher {
    /** Records the destination before making the file visible. */
    suspend fun publish(tempFile: File, job: DownloadJob, stage: suspend (String) -> Unit): String

    /**
     * Returns true only for a visible, complete file, and removes abandoned staging output.
     *
     * [expectedBytes] is the finished job's size when known (<= 0 when not). An implementation
     * must not report success for a document it cannot prove complete: recovery drives a job to
     * COMPLETED and deletes the intact partial file.
     */
    suspend fun recover(uri: String, expectedBytes: Long): Boolean
}