package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import org.junit.Test

/** Origin gating and one-shot handoff for the shared add-link editor (no Android UI required). */
class EditorOriginRoutingTest {

    @Test
    fun `manual origin strips browser and document attribution`() {
        val (tabId, documentId) = attributionFor(DownloadEditorOrigin.MANUAL, "tab-1", "doc-1")
        assertThat(tabId).isNull()
        assertThat(documentId).isNull()
    }

    @Test
    fun `non manual origins preserve tab and document attribution`() {
        for (origin in listOf(
            DownloadEditorOrigin.BROWSER,
            DownloadEditorOrigin.IMAGE,
            DownloadEditorOrigin.CAPTURED,
        )) {
            val (tabId, documentId) = attributionFor(origin, "tab-1", "doc-1")
            assertThat(tabId).isEqualTo("tab-1")
            assertThat(documentId).isEqualTo("doc-1")
        }
    }

    @Test
    fun `pending editor request is consumed once and never accepts blank urls`() {
        PendingEditorRequest.consume()
        PendingEditorRequest.accept("  ", DownloadEditorOrigin.BROWSER)
        assertThat(PendingEditorRequest.consume()).isNull()

        PendingEditorRequest.accept(
            " https://example.invalid/clip.mp4 ",
            DownloadEditorOrigin.CAPTURED,
            tabId = "tab-7",
            documentId = "doc-7",
        )
        val first = PendingEditorRequest.consume()
        assertThat(first?.url).isEqualTo("https://example.invalid/clip.mp4")
        assertThat(first?.origin).isEqualTo(DownloadEditorOrigin.CAPTURED)
        assertThat(first?.tabId).isEqualTo("tab-7")
        assertThat(first?.documentId).isEqualTo("doc-7")
        assertThat(PendingEditorRequest.consume()).isNull()
    }
}
