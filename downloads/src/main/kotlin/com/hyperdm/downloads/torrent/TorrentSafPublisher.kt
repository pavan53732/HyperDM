package com.hyperdm.downloads.torrent

import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Wave 11 follow-up (catalog 2.10.4 / 2.10.11 storage): publish finished torrent payload files
 * from HyperDM's app-private staging tree (`filesDir/torrents/...`) into the SAF folder the
 * user picked, through [TorrentSafDocuments].
 *
 * The engine adapter (W11-02) writes payload files under the resolved save folder using
 * libtorrent's `save_path` semantics, i.e. `<stagingRoot>/<TorrentFileEntry.path>`. Once a job
 * reaches [TorrentJobStatus.COMPLETED] the app layer builds a [TorrentSafPublishRequest] with
 * [TorrentSafPublishPlan] and calls [TorrentSafPublisher.publish]. This file is pure JVM Kotlin:
 * no Android type appears here, so it compiles and is unit-tested as a plain `:downloads` JVM
 * test; the `ContentResolver`/`DocumentsContract` implementation of [TorrentSafDocuments] lives
 * in `:app`.
 *
 * Design rules (kept deliberately honest):
 * - Nothing is logged. Error messages are short fixed strings and never embed tree URIs,
 *   document URIs, local staging paths, torrent names or credentials.
 * - All request inputs are treated as untrusted: relative paths are validated before any
 *   filesystem access, staged files are opened with `NOFOLLOW_LINKS`, and every resolved file
 *   must stay inside the canonical staging root.
 * - The whole batch is preflighted (staging root, every source path, symlink and file type)
 *   before the first document is created, so a bad source can never leave a half-published
 *   folder behind. I/O failures during the actual publish stop the batch, delete the
 *   in-flight document through the port and report exact progress so a caller can resume.
 * - Conflict handling follows SAF reality: a documents provider never overwrites on
 *   `createDocument` and assigns a unique display name to a duplicate, which is exactly
 *   [TorrentAutoSaveConflictPolicy.KEEP_BOTH]. [TorrentAutoSaveConflictPolicy.SKIP_EXISTING]
 *   is supported through [TorrentSafDocuments.findDocument]. `OVERWRITE` is rejected with a
 *   typed non-retryable error because replacing an existing user document is not something
 *   `createDocument` can do safely.
 */

/**
 * Port for the SAF operations [TorrentSafPublisher] needs. The `:app` layer implements it with
 * `ContentResolver` / `DocumentsContract` on a persisted SAF tree URI.
 *
 * Exception contract (implementations throw, the publisher maps):
 * - [SecurityException] — the tree permission is missing or was revoked. Mapped to
 *   [TorrentErrorCode.PERMISSION_DENIED], not retryable.
 * - [ IOException] — the provider or storage failed. Mapped to [TorrentErrorCode.STORAGE_ERROR]
 *   with `retryable = true`.
 * - [IllegalArgumentException] — the tree or document URI is not a usable SAF URI. Mapped to
 *   [TorrentErrorCode.STORAGE_ERROR] with `retryable = false`.
 * - Any other [RuntimeException] (for example a binder/provider failure) is mapped to
 *   [TorrentErrorCode.STORAGE_ERROR] with `retryable = true`.
 *
 * Implementations must not log URIs or file names and must not close or retain the streams
 * they return: the publisher closes them. Every call is blocking and runs on the publisher's
 * I/O dispatcher.
 */
interface TorrentSafDocuments {
    /**
     * Create an empty document named [displayName] (a sanitized single file name) in the SAF
     * tree [treeUri] with [mimeType]. Returns the new document's URI, or null when the provider
     * did not create a document. A documents provider never overwrites an existing document:
     * a duplicate display name receives a provider-assigned unique name.
     */
    fun createDocument(treeUri: String, mimeType: String, displayName: String): String?

    /**
     * Open a fresh, truncating write stream on [documentUri] (a URI previously returned by
     * [createDocument]). Returns null when no stream could be opened. The publisher closes the
     * stream. On failure it deletes the partially written document through [deleteDocument].
     */
    fun openOutputStream(documentUri: String): OutputStream?

    /**
     * Best-effort deletion of [documentUri] as cleanup for a cancelled or failed publish.
     * Returns true when the document was deleted. The publisher ignores exceptions thrown here
     * so the original typed failure or cancellation is preserved.
     */
    fun deleteDocument(documentUri: String): Boolean

    /**
     * Look up a child document of the SAF tree [treeUri] whose display name is exactly
     * [displayName] and return its document URI, or null when no such child exists. Used only
     * for [TorrentAutoSaveConflictPolicy.SKIP_EXISTING]; implementations normally query the
     * tree's children with `DocumentsContract.buildChildDocumentsUriUsingTree` on
     * `COLUMN_DOCUMENT_ID` and `COLUMN_DISPLAY_NAME`.
     */
    fun findDocument(treeUri: String, displayName: String): String?
}

/** One staged payload file to publish. Untrusted input: validated by [TorrentSafPublisher]. */
data class TorrentSafPublishFile(
    /**
     * Torrent-relative path as produced by the engine (`/`-separated, for example
     * `Some Torrent/video.mp4`). Must be relative and free of traversal; it is resolved against
     * the request's staging root without following symbolic links.
     */
    val relativePath: String,
    /**
     * Suggested display name inside the SAF folder. Null uses the last path segment of
     * [relativePath]. The publisher sanitizes it with [TorrentSafNaming.sanitize] before the
     * name reaches the documents port.
     */
    val displayName: String? = null,
)

/**
 * Inputs for one publish pass over a finished torrent job.
 *
 * [treeUri] is the SAF tree URI the user picked (must start with `content://`), [stagingRoot]
 * is the resolved local folder the engine downloaded into, and [files] is the batch to publish
 * in order. The type intentionally performs no validation in `init`: invalid requests are
 * reported as typed [TorrentSafPublishResult.Failed] values instead of thrown exceptions.
 */
data class TorrentSafPublishRequest(
    val treeUri: String,
    val stagingRoot: Path,
    val files: List<TorrentSafPublishFile>,
    /**
     * Mirrors the W11-04 `.torrent` auto-save policy so both surfaces behave the same.
     * [TorrentAutoSaveConflictPolicy.KEEP_BOTH] (the default) is what SAF providers do
     * natively; [TorrentAutoSaveConflictPolicy.SKIP_EXISTING] requires
     * [TorrentSafDocuments.findDocument]; [TorrentAutoSaveConflictPolicy.OVERWRITE] is
     * rejected as unsupported.
     */
    val conflictPolicy: TorrentAutoSaveConflictPolicy = TorrentAutoSaveConflictPolicy.KEEP_BOTH,
)

/**
 * One document published (or skipped, under `SKIP_EXISTING`) by a publish pass.
 * [displayName] is the sanitized display name that was requested from the documents port; the
 * provider may store a unique variant of it when `KEEP_BOTH` resolves a collision.
 * Document URIs are deliberately not surfaced, so no SAF URI leaks into UI state or reports.
 */
data class PublishedDocument(val displayName: String, val sizeBytes: Long) {
    init {
        require(displayName.isNotBlank()) { "Published document name must not be blank" }
        require(sizeBytes >= 0L) { "Published document size must not be negative" }
    }
}

/** Outcome of [TorrentSafPublisher.publish]. */
sealed interface TorrentSafPublishResult {
    /** Every file of the request was published or, under `SKIP_EXISTING`, already present. */
    data class Published(
        /** Documents written by this call, in request order. */
        val published: List<PublishedDocument>,
        /** Documents skipped by `SKIP_EXISTING` because a same-named child already existed. */
        val skipped: List<PublishedDocument> = emptyList(),
        /** Bytes written by this call; skipped documents are not counted. */
        val totalBytes: Long,
    ) : TorrentSafPublishResult {
        init {
            require(published.isNotEmpty() || skipped.isNotEmpty()) {
                "A published result must list at least one document"
            }
            require(totalBytes >= 0L) { "Total bytes must not be negative" }
        }
    }

    /**
     * The pass stopped. [publishedSoFar] and [skippedSoFar] list what completed before the
     * failure; [remaining] holds the request entries that were not published (starting with the
     * one that failed) so a caller can resume by calling [TorrentSafPublisher.publish] again
     * with `files = remaining`. Under `SKIP_EXISTING`, re-running the full original request is
     * also idempotent for documents that already exist under the same display name.
     */
    data class Failed(
        val error: TorrentError,
        val publishedSoFar: List<PublishedDocument> = emptyList(),
        val skippedSoFar: List<PublishedDocument> = emptyList(),
        val remaining: List<TorrentSafPublishFile> = emptyList(),
    ) : TorrentSafPublishResult {
        val remainingCount: Int get() = remaining.size
    }
}

/**
 * Publishes finished torrent payload files into a SAF folder.
 *
 * [publish] is safe to call from the main dispatcher: all blocking file and provider work runs
 * on [ioDispatcher]. Ordinary failures are returned as [TorrentSafPublishResult.Failed];
 * coroutine cancellation is rethrown after the in-flight document is deleted through the port.
 * Nothing is logged and no error message embeds a path, URI or file name.
 *
 * Supported conflict policies (see [TorrentSafPublishRequest.conflictPolicy]):
 * - `KEEP_BOTH` (default): every file is created with `createDocument`; duplicate names get a
 *   provider-assigned unique name. No lookup is performed.
 * - `SKIP_EXISTING`: before creating a document, [TorrentSafDocuments.findDocument] is asked
 *   for a child with the same sanitized display name; an existing child is reported in
 *   `skipped` and left untouched.
 * - `OVERWRITE`: rejected before any work with a non-retryable [TorrentErrorCode.STORAGE_ERROR].
 */
class TorrentSafPublisher(
    private val documents: TorrentSafDocuments,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
) {
    init {
        require(chunkSize >= 1) { "Chunk size must be positive" }
    }

    /**
     * Publishes the request's files in request order. A legitimate 0-byte staged file is
     * published as a 0-byte document. Returns a typed result for every ordinary failure;
     * rethrows [CancellationException] after deleting the document being written.
     */
    suspend fun publish(request: TorrentSafPublishRequest): TorrentSafPublishResult =
        withContext(ioDispatcher) { publishBlocking(request) }

    private suspend fun publishBlocking(request: TorrentSafPublishRequest): TorrentSafPublishResult {
        val treeUri = request.treeUri.trim()
        if (!isSafTreeUri(treeUri)) {
            return failed(folderUnavailableError(), request.files)
        }
        if (request.conflictPolicy == TorrentAutoSaveConflictPolicy.OVERWRITE) {
            return failed(overwriteUnsupportedError(), request.files)
        }
        if (request.files.isEmpty()) {
            return failed(nothingToPublishError(), emptyList())
        }

        val realRoot = when (val resolution = resolveStagingRoot(request.stagingRoot)) {
            is RootResolution.Available -> resolution.root
            is RootResolution.Rejected -> return failed(resolution.error, request.files)
        }

        // Preflight the whole batch before creating anything in the user's folder.
        val prepared = ArrayList<PreparedFile>(request.files.size)
        for (file in request.files) {
            when (val preparation = prepareFile(realRoot, file)) {
                is Preparation.Ready -> prepared.add(preparation.file)
                is Preparation.Rejected -> return failed(preparation.error, request.files)
            }
        }

        val published = ArrayList<PublishedDocument>(prepared.size)
        val skipped = ArrayList<PublishedDocument>(prepared.size)
        var totalBytes = 0L

        for ((index, item) in prepared.withIndex()) {
            if (request.conflictPolicy == TorrentAutoSaveConflictPolicy.SKIP_EXISTING) {
                val existing = try {
                    documents.findDocument(treeUri, item.displayName)
                } catch (cause: Exception) {
                    return failed(errorFor(cause), published, skipped, remainingFrom(request, index))
                }
                if (existing != null) {
                    skipped.add(PublishedDocument(item.displayName, item.sizeBytes))
                    continue
                }
            }

            val documentUri = try {
                documents.createDocument(treeUri, item.mimeType, item.displayName)
            } catch (cause: Exception) {
                return failed(errorFor(cause), published, skipped, remainingFrom(request, index))
            }
            if (documentUri == null) {
                return failed(publishFailedError(), published, skipped, remainingFrom(request, index))
            }

            var written = 0L
            var copied = false
            try {
                written = copyToDocument(item, documentUri)
                copied = true
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (cause: Exception) {
                return failed(errorFor(cause), published, skipped, remainingFrom(request, index))
            } finally {
                if (!copied) deleteQuietly(documentUri)
            }
            published.add(PublishedDocument(item.displayName, written))
            totalBytes += written
        }

        return TorrentSafPublishResult.Published(
            published = published.toList(),
            skipped = skipped.toList(),
            totalBytes = totalBytes,
        )
    }

    /**
     * Streams the staged file into [documentUri] in [chunkSize] chunks without buffering the
     * whole file. Checks for coroutine cancellation between chunks so a cancelled publish stops
     * promptly and its caller can delete the in-flight document.
     */
    private suspend fun copyToDocument(item: PreparedFile, documentUri: String): Long {
        var total = 0L
        Files.newInputStream(
            item.stagedPath,
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS,
        ).use { input ->
            val output = documents.openOutputStream(documentUri) ?: throw IOException(NO_STREAM_MESSAGE)
            output.use { sink ->
                val buffer = ByteArray(chunkSize)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    sink.write(buffer, 0, read)
                    total += read
                }
                sink.flush()
            }
        }
        return total
    }

    private fun resolveStagingRoot(stagingRoot: Path): RootResolution {
        val normalized = try {
            stagingRoot.toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
            return RootResolution.Rejected(stagingUnavailableError())
        } catch (_: SecurityException) {
            return RootResolution.Rejected(permissionDeniedError())
        }
        return try {
            if (!Files.isDirectory(normalized)) return RootResolution.Rejected(stagingUnavailableError())
            val real = normalized.toRealPath()
            if (!Files.isDirectory(real)) return RootResolution.Rejected(stagingUnavailableError())
            RootResolution.Available(real)
        } catch (_: IOException) {
            RootResolution.Rejected(stagingUnavailableError())
        } catch (_: SecurityException) {
            RootResolution.Rejected(permissionDeniedError())
        }
    }

    /**
     * Validates one staged file without following links: the relative path must be a safe
     * torrent-relative path, every intermediate segment must be a real directory, the target
     * must exist as a regular file (a directory or symbolic link is refused), and the resolved
     * canonical path must stay under [realRoot].
     */
    private fun prepareFile(realRoot: Path, file: TorrentSafPublishFile): Preparation {
        val relativePath = file.relativePath
        if (!isSafeRelativePath(relativePath)) return Preparation.Rejected(invalidPathError())

        val candidate = try {
            realRoot.resolve(relativePath).normalize()
        } catch (_: InvalidPathException) {
            return Preparation.Rejected(invalidPathError())
        } catch (_: SecurityException) {
            return Preparation.Rejected(permissionDeniedError())
        }
        if (candidate == realRoot || !candidate.startsWith(realRoot)) {
            return Preparation.Rejected(invalidPathError())
        }

        val segments = relativePath.split('/')
        var cursor = realRoot
        for (index in 0 until segments.size - 1) {
            cursor = cursor.resolve(segments[index])
            try {
                if (Files.isSymbolicLink(cursor)) return Preparation.Rejected(invalidPathError())
                if (Files.isDirectory(cursor, LinkOption.NOFOLLOW_LINKS)) continue
                val exists = Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)
                return Preparation.Rejected(if (exists) invalidPathError() else missingFileError())
            } catch (_: SecurityException) {
                return Preparation.Rejected(permissionDeniedError())
            }
        }

        val size: Long
        try {
            if (Files.isSymbolicLink(candidate)) return Preparation.Rejected(invalidPathError())
            if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                return Preparation.Rejected(missingFileError())
            }
            if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                return Preparation.Rejected(invalidPathError())
            }
            size = Files.size(candidate)
        } catch (_: IOException) {
            return Preparation.Rejected(missingFileError())
        } catch (_: SecurityException) {
            return Preparation.Rejected(permissionDeniedError())
        }

        val canonical = try {
            candidate.toRealPath()
        } catch (_: IOException) {
            return Preparation.Rejected(missingFileError())
        } catch (_: SecurityException) {
            return Preparation.Rejected(permissionDeniedError())
        }
        if (!canonical.startsWith(realRoot)) return Preparation.Rejected(invalidPathError())

        val suggestedName = file.displayName ?: relativePath.substringAfterLast('/')
        val displayName = TorrentSafNaming.sanitize(suggestedName)
        return Preparation.Ready(
            PreparedFile(
                stagedPath = canonical,
                displayName = displayName,
                mimeType = TorrentSafNaming.mimeTypeFor(displayName),
                sizeBytes = size,
            ),
        )
    }

    private fun deleteQuietly(documentUri: String) {
        try {
            documents.deleteDocument(documentUri)
        } catch (_: Exception) {
            // Best-effort cleanup; the original typed failure or cancellation is reported.
        }
    }

    private fun errorFor(cause: Throwable): TorrentError = when (cause) {
        is SecurityException -> permissionDeniedError()
        is IllegalArgumentException -> folderUnavailableError()
        is IOException -> publishFailedError()
        else -> publishFailedError()
    }

    private fun remainingFrom(request: TorrentSafPublishRequest, index: Int): List<TorrentSafPublishFile> =
        request.files.subList(index, request.files.size).toList()

    private fun failed(
        error: TorrentError,
        remaining: List<TorrentSafPublishFile>,
    ): TorrentSafPublishResult.Failed = TorrentSafPublishResult.Failed(
        error = error,
        publishedSoFar = emptyList(),
        skippedSoFar = emptyList(),
        remaining = remaining.toList(),
    )

    private fun failed(
        error: TorrentError,
        published: List<PublishedDocument>,
        skipped: List<PublishedDocument>,
        remaining: List<TorrentSafPublishFile>,
    ): TorrentSafPublishResult.Failed = TorrentSafPublishResult.Failed(
        error = error,
        publishedSoFar = published.toList(),
        skippedSoFar = skipped.toList(),
        remaining = remaining.toList(),
    )

    private sealed interface RootResolution {
        data class Available(val root: Path) : RootResolution
        data class Rejected(val error: TorrentError) : RootResolution
    }

    private sealed interface Preparation {
        data class Ready(val file: PreparedFile) : Preparation
        data class Rejected(val error: TorrentError) : Preparation
    }

    private class PreparedFile(
        val stagedPath: Path,
        val displayName: String,
        val mimeType: String,
        val sizeBytes: Long,
    )

    companion object {
        /** Streaming buffer used when copying a staged file into a document. */
        const val DEFAULT_CHUNK_SIZE: Int = 64 * 1024

        private const val SAF_SCHEME_PREFIX = "content://"
        private const val NO_STREAM_MESSAGE = "The provider returned no output stream"
        private const val MAX_RELATIVE_PATH_LENGTH = 1024
        private const val MAX_SEGMENT_LENGTH = 255

        private val WINDOWS_RESERVED_NAMES: Set<String> = buildSet {
            add("CON")
            add("PRN")
            add("AUX")
            add("NUL")
            for (digit in 1..9) {
                add("COM$digit")
                add("LPT$digit")
            }
        }

        private fun isSafTreeUri(uri: String): Boolean {
            if (!uri.startsWith(SAF_SCHEME_PREFIX, ignoreCase = true)) return false
            if (uri.length <= SAF_SCHEME_PREFIX.length) return false
            return uri.none { it.isWhitespace() || it.isISOControl() }
        }

        /**
         * Stricter version of [TorrentPathPolicy.isSafeRelative] for paths that will be resolved
         * against the local staging root: rejects control characters, empty segments, trailing
         * dots/spaces, `:` (alternate data streams), oversized segments and Windows reserved
         * device names.
         */
        internal fun isSafeRelativePath(path: String): Boolean {
            if (path.isEmpty() || path.length > MAX_RELATIVE_PATH_LENGTH) return false
            if (path.any { it.isISOControl() || it == '\u0000' }) return false
            if (path.contains('\\') || path.startsWith('/')) return false
            if (path.length >= 2 && path[1] == ':') return false
            val segments = path.split('/')
            for (segment in segments) {
                if (segment.isEmpty() || segment == "." || segment == "..") return false
                if (segment.length > MAX_SEGMENT_LENGTH) return false
                if (segment.endsWith(".") || segment.endsWith(" ")) return false
                if (':' in segment) return false
                if (isReservedDeviceName(segment)) return false
            }
            return true
        }

        private fun isReservedDeviceName(segment: String): Boolean {
            val head = segment.substringBefore('.').trimEnd(' ').uppercase()
            return head in WINDOWS_RESERVED_NAMES
        }

        private fun permissionDeniedError(): TorrentError = TorrentError(
            TorrentErrorCode.PERMISSION_DENIED,
            "HyperDM no longer has permission to use the selected folder.",
        )

        private fun folderUnavailableError(): TorrentError = TorrentError(
            TorrentErrorCode.STORAGE_ERROR,
            "The selected folder is not available.",
        )

        private fun overwriteUnsupportedError(): TorrentError = TorrentError(
            TorrentErrorCode.STORAGE_ERROR,
            "Overwriting files in the selected folder is not supported.",
        )

        private fun nothingToPublishError(): TorrentError = TorrentError(
            TorrentErrorCode.INVALID_STATE,
            "There are no completed files to publish.",
        )

        private fun stagingUnavailableError(): TorrentError = TorrentError(
            TorrentErrorCode.STORAGE_ERROR,
            "The download folder is not available.",
        )

        private fun invalidPathError(): TorrentError = TorrentError(
            TorrentErrorCode.STORAGE_ERROR,
            "A downloaded file path is not valid for publishing.",
        )

        private fun missingFileError(): TorrentError = TorrentError(
            TorrentErrorCode.STORAGE_ERROR,
            "A downloaded file is missing.",
        )

        private fun publishFailedError(): TorrentError = TorrentError(
            TorrentErrorCode.STORAGE_ERROR,
            "The file could not be saved in the selected folder.",
            retryable = true,
        )
    }
}

/**
 * Safe naming and MIME resolution for documents published into a SAF folder. Torrent payload
 * names are untrusted: they may contain path separators, traversal segments, control
 * characters, Windows device names or be arbitrarily long. [sanitize] always returns a single
 * file-name component with no `/`, `\`, `:`, control character or `..` dot run. Overlong names
 * are truncated with a deterministic hash suffix taken from the complete suggested name, so two
 * different long names can never silently collapse into the same display name.
 */
object TorrentSafNaming {
    /** Longest base name (before the extension) kept from the suggested name. */
    const val MAX_BASE_CODE_POINTS: Int = 96

    /** Longest extension kept as an extension; longer dot suffixes stay part of the base. */
    const val MAX_EXTENSION_LENGTH: Int = 12

    /** MIME type used when the extension is unknown. */
    const val DEFAULT_MIME_TYPE: String = "application/octet-stream"

    private const val TRUNCATION_MARKER = "~"
    private const val HASH_HEX_LENGTH = 8
    private const val FALLBACK_PREFIX = "file-"

    private val WINDOWS_RESERVED_NAMES: Set<String> = buildSet {
        add("CON")
        add("PRN")
        add("AUX")
        add("NUL")
        for (digit in 1..9) {
            add("COM$digit")
            add("LPT$digit")
        }
    }

    /** Small closed extension-to-MIME map for common torrent payload files. */
    private val MIME_TYPES: Map<String, String> = mapOf(
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "avi" to "video/x-msvideo",
        "mov" to "video/quicktime",
        "ts" to "video/mp2t",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "opus" to "audio/ogg",
        "wav" to "audio/wav",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "bmp" to "image/bmp",
        "pdf" to "application/pdf",
        "txt" to "text/plain",
        "nfo" to "text/plain",
        "srt" to "application/x-subrip",
        "vtt" to "text/vtt",
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "gz" to "application/gzip",
        "iso" to "application/x-iso9660-image",
        "apk" to "application/vnd.android.package-archive",
    )

    /**
     * Builds a safe single-component display name from [suggestedName]. Path separators are
     * stripped by taking the last path segment, unsafe characters become `_`, dot runs and
     * spaces are collapsed, leading/trailing dots and spaces are removed, reserved Windows
     * device names are prefixed with `_`, and an overlong base is truncated to
     * [MAX_BASE_CODE_POINTS] code points without splitting a surrogate pair, with a
     * deterministic `~<8 hex>` suffix derived from the complete suggested name so truncation
     * cannot collide silently.
     */
    fun sanitize(suggestedName: String): String {
        val trimmed = suggestedName.trim()
        val leaf = trimmed.substringAfterLast('/').substringAfterLast('\\')
        val mapped = collapse(leaf)
        val (rawBase, extension) = splitExtension(mapped)
        var base = rawBase
        // A base with no letter or digit at all (empty, or only underscores left from control
        // characters and other unsafe input) carries no usable name: use the deterministic hash
        // fallback so two such names cannot collapse into the same display name.
        if (base.isEmpty() || base.none { it.isLetterOrDigit() }) {
            base = FALLBACK_PREFIX + shortHash(trimmed)
        }
        if (isReservedDeviceName(base)) base = "_$base"
        if (base.codePointCount(0, base.length) > MAX_BASE_CODE_POINTS) {
            val suffix = TRUNCATION_MARKER + shortHash(trimmed)
            val keep = MAX_BASE_CODE_POINTS - suffix.length
            base = truncateCodePoints(base, keep).trimEnd('.', ' ') + suffix
        }
        val result = if (extension.isEmpty()) base else "$base.$extension"
        if (result.isEmpty() || result == "." || result == "..") {
            return FALLBACK_PREFIX + shortHash(trimmed)
        }
        return result
    }

    /** MIME type for [fileName], resolved from its lowercased extension or [DEFAULT_MIME_TYPE]. */
    fun mimeTypeFor(fileName: String): String {
        val trimmed = fileName.trim()
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0 || dot == trimmed.length - 1) return DEFAULT_MIME_TYPE
        val extension = trimmed.substring(dot + 1).lowercase()
        return MIME_TYPES[extension] ?: DEFAULT_MIME_TYPE
    }

    private fun collapse(raw: String): String {
        val out = StringBuilder(raw.length)
        var lastWasSpace = false
        var lastWasDot = false
        for (ch in raw) {
            val mapped: Char? = when {
                ch == '.' -> if (lastWasDot) null else '.'
                ch.isLetterOrDigit() -> ch
                ch == ' ' || ch == '_' || ch == '-' || ch == '(' || ch == ')' || ch == '[' || ch == ']' ||
                    ch == '+' || ch == ',' || ch == '&' || ch == '\'' -> ch
                ch.isWhitespace() -> ' '
                else -> '_'
            }
            if (mapped == null) continue
            if (mapped == ' ') {
                if (lastWasSpace || out.isEmpty()) {
                    lastWasDot = false
                    continue
                }
                lastWasSpace = true
                lastWasDot = false
                out.append(mapped)
                continue
            }
            lastWasSpace = false
            lastWasDot = mapped == '.'
            out.append(mapped)
        }
        return out.toString().trim('.', ' ')
    }

    private fun splitExtension(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return name to ""
        val extension = name.substring(dot + 1)
        if (extension.length > MAX_EXTENSION_LENGTH || !extension.all { it.isLetterOrDigit() }) {
            return name to ""
        }
        return name.substring(0, dot).trimEnd('.', ' ') to extension
    }

    private fun isReservedDeviceName(base: String): Boolean {
        val head = base.substringBefore('.').trimEnd(' ').uppercase()
        return head in WINDOWS_RESERVED_NAMES
    }

    private fun truncateCodePoints(value: String, maxCodePoints: Int): String {
        val codePoints = value.codePointCount(0, value.length)
        if (codePoints <= maxCodePoints) return value
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints))
    }

    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(HASH_HEX_LENGTH / 2).joinToString("") { byte -> "%02x".format(byte) }
    }
}

/**
 * Builds [TorrentSafPublishRequest]s from a finished [TorrentJobState].
 *
 * The engine adapter writes payload files under the resolved save folder using libtorrent
 * `save_path` semantics, so each [TorrentFileEntry.path] resolves to
 * `<stagingRoot>/<entry.path>`. Only selected, complete files are included, in engine file-index
 * order; deselected (`SKIP`) entries and incomplete files are never offered to the publisher,
 * which keeps publishing strictly scoped to the torrent's own finished payload.
 *
 * Callers should only publish when `job.status == TorrentJobStatus.COMPLETED`; this helper does
 * not itself enforce the job status so a finished-but-rechecked job's complete files can still
 * be republished on demand.
 */
object TorrentSafPublishPlan {
    /** Selected, complete payload files of [job] in engine file-index order. */
    fun publishableFiles(job: TorrentJobState): List<TorrentSafPublishFile> =
        job.files
            .asSequence()
            .filter { it.isSelected && it.isComplete }
            .sortedBy { it.index }
            .map { TorrentSafPublishFile(relativePath = it.path) }
            .toList()

    /** Convenience builder for the request that publishes [job] into [treeUri]. */
    fun request(
        job: TorrentJobState,
        stagingRoot: Path,
        treeUri: String,
        conflictPolicy: TorrentAutoSaveConflictPolicy = TorrentAutoSaveConflictPolicy.KEEP_BOTH,
    ): TorrentSafPublishRequest = TorrentSafPublishRequest(
        treeUri = treeUri,
        stagingRoot = stagingRoot,
        files = publishableFiles(job),
        conflictPolicy = conflictPolicy,
    )
}
