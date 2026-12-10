package com.hyperdm.media.discovery

/**
 * Discovery models for pre-Play media detection (Milestone 2B).
 *
 * These types are intentionally independent of the existing `MediaCandidate` catalog model:
 * discovery owns the inferred/possible side, and `:app` wires discovery results into the catalog
 * after a candidate is confirmed. See ARCHITECTURE.md "Discovery before Play".
 */

/** Where a candidate's evidence originated. */
enum class SourceOrigin {
    /** Declared in page markup or structured page metadata (HTML elements, Open Graph, JSON-LD). */
    MARKUP,

    /** Observed from the player/network during normal navigation or playback. */
    NETWORK,

    /** Shared or pasted by the user. */
    USER_SHARED,
}

/** How a source was found in the document. */
enum class DeclarationKind {
    VIDEO_ELEMENT,
    AUDIO_ELEMENT,
    MANIFEST_REFERENCE,
    DIRECT_EXTENSION,
    OPEN_GRAPH,
    JSON_LD,
}

/**
 * Whether a candidate's playability/downloadability is established.
 *
 * All page-supplied declarations start [POSSIBLE]. A candidate is promoted to [CONFIRMED] only by
 * a successful supported browser observation of the same URL, or by an explicit user confirmation.
 */
enum class Confidence { POSSIBLE, CONFIRMED }

/** A media source declared by a document, before URL resolution. */
data class DeclaredMedia(
    val url: String,
    val kind: DeclarationKind,
)

/** Immutable input to the scanner: one document's markup plus its effective base URL. */
data class DocumentInput(
    val tabId: String,
    val documentId: String,
    val baseUrl: String?,
    val html: String,
)

/**
 * A normalized, deduplicated discovery candidate.
 *
 * [key] is the resolved absolute URL and is the only deduplication key: distinct signed URLs
 * (for example same path, different query parameters) are never merged, and query parameters are
 * preserved exactly as observed. [primaryOrigin] is the first source that produced the candidate;
 * [origins] records every source that has since corroborated it. UI labels must never be derived
 * from the raw URL (see [RedactedLabel]).
 */
data class DiscoveryCandidate(
    val key: String,
    val url: String,
    val primaryOrigin: SourceOrigin,
    val origins: Set<SourceOrigin>,
    val sources: Set<DeclarationKind>,
    val confidence: Confidence,
    val contentTypeSeen: String? = null,
)

/**
 * Lifecycle of one explicit bounded probe for a candidate URL within one document.
 *
 * [IN_FLIGHT] is claimed before the request starts, so a second `consider` for the same URL in
 * the same document is suppressed. Every other value is terminal for that document: the URL is
 * not probed again until the document changes. Only [SUPPORTED] may promote a candidate to
 * [Confidence.CONFIRMED]; a manifest needs the later stream-eligibility stage.
 */
enum class ProbeStatus {
    IN_FLIGHT,

    /** Supported direct media (content type or container signature). */
    SUPPORTED,

    /** Supported manifest bytes (HLS/DASH); stays possible until eligibility is parsed. */
    SUPPORTED_MANIFEST,

    /** The server answered, but the response is not supported media. */
    UNSUPPORTED,

    /** Transport failure or a non-2xx response. */
    FAILED,
}

/** Recorded probe state for one candidate URL. Never contains a raw URL in a label. */
data class ProbeRecord(
    val key: String,
    val status: ProbeStatus,
    val contentType: String? = null,
)
