package com.hyperdm.downloads.sheet

/**
 * Link actions a quality row offers. The sheet model emits these intents; `:app` wires them to
 * the transfer contracts. Actions never carry a raw URL — reveal/copy intents identify the
 * quality, and the UI resolves the URL only on the explicit user action.
 *
 * [SaveForLater] maps to the transfer contract's held-job state (HELD). It is only offered when
 * the wiring reports the transfer contracts currently support creating held jobs.
 */
sealed class LinkAction {
    data class DownloadNow(val videoId: String, val qualityId: String) : LinkAction()
    data class SaveForLater(val videoId: String, val qualityId: String) : LinkAction()
    data class RevealUrl(val videoId: String, val qualityId: String) : LinkAction()
    data class CopyUrl(val videoId: String, val qualityId: String) : LinkAction()
}
