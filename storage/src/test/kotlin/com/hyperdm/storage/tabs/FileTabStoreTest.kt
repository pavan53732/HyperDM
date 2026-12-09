package com.hyperdm.storage.tabs

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.tabs.TabMetadataCodec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileTabStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store() = FileTabStore(File(folder.root, "tabs/open_tabs.txt"))

    private fun metadata(tabId: String, url: String = "https://example.com/$tabId") = TabMetadata(
        tabId = tabId,
        documentId = "doc-$tabId",
        url = url,
        title = "Title $tabId",
        privacyMode = PrivacyMode.NORMAL,
        lastActivityAtEpochMs = 1234L,
    )

    @Test
    fun savesAndLoadsRoundTrip() = runTest {
        val store = store()
        val tabs = listOf(metadata("tab-1"), metadata("tab-2", "https://example.com/a?b=c&d=e"))

        store.saveOrdinaryTabs(tabs)

        assertEquals(tabs, store.loadOrdinaryTabs())
    }

    @Test
    fun privateTabsAreNeverSaved() = runTest {
        val store = store()
        store.saveOrdinaryTabs(
            listOf(metadata("tab-1"), metadata("tab-private").copy(privacyMode = PrivacyMode.PRIVATE)),
        )

        assertEquals(listOf("tab-1"), store.loadOrdinaryTabs().map { it.tabId })
    }

    @Test
    fun missingFileLoadsEmpty() = runTest {
        assertTrue(store().loadOrdinaryTabs().isEmpty())
    }

    @Test
    fun corruptFileLoadsEmpty() = runTest {
        val file = File(folder.root, "tabs/open_tabs.txt")
        file.parentFile!!.mkdirs()
        file.writeText("this is not tab metadata\n\u0000garbage")

        assertTrue(FileTabStore(file).loadOrdinaryTabs().isEmpty())
    }

    @Test
    fun saveIsAtomicAndLeavesNoTemporaryFile() = runTest {
        val file = File(folder.root, "tabs/open_tabs.txt")
        val store = FileTabStore(file)

        store.saveOrdinaryTabs(listOf(metadata("tab-1")))
        store.saveOrdinaryTabs(listOf(metadata("tab-2")))

        assertEquals(listOf("tab-2"), store.loadOrdinaryTabs().map { it.tabId })
        assertEquals(listOf("open_tabs.txt"), file.parentFile!!.list()!!.toList())
    }

    @Test
    fun loadIsBoundedForAnOversizedFile() = runTest {
        val file = File(folder.root, "tabs/open_tabs.txt")
        file.parentFile!!.mkdirs()
        val validLine = TabMetadataCodec.encode(listOf(metadata("tab-1"))).lineSequence().last { it.isNotBlank() }
        file.bufferedWriter().use { writer ->
            writer.appendLine(TabMetadataCodec.HEADER)
            writer.appendLine(validLine)
            val chunk = "x".repeat(64 * 1024)
            repeat(TabMetadataCodec.MAX_ENCODED_CHARS / chunk.length + 4) { writer.appendLine(chunk) }
        }

        val loaded = FileTabStore(file).loadOrdinaryTabs()

        assertEquals(listOf("tab-1"), loaded.map { it.tabId })
    }
}
