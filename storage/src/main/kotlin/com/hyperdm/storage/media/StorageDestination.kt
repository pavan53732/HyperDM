package com.hyperdm.storage.media

import java.io.File

/**
 * Parameters of one publication.
 *
 * @property fileName the requested display name; sanitized by the destination.
 * @property mimeType optional explicit MIME type; inferred from [fileName] when null.
 * @property expectedBytes expected final size; the destination verifies the written byte
 *   count against it when non-negative, so an interrupted or mismatched copy can never
 *   surface as a complete file.
 * @property subdirectory optional additional subdirectory under the destination's base
 *   directory (MediaStore relative path); sanitized per segment.
 */
data class PublicationRequest(
    val fileName: String,
    val mimeType: String? = null,
    val expectedBytes: Long = -1L,
    val subdirectory: String? = null,
)

/**
 * A storage destination the transfer layer publishes into. `:storage` implements the
 * adapters ([MediaStoreDestination], [SafTreeDestination]); `:downloads` consumes this
 * interface so it never touches platform storage APIs directly.
 */
interface StorageDestination {

    /** Stable identifier persisted with the job (e.g. `mediastore:downloads` or the SAF tree URI). */
    val key: String

    /**
     * Publishes [source] into this destination.
     *
     * Contract:
     *  1. [stage] is invoked exactly once, after the pending (invisible) row/document
     *     exists but before any bytes are written, so the caller persists the URI and can
     *     recover it after an interruption.
     *  2. The file is copied byte-identically; on success the entry is made visible, and
     *     the visible URI is returned.
     *  3. If anything fails or is cancelled before the entry is visible, the destination
     *     removes the staging output (a destination that exposes a partial file as
     *     completed is a bug) and rethrows.
     */
    suspend fun publish(source: File, request: PublicationRequest, stage: suspend (String) -> Unit): String

    /**
     * Recovery for a job that stopped while finalizing. Returns true when [uri] refers to
     * a visible, complete file. Otherwise the destination removes abandoned staging output
     * and returns false; the caller may then retry publication from the source temp file.
     */
    suspend fun recover(uri: String): Boolean
}
