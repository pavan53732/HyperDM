package com.hyperdm.downloads.sheet

import com.hyperdm.core.network.UrlRedaction

/**
 * Pure, JVM-testable model for the native download sheet.
 *
 * Responsibilities:
 *  - consume the flat candidate list from the discovery layer (Assignment 10),
 *  - split confirmed eligible videos from inferred Possible links,
 *  - group fragments and alternate qualities under one video key,
 *  - order videos main-first,
 *  - expose quality selection state and link-action mappings.
 *
 * The sheet never renders raw URLs: every visible label comes from [UrlRedaction]. Full URLs are
 * retained only for the transfer or an explicit reveal/copy intent.
 */
class DownloadSheetModel {

    /** Builds the sheet view from the flat candidate list. Counts distinct confirmed videos. */
    fun build(candidates: List<SheetCandidate>): DownloadSheetState {
        val confirmed = candidates.filter { it.confirmed }
        val videos = groupAndOrder(confirmed, markMain = true)
        val inferred = candidates.filterNot { it.confirmed }
        return DownloadSheetState(
            videos = videos,
            possibleLinks = groupAndOrder(inferred, markMain = false),
            confirmedVideoCount = videos.count { it.availability == SheetAvailability.AVAILABLE },
        )
    }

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

    private fun groupAndOrder(candidates: List<SheetCandidate>, markMain: Boolean): List<VideoGroup> {
        val byKey = LinkedHashMap<String, MutableList<SheetCandidate>>()
        for (candidate in candidates) {
            byKey.getOrPut(videoKey(candidate)) { mutableListOf() }.add(candidate)
        }
        val groups = byKey.values.map { merge(it) }.sortedWith(groupComparator)
        return groups.mapIndexed { index, group ->
            if (markMain) group.copy(isMain = index == 0) else group.copy(isMain = false)
        }
    }

    private fun merge(members: List<SheetCandidate>): VideoGroup {
        val main = members.maxWithOrNull(memberComparator) ?: error("empty group")
        val seen = HashSet<String>()
        val qualities = mutableListOf<QualityOption>()
        for (member in members.sortedWith(memberComparator)) {
            if (member.variants.isEmpty()) {
                if (seen.add(member.url)) qualities += member.asSingleQuality()
            } else {
                for (variant in member.variants) {
                    if (seen.add(variant.url)) qualities += variant.toQuality(member)
                }
            }
        }
        val tracks = members.flatMap { it.tracks }.distinctBy { it.url }
        return VideoGroup(
            id = "g" + Integer.toHexString(videoKey(members.first()).hashCode()),
            displayName = main.displayName,
            hostLabel = UrlRedaction.hostLabel(main.url),
            isMain = false,
            sourceType = main.sourceType,
            durationMs = members.maxOfOrNull { it.durationMs ?: 0L }?.takeIf { it > 0L },
            contentLength = members.maxOfOrNull { it.contentLength ?: 0L }?.takeIf { it > 0L },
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
        )
    }

    private fun SheetVariant.toQuality(owner: SheetCandidate): QualityOption = QualityOption(
        id = "q:" + Integer.toHexString(url.hashCode()),
        label = UrlRedaction.hostLabel(url),
        resolution = resolution,
        codecs = codecs,
        bandwidth = bandwidth,
        url = url,
        contentType = owner.contentType,
        sourceType = owner.sourceType,
        sessionRequirement = owner.sessionRequirement,
        availability = owner.availability,
    )

    private fun SheetCandidate.asSingleQuality(): QualityOption = QualityOption(
        id = "q:" + Integer.toHexString(url.hashCode()),
        label = UrlRedaction.hostLabel(url),
        url = url,
        contentType = contentType,
        sourceType = sourceType,
        sessionRequirement = sessionRequirement,
        availability = availability,
    )

    /**
     * Group identity: document + host + directory + filename stem without extension. Fragments and
     * alternate qualities of one video (e.g. `main.mp4` and `main.m3u8`) share the stem and merge;
     * distinct videos on the same page stay separate. When no stem can be derived (root paths,
     * opaque URLs), fall back to the candidate identity so nothing merges accidentally.
     */
    private fun videoKey(candidate: SheetCandidate): String =
        (candidate.documentId ?: "") + "|" + (familyStem(candidate.url) ?: "id:" + candidate.id)

    private fun familyStem(url: String): String? = runCatching {
        val uri = java.net.URI(url)
        val host = uri.host ?: return null
        val path = uri.rawPath ?: ""
        val dir = path.substringBeforeLast('/')
        val file = path.substringAfterLast('/').substringBeforeLast('.')
        if (file.isBlank()) null else host + dir + "/" + file
    }.getOrNull()

    private companion object {
        val memberComparator = compareByDescending<SheetCandidate> { it.variants.size }
            .thenByDescending { it.durationMs ?: 0L }
            .thenByDescending { it.contentLength ?: 0L }

        val groupComparator = compareByDescending<VideoGroup> { it.qualities.size }
            .thenByDescending { it.durationMs ?: 0L }
            .thenByDescending { it.contentLength ?: 0L }
    }
}
