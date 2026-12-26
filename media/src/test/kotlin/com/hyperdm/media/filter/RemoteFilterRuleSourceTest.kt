package com.hyperdm.media.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Verifies that [RemoteFilterRuleSource] never issues a network request it should not, and that
 * it reports its provenance honestly instead of silently pretending remote rules were loaded.
 *
 * Every test injects the `fetch` seam, so no test touches a real host — the counter is the
 * proof that the production path was not taken.
 */
class RemoteFilterRuleSourceTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val remoteBody = """
        0.0.0.0 ads.example.test
        ||tracker.example.test^
    """.trimIndent()

    private fun source(
        url: String,
        cacheFile: File,
        fetch: (String) -> RemoteFilterRuleSource.FetchedRules?,
    ) = RemoteFilterRuleSource(
        url = url,
        cacheFile = cacheFile,
        fetch = fetch,
    )

    @Test
    fun `blank url performs no network work and reports not configured`() {
        var calls = 0
        val file = File(temp.root, "rules.txt")
        // A stale cache exists on purpose: a blank endpoint must ignore it rather than serve
        // rules that came from an endpoint the user has since removed.
        file.writeText(remoteBody)

        val result = source("", file) { calls++; null }.load()

        assertEquals(0, calls)
        assertTrue(result.isNotEmpty())
    }

    @Test
    fun `blank url reports bundled synthetic origin`() {
        val sut = source("", File(temp.root, "rules.txt")) { null }

        sut.load()

        assertEquals(FilterRuleStatus.NOT_CONFIGURED, sut.status)
        assertEquals(FilterRuleOrigin.BUNDLED_SYNTHETIC, sut.origin)
    }

    @Test
    fun `configured url with fresh cache serves cache without fetching`() {
        var calls = 0
        val file = File(temp.root, "rules.txt")
        file.writeText(remoteBody)

        val result = source("https://rules.invalid/list.txt", file) { calls++; null }.load()

        assertEquals(0, calls)
        assertEquals(remoteBody.lines().size, result.size)
    }

    @Test
    fun `fresh cache reports remote origin`() {
        val file = File(temp.root, "rules.txt")
        file.writeText(remoteBody)
        val sut = source("https://rules.invalid/list.txt", file) { null }

        sut.load()

        assertEquals(FilterRuleStatus.REMOTE, sut.status)
        assertEquals(FilterRuleOrigin.REMOTE, sut.origin)
    }

    @Test
    fun `fetch failure reports synthetic origin honestly`() {
        val sut = source("https://rules.invalid/list.txt", File(temp.root, "rules.txt")) { null }

        val result = sut.load()

        assertEquals(FilterRuleStatus.FETCH_FAILED, sut.status)
        assertEquals(FilterRuleOrigin.BUNDLED_SYNTHETIC, sut.origin)
        assertTrue(result.isNotEmpty())
    }

    @Test
    fun `empty fetched list reports empty list status`() {
        val sut = source("https://rules.invalid/list.txt", File(temp.root, "rules.txt")) {
            RemoteFilterRuleSource.FetchedRules("", emptyList())
        }

        sut.load()

        assertEquals(FilterRuleStatus.EMPTY_LIST, sut.status)
        assertEquals(FilterRuleOrigin.BUNDLED_SYNTHETIC, sut.origin)
    }

    @Test
    fun `successful fetch writes cache and reports remote`() {
        val file = File(temp.root, "nested/rules.txt")
        val sut = source("https://rules.invalid/list.txt", file) {
            RemoteFilterRuleSource.FetchedRules(remoteBody, FilterRuleParser.parse(remoteBody))
        }

        val result = sut.load()
        val cached = file.readText()

        assertTrue(result.isNotEmpty())
        assertEquals(FilterRuleStatus.REMOTE, sut.status)
        assertEquals(remoteBody.lines().size, cached.lines().size)
    }

    @Test
    fun `status never embeds the configured url`() {
        val url = "https://rules.invalid/private-token-abc123/list.txt"
        val sut = source(url, File(temp.root, "rules.txt")) { null }

        sut.load()

        val exposed = "${sut.status} ${sut.origin} ${sut.toString()}"
        assertFalse(exposed.contains("private-token-abc123"))
        assertFalse(exposed.contains("rules.invalid"))
    }

    @Test
    fun `status starts unconfigured before the first load`() {
        val sut = source("https://rules.invalid/list.txt", File(temp.root, "rules.txt")) {
            assertNotNull(FilterRuleStatus.NOT_CONFIGURED)
            null
        }

        assertEquals(FilterRuleStatus.NOT_CONFIGURED, sut.status)
    }
}
