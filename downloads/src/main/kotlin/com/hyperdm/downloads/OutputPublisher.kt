package com.hyperdm.downloads

import java.io.File

/** Publication port. `:downloads` owns the lifecycle; `:storage` implements the destination. */
interface OutputPublisher {
    /** Records the destination before making the file visible. */
    suspend fun publish(tempFile: File, job: DownloadJob, stage: suspend (String) -> Unit): String

    /** Returns true for a visible file and removes abandoned staging output. */
    suspend fun recover(uri: String): Boolean
}