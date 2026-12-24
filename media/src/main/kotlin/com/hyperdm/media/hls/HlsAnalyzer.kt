package com.hyperdm.media.hls

/**
 * Orchestrates HLS analysis for one candidate: parse, authorize, signal unsupported features,
 * select a variant, and build the transfer plan. This class is pure — it never performs
 * network I/O. The caller fetches the manifest text through the shared `:core` HTTP client with
 * the authorized [RequestContext] and hands the text in.
 *
 * Flow (two-phase, because the selected variant's media playlist must be fetched first):
 * 1. [analyzeMaster] — parse + authorize the master and its variant references; returns
 *    [HlsAnalysisResult.MasterReady] or an unsupported signal (e.g. DRM session keys).
 * 2. [HlsVariantSelector.select] — choose the variant for the requested quality.
 * 3. Fetch the selected variant's media playlist text (caller).
 * 4. [analyzeMedia] — parse + eligibility + authorization; returns
 *    [HlsAnalysisResult.PlanReady] with the ordered, authorized segment list, or an unsupported
 *    signal (live, encryption, DRM). A transfer (Assignment 14) consumes [HlsTransferPlan].
 *
 * Check order is deliberate and documented: parse errors reject first; encryption/DRM and live
 * signals are then reported as explicit unsupported results (never silent); authorization of
 * segments follows, so an encrypted playlist is reported as encryption-unsupported rather than
 * leaking anything about unauthorized key hosts.
 */
object HlsAnalyzer {

    /**
     * Parses and authorizes a master playlist. Rejects malformed content, unauthorized variant or
     * rendition references, and masters without usable variants. Returns an unsupported signal
     * when the master declares session keys (DRM or AES-128), before any media playlist is read.
     */
    fun analyzeMaster(text: String, uri: String?, policy: HlsSourcePolicy): HlsAnalysisResult {
        val master = HlsParser.parseMaster(text, uri)

        master.sessionKeys.firstOrNull { it.method != "NONE" }?.let { key ->
            key.reason()?.let { reason ->
                return HlsAnalysisResult.Unsupported(reason, "the master declares a session key")
            }
        }

        master.variants.forEach { ensureAuthorized(policy, it.uri, "variant playlist") }
        master.renditions.forEach { it.uri?.let { u -> ensureAuthorized(policy, u, "rendition") } }
        master.sessionKeys.forEach { it.uri?.let { u -> ensureAuthorized(policy, u, "session key") } }

        if (master.variants.isEmpty()) {
            throw HlsRejectedException(HlsRejectionReason.NO_VARIANTS, "no EXT-X-STREAM-INF variants")
        }
        return HlsAnalysisResult.MasterReady(master)
    }

    /**
     * Parses, checks, and authorizes a selected variant's media playlist and builds its transfer
     * plan. [variant] is the variant this playlist belongs to, used for the byte estimate.
     */
    fun analyzeMedia(
        text: String,
        uri: String?,
        policy: HlsSourcePolicy,
        variant: HlsVariant? = null,
    ): HlsAnalysisResult {
        val media = HlsParser.parseMedia(text, uri)

        media.encryptionSignal()?.let { reason ->
            return HlsAnalysisResult.Unsupported(reason, "the selected media playlist is encrypted")
        }
        if (!media.endList) {
            return HlsAnalysisResult.Unsupported(
                HlsUnsupportedReason.LIVE,
                "the media playlist has no EXT-X-ENDLIST",
            )
        }

        uri?.let { ensureAuthorized(policy, it, "media playlist") }
        media.segments.forEach { ensureAuthorized(policy, it.uri, "segment") }
        media.keys.forEach { key -> key.uri?.let { ensureAuthorized(policy, it, "encryption key") } }
        media.initSegment?.let { ensureAuthorized(policy, it.uri, "initialization segment") }

        return HlsAnalysisResult.PlanReady(buildPlan(media, variant))
    }

    /** Selects the best variant for [quality]; see [HlsVariantSelector]. */
    fun selectVariant(variants: List<HlsVariant>, quality: HlsQualityContext): HlsSelection =
        HlsVariantSelector.select(variants, quality)

    /**
     * Builds the plan for an eligible media playlist. Segments keep playlist order; byte
     * estimate = Σ duration × selected bandwidth / 8 (AVERAGE-BANDWIDTH preferred).
     */
    fun buildPlan(media: HlsMediaPlaylist, variant: HlsVariant? = null): HlsTransferPlan {
        val bandwidth = variant?.averageBandwidth ?: variant?.bandwidth
        val estimatedBytes = if (bandwidth != null && bandwidth > 0L) {
            media.segments.sumOf { it.durationMs * bandwidth / 8000L }
        } else {
            null
        }
        return HlsTransferPlan(
            variant = variant ?: HlsVariant(
                uri = media.uri ?: "",
                bandwidth = 0L,
                averageBandwidth = null,
                resolutionWidth = null,
                resolutionHeight = null,
                codecs = null,
                frameRate = null,
                audioGroup = null,
                score = null,
            ),
            mediaUri = media.uri ?: "",
            segments = media.segments,
            initSegment = media.initSegment,
            totalDurationMs = media.durationMs,
            estimatedBytes = estimatedBytes,
            mediaSequence = media.mediaSequence,
        )
    }

    private fun ensureAuthorized(policy: HlsSourcePolicy, url: String, what: String) {
        if (!policy.isAuthorized(url)) {
            throw HlsRejectedException(HlsRejectionReason.UNAUTHORIZED, "the $what is not authorized")
        }
    }

    private fun HlsKeyInfo.reason(): HlsUnsupportedReason? = when {
        isDrm -> HlsUnsupportedReason.DRM
        method == "SAMPLE-AES" -> HlsUnsupportedReason.SAMPLE_AES_ENCRYPTED
        else -> null
    }
}
