package com.hyperdm.downloads.sheet

import com.hyperdm.core.network.UrlRedaction

/**
 * Pure, JVM-testable model for the native download sheet.
 *
 * Responsibilities:
 *  - consume the flat candidate list from the discovery layer (Assignment 10),
 *  - split confirmed eligible videos from inferred Possible links,
 *  - collapse streaming segments and tiny partial clips,
 *  - group fragments and alternate qualities under one video key,
 *  - order videos main-first,
 *  - expose redacted, human-readable quality labels and ballpark sizes.
 *
 * The sheet never renders raw URLs: every visible label comes from fixed format/resolution tokens
 * or [UrlRedaction]. Full URLs are retained only for the transfer or an explicit reveal/copy intent.
 */
class DownloadSheetModel {

    /**
     * Builds the sheet view from the flat candidate list. Counts distinct confirmed videos.
     *
     * [pageTitle] is the selected tab's document title; when the main video carries no
     * Content-Disposition name of its own it becomes the group's human name, the sheet's title
     * line and the downloaded file's name base. It is cleaned of site suffixes (matched against
     * [pageHostLabel], the page host as produced by `UrlRedaction.hostLabel`, or the candidate
     * host when omitted) and rejected if it looks like a URL or carries a query string.
     */
    fun build(
        candidates: List<SheetCandidate>,
        pageTitle: String? = null,
        pageHostLabel: String? = null,
    ): DownloadSheetState {
        val sanitized = candidates.map { candidate ->
            candidate.copy(displayName = sanitizeDisplayName(candidate.displayName, candidate.url))
        }
        val filtered = suppressSegmentNoise(sanitized)
        val confirmed = filtered.filter { it.confirmed }
        val titleHost = pageHostLabel
            ?: (confirmed.firstOrNull()?.url ?: filtered.firstOrNull()?.url)?.let(UrlRedaction::hostLabel)
        val title = cleanPageTitle(pageTitle, titleHost)
        val videos = groupAndOrder(confirmed, markMain = true, fallbackTitle = title)
        val inferred = filtered.filterNot { it.confirmed }
        return DownloadSheetState(
            videos = videos,
            possibleLinks = groupAndOrder(inferred, markMain = false),
            confirmedVideoCount = videos.count { it.availability == SheetAvailability.AVAILABLE },
        )
    }

    /**
     * Suggested download file name for [quality] of [group]: the video's own title (or a
     * Content-Disposition name) plus the quality tag, e.g. `My video - 2160p.mp4`.
     * The result is a safe single path segment with no forbidden characters.
     */
    fun fileNameFor(group: VideoGroup, quality: QualityOption): String {
        val base = sanitizeFileBase(group.displayName) ?: DEFAULT_FILE_BASE
        val tag = qualityTag(quality)
        val stem = if (tag != null && !base.contains(tag, ignoreCase = true)) {
            "$base - $tag"
        } else {
            base
        }
        return "$stem.${extensionFor(quality.contentType)}"
    }

    /**
     * Link-like, redacted display form of a media URL: host plus the final file name when that
     * segment is a plain media file name. Query strings, fragments and opaque path tokens are
     * never included; the full URL stays behind the explicit Reveal action.
     */
    fun redactedUrl(url: String): String {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return UrlRedaction.hostLabel(url)
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return UrlRedaction.hostLabel(url)
        val safeTail = safeLinkTail(uri.rawPath)
        return if (safeTail != null) "$host/…/$safeTail" else "$host/…"
    }

    /**
     * Raw server-side name of a media file (its final path segment), when that segment is a plain
     * media file name rather than an opaque token. Rows are named after the video title, so this
     * is shown only as the row menu's informational "Server name" entry; query strings and
     * fragments are never part of it, and null means the URL carries no printable file name.
     */
    fun serverFileName(url: String): String? {
        val path = runCatching { java.net.URI(url) }.getOrNull()?.rawPath ?: return null
        return safeLinkTail(path)
    }

    private fun safeLinkTail(path: String?): String? {
        val last = (path ?: "").substringAfterLast('/')
        return last.takeIf { candidate ->
            candidate.length <= MAX_LINK_TAIL_CHARS && SAFE_LINK_TAIL_REGEX.matches(candidate)
        }
    }

    /** Number of selectable file rows across confirmed videos (one row per quality). */
    fun detectedFileCount(state: DownloadSheetState): Int =
        state.videos.sumOf { it.qualities.size } + state.possibleLinks.size

    /** Drops every explicit selection, revealed URL and batch check so the sheet starts fresh. */
    fun withSelectionsCleared(state: DownloadSheetState): DownloadSheetState =
        state.copy(selectedQualities = emptyMap())

    /** Returns a copy with the quality chosen for a video. */
    fun withSelectedQuality(state: DownloadSheetState, videoId: String, qualityId: String): DownloadSheetState =
        state.copy(selectedQualities = state.selectedQualities + (videoId to qualityId))

    /** The selected quality for a video, falling back to its first (preferred) quality. */
    fun selectedQuality(state: DownloadSheetState, group: VideoGroup): QualityOption {
        val byId = group.qualities.associateBy { it.id }
        return state.selectedQualities[group.id]?.let { byId[it] } ?: group.qualities.firstOrNull()
            ?: error("Video group has no qualities")
    }

    /**
     * Actionable link actions for a quality row, gated by transfer-contract support.
     * Unavailable videos (DRM, live, unsupported) and unknown rows yield no actions.
     */
    fun actionsFor(
        state: DownloadSheetState,
        videoId: String,
        qualityId: String,
        saveForLaterSupported: Boolean,
    ): List<LinkAction> {
        val group = state.videos.firstOrNull { it.id == videoId } ?: return emptyList()
        if (group.qualities.none { it.id == qualityId }) return emptyList()
        if (group.availability != SheetAvailability.AVAILABLE) return emptyList()
        val actions = mutableListOf<LinkAction>()
        actions += LinkAction.DownloadNow(videoId, qualityId)
        if (saveForLaterSupported) actions += LinkAction.SaveForLater(videoId, qualityId)
        actions += LinkAction.RevealUrl(videoId, qualityId)
        actions += LinkAction.CopyUrl(videoId, qualityId)
        return actions
    }

    /**
     * Drops obvious streaming segments and tiny ungrouped range-clip leftovers when the same
     * document already has a confirmed manifest or a much larger main video. This is the sheet's
     * last line of defence; [com.hyperdm.media.MediaCatalog] rejects segments at observation time.
     */
    private fun suppressSegmentNoise(candidates: List<SheetCandidate>): List<SheetCandidate> {
        val byDocument = candidates.groupBy { it.documentId ?: "" }
        val hasEnrichedManifest = byDocument.mapValues { (_, list) ->
            list.any { candidate ->
                candidate.availability == SheetAvailability.AVAILABLE &&
                    (candidate.sourceType == SheetSourceType.HLS ||
                        candidate.sourceType == SheetSourceType.DASH ||
                        candidate.variants.isNotEmpty())
            }
        }
        val largestByDocument = byDocument.mapValues { (_, list) ->
            list.filter { it.confirmed }.maxOfOrNull { it.contentLength ?: 0L } ?: 0L
        }
        return candidates.filterNot { candidate ->
            val doc = candidate.documentId ?: ""
            val tinyPartial = candidate.sourceType == SheetSourceType.DIRECT &&
                candidate.variants.isEmpty() &&
                candidate.contentLength in 1L until MIN_CLIP_BYTES &&
                (hasEnrichedManifest[doc] == true || (largestByDocument[doc] ?: 0L) >= MIN_CLIP_BYTES)
            isSegmentLike(candidate) || tinyPartial
        }
    }

    private fun isSegmentLike(candidate: SheetCandidate): Boolean {
        val base = candidate.contentType?.substringBefore(';')?.trim()?.lowercase()
        if (base in SEGMENT_CONTENT_TYPES) return true
        val path = runCatching {
            val uri = java.net.URI(candidate.url)
            uri.rawPath ?: uri.path ?: ""
        }.getOrNull() ?: return false
        return SEGMENT_PATH_PATTERNS.any { it.containsMatchIn(path) }
    }

    private fun groupAndOrder(
        candidates: List<SheetCandidate>,
        markMain: Boolean,
        fallbackTitle: String? = null,
    ): List<VideoGroup> {
        val byKey = LinkedHashMap<String, MutableList<SheetCandidate>>()
        for (candidate in candidates) {
            byKey.getOrPut(videoKey(candidate)) { mutableListOf() }.add(candidate)
        }
        val groups = byKey.values.map { merge(it) }.sortedWith(groupComparator)
        return groups.mapIndexed { index, group ->
            if (markMain) {
                group.copy(
                    isMain = index == 0,
                    // The page title describes the page's main video; never attach it to other
                    // clips that happen to be on the same page.
                    displayName = group.displayName ?: if (index == 0) fallbackTitle else null,
                )
            } else {
                group.copy(isMain = false)
            }
        }
    }

    private fun merge(members: List<SheetCandidate>): VideoGroup {
        val main = members.maxWithOrNull(memberComparator) ?: error("empty group")
        val durationMs = members.maxOfOrNull { it.durationMs ?: 0L }?.takeIf { it > 0L }
        val seen = HashSet<String>()
        val qualities = mutableListOf<QualityOption>()
        for (member in members.sortedWith(memberComparator)) {
            if (member.variants.isEmpty()) {
                if (seen.add(member.url)) {
                    qualities += member.asSingleQuality(ordinal = fallbackOrdinal(qualities, member))
                }
            } else {
                for (variant in member.variants) {
                    // Renditions of one manifest share the same internal source URL; key on the
                    // rendition metadata so distinct qualities are never collapsed into one.
                    val key = variant.url + "|" + variant.resolution + "|" +
                        variant.bandwidth + "|" + variant.codecs
                    if (seen.add(key)) {
                        qualities += variant.toQuality(
                            member,
                            ordinal = fallbackOrdinal(qualities, member),
                            durationMs = durationMs,
                        )
                        // Keep the declared pixel dimensions on the row for "Resolution: WxH".
                    }
                }
            }
        }
        val tracks = members.flatMap { it.tracks }.distinctBy { it.url }
        val bandwidth = members.flatMap { it.variants }
            .mapNotNull { it.bandwidth?.takeIf { bps -> bps > 0 } }
            .maxOrNull()
        val estimatedFromBandwidth = if (durationMs != null && bandwidth != null) {
            durationMs * bandwidth.toLong() / 8_000L
        } else {
            null
        }
        val estimatedSizeBytes = members.firstNotNullOfOrNull { it.estimatedSizeBytes?.takeIf { it > 0L } }
            ?: estimatedFromBandwidth
        return VideoGroup(
            id = "g" + Integer.toHexString(videoKey(members.first()).hashCode()),
            displayName = main.displayName,
            hostLabel = UrlRedaction.hostLabel(main.url),
            isMain = false,
            sourceType = main.sourceType,
            durationMs = durationMs,
            // A manifest's Content-Length is the playlist text size, not the video size; only
            // direct media responses carry an exact byte length.
            contentLength = members
                .filter { it.sourceType == SheetSourceType.DIRECT || it.sourceType == SheetSourceType.UNKNOWN }
                .maxOfOrNull { it.contentLength ?: 0L }
                ?.takeIf { it > 0L },
            availability = main.availability,
            sessionRequirement = if (members.any { it.sessionRequirement == SheetSessionRequirement.REQUIRED }) {
                SheetSessionRequirement.REQUIRED
            } else {
                SheetSessionRequirement.UNKNOWN
            },
            qualities = qualities,
            tracks = tracks,
            candidateIds = members.map { it.id },
            tabId = main.tabId,
            documentId = main.documentId,
            estimatedSizeBytes = estimatedSizeBytes,
        )
    }

    /** Ordinal among fallback (no resolution/bandwidth) qualities of the same format. */
    private fun fallbackOrdinal(qualities: List<QualityOption>, owner: SheetCandidate): Int {
        val format = SheetLabels.formatLabel(owner.sourceType, owner.contentType)
        return 1 + qualities.count { quality ->
            quality.resolution == null && quality.bandwidth == null &&
                SheetLabels.formatLabel(quality.sourceType, quality.contentType) == format
        }
    }

    private fun SheetVariant.toQuality(
        owner: SheetCandidate,
        ordinal: Int,
        durationMs: Long?,
    ): QualityOption {
        val identity = url + "|" + resolution + "|" + bandwidth + "|" + codecs
        return QualityOption(
            id = "q:" + Integer.toHexString(identity.hashCode()),
            label = SheetLabels.qualityLabel(
                resolution = resolution,
                bandwidth = bandwidth,
                sourceType = owner.sourceType,
                contentType = owner.contentType,
                ordinal = ordinal,
                hostLabel = UrlRedaction.hostLabel(url),
            ),
            resolution = resolution,
            codecs = codecs,
            bandwidth = bandwidth,
            width = width,
            height = height,
            url = url,
            contentType = owner.contentType,
            sourceType = owner.sourceType,
            sessionRequirement = owner.sessionRequirement,
            availability = owner.availability,
            estimatedSizeBytes = if (durationMs != null && bandwidth != null && bandwidth > 0) {
                durationMs * bandwidth.toLong() / 8_000L
            } else {
                null
            },
        )
    }

    private fun SheetCandidate.asSingleQuality(ordinal: Int): QualityOption = QualityOption(
        id = "q:" + Integer.toHexString(url.hashCode()),
        label = SheetLabels.qualityLabel(
            resolution = null,
            bandwidth = null,
            sourceType = sourceType,
            contentType = contentType,
            ordinal = ordinal,
            hostLabel = UrlRedaction.hostLabel(url),
        ),
        url = url,
        contentType = contentType,
        sourceType = sourceType,
        sessionRequirement = sessionRequirement,
        availability = availability,
    )

    /**
     * Group identity: document + host + directory + normalized filename stem. Fragments and
     * alternate qualities of one video (e.g. `main.mp4` and `main.m3u8`) share the stem and merge;
     * numbered segments (`seg-001.m4s`, `00001.ts`, `chunk_12.mp4`) collapse to one family key;
     * distinct videos on the same page stay separate. When no stem can be derived, fall back to
     * the candidate identity so nothing merges accidentally.
     */
    private fun videoKey(candidate: SheetCandidate): String =
        (candidate.documentId ?: "") + "|" + (familyStem(candidate.url) ?: "id:" + candidate.id)

    private fun familyStem(url: String): String? = runCatching {
        val uri = java.net.URI(url)
        val host = uri.host ?: return null
        val path = uri.rawPath ?: ""
        val dir = path.substringBeforeLast('/')
        val stem = path.substringAfterLast('/').substringBeforeLast('.')
        if (stem.isBlank()) null else host + dir + "/" + normalizeStem(stem)
    }.getOrNull()

    /** Collapses numbered segment stems while leaving distinct numbered videos untouched. */
    private fun normalizeStem(stem: String): String {
        if (PURE_NUMBER_REGEX.matches(stem)) return "segments"
        val prefixed = PREFIXED_SEGMENT_REGEX.find(stem)?.groupValues?.get(1)
        if (prefixed != null) return prefixed.ifBlank { "segments" }
        if (LEADING_SEGMENT_REGEX.matches(stem)) return "segments"
        return stem
    }

    /** Rejects display names that are URLs, paths, query strings, or just the host label. */
    private fun sanitizeDisplayName(raw: String?, url: String): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.length > MAX_DISPLAY_NAME_CHARS) return null
        if (value.contains("://") || value.contains('?') || value.contains('/') ||
            value.contains('\\') || value == UrlRedaction.hostLabel(url)
        ) return null
        return value.takeIf { it.isNotBlank() }
    }

    /**
     * Cleans a page title for display and file naming: collapses whitespace, rejects URL-like
     * or query-bearing strings, and drops a trailing site-name segment such as " | xHamster"
     * when it matches the host's brand. Returns null when nothing usable remains.
     */
    private fun cleanPageTitle(raw: String?, hostLabel: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.length > MAX_PAGE_TITLE_CHARS) return null
        if (value.contains("://") || value.contains('?')) return null
        val stripped = stripSiteSuffix(value, hostLabel)
        val cleaned = stripped.replace(Regex("\\s+"), " ").trim(' ', '-', '|', '·', '—')
        return cleaned.takeIf { it.isNotBlank() }
    }

    private fun stripSiteSuffix(title: String, hostLabel: String?): String {
        val brands = hostBrands(hostLabel)
        if (brands.isEmpty()) return title
        for (separator in SITE_TITLE_SEPARATORS) {
            val index = title.lastIndexOf(separator)
            if (index <= 0) continue
            val tail = title.substring(index + separator.length)
            val normalized = tail.lowercase().filter { it.isLetterOrDigit() }
            if (normalized.length >= 3 && brands.any { normalized.startsWith(it) }) {
                return title.substring(0, index).trim()
            }
        }
        return title
    }

    /**
     * Brand-like tokens of the host: every label except the public suffix, letters only
     * (e.g. `video-nss.xhamster46.desi` → `videonss`, `xhamster`), keeping those ≥ 4 chars.
     */
    private fun hostBrands(hostLabel: String?): List<String> {
        val host = hostLabel?.substringBefore('/')?.substringBefore(':') ?: return emptyList()
        val labels = host.split('.').filter { it.isNotBlank() }
        if (labels.isEmpty()) return emptyList()
        val brandLabels = if (labels.size > 1) labels.dropLast(1) else labels
        return brandLabels.map { it.lowercase().filter(Char::isLetter) }
            .filter { it.length >= 4 }
            .sortedByDescending { it.length }
    }

    /** Turns an arbitrary title into a safe file-name base (no path separators or controls). */
    private fun sanitizeFileBase(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleaned = buildString {
            for (ch in value) {
                append(if (ch in FORBIDDEN_FILE_CHARS || ch.isISOControl()) ' ' else ch)
            }
        }.replace(Regex("\\s+"), " ").trim(' ', '.')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return null
        return cleaned.take(MAX_FILE_BASE_CHARS).trim(' ', '.', '-').takeIf { it.isNotEmpty() }
    }

    /** Short quality token used in a file name: "2160p", "720p", "4K" or null. */
    private fun qualityTag(quality: QualityOption): String? {
        val firstToken = quality.label.substringBefore(" · ").trim()
        if (RESOLUTION_TAG_REGEX.matches(firstToken)) return firstToken
        val height = quality.height?.takeIf { it > 0 }
            ?: quality.resolution?.trim()?.let { res ->
                res.substringAfter('x', res).filter { it.isDigit() }.toIntOrNull()
            }
        return height?.takeIf { it > 0 }?.let { "${it}p" }
    }

    private fun extensionFor(contentType: String?): String {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return "mp4"
        return when {
            base.contains("webm") -> "webm"
            base.contains("quicktime") -> "mov"
            base.contains("matroska") -> "mkv"
            base.contains("ogg") -> "ogg"
            base.startsWith("audio/") -> "m4a"
            base.startsWith("image/") ->
                base.substringAfter('/').substringBefore('+').takeIf { it.isNotBlank() } ?: "jpg"
            else -> "mp4"
        }
    }

    private companion object {
        const val MIN_CLIP_BYTES = 1_000_000L
        const val MAX_DISPLAY_NAME_CHARS = 120
        const val MAX_PAGE_TITLE_CHARS = 200
        const val MAX_FILE_BASE_CHARS = 110
        const val MAX_LINK_TAIL_CHARS = 48
        const val DEFAULT_FILE_BASE = "video"

        val FORBIDDEN_FILE_CHARS = charArrayOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
        val SITE_TITLE_SEPARATORS = listOf(" | ", " — ", " - ", " · ", " • ")
        val RESOLUTION_TAG_REGEX = Regex("^(?:\\d{3,4}[pP]|[248][kK])$")
        val SAFE_LINK_TAIL_REGEX = Regex(
            "^[A-Za-z0-9._-]{1,48}\\.(?:m3u8|mpd|mp4|webm|mov|mkv|ts|m4s)$",
            RegexOption.IGNORE_CASE,
        )

        val SEGMENT_CONTENT_TYPES = setOf(
            "video/mp2t",
            "video/iso.segment",
            "video/mp4s",
            "audio/mp2t",
            "audio/iso.segment",
            "audio/mp4s",
        )

        val SEGMENT_PATH_PATTERNS = listOf(
            Regex("\\.(?:ts|m4s|cmfv|cmfa|m4f)$", RegexOption.IGNORE_CASE),
            Regex("(?:^|[._/-])seg(?:ment)?[-_]?\\d+", RegexOption.IGNORE_CASE),
            Regex("(?:^|[._/-])chunk[-_]?\\d+", RegexOption.IGNORE_CASE),
            Regex("(?:^|[._/-])fragment", RegexOption.IGNORE_CASE),
            Regex("(?:^|/)\\d{4,}\\.(?:ts|m4s)$", RegexOption.IGNORE_CASE),
        )

        val PURE_NUMBER_REGEX = Regex("^\\d{3,}$")
        val PREFIXED_SEGMENT_REGEX =
            Regex("(?i)^(.+?)[._-]?(?:seg|segment|chunk|part|frag|fragment)[._-]?\\d+$")
        val LEADING_SEGMENT_REGEX =
            Regex("(?i)^(?:seg|segment|chunk|part|frag|fragment)[._-]?\\d+$")

        val memberComparator = compareByDescending<SheetCandidate> { it.variants.size }
            .thenByDescending { it.durationMs ?: 0L }
            .thenByDescending { it.contentLength ?: 0L }

        val groupComparator = compareByDescending<VideoGroup> { it.qualities.size }
            .thenByDescending { it.durationMs ?: 0L }
            .thenByDescending { it.contentLength ?: 0L }
    }
}

/**
 * Builds redacted, human-readable quality labels from metadata only. No URL, path, query or host
 * string is ever used when source type, content type, resolution or bandwidth is available.
 */
object SheetLabels {

    /**
     * Redacted headline label for a video group: the best quality's label (`1080p · HLS`,
     * `720p · MP4`, `~2.5 Mbps · DASH`), falling back to the host label only when the quality
     * label repeats it. Never a URL.
     */
    fun primaryLabel(group: VideoGroup): String {
        val best = group.qualities.maxWithOrNull(
            compareBy<QualityOption>(
                { it.height ?: resolutionHeight(it.resolution) ?: 0 },
                { it.width ?: 0 },
                { it.bandwidth ?: 0 },
            ),
        ) ?: return group.hostLabel
        return best.label.trim().takeIf { it.isNotEmpty() && it != group.hostLabel } ?: group.hostLabel
    }

    private fun resolutionHeight(resolution: String?): Int? {
        val text = resolution?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        regexHeight.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return text.substringAfter('x', "").filter { it.isDigit() }.toIntOrNull()
    }

    private val regexHeight = Regex("(\\d{3,4})p\\b")

    fun formatLabel(sourceType: SheetSourceType, contentType: String?): String? = when (sourceType) {
        SheetSourceType.HLS -> "HLS"
        SheetSourceType.DASH -> "DASH"
        SheetSourceType.DIRECT -> when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
            "video/mp4" -> "MP4"
            "video/webm" -> "WebM"
            "video/quicktime" -> "MOV"
            "video/x-matroska" -> "MKV"
            "video/ogg" -> "OGG"
            null -> null
            else -> if (contentType.startsWith("audio/", ignoreCase = true)) "Audio" else null
        }
        SheetSourceType.UNKNOWN -> null
    }

    fun qualityLabel(
        resolution: String?,
        bandwidth: Int?,
        sourceType: SheetSourceType,
        contentType: String?,
        ordinal: Int,
        hostLabel: String,
    ): String {
        val format = formatLabel(sourceType, contentType)
        val res = resolution?.trim()?.takeIf { it.isNotEmpty() }
        val rate = bandwidth?.takeIf { it > 0 }?.let(::formatBitrate)
        val parts = mutableListOf<String>()
        when {
            res != null -> {
                parts += res
                format?.let { parts += it }
                rate?.let { parts += it }
            }
            rate != null -> {
                parts += "~$rate"
                format?.let { parts += it }
            }
            format != null -> {
                parts += format
                parts += ordinal.toString()
            }
        }
        return parts.joinToString(" · ").ifEmpty { hostLabel }
    }

    private fun formatBitrate(bps: Int): String {
        val mbps = bps / 1_000_000.0
        return if (mbps >= 1.0) "%.1f Mbps".format(mbps) else "%.0f kbps".format(bps / 1_000.0)
    }
}
