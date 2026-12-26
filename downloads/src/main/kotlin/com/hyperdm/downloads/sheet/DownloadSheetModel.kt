package com.hyperdm.downloads.sheet

import com.hyperdm.core.network.UrlRedaction

import java.net.URI
import kotlin.math.floor

/**
 * Pure, JVM-testable model for the native download sheet.
 *
 * Responsibilities:
 *  - consume the flat candidate list from the discovery layer,
 *  - split confirmed eligible videos from inferred Possible links,
 *  - collapse streaming segments and tiny partial clips,
 *  - group fragments and alternate qualities under one video key,
 *  - apply captured-list filters and the webpage-title toggle,
 *  - expose redacted, human-readable quality labels and ballpark sizes.
 *
 * The sheet never renders raw URLs: every visible label comes from fixed format/resolution tokens
 * or [UrlRedaction]. Full URLs are retained only for the transfer or an explicit reveal/copy intent.
 */
class DownloadSheetModel {

    /**
     * Builds the sheet view from the flat candidate list. Counts distinct confirmed videos.
     * [pageTitle] is used as a filename label for the main video when it has no name of its own;
     * [showPageTitle] toggles webpage-title display (2.6.27); [filter] narrows captured rows (2.6.5).
     */
    fun build(
        candidates: List<SheetCandidate>,
        filter: CaptureListFilter = CaptureListFilter.DEFAULT,
        pageTitle: String? = null,
        pageHostLabel: String? = null,
        showPageTitle: Boolean = true,
    ): DownloadSheetState {
        val sanitized = candidates.map { candidate ->
            candidate.copy(
                displayName = sanitizeDisplayName(candidate.displayName, candidate.url),
                pageTitle = if (showPageTitle) sanitizeDisplayName(candidate.pageTitle, candidate.url) else null,
            )
        }
        val filtered = suppressSegmentNoise(sanitized)
        val confirmed = filtered.filter { it.confirmed }.collapseChunks()
        val titleHost = pageHostLabel
            ?: (confirmed.firstOrNull()?.url ?: filtered.firstOrNull()?.url)?.let(UrlRedaction::hostLabel)
        val title = if (showPageTitle) cleanPageTitle(pageTitle, titleHost) else null
        val videos = groupAndOrder(confirmed, markMain = true, fallbackTitle = title, showPageTitle = showPageTitle)
            .filter(filter::accepts)
        val inferred = filtered.filterNot { it.confirmed }.collapseChunks()
        return DownloadSheetState(
            videos = videos,
            possibleLinks = groupAndOrder(inferred, false).filter(filter::accepts),
            confirmedVideoCount = videos.count { it.availability == SheetAvailability.AVAILABLE },
        )
    }

    /**
     * Suggested download file name for [quality] of [group]: the video's own title (or a
     * Content-Disposition name) plus the quality tag, e.g. `My video - 2160p.mp4`.
     * The result is a safe single path segment with no forbidden characters.
     */
    fun fileNameFor(group: VideoGroup, quality: QualityOption): String {
        quality.firstSegmentFileName?.takeIf { it.isNotBlank() }?.let { return it }
        group.firstSegmentFileName?.takeIf { it.isNotBlank() }?.let { return it }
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
     * media file name rather than an opaque token.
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

    fun selectedQuality(state: DownloadSheetState, group: VideoGroup): QualityOption =
        state.selectedQualities[group.id]?.let { selected -> group.qualities.firstOrNull { it.id == selected } }
            ?: group.qualities.firstOrNull() ?: error("Video group has no qualities")

    fun actionsFor(state: DownloadSheetState, videoId: String, qualityId: String, saveForLaterSupported: Boolean): List<LinkAction> {
        val group = state.videos.firstOrNull { it.id == videoId } ?: return emptyList()
        if (group.qualities.none { it.id == qualityId } || group.availability != SheetAvailability.AVAILABLE) return emptyList()
        return buildList {
            add(LinkAction.DownloadNow(videoId, qualityId))
            if (saveForLaterSupported) add(LinkAction.SaveForLater(videoId, qualityId))
            add(LinkAction.RevealUrl(videoId, qualityId)); add(LinkAction.CopyUrl(videoId, qualityId))
        }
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
            // Numbered chunks are collapsed explicitly by collapseChunks(), never dropped as noise.
            (isSegmentLike(candidate) && !isNumberedChunk(candidate)) || tinyPartial
        }
    }

    /** Keeps one representative per numbered segment group before grouping (Wave 4). */
    private fun List<SheetCandidate>.collapseChunks(): List<SheetCandidate> {
        val keys = LinkedHashSet<String>()
        return filter { !isNumberedChunk(it) || keys.add(videoKey(it)) }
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
        showPageTitle: Boolean = true,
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
                    displayName = group.displayName ?: if (index == 0) fallbackTitle else null,
                    pageTitle = if (showPageTitle) group.pageTitle else null,
                )
            } else {
                group.copy(isMain = false, pageTitle = if (showPageTitle) group.pageTitle else null)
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
                    val key = variant.url + "|" + variant.resolution + "|" +
                        variant.bandwidth + "|" + variant.codecs
                    if (seen.add(key)) {
                        qualities += variant.toQuality(
                            member,
                            ordinal = fallbackOrdinal(qualities, member),
                            durationMs = durationMs,
                        )
                    }
                }
            }
        }
        val tracks = members.flatMap { it.tracks }.distinctBy { it.url }
        val hasSegments = members.any { isNumberedChunk(it) }
        val format = when (main.sourceType) {
            SheetSourceType.HLS -> "HLS"
            SheetSourceType.DASH -> "DASH"
            else -> format(main.contentType) ?: "Video"
        }
        val resolutions = members.flatMap { it.variants }.mapNotNull(SheetVariant::resolution)
        val bandwidth = members.flatMap { it.variants }
            .mapNotNull { it.bandwidth?.takeIf { bps -> bps > 0 } }.maxOrNull()
        val estimatedFromBandwidth = if (durationMs != null && bandwidth != null) {
            durationMs * bandwidth.toLong() / 8_000L
        } else {
            null
        }
        val estimatedSizeBytes = members.firstNotNullOfOrNull { it.estimatedSizeBytes?.takeIf { it > 0L } }
            ?: estimatedFromBandwidth
        // Meaningful redacted technical label ("1080p · HLS · 5.0 Mbps", "720p · MP4"), never a URL or host.
        val technicalMetadata = listOfNotNull(
            resolutions.maxOrNull() ?: option("Auto", hasSegments),
            format,
            bandwidth?.takeIf { it > 0 }?.let { "${bitrateLabel(it.toLong())} Mbps" },
        ).joinToString(" · ")
        return VideoGroup(
            id = "g" + Integer.toHexString(videoKey(members.first()).hashCode()),
            displayName = main.displayName,
            hostLabel = UrlRedaction.hostLabel(main.url),
            technicalMetadata = technicalMetadata,
            isMain = false,
            sourceType = main.sourceType,
            durationMs = durationMs,
            contentLength = members
                .filter { it.sourceType == SheetSourceType.DIRECT || it.sourceType == SheetSourceType.UNKNOWN }
                .maxOfOrNull { it.contentLength ?: 0L }
                ?.takeIf { it > 0L },
            availability = main.availability,
            sessionRequirement = if (members.any { it.sessionRequirement == SheetSessionRequirement.REQUIRED })
                SheetSessionRequirement.REQUIRED else SheetSessionRequirement.UNKNOWN,
            qualities = qualities,
            tracks = tracks,
            candidateIds = members.map { it.id },
            tabId = main.tabId,
            documentId = main.documentId,
            estimatedSizeBytes = estimatedSizeBytes,
            pageTitle = members.firstNotNullOfOrNull { sanitizeDisplayName(it.pageTitle, it.url) },
            searchLabels = members.mapNotNull { sanitizeDisplayName(it.displayName, it.url) } +
                listOf(format) + resolutions +
                members.mapNotNull { it.contentType?.substringAfter('/')?.uppercase() },
            segmentCount = members.firstNotNullOfOrNull { it.segmentCount?.takeIf { c -> c > 0 } },
            firstSegmentFileName = members.firstNotNullOfOrNull { it.firstSegmentFileName?.takeIf(String::isNotBlank) },
        )
    }

    /** Ordinal among fallback (no resolution/bandwidth) qualities of the same format. */
    private fun fallbackOrdinal(qualities: List<QualityOption>, owner: SheetCandidate): Int {
        val formatLabel = SheetLabels.formatLabel(owner.sourceType, owner.contentType)
        return 1 + qualities.count { quality ->
            quality.resolution == null && quality.bandwidth == null &&
                SheetLabels.formatLabel(quality.sourceType, quality.contentType) == formatLabel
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
            segmentCount = owner.segmentCount,
            firstSegmentFileName = owner.firstSegmentFileName,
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
        resolution = null,
        url = url,
        contentType = contentType,
        sourceType = sourceType,
        sessionRequirement = sessionRequirement,
        availability = availability,
        estimatedSizeBytes = estimate(),
        segmentCount = segmentCount,
        firstSegmentFileName = firstSegmentFileName,
    )

    private fun SheetCandidate.estimate(): Long? = when {
        estimatedSizeBytes != null -> estimatedSizeBytes.takeIf { it >= 0 }
        durationMs != null && durationMs > 0 -> variants.mapNotNull(SheetVariant::bandwidth)
            .mapNotNull { bits ->
                if (bits <= 0) return@mapNotNull null
                val bytes = durationMs / 1_000.0 * (bits / 8.0)
                bytes.takeIf { it.isFinite() && it > 0 }
                    ?.coerceAtMost(Long.MAX_VALUE.toDouble())?.toLong()?.takeIf { it > 0 }
            }.maxOrNull()
        else -> null
    }

    private fun videoKey(candidate: SheetCandidate): String {
        val chunk = chunkKey(candidate.url)
        if (chunk != null) return (candidate.documentId ?: "") + "|segments"
        val url = runCatching { URI(candidate.url) }.getOrNull()
            ?: return (candidate.documentId ?: "") + "|" + candidate.id
        if (url.scheme == "blob") return (candidate.documentId ?: "") + "|" + url.schemeSpecificPart.substringBeforeLast('/')
        val host = url.host ?: return (candidate.documentId ?: "") + "|" + candidate.id
        val path = url.path.orEmpty().substringBeforeLast('.')
        val base = path.substringAfterLast('/')
        val stem = when {
            Regex("(?i)720[pi]?$").containsMatchIn(base) -> base.replace(Regex("(?i)720[pi]?$"), "")
            Regex("(?i)1080[pi]?$").containsMatchIn(base) -> base.replace(Regex("(?i)1080[pi]?$"), "")
            Regex("(?i)_a\\d+$").containsMatchIn(base) -> base.replace(Regex("(?i)_a\\d+$"), "")
            Regex("(?i)_v\\d+$").containsMatchIn(base) -> base.replace(Regex("(?i)_v\\d+$"), "")
            else -> base
        }
        return (candidate.documentId ?: "") + "|" + host + path.substringBeforeLast('/') + "/" + stem
    }

    private fun isNumberedChunk(candidate: SheetCandidate): Boolean = chunkKey(candidate.url) != null

    private fun chunkKey(url: String): String? {
        val path = runCatching { URI(url).path.orEmpty().lowercase() }.getOrDefault("")
        val extension = path.substringAfterLast('.', "")
        if (extension !in setOf("ts", "m4s", "m2ts", "cmfv", "cmfa")) return null
        val number = path.substringAfterLast('/').substringBefore('.')
        if (!number.any(Char::isDigit)) return null
        if (!Regex("^(?:seg|segment|chunk|fragment|frag|part|media|video|audio|init)?[-_]?[a-z]*\\d+(?:[-_.][a-z0-9]+)*$").matches(number)) return null
        return path.substringBeforeLast('/') + "/" + number.replace(Regex("\\d+"), "#")
    }

    private fun format(mime: String?) = when (mime?.substringBefore(';')?.lowercase()) {
        "video/mp4" -> "MP4"; "video/webm" -> "WebM"; "video/mpeg" -> "MPG"
        "video/vnd.mpeg.dash.mpd" -> "DASH"; "application/vnd.mpeg.dash.mpd" -> "DASH"
        "application/x-mpegurl" -> "HLS"; "application/vnd.apple.mpegurl" -> "HLS"
        else -> mime?.substringAfter('/')?.uppercase()
    }

    private fun bitrateLabel(bits: Long) = floor(bits / 100_000.0) / 10.0
    private fun option(value: String, condition: Boolean) = value.takeIf { condition }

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
        val SAFE_PREFIX_REGEX = Regex("^[A-Za-z0-9._-]{1,16}$")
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
            .thenByDescending { it.durationMs ?: 0L }.thenByDescending { it.contentLength ?: 0L }
        val groupComparator = compareByDescending<VideoGroup> { it.qualities.size }
            .thenByDescending { it.durationMs ?: 0L }.thenByDescending { it.contentLength ?: 0L }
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
