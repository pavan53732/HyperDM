package com.hyperdm.core.sdk

import com.hyperdm.core.network.UrlRedaction
import kotlinx.coroutines.flow.Flow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Pure Kotlin contract for the HyperDM Downloader SDK (`1DM_COMPLETE_FEATURE_CAPTURE` 2.23.11).
 *
 * `:core` owns the request/response/progress DTOs, the typed [SdkResultCode] taxonomy and the
 * request validation rules; `:app` implements [HyperDmDownloaderSdk] behind a permission-gated
 * bound service (`W15-02`). Nothing here depends on Android UI, `:downloads` transfer types or
 * third-party SDK types, and nothing here logs or renders a raw media URL or query token.
 *
 * YouTube hosts and DRM/encrypted streams are excluded by policy; [SdkRequestValidator] rejects
 * them with [SdkResultCode.YOUTUBE_NOT_SUPPORTED], [SdkResultCode.DRM_PROTECTED] or
 * [SdkResultCode.ENCRYPTED_STREAM_NOT_SUPPORTED].
 */

/** The public lifecycle states a download exposes to SDK callers. */
enum class SdkDownloadState {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    /** Terminal states never change again without a new start request. */
    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED

    /** Active states currently occupy the transfer queue. */
    val isActive: Boolean
        get() = this == QUEUED || this == RUNNING
}

/**
 * Content-protection classification supplied by the caller or observed while probing content.
 * [ENCRYPTED_STREAM] and [DRM_PROTECTED] are always rejected by [SdkRequestValidator.validate].
 */
enum class SdkContentProtection {
    /** No protection observed; URL validation still applies. */
    NONE,

    /** The stream is encrypted (for example a CENC/SAMPLE-AES manifest) and cannot be saved in the clear. */
    ENCRYPTED_STREAM,

    /** The stream requires a DRM licence; HyperDM never attempts licence acquisition or circumvention. */
    DRM_PROTECTED,
}

/** Optional transfer preferences for an SDK-started download. */
data class SdkTransferOptions(
    /** Only transfer while on an unmetered (Wi-Fi) network. */
    val wifiOnly: Boolean = false,
    /** Replace a completed or partial file with the same name instead of auto-renaming. */
    val overwriteExisting: Boolean = false,
)

/** Where the app places the downloaded file. Paths stay app-owned; callers only pick a folder. */
sealed interface SdkDestination {
    /** The app's default downloads folder. */
    data object AppDefault : SdkDestination

    /** A single folder below the app's downloads folder; [name] is validated by [SdkRequestValidator]. */
    data class SubFolder(val name: String) : SdkDestination
}

/**
 * Structured request to start a download.
 *
 * [url] is required and validated before any work starts. [toString] redacts [url] to its host so a
 * request can never leak a signed URL or query token into logs or crash reports.
 */
data class SdkDownloadRequest(
    val url: String,
    val fileName: String? = null,
    val destination: SdkDestination = SdkDestination.AppDefault,
    val options: SdkTransferOptions = SdkTransferOptions(),
    val clientRequestId: String? = null,
) {
    override fun toString(): String =
        "SdkDownloadRequest(url=${safeHostLabel(url)}, fileName=$fileName, " +
            "destination=$destination, options=$options, clientRequestId=$clientRequestId)"
}

/**
 * Snapshot of a download's state. [hostLabel] is the redacted host label (`host/…`), never a raw
 * URL; implementations must never put a full URL, signed query, cookie or header here.
 */
data class SdkDownloadStatus(
    val downloadId: String,
    val state: SdkDownloadState,
    val downloadedBytes: Long,
    val totalBytes: Long? = null,
    val fileName: String? = null,
    val hostLabel: String,
    val resultCode: SdkResultCode = SdkResultCode.OK,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    init {
        require(downloadedBytes >= 0L) { "downloadedBytes must be >= 0" }
        require(totalBytes == null || totalBytes >= 0L) { "totalBytes must be >= 0" }
    }

    /** Completion fraction in `0.0..1.0`, or `null` when the total size is unknown or zero. */
    val fraction: Float?
        get() = totalBytes
            ?.takeIf { it > 0L }
            ?.let { (downloadedBytes.toDouble() / it.toDouble()).coerceIn(0.0, 1.0).toFloat() }

    override fun toString(): String =
        "SdkDownloadStatus(downloadId=$downloadId, state=$state, downloadedBytes=$downloadedBytes, " +
            "totalBytes=$totalBytes, fileName=$fileName, hostLabel=${safeHostLabel(hostLabel)}, " +
            "resultCode=$resultCode, createdAtMillis=$createdAtMillis, updatedAtMillis=$updatedAtMillis)"
}

/**
 * A progress tick streamed by [HyperDmDownloaderSdk.observeProgress]. It carries byte counters and
 * state only; no URL, query token or header is ever part of a progress update.
 */
data class SdkProgressUpdate(
    val downloadId: String,
    val state: SdkDownloadState,
    val downloadedBytes: Long,
    val totalBytes: Long? = null,
    val resultCode: SdkResultCode = SdkResultCode.OK,
    val updatedAtMillis: Long = 0L,
) {
    init {
        require(downloadedBytes >= 0L) { "downloadedBytes must be >= 0" }
        require(totalBytes == null || totalBytes >= 0L) { "totalBytes must be >= 0" }
    }

    /** Completion fraction in `0.0..1.0`, or `null` when the total size is unknown or zero. */
    val fraction: Float?
        get() = totalBytes
            ?.takeIf { it > 0L }
            ?.let { (downloadedBytes.toDouble() / it.toDouble()).coerceIn(0.0, 1.0).toFloat() }
}

/**
 * Typed result envelope. [Success] always carries a success code ([SdkResultCode.OK] or
 * [SdkResultCode.ACCEPTED]); [Failure] always carries a non-success code and no free-form detail.
 */
sealed interface SdkResponse<out T> {
    val code: SdkResultCode

    val isSuccess: Boolean get() = code.isSuccess

    data class Success<out T>(
        val value: T,
        override val code: SdkResultCode = SdkResultCode.OK,
    ) : SdkResponse<T> {
        init {
            require(code.isSuccess) { "Success response requires a success SdkResultCode" }
        }
    }

    data class Failure(
        override val code: SdkResultCode,
    ) : SdkResponse<Nothing> {
        init {
            require(code.isFailure) { "Failure response requires a non-success SdkResultCode" }
        }
    }
}

/**
 * Downloader SDK surface implemented by the app's bound service (`W15-02`).
 *
 * All operations return an [SdkResponse] instead of throwing for expected failures, so callers map
 * [SdkResultCode] to their own UI. Implementations must validate requests with
 * [SdkRequestValidator] before starting work, must reject YouTube and DRM/encrypted content, and
 * must enforce caller identity in the bound service rather than here.
 */
interface HyperDmDownloaderSdk {

    /**
     * Validates and starts a download.
     *
     * Returns [SdkResponse.Success] with code [SdkResultCode.ACCEPTED] when newly queued or
     * [SdkResultCode.OK] when the operation ran synchronously. Rejections use
     * [SdkResultCode.INVALID_REQUEST], [SdkResultCode.INVALID_URL], [SdkResultCode.UNSUPPORTED_SCHEME],
     * [SdkResultCode.YOUTUBE_NOT_SUPPORTED], [SdkResultCode.DRM_PROTECTED],
     * [SdkResultCode.ENCRYPTED_STREAM_NOT_SUPPORTED], [SdkResultCode.INVALID_DESTINATION],
     * [SdkResultCode.PERMISSION_DENIED], [SdkResultCode.CALLER_NOT_AUTHORIZED],
     * [SdkResultCode.DUPLICATE_REQUEST], [SdkResultCode.ALREADY_STARTED] or [SdkResultCode.BUSY].
     */
    suspend fun start(request: SdkDownloadRequest): SdkResponse<SdkDownloadStatus>

    /** Pauses a queued or running download; otherwise [SdkResultCode.INVALID_STATE]. */
    suspend fun pause(downloadId: String): SdkResponse<SdkDownloadStatus>

    /** Resumes a paused download; otherwise [SdkResultCode.INVALID_STATE]. */
    suspend fun resume(downloadId: String): SdkResponse<SdkDownloadStatus>

    /**
     * Cancels a non-terminal download. When [deletePartialFile] is true the app removes only the
     * partial file it created for this download, never sibling files.
     */
    suspend fun cancel(
        downloadId: String,
        deletePartialFile: Boolean = false,
    ): SdkResponse<SdkDownloadStatus>

    /** Returns the current status snapshot for [downloadId], or [SdkResultCode.NOT_FOUND]. */
    suspend fun queryStatus(downloadId: String): SdkResponse<SdkDownloadStatus>

    /**
     * Lists the app's SDK-started downloads, newest first. When [includeTerminal] is false only
     * downloaded entries whose state is not terminal are returned.
     */
    suspend fun listDownloads(includeTerminal: Boolean = true): SdkResponse<List<SdkDownloadStatus>>

    /**
     * Streams progress updates for one download, or for all downloads when [downloadId] is null.
     * The stream never emits a raw URL or token; implementations stop it cleanly when the caller
     * cancels collection.
     */
    fun observeProgress(downloadId: String? = null): Flow<SdkProgressUpdate>

    companion object {
        /** Version of this pure contract; bumped when a DTO or code changes incompatibly. */
        const val CONTRACT_VERSION: Int = 1
    }
}

/**
 * Pure validation rules shared by the app service and its tests.
 *
 * Validation order is deterministic: URL (blank/format/scheme -> YouTube -> DRM indicators) ->
 * explicit [SdkContentProtection] -> file name -> destination folder -> client request id.
 * Validation returns a typed [SdkResultCode] and never embeds the rejected URL in an exception or
 * log message.
 */
object SdkRequestValidator {

    const val MAX_ID_LENGTH: Int = 128
    const val MAX_FILE_NAME_LENGTH: Int = 255
    const val MAX_FOLDER_NAME_LENGTH: Int = 128

    private val SCHEME_REGEX = Regex("^([A-Za-z][A-Za-z0-9+.\\-]*):")

    /** Hosts (and subdomains) excluded by the YouTube policy. */
    private val YOUTUBE_BASE_DOMAINS = listOf(
        "youtube.com",
        "youtu.be",
        "yt.be",
        "youtube-nocookie.com",
        "googlevideo.com",
        "ytimg.com",
        "youtube.googleapis.com",
        "youtubei.googleapis.com",
    )

    private val YOUTUBE_SCHEMES = setOf("youtube", "vnd.youtube")

    /** Strong DRM indicator tokens kept lowercase; matched against host, path and query. */
    private val DRM_SUBSTRING_MARKERS = listOf(
        "widevine",
        "playready",
        "fairplay",
        "clearkey",
        "drmtoday",
        "edef8ba9",
        "contentprotection",
    )

    /** DRM/encrypted container or manifest path markers. */
    private val DRM_PATH_MARKERS = listOf(".ism", ".wvm", ".dcf")

    private val DRM_TOKEN_REGEX = Regex("(^|[^a-z0-9])drm([^a-z0-9]|$)")

    /**
     * Validates a full start request. Returns [SdkResultCode.OK] when the request may start.
     */
    fun validate(
        request: SdkDownloadRequest,
        protection: SdkContentProtection = SdkContentProtection.NONE,
    ): SdkResultCode {
        val urlCode = validateUrl(request.url)
        if (urlCode != SdkResultCode.OK) return urlCode
        when (protection) {
            SdkContentProtection.NONE -> Unit
            SdkContentProtection.ENCRYPTED_STREAM -> return SdkResultCode.ENCRYPTED_STREAM_NOT_SUPPORTED
            SdkContentProtection.DRM_PROTECTED -> return SdkResultCode.DRM_PROTECTED
        }
        request.fileName?.let { name ->
            if (validateFileName(name) != SdkResultCode.OK) return SdkResultCode.INVALID_REQUEST
        }
        if (validateDestination(request.destination) != SdkResultCode.OK) {
            return SdkResultCode.INVALID_DESTINATION
        }
        request.clientRequestId?.let { id ->
            if (validateClientRequestId(id) != SdkResultCode.OK) return SdkResultCode.INVALID_REQUEST
        }
        return SdkResultCode.OK
    }

    /**
     * Validates one URL in isolation. Leading/trailing whitespace is trimmed; the schemes `http`
     * and `https` are accepted, YouTube hosts/schemes return [SdkResultCode.YOUTUBE_NOT_SUPPORTED],
     * DRM/encrypted-stream indicators return [SdkResultCode.DRM_PROTECTED], other schemes return
     * [SdkResultCode.UNSUPPORTED_SCHEME] and blank/malformed URLs (including URLs with embedded
     * credentials) return [SdkResultCode.INVALID_URL].
     */
    fun validateUrl(rawUrl: String): SdkResultCode {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return SdkResultCode.INVALID_URL
        if (trimmed.any { it.isISOControl() }) return SdkResultCode.INVALID_URL
        val schemeMatch = SCHEME_REGEX.find(trimmed) ?: return SdkResultCode.INVALID_URL
        val scheme = schemeMatch.groupValues[1].lowercase()
        if (scheme in YOUTUBE_SCHEMES) return SdkResultCode.YOUTUBE_NOT_SUPPORTED
        if (scheme != "http" && scheme != "https") return SdkResultCode.UNSUPPORTED_SCHEME
        val normalized = "$scheme:" + trimmed.substring(schemeMatch.value.length)
        val afterScheme = normalized.substring(scheme.length + 1)
        if (!afterScheme.startsWith("//")) return SdkResultCode.INVALID_URL
        val authority = afterScheme.substring(2)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        if (authority.isEmpty()) return SdkResultCode.INVALID_URL
        val parsed = normalized.toHttpUrlOrNull() ?: return SdkResultCode.INVALID_URL
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return SdkResultCode.INVALID_URL
        }
        if (isYoutubeHost(parsed.host)) return SdkResultCode.YOUTUBE_NOT_SUPPORTED
        if (isDrmIndicatingUrl(parsed.host, parsed.encodedPath, parsed.query.orEmpty())) {
            return SdkResultCode.DRM_PROTECTED
        }
        return SdkResultCode.OK
    }

    /** True when [host] is a YouTube-owned host (exact or subdomain, trailing dot ignored). */
    fun isYoutubeHost(host: String): Boolean {
        val normalized = host.trim().trimEnd('.').lowercase()
        if (normalized.isEmpty()) return false
        return YOUTUBE_BASE_DOMAINS.any { normalized == it || normalized.endsWith(".$it") }
    }

    /** Validates an optional caller file name; `null` is allowed. */
    fun validateFileName(fileName: String): SdkResultCode {
        if (fileName.isBlank() || fileName != fileName.trim()) return SdkResultCode.INVALID_REQUEST
        if (fileName.length > MAX_FILE_NAME_LENGTH) return SdkResultCode.INVALID_REQUEST
        if (fileName == "." || fileName == "..") return SdkResultCode.INVALID_REQUEST
        if (fileName.any { it.isISOControl() || it == '/' || it == '\\' }) {
            return SdkResultCode.INVALID_REQUEST
        }
        return SdkResultCode.OK
    }

    /** Validates the destination folder; [SdkDestination.AppDefault] is always valid. */
    fun validateDestination(destination: SdkDestination): SdkResultCode = when (destination) {
        SdkDestination.AppDefault -> SdkResultCode.OK
        is SdkDestination.SubFolder -> validateFolderName(destination.name)
    }

    /** Validates an SDK-issued download id before lookup or transition. */
    fun validateDownloadId(downloadId: String): SdkResultCode {
        if (downloadId.isBlank() || downloadId.length > MAX_ID_LENGTH) return SdkResultCode.INVALID_REQUEST
        if (downloadId != downloadId.trim()) return SdkResultCode.INVALID_REQUEST
        if (downloadId.any { it.isISOControl() || it.isWhitespace() || it == '/' || it == '\\' }) {
            return SdkResultCode.INVALID_REQUEST
        }
        return SdkResultCode.OK
    }

    /** Validates an optional caller correlation id used for idempotent start requests. */
    fun validateClientRequestId(clientRequestId: String): SdkResultCode {
        if (clientRequestId.isBlank() || clientRequestId.length > MAX_ID_LENGTH) {
            return SdkResultCode.INVALID_REQUEST
        }
        if (clientRequestId != clientRequestId.trim()) return SdkResultCode.INVALID_REQUEST
        if (clientRequestId.any { it.isISOControl() || it.isWhitespace() }) {
            return SdkResultCode.INVALID_REQUEST
        }
        return SdkResultCode.OK
    }

    private fun validateFolderName(name: String): SdkResultCode {
        if (name.isBlank() || name != name.trim()) return SdkResultCode.INVALID_DESTINATION
        if (name.length > MAX_FOLDER_NAME_LENGTH) return SdkResultCode.INVALID_DESTINATION
        if (name == "." || name == ".." || name.startsWith('.') || name.endsWith('.')) {
            return SdkResultCode.INVALID_DESTINATION
        }
        if (name.contains("..")) return SdkResultCode.INVALID_DESTINATION
        if (name.any { it.isISOControl() || it == '/' || it == '\\' }) {
            return SdkResultCode.INVALID_DESTINATION
        }
        return SdkResultCode.OK
    }

    private fun isDrmIndicatingUrl(host: String, encodedPath: String, query: String): Boolean {
        val loweredHost = host.lowercase()
        val loweredPath = encodedPath.lowercase()
        val loweredQuery = query.lowercase()
        val combined = "$loweredHost $loweredPath $loweredQuery"
        if (DRM_SUBSTRING_MARKERS.any { combined.contains(it) }) return true
        if (DRM_PATH_MARKERS.any { loweredPath.contains(it) }) return true
        return DRM_TOKEN_REGEX.containsMatchIn(combined)
    }
}

private const val UNKNOWN_HOST_LABEL = "unknown/…"

/**
 * Renders only a host label for display/logging. A full URL is reduced with [UrlRedaction];
 * any other value that still looks like a URL fragment (path, query, credentials) collapses to
 * [UNKNOWN_HOST_LABEL] instead of leaking it through `toString`.
 */
private fun safeHostLabel(value: String): String {
    if (value.contains("://")) return UrlRedaction.hostLabel(value)
    val raw = value.trim().removeSuffix("/…")
    val looksLikeHost = raw.isNotEmpty() && raw.none {
        it == '/' || it == '\\' || it == '?' || it == '#' || it == '@' ||
            it.isWhitespace() || it.isISOControl()
    }
    return if (looksLikeHost) value else UNKNOWN_HOST_LABEL
}
