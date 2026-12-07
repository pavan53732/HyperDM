package com.hyperdm.browser.session

/** Whether a tab is an ordinary tab or a private (in-memory only) tab. */
enum class PrivacyMode {

    /** Ordinary tab: metadata is durable and committed visits may be recorded. */
    NORMAL,

    /**
     * Private tab: metadata stays in memory only, no history entries are created, and a
     * durable download requires an explicit user action (see [PrivateDownloadPolicy]).
     */
    PRIVATE,
}

/**
 * Durable, ordinary tab metadata.
 *
 * Exactly the fields the architecture allows to persist for ordinary tabs: tab id,
 * document id, URL, title, privacy mode, and last activity. Private-tab metadata must
 * never reach a [TabStore]; the registry excludes it from [TabRegistry.persistentMetadata].
 */
data class TabMetadata(
    val tabId: String,
    val documentId: String,
    val url: String = "",
    val title: String = "",
    val privacyMode: PrivacyMode = PrivacyMode.NORMAL,
    val lastActivityAtEpochMs: Long = 0L,
) {
    val isPrivate: Boolean get() = privacyMode == PrivacyMode.PRIVATE
}
