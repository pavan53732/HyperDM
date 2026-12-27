package com.hyperdm.app.features.pageresources

/**
 * UI state of the paste-URL QR fallback screen (decision H5: no camera scanner exists).
 *
 * - [Empty]: nothing pasted yet.
 * - [Loading]: a valid link was accepted and is being handed to the browser (prevents double
 *   opens while the host navigates).
 * - [Invalid]: the pasted text cannot be opened; [Invalid.error] names why.
 * - [Ready]: the normalized link can be opened.
 */
sealed interface QrFallbackUiState {
    data object Empty : QrFallbackUiState

    data class Loading(val pending: QrParsedLink) : QrFallbackUiState

    data class Invalid(val error: QrLinkError) : QrFallbackUiState

    data class Ready(val link: QrParsedLink) : QrFallbackUiState
}

/** Outcome of requesting to open the current link. [urlToOpen] is null unless a Ready link opened. */
data class QrFallbackOpenRequest(
    val state: QrFallbackUiState,
    val urlToOpen: String?,
)

/**
 * Pure transitions for [QrFallbackUiState], so the screen's behavior is JVM-testable and has no
 * side effects. Input changes are ignored while a handoff is [QrFallbackUiState.Loading] so a
 * second tap cannot open a different URL mid-navigation.
 */
object QrFallbackStates {
    /** Applies new pasted text. Blank, invalid, and valid text map to Empty, Invalid, and Ready. */
    fun onInput(current: QrFallbackUiState, raw: String): QrFallbackUiState {
        if (current is QrFallbackUiState.Loading) return current
        return when (val result = parseQrLink(raw)) {
            QrParseResult.Empty -> QrFallbackUiState.Empty
            is QrParseResult.Invalid -> QrFallbackUiState.Invalid(result.error)
            is QrParseResult.Valid -> QrFallbackUiState.Ready(result.link)
        }
    }

    /**
     * Requests opening the current link. Only a [QrFallbackUiState.Ready] state starts a handoff:
     * the returned state becomes [QrFallbackUiState.Loading] and carries the URL to open. Any other
     * state is returned unchanged with no URL, so repeated taps while Loading are ignored.
     */
    fun requestOpen(current: QrFallbackUiState): QrFallbackOpenRequest = when (current) {
        is QrFallbackUiState.Ready -> QrFallbackOpenRequest(
            state = QrFallbackUiState.Loading(current.link),
            urlToOpen = current.link.url,
        )
        else -> QrFallbackOpenRequest(state = current, urlToOpen = null)
    }

    /**
     * Returns a [QrFallbackUiState.Loading] handoff to [QrFallbackUiState.Ready] when the host did
     * not navigate away (for example a preview or a caller that declined the link). Other states
     * are unchanged.
     */
    fun cancelOpen(current: QrFallbackUiState): QrFallbackUiState =
        if (current is QrFallbackUiState.Loading) QrFallbackUiState.Ready(current.pending) else current
}
