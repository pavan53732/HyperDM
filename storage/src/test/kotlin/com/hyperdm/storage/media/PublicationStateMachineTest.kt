package com.hyperdm.storage.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PublicationStateMachineTest {

    private val stagedUri = "content://media/external/downloads/42"

    @Test
    fun `happy path stages then commits`() {
        val staged = PublicationStateMachine.transition(PublicationState.Unpublished, PublicationEvent.Stage(stagedUri))
        assertThat(staged.error).isNull()
        assertThat(staged.state).isEqualTo(PublicationState.Pending(stagedUri))

        val published = PublicationStateMachine.transition(staged.state, PublicationEvent.Commit)
        assertThat(published.error).isNull()
        assertThat(published.state).isEqualTo(PublicationState.Published(stagedUri))
    }

    @Test
    fun `abandon before commit removes the pending entry`() {
        val staged = PublicationStateMachine.transition(PublicationState.Unpublished, PublicationEvent.Stage(stagedUri))
        val removed = PublicationStateMachine.transition(staged.state, PublicationEvent.Abandon("copy interrupted"))
        assertThat(removed.error).isNull()
        assertThat(removed.state).isEqualTo(PublicationState.Removed)
    }

    @Test
    fun `recovery promotes a visible pending entry`() {
        val staged = PublicationStateMachine.transition(PublicationState.Unpublished, PublicationEvent.Stage(stagedUri))
        val recovered = PublicationStateMachine.transition(staged.state, PublicationEvent.Recover(visible = true))
        assertThat(recovered.state).isEqualTo(PublicationState.Published(stagedUri))
    }

    @Test
    fun `recovery removes an abandoned pending entry`() {
        val staged = PublicationStateMachine.transition(PublicationState.Unpublished, PublicationEvent.Stage(stagedUri))
        val recovered = PublicationStateMachine.transition(staged.state, PublicationEvent.Recover(visible = false))
        assertThat(recovered.state).isEqualTo(PublicationState.Removed)
    }

    @Test
    fun `commit before staging is rejected and keeps state`() {
        val transition = PublicationStateMachine.transition(PublicationState.Unpublished, PublicationEvent.Commit)
        assertThat(transition.error).isNotNull()
        assertThat(transition.state).isEqualTo(PublicationState.Unpublished)
    }

    @Test
    fun `staging twice is rejected`() {
        val staged = PublicationStateMachine.transition(PublicationState.Unpublished, PublicationEvent.Stage(stagedUri))
        val second = PublicationStateMachine.transition(staged.state, PublicationEvent.Stage("other-uri"))
        assertThat(second.error).isNotNull()
        assertThat(second.state).isEqualTo(PublicationState.Pending(stagedUri))
    }

    @Test
    fun `published state rejects commit, stage, and abandon`() {
        val published = PublicationStateMachine.transition(
            PublicationState.Pending(stagedUri),
            PublicationEvent.Commit,
        )
        assertThat(PublicationStateMachine.transition(published.state, PublicationEvent.Commit).error).isNotNull()
        assertThat(PublicationStateMachine.transition(published.state, PublicationEvent.Stage("x")).error).isNotNull()
        assertThat(PublicationStateMachine.transition(published.state, PublicationEvent.Abandon("late")).error).isNotNull()
    }

    @Test
    fun `recovery on published state is idempotent and handles disappearance`() {
        val published = PublicationState.Published(stagedUri)
        assertThat(PublicationStateMachine.transition(published, PublicationEvent.Recover(visible = true)).state)
            .isEqualTo(published)
        assertThat(PublicationStateMachine.transition(published, PublicationEvent.Recover(visible = false)).state)
            .isEqualTo(PublicationState.Removed)
    }

    @Test
    fun `removed state is final except idempotent cleanup events`() {
        assertThat(PublicationStateMachine.transition(PublicationState.Removed, PublicationEvent.Abandon("again")).state)
            .isEqualTo(PublicationState.Removed)
        assertThat(PublicationStateMachine.transition(PublicationState.Removed, PublicationEvent.Recover(visible = false)).state)
            .isEqualTo(PublicationState.Removed)
        assertThat(PublicationStateMachine.transition(PublicationState.Removed, PublicationEvent.Recover(visible = true)).error)
            .isNotNull()
        assertThat(PublicationStateMachine.transition(PublicationState.Removed, PublicationEvent.Commit).error)
            .isNotNull()
    }
}
