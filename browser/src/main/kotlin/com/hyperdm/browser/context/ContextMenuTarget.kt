package com.hyperdm.browser.context

/**
 * Engine-neutral description of the element a long press landed on.
 *
 * Every field is optional: GeckoView reports empty strings for absent attributes, so the
 * engine adapter normalizes those to `null` before constructing a target. Blank values are
 * treated as absent by [actions] as well, so a target built directly from raw strings still
 * derives a sane menu.
 *
 * This model is deliberately free of Android and GeckoView types: the engine adapter lives in
 * `com.hyperdm.browser.geckoview` and the UI in `:app`, while the derivation stays JVM-testable.
 */
data class ContextMenuTarget(
    /** What the press landed on. Media kinds win over [ContextMenuTargetKind.LINK]. */
    val kind: ContextMenuTargetKind = ContextMenuTargetKind.NONE,
    /** The anchor's `href`; null when the press was not on a link. */
    val linkUri: String? = null,
    /** The element's media source; null for a plain link. */
    val mediaUri: String? = null,
    /** The element's `title` attribute. */
    val title: String? = null,
    /** The element's `alt` attribute. */
    val altText: String? = null,
    /** The anchor's visible text, distinct from [linkUri]. */
    val linkText: String? = null,
) {

    /** True when this target carries a usable link URI. */
    val hasLink: Boolean get() = !linkUri.isNullOrBlank()

    /** True when this target carries a usable media source URI. */
    val hasMedia: Boolean get() = !mediaUri.isNullOrBlank()

    /**
     * The ordered menu rows for this target, following 1DM's order for the rows HyperDM ships:
     * Download, Open in new tab, Open in background tab, Open in incognito tab, Copy link,
     * Share link, Preview (media only), Download image (image only).
     *
     * Download uses the media source for a media element and the link URI otherwise; the
     * link rows require a link URI, and the media rows require a media source. A target with
     * neither URI yields no actions.
     */
    fun actions(): List<ContextMenuAction> {
        val link = linkUri?.takeIf { it.isNotBlank() }
        val media = mediaUri?.takeIf { it.isNotBlank() }
        val mediaKind = kind.isMedia

        val downloadUri = when {
            mediaKind && media != null -> media
            link != null -> link
            else -> media
        }

        return buildList {
            downloadUri?.let { add(ContextMenuAction(ContextMenuActionId.DOWNLOAD, it)) }
            downloadUri?.let { add(ContextMenuAction(ContextMenuActionId.OPEN_IN_EDITOR, it)) }
            if (link != null) {
                add(ContextMenuAction(ContextMenuActionId.OPEN_IN_NEW_TAB, link))
                add(ContextMenuAction(ContextMenuActionId.OPEN_IN_BACKGROUND_TAB, link))
                add(ContextMenuAction(ContextMenuActionId.OPEN_IN_INCOGNITO_TAB, link))
                add(ContextMenuAction(ContextMenuActionId.COPY_LINK, link))
                add(ContextMenuAction(ContextMenuActionId.SHARE_LINK, link))
            }
            if (mediaKind && media != null) {
                add(ContextMenuAction(ContextMenuActionId.PREVIEW, media))
            }
            if (kind == ContextMenuTargetKind.IMAGE && media != null) {
                add(ContextMenuAction(ContextMenuActionId.DOWNLOAD_IMAGE, media))
            }
        }
    }

    /**
     * Describes the target without its URIs. The generated data-class string would print raw
     * URLs, which must never reach a log or a diagnostic; rows and targets are identified by
     * kind and action id instead.
     */
    override fun toString(): String =
        "ContextMenuTarget(kind=$kind, linkUri=${linkUri.redactedUri()}, " +
            "mediaUri=${mediaUri.redactedUri()}, title=$title, altText=$altText, linkText=$linkText)"
}

/** Kind of element a long press landed on. */
enum class ContextMenuTargetKind {
    /** Neither a link nor a media element. */
    NONE,

    /** An anchor without a media element. */
    LINK,

    IMAGE,
    VIDEO,
    AUDIO;

    /** True for the element kinds that carry a media source. */
    val isMedia: Boolean get() = this == IMAGE || this == VIDEO || this == AUDIO
}

/**
 * Stable identifier of one context-menu row. The string [id] is the contract shared with the
 * UI and is never derived from a URI, so rows stay identifiable without logging a URL.
 */
enum class ContextMenuActionId(val id: String) {
    DOWNLOAD("download"),
    OPEN_IN_NEW_TAB("open_in_new_tab"),
    OPEN_IN_BACKGROUND_TAB("open_in_background_tab"),
    OPEN_IN_INCOGNITO_TAB("open_in_incognito_tab"),
    COPY_LINK("copy_link"),
    SHARE_LINK("share_link"),
    PREVIEW("preview"),
    DOWNLOAD_IMAGE("download_image"),
    OPEN_IN_EDITOR("open_in_editor");

    companion object {

        /** Resolves a persisted or UI-supplied id, or null when it is unknown. */
        fun fromId(id: String): ContextMenuActionId? = entries.firstOrNull { it.id == id }
    }
}

/**
 * One menu row: the stable [id] plus the URI that row acts on. The URI stays in memory for
 * the lifetime of the menu and must never be logged or put in a diagnostic string.
 */
data class ContextMenuAction(
    val id: ContextMenuActionId,
    val uri: String,
) {
    /** Identifies the row by action id only; the URI stays out of diagnostics. */
    override fun toString(): String = "ContextMenuAction(id=${id.id}, uri=<redacted>)"
}

/** A URI marker safe for logs: presence only, never the value. */
private fun String?.redactedUri(): String = if (isNullOrBlank()) "null" else "<redacted>"
