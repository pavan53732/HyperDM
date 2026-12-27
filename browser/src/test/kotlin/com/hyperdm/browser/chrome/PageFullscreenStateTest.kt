package com.hyperdm.browser.chrome

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Page-owned (DOM) fullscreen state that feeds `EdgeGestureContext.pageOwnsFullscreen`. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PageFullscreenStateTest {

    @Test
    fun `page fullscreen starts inactive`() {
        val state = PageFullscreenState()

        assertFalse(state.isActive)
        assertFalse(state.active.value)
    }

    @Test
    fun `engine fullscreen report activates and deactivates the state`() {
        val state = PageFullscreenState()

        state.onFullScreenChanged(true)
        assertTrue(state.isActive)
        assertTrue(state.active.value)

        state.onFullScreenChanged(false)
        assertFalse(state.isActive)
        assertFalse(state.active.value)
    }

    @Test
    fun `document change clears a page-owned fullscreen`() {
        val state = PageFullscreenState()
        state.onFullScreenChanged(true)

        state.onDocumentChanged()

        assertFalse(state.isActive)
        assertFalse(state.active.value)
    }

    @Test
    fun `document change leaves an inactive state inactive`() {
        val state = PageFullscreenState()

        state.onDocumentChanged()

        assertFalse(state.isActive)
    }

    @Test
    fun `repeated identical reports keep the latest value`() {
        val state = PageFullscreenState()

        state.onFullScreenChanged(true)
        state.onFullScreenChanged(true)
        assertTrue(state.isActive)

        state.onFullScreenChanged(false)
        state.onFullScreenChanged(false)
        assertFalse(state.isActive)
    }

    @Test
    fun `active flow reports only changes`() = runTest {
        val state = PageFullscreenState()
        val seen = mutableListOf<Boolean>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            state.active.collect { seen += it }
        }
        runCurrent()

        state.onFullScreenChanged(true)
        state.onFullScreenChanged(true)
        state.onDocumentChanged()
        state.onDocumentChanged()
        runCurrent()
        job.cancel()

        assertTrue(seen == listOf(false, true, false))
    }
}
