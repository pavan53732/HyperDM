package com.hyperdm.browser.navigation.popup

/** Why a popup/new-session request was blocked; shown in the tab's protection panel. */
enum class BlockReason {
    /** Matched a navigation ad rule (popup or top-level document rule). */
    AD_RULE,

    /** No trusted input accompanied the request. */
    NO_INPUT,

    /** The triggering gesture hit the player's Play control; a Play tap authorizes nothing. */
    PLAY_TRIGGERED,

    /** Blocked after trusted input and offered the one-time "Open anyway?" approval. */
    AWAITING_APPROVAL,

    /** Destination uses a non-HTTP(S) scheme (app launch, javascript:, mailto:, ...). */
    NON_HTTP_SCHEME,
}

/**
 * One blocked popup/new-session event for the protection panel.
 *
 * [destinationHost] is deliberately redacted to the bare host: full URLs, credentials,
 * and signed tokens never reach the panel or diagnostics.
 */
data class ProtectionEntry(
    val tabId: String,
    val documentId: String,
    val reason: BlockReason,
    val destinationHost: String,
    val atEpochMs: Long,
)

/** Receives quiet block events; the protection panel consumes these. */
fun interface BlockRecorder {
    fun record(entry: ProtectionEntry)

    companion object {
        val NoOp: BlockRecorder = BlockRecorder {}
    }
}
