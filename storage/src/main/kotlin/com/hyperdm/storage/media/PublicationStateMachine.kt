package com.hyperdm.storage.media

/**
 * Interruption-safe publication state.
 *
 * The transfer layer stages output privately (Source temp file), asks the destination to
 * create a *pending* (invisible) row or document, writes the bytes, and only then commits
 * the final visible entry. If the process dies between staging and commit, the persisted
 * staged URI tells recovery exactly what to delete. This machine encodes the legal
 * transitions; the destinations enforce them in code.
 *
 * States:
 *  - [Unpublished]: nothing exists in the destination; the source temp is intact.
 *  - [Pending]: a row/document exists but is not visible (MediaStore `IS_PENDING=1`,
 *    or a SAF document mid-copy). This is the only state that needs recovery cleanup.
 *  - [Published]: fully written and visible.
 *  - [Removed]: staging output was cleaned up; nothing remains.
 */
sealed class PublicationState {
    data object Unpublished : PublicationState()
    data class Pending(val stagedUri: String) : PublicationState()
    data class Published(val uri: String) : PublicationState()
    data object Removed : PublicationState()
}

/** Events that move [PublicationState] forward. */
sealed class PublicationEvent {
    /** Create the pending staging entry at [uri]; only valid from [PublicationState.Unpublished]. */
    data class Stage(val uri: String) : PublicationEvent()

    /** The byte copy finished; make the entry visible. Only valid from [PublicationState.Pending]. */
    data object Commit : PublicationEvent()

    /** The copy failed, was cancelled, or finalization was cancelled before commit. */
    data class Abandon(val reason: String) : PublicationEvent()

    /** Process restart: what the destination reported about the staged URI. */
    data class Recover(val visible: Boolean) : PublicationEvent()
}

data class PublicationTransition(val state: PublicationState, val error: String? = null)

object PublicationStateMachine {

    fun transition(state: PublicationState, event: PublicationEvent): PublicationTransition =
        when (state) {
            is PublicationState.Unpublished -> when (event) {
                is PublicationEvent.Stage -> PublicationTransition(PublicationState.Pending(event.uri))
                is PublicationEvent.Abandon -> PublicationTransition(PublicationState.Removed)
                is PublicationEvent.Commit -> invalid(state, "Commit before staging: nothing to publish")
                is PublicationEvent.Recover -> invalid(state, "Recover without a staged URI")
            }

            is PublicationState.Pending -> when (event) {
                is PublicationEvent.Commit -> PublicationTransition(PublicationState.Published(state.stagedUri))
                is PublicationEvent.Abandon -> PublicationTransition(PublicationState.Removed)
                is PublicationEvent.Recover ->
                    if (event.visible) PublicationTransition(PublicationState.Published(state.stagedUri))
                    else PublicationTransition(PublicationState.Removed)
                is PublicationEvent.Stage -> invalid(state, "Already staged; cannot stage twice")
            }

            is PublicationState.Published -> when (event) {
                is PublicationEvent.Recover ->
                    if (event.visible) PublicationTransition(state)
                    else PublicationTransition(PublicationState.Removed)
                is PublicationEvent.Commit -> invalid(state, "Already published")
                is PublicationEvent.Stage -> invalid(state, "Already published")
                is PublicationEvent.Abandon -> invalid(state, "Already published; delete the file through the documents UI")
            }

            is PublicationState.Removed -> when (event) {
                is PublicationEvent.Stage -> invalid(state, "Removed output cannot be staged again")
                is PublicationEvent.Commit -> invalid(state, "No pending output to commit")
                is PublicationEvent.Recover ->
                    if (event.visible) invalid(state, "Staged URI no longer tracked")
                    else PublicationTransition(state)
                is PublicationEvent.Abandon -> PublicationTransition(state)
            }
        }

    private fun invalid(state: PublicationState, message: String): PublicationTransition =
        PublicationTransition(state, message)
}
