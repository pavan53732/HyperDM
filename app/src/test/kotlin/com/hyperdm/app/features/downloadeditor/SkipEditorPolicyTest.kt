package com.hyperdm.app.features.downloadeditor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipEditorPolicyTest {
    @Test
    fun `manual add always opens and defaults preserve all editors`() {
        assertTrue(EditorSkipChoices().shouldOpen(DownloadEditorOrigin.MANUAL))
        assertTrue(EditorSkipChoices().shouldOpen(DownloadEditorOrigin.BROWSER))
        assertTrue(EditorSkipChoices().shouldOpen(DownloadEditorOrigin.IMAGE))
        assertTrue(EditorSkipChoices().shouldOpen(DownloadEditorOrigin.CAPTURED))
        assertFalse(EditorSkipChoices(setOf(DownloadEditorOrigin.BROWSER)).shouldOpen(DownloadEditorOrigin.BROWSER))
    }
}
