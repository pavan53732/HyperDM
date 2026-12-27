package com.hyperdm.downloads.cloud

import java.net.URI

/**
 * Cloud storage providers supported by HyperDM's transfer contracts (catalog 2.11.1–2.11.8, 2.6.16).
 *
 * Everything in this package is pure Kotlin and provider-neutral: no HTTP client types, no JSON
 * library types, no Android types and no token material appear in the public API.
 */
enum class CloudProvider {
    GOOGLE_DRIVE,
    DROPBOX,
    MEGA,
}

/** The kind of a cloud resource. */
enum class CloudResourceKind {
    FILE,
    FOLDER,
}

/** Coarse category of a file, used for picker icons and locked-video handling. */
enum class CloudFileCategory {
    VIDEO,
    AUDIO,
    IMAGE,
    DOCUMENT,
    ARCHIVE,
    OTHER,
}

/**
 * The provider-side URL shape that produced a [CloudLink]. It is provenance for diagnostics and
 * tests; the canonical location is [CloudLink.normalizedUrl] plus [CloudLink.shareKey].
 */
enum class CloudLinkForm {
    GOOGLE_DRIVE_FILE_PATH,
    GOOGLE_DRIVE_FOLDER_PATH,
    /** `drive.google.com/open?id=...`: Drive does not encode file vs folder in this URL, so the kind is probed via metadata. */
    GOOGLE_DRIVE_OPEN_QUERY,
    GOOGLE_DRIVE_UC_DOWNLOAD,
    GOOGLE_DRIVE_USERCONTENT_DOWNLOAD,
    DROPBOX_SCL_FILE,
    DROPBOX_SCL_FOLDER,
    DROPBOX_SHARED_FILE,
    DROPBOX_SHARED_FOLDER,
    DROPBOX_DIRECT_FILE,
    MEGA_FILE,
    MEGA_FOLDER,
    MEGA_EMBED,
    MEGA_LEGACY_FILE,
    MEGA_LEGACY_FOLDER,
}

/**
 * A recognized cloud share link.
 *
 * Privacy:
 * - [normalizedUrl] is the share URL with tracking parameters, OAuth parameters and fragment keys
 *   removed. It still identifies the shared item, so it is redacted from [toString] and must never
 *   be logged or sent to diagnostics.
 * - [shareKey] carries provider access/decryption key material (MEGA decryption key, Dropbox
 *   `rlkey`, Drive `resourcekey`). It is never placed in [normalizedUrl] and is redacted from
 *   [toString]. Never log it.
 */
data class CloudLink(
    val provider: CloudProvider,
    val form: CloudLinkForm,
    val resourceId: String,
    /** `null` when the link shape is ambiguous (Drive `/open?id=`); resolvers probe metadata to decide. */
    val resourceKind: CloudResourceKind?,
    /** Sensitive sharing/decryption key, if the link carries one. Never log. */
    val shareKey: String? = null,
    /** Share URL without tracking parameters and without secret query parameters/fragments. Do not log. */
    val normalizedUrl: String,
) {
    override fun toString(): String =
        "CloudLink(provider=$provider, form=$form, resourceId=$resourceId, resourceKind=$resourceKind, " +
            "shareKey=${if (shareKey == null) "null" else "<redacted>"}, normalizedUrl=<redacted>)"
}

/** Result of classifying an arbitrary string as a cloud link. */
sealed interface CloudUrlClassification {
    /** The string is a supported cloud share link. */
    data class Cloud(val link: CloudLink) : CloudUrlClassification

    /** The host belongs to a supported provider, but the URL is not a supported file/folder share link. */
    data class Unsupported(
        val provider: CloudProvider,
        val reason: CloudUnsupportedReason,
        val host: String,
    ) : CloudUrlClassification

    /** Not a supported cloud host (or not a valid http/https URL). */
    data object NotCloud : CloudUrlClassification

    val isCloud: Boolean
        get() = this !is NotCloud
}

/** Why a provider URL was not accepted as a cloud share link. */
enum class CloudUnsupportedReason {
    UNRECOGNIZED_PATH,
    MISSING_RESOURCE_ID,
    SHORT_LINK,
    PERSONAL_PAGE,
    UNSUPPORTED_HOST,
}

/**
 * Detects Google Drive, Dropbox and MEGA share links and extracts their provider resource ids and
 * sharing keys (2.11.2, 2.11.4, 2.11.5, 2.6.16).
 *
 * The classifier is total: malformed strings, non-http schemes and lookalike hosts return
 * [CloudUrlClassification.NotCloud] and never throw.
 */
object CloudUrlClassifier {

    private const val MAX_URL_LENGTH = 8_192

    private val DRIVE_FILE_PATH = Regex("""^/file(?:/u/\d+)?/d/([A-Za-z0-9_-]+)(?:/.*)?$""")
    private val DRIVE_FOLDER_PATH = Regex("""^/drive(?:/u/\d+|/mobile)?/folders/([A-Za-z0-9_-]+)(?:/.*)?$""")
    private val DROPBOX_SCL_FILE = Regex("""^/scl/fi/([A-Za-z0-9_-]+)(?:/.*)?$""")
    private val DROPBOX_SCL_FOLDER = Regex("""^/scl/fo/([A-Za-z0-9_-]+)(?:/.*)?$""")
    private val DROPBOX_SHARED_FILE = Regex("""^/s/([A-Za-z0-9_-]+)(?:/.*)?$""")
    private val DROPBOX_SHARED_FOLDER = Regex("""^/sh/([A-Za-z0-9_-]+)(?:/.*)?$""")
    private val MEGA_FILE_PATH = Regex("""^/(?:file|embed)/([A-Za-z0-9_-]{6,})(?:/.*)?$""")
    private val MEGA_FOLDER_PATH = Regex("""^/folder/([A-Za-z0-9_-]{6,})(?:/.*)?$""")

    private val DRIVE_ID = Regex("""^[A-Za-z0-9_-]+$""")
    private val SHARE_KEY = Regex("""^[A-Za-z0-9_-]+$""")
    private val MEGA_KEY = Regex("""^[A-Za-z0-9_-]{6,}$""")
    private val MEGA_ID = Regex("""^[A-Za-z0-9_-]{6,}$""")

    private const val DRIVE_HOST = "drive.google.com"
    private const val DRIVE_UC_HOST = "drive.usercontent.google.com"
    private const val DOCS_HOST = "docs.google.com"
    private const val DROPBOX_HOST = "www.dropbox.com"
    private const val MEGA_CANONICAL_HOST = "mega.nz"

    /** Classifies [rawUrl]. Never throws. */
    fun classify(rawUrl: String): CloudUrlClassification {
        val prepared = prepare(rawUrl) ?: return CloudUrlClassification.NotCloud
        val uri = try {
            URI(prepared)
        } catch (_: Exception) {
            return CloudUrlClassification.NotCloud
        }
        val scheme = uri.scheme?.lowercase() ?: return CloudUrlClassification.NotCloud
        if (scheme != "http" && scheme != "https") return CloudUrlClassification.NotCloud
        val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return CloudUrlClassification.NotCloud
        if (uri.userInfo != null) return CloudUrlClassification.NotCloud
        val port = uri.port
        if (port != -1 && port != 80 && port != 443) return CloudUrlClassification.NotCloud

        val path = trimTrailingSlash(uri.rawPath.orEmpty())
        val rawQuery = uri.rawQuery
        val rawFragment = uri.rawFragment.orEmpty()
        val query = parseQuery(rawQuery)

        return when {
            isDriveHost(host) -> classifyDrive(host, path, query)
            isDropboxHost(host) -> classifyDropbox(host, path, query)
            isMegaHost(host) -> classifyMega(host, path, rawFragment)
            else -> CloudUrlClassification.NotCloud
        }
    }

    /** Convenience for callers that only need the matched link. */
    fun classifyLink(rawUrl: String): CloudLink? =
        (classify(rawUrl) as? CloudUrlClassification.Cloud)?.link

    fun isCloudLink(rawUrl: String): Boolean = classify(rawUrl) is CloudUrlClassification.Cloud

    // region Google Drive

    private fun classifyDrive(
        host: String,
        path: String,
        query: List<Pair<String, String>>,
    ): CloudUrlClassification {
        if (host == DOCS_HOST) {
            return CloudUrlClassification.Unsupported(CloudProvider.GOOGLE_DRIVE, CloudUnsupportedReason.UNRECOGNIZED_PATH, host)
        }
        if (host == DRIVE_UC_HOST) {
            if (path == "/download") {
                val id = queryValue(query, "id")?.takeIf { DRIVE_ID.matches(it) }
                    ?: return CloudUrlClassification.Unsupported(
                        CloudProvider.GOOGLE_DRIVE,
                        CloudUnsupportedReason.MISSING_RESOURCE_ID,
                        host,
                    )
                val normalized = buildUrl(
                    host = DRIVE_UC_HOST,
                    path = "/download",
                    params = essentialParams(query, setOf("id", "export")),
                )
                return CloudUrlClassification.Cloud(
                    CloudLink(
                        provider = CloudProvider.GOOGLE_DRIVE,
                        form = CloudLinkForm.GOOGLE_DRIVE_USERCONTENT_DOWNLOAD,
                        resourceId = id,
                        resourceKind = CloudResourceKind.FILE,
                        shareKey = queryValue(query, "resourcekey")?.takeIf { SHARE_KEY.matches(it) },
                        normalizedUrl = normalized,
                    ),
                )
            }
            return CloudUrlClassification.Unsupported(CloudProvider.GOOGLE_DRIVE, CloudUnsupportedReason.UNRECOGNIZED_PATH, host)
        }
        if (host != DRIVE_HOST && !host.endsWith(".$DRIVE_HOST")) {
            return CloudUrlClassification.NotCloud
        }

        val shareKey = queryValue(query, "resourcekey")?.takeIf { SHARE_KEY.matches(it) }

        DRIVE_FILE_PATH.matchEntire(path)?.let { match ->
            val id = match.groupValues[1]
            return CloudUrlClassification.Cloud(
                CloudLink(
                    provider = CloudProvider.GOOGLE_DRIVE,
                    form = CloudLinkForm.GOOGLE_DRIVE_FILE_PATH,
                    resourceId = id,
                    resourceKind = CloudResourceKind.FILE,
                    shareKey = shareKey,
                    normalizedUrl = buildUrl(host = DRIVE_HOST, path = path, params = emptyList()),
                ),
            )
        }
        DRIVE_FOLDER_PATH.matchEntire(path)?.let { match ->
            val id = match.groupValues[1]
            return CloudUrlClassification.Cloud(
                CloudLink(
                    provider = CloudProvider.GOOGLE_DRIVE,
                    form = CloudLinkForm.GOOGLE_DRIVE_FOLDER_PATH,
                    resourceId = id,
                    resourceKind = CloudResourceKind.FOLDER,
                    shareKey = shareKey,
                    normalizedUrl = buildUrl(host = DRIVE_HOST, path = path, params = emptyList()),
                ),
            )
        }
        if (path == "/open") {
            val id = queryValue(query, "id")?.takeIf { DRIVE_ID.matches(it) }
                ?: return CloudUrlClassification.Unsupported(
                    CloudProvider.GOOGLE_DRIVE,
                    CloudUnsupportedReason.MISSING_RESOURCE_ID,
                    host,
                )
            return CloudUrlClassification.Cloud(
                CloudLink(
                    provider = CloudProvider.GOOGLE_DRIVE,
                    form = CloudLinkForm.GOOGLE_DRIVE_OPEN_QUERY,
                    resourceId = id,
                    resourceKind = null,
                    shareKey = shareKey,
                    normalizedUrl = buildUrl(host = DRIVE_HOST, path = "/open", params = listOf("id" to id)),
                ),
            )
        }
        if (path == "/uc") {
            val id = queryValue(query, "id")?.takeIf { DRIVE_ID.matches(it) }
                ?: return CloudUrlClassification.Unsupported(
                    CloudProvider.GOOGLE_DRIVE,
                    CloudUnsupportedReason.MISSING_RESOURCE_ID,
                    host,
                )
            return CloudUrlClassification.Cloud(
                CloudLink(
                    provider = CloudProvider.GOOGLE_DRIVE,
                    form = CloudLinkForm.GOOGLE_DRIVE_UC_DOWNLOAD,
                    resourceId = id,
                    resourceKind = CloudResourceKind.FILE,
                    shareKey = shareKey,
                    normalizedUrl = buildUrl(host = DRIVE_HOST, path = "/uc", params = essentialParams(query, setOf("id", "export"))),
                ),
            )
        }
        if (path.startsWith("/file/d/") || path.startsWith("/file/u/") ||
            path.startsWith("/drive/") || path == "/open" || path == "/uc"
        ) {
            return CloudUrlClassification.Unsupported(CloudProvider.GOOGLE_DRIVE, CloudUnsupportedReason.MISSING_RESOURCE_ID, host)
        }
        return CloudUrlClassification.Unsupported(CloudProvider.GOOGLE_DRIVE, CloudUnsupportedReason.UNRECOGNIZED_PATH, host)
    }

    // endregion

    // region Dropbox

    private fun classifyDropbox(
        host: String,
        path: String,
        query: List<Pair<String, String>>,
    ): CloudUrlClassification {
        val rlkey = queryValue(query, "rlkey")?.takeIf { SHARE_KEY.matches(it) }
        val essential = essentialParams(query, setOf("dl", "preview", "raw"))
        val normalizedHost = if (host == "dropbox.com") DROPBOX_HOST else host

        DROPBOX_SCL_FILE.matchEntire(path)?.let { match ->
            return dropboxLink(
                CloudLinkForm.DROPBOX_SCL_FILE,
                CloudResourceKind.FILE,
                match.groupValues[1],
                rlkey,
                buildUrl(normalizedHost, path, essential),
            )
        }
        DROPBOX_SCL_FOLDER.matchEntire(path)?.let { match ->
            return dropboxLink(
                CloudLinkForm.DROPBOX_SCL_FOLDER,
                CloudResourceKind.FOLDER,
                match.groupValues[1],
                rlkey,
                buildUrl(normalizedHost, path, essential),
            )
        }
        DROPBOX_SHARED_FOLDER.matchEntire(path)?.let { match ->
            return dropboxLink(
                CloudLinkForm.DROPBOX_SHARED_FOLDER,
                CloudResourceKind.FOLDER,
                match.groupValues[1],
                rlkey,
                buildUrl(normalizedHost, path, essential),
            )
        }
        DROPBOX_SHARED_FILE.matchEntire(path)?.let { match ->
            val form = if (host.startsWith("dl.")) CloudLinkForm.DROPBOX_DIRECT_FILE else CloudLinkForm.DROPBOX_SHARED_FILE
            return dropboxLink(
                form,
                CloudResourceKind.FILE,
                match.groupValues[1],
                rlkey,
                buildUrl(normalizedHost, path, essential),
            )
        }
        if (path == "/l" || path.startsWith("/l/")) {
            return CloudUrlClassification.Unsupported(CloudProvider.DROPBOX, CloudUnsupportedReason.SHORT_LINK, host)
        }
        if (path.startsWith("/scl/")) {
            return CloudUrlClassification.Unsupported(CloudProvider.DROPBOX, CloudUnsupportedReason.UNRECOGNIZED_PATH, host)
        }
        if (path.isEmpty() || path == "/home" || path.startsWith("/home/") ||
            path == "/app" || path == "/recents" || path == "/preview"
        ) {
            return CloudUrlClassification.Unsupported(CloudProvider.DROPBOX, CloudUnsupportedReason.PERSONAL_PAGE, host)
        }
        return CloudUrlClassification.Unsupported(CloudProvider.DROPBOX, CloudUnsupportedReason.UNRECOGNIZED_PATH, host)
    }

    private fun dropboxLink(
        form: CloudLinkForm,
        kind: CloudResourceKind,
        id: String,
        shareKey: String?,
        normalizedUrl: String,
    ): CloudUrlClassification =
        CloudUrlClassification.Cloud(
            CloudLink(
                provider = CloudProvider.DROPBOX,
                form = form,
                resourceId = id,
                resourceKind = kind,
                shareKey = shareKey,
                normalizedUrl = normalizedUrl,
            ),
        )

    // endregion

    // region MEGA

    private fun classifyMega(
        host: String,
        path: String,
        rawFragment: String,
    ): CloudUrlClassification {
        if (path.isEmpty() || path == "/") {
            return classifyMegaLegacy(host, rawFragment)
        }
        MEGA_FILE_PATH.matchEntire(path)?.let { match ->
            val id = match.groupValues[1]
            if (!MEGA_ID.matches(id)) {
                return CloudUrlClassification.Unsupported(CloudProvider.MEGA, CloudUnsupportedReason.MISSING_RESOURCE_ID, host)
            }
            val form = if (path.startsWith("/embed/")) CloudLinkForm.MEGA_EMBED else CloudLinkForm.MEGA_FILE
            return megaLink(form, CloudResourceKind.FILE, id, megaKeyFromFragment(rawFragment))
        }
        MEGA_FOLDER_PATH.matchEntire(path)?.let { match ->
            val id = match.groupValues[1]
            return megaLink(CloudLinkForm.MEGA_FOLDER, CloudResourceKind.FOLDER, id, megaKeyFromFragment(rawFragment))
        }
        if (path.startsWith("/file/") || path.startsWith("/folder/") || path.startsWith("/embed/")) {
            return CloudUrlClassification.Unsupported(CloudProvider.MEGA, CloudUnsupportedReason.MISSING_RESOURCE_ID, host)
        }
        return CloudUrlClassification.Unsupported(CloudProvider.MEGA, CloudUnsupportedReason.UNRECOGNIZED_PATH, host)
    }

    private fun classifyMegaLegacy(host: String, rawFragment: String): CloudUrlClassification {
        val folderPrefix = rawFragment.startsWith("F!")
        val filePrefix = rawFragment.startsWith("!")
        if (!folderPrefix && !filePrefix) {
            return CloudUrlClassification.Unsupported(CloudProvider.MEGA, CloudUnsupportedReason.MISSING_RESOURCE_ID, host)
        }
        val payload = rawFragment.substring(if (folderPrefix) 2 else 1)
        val tokens = payload.split('!')
        val id = tokens.getOrNull(0).orEmpty()
        if (!MEGA_ID.matches(id)) {
            return CloudUrlClassification.Unsupported(CloudProvider.MEGA, CloudUnsupportedReason.MISSING_RESOURCE_ID, host)
        }
        val key = tokens.getOrNull(1)?.takeIf { MEGA_KEY.matches(it) }
        return if (folderPrefix) {
            megaLink(CloudLinkForm.MEGA_LEGACY_FOLDER, CloudResourceKind.FOLDER, id, key)
        } else {
            megaLink(CloudLinkForm.MEGA_LEGACY_FILE, CloudResourceKind.FILE, id, key)
        }
    }

    private fun megaKeyFromFragment(rawFragment: String): String? {
        if (rawFragment.isEmpty()) return null
        val candidate = if ('!' in rawFragment) rawFragment.substringAfterLast('!') else rawFragment
        return candidate.takeIf { MEGA_KEY.matches(it) }
    }

    private fun megaLink(
        form: CloudLinkForm,
        kind: CloudResourceKind,
        id: String,
        key: String?,
    ): CloudUrlClassification {
        val segment = if (kind == CloudResourceKind.FOLDER) "folder" else "file"
        return CloudUrlClassification.Cloud(
            CloudLink(
                provider = CloudProvider.MEGA,
                form = form,
                resourceId = id,
                resourceKind = kind,
                shareKey = key,
                normalizedUrl = "https://$MEGA_CANONICAL_HOST/$segment/$id",
            ),
        )
    }

    // endregion

    // region shared helpers

    private fun isDriveHost(host: String): Boolean =
        host == DRIVE_HOST || host.endsWith(".$DRIVE_HOST") || host == DRIVE_UC_HOST ||
            host.endsWith(".$DRIVE_UC_HOST") || host == DOCS_HOST

    private fun isDropboxHost(host: String): Boolean =
        host == "www.dropbox.com" || host == "dropbox.com" || host == "dl.dropbox.com" ||
            host == "dl.dropboxusercontent.com" || host.endsWith(".dropbox.com")

    private fun isMegaHost(host: String): Boolean =
        host == "mega.nz" || host == "www.mega.nz" || host == "mega.io" || host == "www.mega.io" ||
            host == "mega.co.nz" || host == "www.mega.co.nz" || host.endsWith(".mega.nz") ||
            host.endsWith(".mega.io")

    /**
     * Trims, unwraps common copy artifacts, rejects control characters/whitespace and lowercases the
     * scheme and authority while preserving path and query case (resource ids are case-sensitive).
     * Returns `null` for anything that is not an http(s) authority URL without user info.
     */
    private fun prepare(raw: String): String? {
        var value = raw.trim()
        if (value.isEmpty() || value.length > MAX_URL_LENGTH) return null
        if (value.startsWith("<") && value.endsWith(">")) {
            value = value.substring(1, value.length - 1).trim()
        }
        value = value.trim('"', '\'', '`').trim()
        if (value.isEmpty()) return null
        if (value.any { it.isWhitespace() || it.isISOControl() }) return null
        if (value.startsWith("//")) {
            value = "https:$value"
        } else if (!SCHEME_PREFIX.containsMatchIn(value)) {
            value = "https://$value"
        }
        val separator = value.indexOf("://")
        if (separator <= 0) return null
        val scheme = value.substring(0, separator).lowercase()
        if (scheme != "http" && scheme != "https") return null
        val after = value.substring(separator + 3)
        val authorityEnd = after.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) after.length else it }
        val authority = after.substring(0, authorityEnd)
        if (authority.isEmpty() || authority.contains('@')) return null
        if (!AUTHORITY_PATTERN.matches(authority)) return null
        val rest = after.substring(authorityEnd)
        return "$scheme://${authority.lowercase()}$rest"
    }

    private fun trimTrailingSlash(path: String): String {
        if (path.length <= 1) return path
        return path.trimEnd('/').ifEmpty { "/" }
    }

    private fun parseQuery(rawQuery: String?): List<Pair<String, String>> {
        if (rawQuery.isNullOrEmpty()) return emptyList()
        val result = ArrayList<Pair<String, String>>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) continue
            val index = part.indexOf('=')
            val key = if (index < 0) part else part.substring(0, index)
            val value = if (index < 0) "" else part.substring(index + 1)
            if (key.isNotEmpty()) result.add(key to value)
        }
        return result
    }

    private fun queryValue(query: List<Pair<String, String>>, key: String): String? =
        query.firstOrNull { it.first == key }?.second?.takeIf { it.isNotEmpty() }

    private fun essentialParams(query: List<Pair<String, String>>, allowed: Set<String>): List<Pair<String, String>> =
        query.filter { it.first in allowed && it.second.isNotEmpty() && isSafeParamValue(it.second) }

    private fun isSafeParamValue(value: String): Boolean =
        value.length <= 512 && value.all { it.code in 0x21..0x7E && it != '&' && it != '#' }

    private fun buildUrl(host: String, path: String, params: List<Pair<String, String>>): String {
        val base = "https://$host$path"
        if (params.isEmpty()) return base
        return base + "?" + params.joinToString("&") { "${it.first}=${it.second}" }
    }

    private val SCHEME_PREFIX = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""")
    private val AUTHORITY_PATTERN = Regex("""^[A-Za-z0-9.-]+(?::\d{1,5})?$""")

    // endregion
}

/**
 * Provider-neutral auth state snapshot. It never carries token material (2.11.1, 2.11.3, 2.11.5).
 *
 * A file owner disabling downloads is a per-file restriction, not an auth state: it is represented
 * by [CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS] and [CloudError.OwnerDisabledDownloads] and
 * must never be turned into a sign-in prompt. [Blocked] covers a provider-disabled account.
 */
sealed interface CloudAuthState {
    val provider: CloudProvider

    /** No token for the provider. */
    data class SignedOut(override val provider: CloudProvider) : CloudAuthState

    /**
     * A token is stored. The token value itself is intentionally absent from this contract.
     * [expiresAtEpochMillis] is the wall-clock expiry when known; scopes are provider scope ids.
     */
    data class TokenPresent(
        override val provider: CloudProvider,
        val expiresAtEpochMillis: Long? = null,
        val scopes: List<String> = emptyList(),
    ) : CloudAuthState {
        fun isExpiredAt(nowMillis: Long): Boolean =
            expiresAtEpochMillis != null && nowMillis >= expiresAtEpochMillis

        override fun toString(): String =
            "TokenPresent(provider=$provider, expiresAtEpochMillis=$expiresAtEpochMillis, scopes=$scopes)"
    }

    /** The stored token/session is expired and a refresh is required. [canRefresh] is false when the refresh credential is unusable. */
    data class Expired(
        override val provider: CloudProvider,
        val canRefresh: Boolean = true,
    ) : CloudAuthState

    /** The provider account is blocked, suspended or disabled (e.g. MEGA account blocked). */
    data class Blocked(override val provider: CloudProvider) : CloudAuthState
}

val CloudAuthState.isSignedIn: Boolean
    get() = this is CloudAuthState.TokenPresent

/** True when a refresh must happen before another provider call can succeed. */
val CloudAuthState.requiresRefresh: Boolean
    get() = this is CloudAuthState.Expired && canRefresh

/** True when the user must sign in again (no token, or refresh credential unusable). */
val CloudAuthState.requiresSignIn: Boolean
    get() = this is CloudAuthState.SignedOut || (this is CloudAuthState.Expired && !canRefresh)

/** The action a person must take to resolve a restriction or error. UI maps this to localized text. */
enum class CloudUserAction {
    NONE,
    SIGN_IN,
    REFRESH_SESSION,
    RETRY_LATER,
    REQUEST_ACCESS,
    CONTACT_OWNER,
    OPEN_IN_BROWSER,
    CHOOSE_OTHER_FILE,
}

/**
 * Why a cloud node or request is restricted (2.11.2, 2.11.4, 2.11.7).
 *
 * [userAction] is the honest next step. In particular [OWNER_DISABLED_DOWNLOADS] maps to
 * [CloudUserAction.CONTACT_OWNER] and [promptsSignIn] is `false`, so an owner-disabled file never
 * shows a misleading "sign in" prompt. Only [SIGN_IN_REQUIRED] and [SESSION_EXPIRED] prompt for
 * authentication.
 */
enum class CloudRestrictionReason(
    val userAction: CloudUserAction,
    val retryable: Boolean,
) {
    OWNER_DISABLED_DOWNLOADS(CloudUserAction.CONTACT_OWNER, retryable = false),
    RESTRICTED_FILE(CloudUserAction.REQUEST_ACCESS, retryable = false),
    ACCESS_DENIED(CloudUserAction.REQUEST_ACCESS, retryable = false),
    LOCKED_VIDEO(CloudUserAction.OPEN_IN_BROWSER, retryable = false),
    SIGN_IN_REQUIRED(CloudUserAction.SIGN_IN, retryable = false),
    SESSION_EXPIRED(CloudUserAction.REFRESH_SESSION, retryable = false),
    UNSUPPORTED_LINK(CloudUserAction.OPEN_IN_BROWSER, retryable = false),
    INVALID_SHARE_KEY(CloudUserAction.OPEN_IN_BROWSER, retryable = false),
    NOT_FOUND(CloudUserAction.CHOOSE_OTHER_FILE, retryable = false),
    LINK_EXPIRED(CloudUserAction.OPEN_IN_BROWSER, retryable = false),
    RATE_LIMITED(CloudUserAction.RETRY_LATER, retryable = true),
    QUOTA_EXCEEDED(CloudUserAction.RETRY_LATER, retryable = true),
    ACCOUNT_BLOCKED(CloudUserAction.OPEN_IN_BROWSER, retryable = false),
    TRANSIENT_FAILURE(CloudUserAction.RETRY_LATER, retryable = true),
    MALFORMED_RESPONSE(CloudUserAction.RETRY_LATER, retryable = true),
    UNKNOWN(CloudUserAction.RETRY_LATER, retryable = false),
    ;

    /** True only for authentication failures; owner-disabled/restricted/access-denied never prompt to sign in. */
    val promptsSignIn: Boolean
        get() = userAction == CloudUserAction.SIGN_IN || userAction == CloudUserAction.REFRESH_SESSION

    val isAuthenticationProblem: Boolean
        get() = this == SIGN_IN_REQUIRED || this == SESSION_EXPIRED
}

/**
 * Typed cloud resolution error (2.11.2, 2.11.3, 2.11.4, 2.11.7).
 *
 * Errors carry provider status codes and a short provider error code only; they never carry OAuth
 * tokens, raw URLs, signed parameters or full response bodies.
 */
sealed class CloudError(
    val restriction: CloudRestrictionReason,
    message: String,
) : Exception(message) {
    abstract val provider: CloudProvider?
    open val httpStatus: Int? = null
    open val retryAfterSeconds: Long? = null

    /** Short provider error token/reason (e.g. `fileOwnerDisabled`, `invalid_token`, `mega:-16`). Never a body dump. */
    open val providerCode: String? = null

    val userAction: CloudUserAction get() = restriction.userAction
    val retryable: Boolean get() = restriction.retryable
    val promptsSignIn: Boolean get() = restriction.promptsSignIn
    val isAuthenticationProblem: Boolean get() = restriction.isAuthenticationProblem
    val isOwnerDisabled: Boolean get() = restriction == CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS

    /** The file owner disabled downloads; the honest remedy is contacting the owner, never signing in. */
    data class OwnerDisabledDownloads(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS,
        "The owner of this file has disabled downloads.",
    )

    data class RestrictedFile(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.RESTRICTED_FILE,
        "This file is restricted by the cloud provider and cannot be downloaded.",
    )

    data class AccessDenied(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.ACCESS_DENIED,
        "Access to this cloud item was denied.",
    )

    data class SignInRequired(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = 401,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.SIGN_IN_REQUIRED,
        "Sign in to the cloud provider to continue.",
    )

    /** Expired session/token: refresh the stored session before retrying (2.11.3). */
    data class SessionExpired(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = 401,
        val refreshAvailable: Boolean = true,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.SESSION_EXPIRED,
        "The cloud session has expired. Refresh the session to continue.",
    ) {
        val requiresRefresh: Boolean get() = refreshAvailable
        val signInFallbackRequired: Boolean get() = !refreshAvailable
    }

    /** Browser-detected locked video link (Drive): playable in the browser only, not directly downloadable (2.11.2). */
    data class LockedVideo(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.LOCKED_VIDEO,
        "This video is locked by its owner and can only be played in the browser.",
    )

    data class NotFound(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.NOT_FOUND,
        "The cloud item was not found.",
    )

    data class LinkExpired(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.LINK_EXPIRED,
        "This shared cloud link has expired.",
    )

    data class InvalidShareKey(
        override val provider: CloudProvider? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.INVALID_SHARE_KEY,
        "This shared link is missing or has an invalid access key.",
    )

    data class UnsupportedLink(
        override val provider: CloudProvider? = null,
        val unsupportedReason: CloudUnsupportedReason? = null,
    ) : CloudError(
        CloudRestrictionReason.UNSUPPORTED_LINK,
        "This cloud link is not supported.",
    )

    data class RateLimited(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = 429,
        override val retryAfterSeconds: Long? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.RATE_LIMITED,
        "The cloud provider is rate limiting requests. Try again later.",
    )

    data class QuotaExceeded(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val retryAfterSeconds: Long? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.QUOTA_EXCEEDED,
        "The cloud provider download quota was exceeded. Try again later.",
    )

    data class AccountBlocked(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.ACCOUNT_BLOCKED,
        "The cloud provider account is blocked or disabled.",
    )

    data class TransientFailure(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val retryAfterSeconds: Long? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.TRANSIENT_FAILURE,
        "The cloud provider returned a temporary error. Try again later.",
    )

    data class MalformedResponse(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.MALFORMED_RESPONSE,
        "The cloud provider returned a response that could not be understood.",
    )

    data class Unknown(
        override val provider: CloudProvider? = null,
        override val httpStatus: Int? = null,
        override val retryAfterSeconds: Long? = null,
        override val providerCode: String? = null,
    ) : CloudError(
        CloudRestrictionReason.UNKNOWN,
        "The cloud provider request failed.",
    )
}

/** Outcome of a resolver call: either a value or a typed [CloudError]. */
sealed interface CloudResult<out T> {
    data class Success<T>(val value: T) : CloudResult<T>
    data class Failure(val error: CloudError) : CloudResult<Nothing>
}

val CloudResult<*>.isSuccess: Boolean get() = this is CloudResult.Success
val CloudResult<*>.isFailure: Boolean get() = this is CloudResult.Failure

fun <T> CloudResult<T>.getOrNull(): T? = when (this) {
    is CloudResult.Success -> value
    is CloudResult.Failure -> null
}

fun CloudResult<*>.errorOrNull(): CloudError? = when (this) {
    is CloudResult.Failure -> error
    is CloudResult.Success -> null
}

/** Where a [CloudNode] came from. */
enum class CloudNodeSource {
    /** The node is the target of the share link itself. */
    SHARED_LINK,
    /** The node was returned while listing a shared folder. */
    FOLDER_LISTING,
    /** The node was returned from an authenticated account listing (e.g. Drive metadata lookup). */
    ACCOUNT_LOOKUP,
    /** The node was created from browser-level detection (e.g. a locked video link). */
    BROWSER_DETECTED,
}

/** Provenance of a [CloudNode]: how it was discovered. Contains no link keys or URLs. */
data class CloudProvenance(
    val source: CloudNodeSource,
    val parentId: String? = null,
    /** Path from the link root using `/` separators; always a safe relative path when present. */
    val relativePath: String? = null,
) {
    init {
        if (relativePath != null) {
            require(CloudPathSafety.isSafeRelativePath(relativePath)) {
                "Provenance relativePath must be a safe relative path"
            }
        }
    }
}

/**
 * A file or folder returned by a cloud resolver (2.11.1–2.11.8).
 *
 * A node is downloadable exactly when [restriction] is `null`. Restricted nodes explain why with a
 * [CloudRestrictionReason] so the picker and Link Grabber can show clearer explanations (2.11.4, 2.11.7).
 */
data class CloudNode(
    val provider: CloudProvider,
    val id: String,
    val name: String,
    val kind: CloudResourceKind,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val fileCategory: CloudFileCategory = CloudFileCategory.OTHER,
    val children: List<CloudNode> = emptyList(),
    /** True when [children] is the complete folder listing (an empty loaded folder is genuinely empty). */
    val childrenLoaded: Boolean = false,
    /** Non-null when the item cannot be downloaded directly; the reason explains why. */
    val restriction: CloudRestrictionReason? = null,
    val provenance: CloudProvenance = CloudProvenance(CloudNodeSource.SHARED_LINK),
    val modifiedAtEpochMillis: Long? = null,
) {
    init {
        require(id.isNotBlank()) { "Cloud node id must not be blank" }
        require(name.isNotBlank()) { "Cloud node name must not be blank" }
        require(sizeBytes == null || sizeBytes >= 0L) { "Cloud node size must not be negative" }
        require(modifiedAtEpochMillis == null || modifiedAtEpochMillis >= 0L) { "Cloud node modified time must not be negative" }
        require(kind != CloudResourceKind.FILE || children.isEmpty()) { "A file node cannot have children" }
    }

    val downloadable: Boolean get() = restriction == null
    val isFolder: Boolean get() = kind == CloudResourceKind.FOLDER
    val isFile: Boolean get() = kind == CloudResourceKind.FILE

    /** Finds this node or a descendant by provider id. */
    fun find(id: String): CloudNode? {
        if (this.id == id) return this
        for (child in children) {
            child.find(id)?.let { return it }
        }
        return null
    }

    /** Pre-order flattening of this node and all descendants. */
    fun flatten(): List<CloudNode> {
        val result = ArrayList<CloudNode>()
        fun visit(node: CloudNode) {
            result.add(node)
            node.children.forEach(::visit)
        }
        visit(this)
        return result
    }

    /** Downloadable file descendants (excludes folders and restricted files). */
    fun downloadableFiles(): List<CloudNode> =
        flatten().filter { it.kind == CloudResourceKind.FILE && it.downloadable }

    /**
     * Total size in bytes for folder dialogs and selection totals (2.11.8):
     * - a file returns [sizeBytes];
     * - a folder with a provider-reported aggregate [sizeBytes] returns that aggregate;
     * - an empty folder returns `0` only when its listing is loaded, otherwise `null` (unknown);
     * - a folder with children returns the sum, or `null` when any child size is unknown.
     */
    fun totalSizeBytes(): Long? {
        if (kind == CloudResourceKind.FILE) return sizeBytes
        if (sizeBytes != null) return sizeBytes
        if (children.isEmpty()) return if (childrenLoaded) 0L else null
        var total = 0L
        for (child in children) {
            val childTotal = child.totalSizeBytes() ?: return null
            total += childTotal
        }
        return total
    }
}

/** Safe path/name helpers shared by resolvers, the picker and archive plans. */
object CloudPathSafety {
    private const val MAX_SEGMENT_LENGTH = 255

    /** A single file or folder name: non-blank, no separators, control characters or dot-only names. */
    fun isSafeSegment(segment: String): Boolean {
        if (segment.isBlank() || segment.length > MAX_SEGMENT_LENGTH) return false
        if (segment == "." || segment == "..") return false
        return segment.none { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() }
    }

    fun isSafeFileName(name: String): Boolean = isSafeSegment(name)

    /**
     * A `/`-separated relative path safe against path traversal and zip-slip: no leading/trailing
     * slash, no empty segments, no `.`/`..`, no backslash and no control characters.
     */
    fun isSafeRelativePath(path: String): Boolean {
        if (path.isEmpty() || path.length > MAX_SEGMENT_LENGTH * 32) return false
        if (path.startsWith("/") || path.endsWith("/") || '\\' in path || '\u0000' in path) return false
        return path.split('/').all { isSafeSegment(it) }
    }

    /** Joins a safe parent path (or null for root) and a segment, returning `null` when the result would be unsafe. */
    fun joinRelativePath(parent: String?, segment: String): String? {
        if (!isSafeSegment(segment)) return null
        if (parent.isNullOrEmpty()) return segment
        if (!isSafeRelativePath(parent)) return null
        val joined = "$parent/$segment"
        return if (isSafeRelativePath(joined)) joined else null
    }
}

/**
 * A resolved HTTP transfer for one cloud node. The download engine performs the request.
 *
 * Privacy: [url] may be a signed/derived URL and [shareKey] may be decryption key material; both are
 * redacted from [toString] and must never be logged or put into diagnostics.
 */
data class CloudTransferTarget(
    val provider: CloudProvider,
    val nodeId: String,
    val fileName: String,
    /** Resolved download URL. Sensitive: never log. */
    val url: String,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    /** Destination path relative to the download root (folder/archive downloads). Must be a safe relative path. */
    val relativePath: String? = null,
    /** True when the request must carry `Authorization: Bearer <token>` from the token store; the token is never stored here. */
    val requiresBearerAuth: Boolean = false,
    /** Provider decryption/sharing key needed to decode the response (MEGA, Dropbox `rlkey`). Sensitive: never log. */
    val shareKey: String? = null,
) {
    init {
        require(nodeId.isNotBlank()) { "Transfer target nodeId must not be blank" }
        require(fileName.isNotBlank()) { "Transfer target fileName must not be blank" }
        require(url.isNotBlank()) { "Transfer target url must not be blank" }
        require(sizeBytes == null || sizeBytes >= 0L) { "Transfer target size must not be negative" }
        if (relativePath != null) {
            require(CloudPathSafety.isSafeRelativePath(relativePath)) {
                "Transfer target relativePath must be a safe relative path"
            }
        }
    }

    override fun toString(): String =
        "CloudTransferTarget(provider=$provider, nodeId=$nodeId, fileName=$fileName, sizeBytes=$sizeBytes, " +
            "mimeType=$mimeType, relativePath=$relativePath, requiresBearerAuth=$requiresBearerAuth, " +
            "url=<redacted>, shareKey=${if (shareKey == null) "null" else "<redacted>"})"
}

/** A node that was deliberately left out of a plan, with its honest explanation (2.11.4, 2.11.7). */
data class CloudSkippedItem(
    val node: CloudNode,
    val reason: CloudRestrictionReason,
) {
    init {
        require(node.restriction == reason) { "Skipped item reason must match the node restriction" }
        require(!node.downloadable) { "A downloadable node cannot be skipped as restricted" }
    }
}

/**
 * What the download engine should do with a resolved cloud link.
 *
 * - [DirectDownload]: one shared file or a single selected file (Drive/Dropbox/MEGA).
 * - [FolderExpansion]: a shared folder expanded into child targets (selected files or the full tree).
 * - [ZipArchive]: a whole shared folder fetched as a provider-generated ZIP (Dropbox whole-folder ZIP).
 */
sealed interface CloudDownloadPlan {
    val link: CloudLink
    val provider: CloudProvider get() = link.provider
    val targets: List<CloudTransferTarget>
    val skipped: List<CloudSkippedItem> get() = emptyList()

    data class DirectDownload(
        override val link: CloudLink,
        val node: CloudNode,
        val target: CloudTransferTarget,
    ) : CloudDownloadPlan {
        init {
            require(node.kind == CloudResourceKind.FILE) { "DirectDownload requires a file node" }
            require(node.downloadable) { "A restricted node cannot produce a direct download" }
            require(target.nodeId == node.id) { "DirectDownload target must reference the node" }
            require(target.provider == link.provider) { "DirectDownload target provider must match the link" }
        }

        override val targets: List<CloudTransferTarget> get() = listOf(target)
    }

    data class FolderExpansion(
        override val link: CloudLink,
        val folder: CloudNode,
        override val targets: List<CloudTransferTarget> = emptyList(),
        override val skipped: List<CloudSkippedItem> = emptyList(),
    ) : CloudDownloadPlan {
        init {
            require(folder.kind == CloudResourceKind.FOLDER) { "FolderExpansion requires a folder node" }
            require(folder.downloadable) { "A restricted folder cannot be expanded" }
            require(targets.all { it.provider == link.provider }) { "All folder targets must belong to the link provider" }
            val paths = targets.mapNotNull { it.relativePath }
            require(paths.size == paths.distinct().size) { "Folder targets must have unique relative paths" }
            val ids = targets.map { it.nodeId }
            require(ids.size == ids.distinct().size) { "Folder targets must have unique node ids" }
            if (folder.children.isNotEmpty()) {
                val knownIds = folder.flatten().map { it.id }.toSet()
                require(targets.all { it.nodeId in knownIds }) { "Folder targets must reference nodes in the folder tree" }
            }
            require(skipped.all { !it.node.downloadable }) { "Skipped items must be restricted nodes" }
        }
    }

    data class ZipArchive(
        override val link: CloudLink,
        val folder: CloudNode,
        val archiveFileName: String,
        val target: CloudTransferTarget,
        override val skipped: List<CloudSkippedItem> = emptyList(),
    ) : CloudDownloadPlan {
        init {
            require(folder.kind == CloudResourceKind.FOLDER) { "ZipArchive requires a folder node" }
            require(archiveFileName.endsWith(".zip", ignoreCase = true)) { "Archive name must end with .zip" }
            require(CloudPathSafety.isSafeFileName(archiveFileName)) { "Archive name must be a safe file name" }
            require(target.nodeId == folder.id) { "ZipArchive target must reference the folder" }
            require(target.provider == link.provider) { "ZipArchive target provider must match the link" }
            require(target.relativePath == null) { "ZipArchive target must not carry a relative path" }
            require(skipped.all { !it.node.downloadable }) { "Skipped items must be restricted nodes" }
        }

        override val targets: List<CloudTransferTarget> get() = listOf(target)
    }
}

/**
 * Contract implemented by every cloud provider resolver (Google Drive, Dropbox, MEGA).
 *
 * Resolvers never throw for provider failures; they return [CloudResult.Failure] with a typed
 * [CloudError]. Tokens are never embedded in plans, nodes or errors: a target only says whether a
 * bearer token is required (`requiresBearerAuth`), and the download engine obtains it from the
 * encrypted token store ([CloudTokenProvider]).
 */
interface CloudProviderResolver {
    val provider: CloudProvider

    /** Reads the stored auth state; never returns token material. */
    suspend fun authState(): CloudAuthState

    /** Resolves a classified share link into a download plan. */
    suspend fun resolve(link: CloudLink, auth: CloudAuthState): CloudResult<CloudDownloadPlan>

    /** Loads the children of a folder node (for the picker and folder expansion). */
    suspend fun expandFolder(folder: CloudNode, auth: CloudAuthState): CloudResult<CloudNode>

    fun supports(link: CloudLink): Boolean = link.provider == provider

    /** Classifies [url] and resolves it, mapping non-cloud/unsupported links to [CloudError.UnsupportedLink]. */
    suspend fun resolve(url: String, auth: CloudAuthState): CloudResult<CloudDownloadPlan> =
        when (val classification = CloudUrlClassifier.classify(url)) {
            is CloudUrlClassification.Cloud ->
                if (supports(classification.link)) {
                    resolve(classification.link, auth)
                } else {
                    CloudResult.Failure(CloudError.UnsupportedLink(provider))
                }
            is CloudUrlClassification.Unsupported ->
                CloudResult.Failure(CloudError.UnsupportedLink(classification.provider))
            CloudUrlClassification.NotCloud ->
                CloudResult.Failure(CloudError.UnsupportedLink(null))
        }
}

/**
 * Narrow token lookup used by download executors for targets with `requiresBearerAuth = true`.
 * Implementations live in `:storage` (encrypted token store); no token value is ever returned to
 * callers of the resolver contracts.
 */
interface CloudTokenProvider {
    suspend fun authState(provider: CloudProvider): CloudAuthState
}
