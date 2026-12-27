package com.hyperdm.browser.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderStateStoreTest {

    private fun doc(title: String = "Doc") = ReaderDocument(
        title = title,
        textContent = "Body text for $title",
        sanitizedHtml = "<p>Body text for $title</p>",
        wordCount = 4,
        readingTimeMinutes = 1,
    )

    @Test
    fun tabStartsInactive() {
        val store = ReaderStateStore()
        assertEquals(ReaderTabState.Inactive, store.stateFor("tab-1"))
        assertFalse(store.stateFor("tab-1").isActive)
    }

    @Test
    fun loadingThenSuccessMovesToReadyAndSavedFlagsPersist() {
        val store = ReaderStateStore()
        val loading = store.beginLoading("tab-1", nowMillis = 100)
        assertEquals(loading, store.stateFor("tab-1"))
        assertTrue(loading.isActive)

        val ready = store.complete("tab-1", loading.requestToken, ReaderExtractionResult.Success(doc()))
        assertTrue(ready is ReaderTabState.Ready)
        ready as ReaderTabState.Ready
        assertEquals("Doc", ready.document.title)
        assertFalse(ready.savedToLibrary)

        store.markSaved("tab-1", true)
        val saved = store.stateFor("tab-1") as ReaderTabState.Ready
        assertTrue(saved.savedToLibrary)

        store.updateScroll("tab-1", 420)
        assertEquals(420, (store.stateFor("tab-1") as ReaderTabState.Ready).scrollPosition)
        store.updateScroll("tab-1", -5)
        assertEquals(0, (store.stateFor("tab-1") as ReaderTabState.Ready).scrollPosition)
    }

    @Test
    fun staleTokenResultIsIgnored() {
        val store = ReaderStateStore()
        val first = store.beginLoading("tab-1", nowMillis = 1)
        val second = store.beginLoading("tab-1", nowMillis = 2)
        assertTrue(second.requestToken > first.requestToken)

        val afterStale = store.complete("tab-1", first.requestToken, ReaderExtractionResult.Success(doc("Stale")))
        assertEquals(second, afterStale)
        assertEquals(second, store.stateFor("tab-1"))

        store.complete("tab-1", second.requestToken, ReaderExtractionResult.Success(doc("Fresh")))
        assertEquals("Fresh", (store.stateFor("tab-1") as ReaderTabState.Ready).document.title)
    }

    @Test
    fun failureMovesToErrorWithReason() {
        val store = ReaderStateStore()
        val loading = store.beginLoading("tab-1", nowMillis = 5)
        val state = store.complete("tab-1", loading.requestToken, ReaderExtractionResult.Failure(ReaderFailure.NO_CONTENT))
        assertTrue(state is ReaderTabState.Error)
        assertEquals(ReaderFailure.NO_CONTENT, (state as ReaderTabState.Error).failure)
        assertTrue(state.isActive)
    }

    @Test
    fun tabsAreIndependentAndCloseRemovesOnlyOne() {
        val store = ReaderStateStore()
        val a = store.beginLoading("a", 1)
        store.complete("a", a.requestToken, ReaderExtractionResult.Success(doc("A")))
        store.beginLoading("b", 2)

        assertEquals(2, store.snapshot().size)
        store.closeTab("a")
        assertEquals(ReaderTabState.Inactive, store.stateFor("a"))
        assertTrue(store.stateFor("b") is ReaderTabState.Loading)

        // Mutations on a non-ready tab are no-ops.
        assertEquals(ReaderTabState.Inactive, store.markSaved("a", true))
        assertEquals(ReaderTabState.Inactive, store.updateScroll("a", 10))
    }

    @Test
    fun explicitTokenBeginLoadingIsSupportedForPreallocatedRequests() {
        val store = ReaderStateStore()
        val loading = store.beginLoading("tab", nowMillis = 50, token = 77)
        assertEquals(77, loading.requestToken)
        val state = store.complete("tab", 77, ReaderExtractionResult.Success(doc()))
        assertTrue(state is ReaderTabState.Ready)
    }
}
