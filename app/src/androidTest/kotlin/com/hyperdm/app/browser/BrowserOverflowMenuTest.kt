package com.hyperdm.app.browser

import android.Manifest
import android.os.Build
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Instrumentation gate for the browser toolbar overflow.
 *
 * The order is read from the semantics tree in traversal order, anchored at the menu's first
 * entry, not from item indices, so it keeps working if the menu is restyled or scrolled. The gate checks
 * that the seven core entries appear exactly once each and in the specified relative order;
 * entries the browser adds around them are tolerated, and below 420 dp the toolbar moves its
 * tab-count chip into the overflow, so that responsive entry is allowed only between
 * "Site protection" and "Fullscreen".
 */
@RunWith(AndroidJUnit4::class)
class BrowserOverflowMenuTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    // MainActivity asks for POST_NOTIFICATIONS on API 33+; grant it so the system dialog
    // cannot sit in front of the Compose UI.
    private val notificationPermissionRule: TestRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TestRule { base, _ -> base }
        }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notificationPermissionRule).around(composeRule)

    @Test
    fun overflowMenu_showsSecondaryActions_inTheSpecifiedOrder() {
        clickByContentDescription(string(R.string.browser_more_options))
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            overflowMenuLabels().size >= requiredLabels().size
        }

        val labels = overflowMenuLabels()
        val required = requiredLabels()
        // Each required entry exists once, and their relative order is exactly the spec's.
        // Other entries the browser adds around them are tolerated; the responsive tab-count
        // entry is checked separately below.
        required.forEach { label ->
            assertEquals("$label appears once", 1, labels.count { it == label })
        }
        val positions = required.map { label ->
            labels.indexOf(label).also { index ->
                assertTrue("$label is missing from the overflow", index >= 0)
            }
        }
        positions.zipWithNext().forEachIndexed { index, (earlier, later) ->
            assertTrue(
                "${required[index]} must come before ${required[index + 1]}",
                earlier < later,
            )
        }
        val tabsEntries = labels.filter { it.startsWith(TABS_PREFIX) }
        if (tabsEntries.isNotEmpty()) {
            assertEquals("one tab-count entry at most", 1, tabsEntries.size)
            val index = labels.indexOf(tabsEntries.single())
            assertEquals(string(R.string.browser_site_protection), labels.getOrNull(index - 1))
            assertEquals(string(R.string.browser_fullscreen), labels.getOrNull(index + 1))
        }
    }

    /**
     * Clicks the toolbar control carrying [label]. The description can sit on the clickable
     * node itself or on a child icon, so both shapes are accepted.
     */
    private fun clickByContentDescription(label: String) {
        val description = hasContentDescription(label)
        val target = hasClickAction() and (description or hasAnyDescendant(description))
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(target).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(target).onFirst().performClick()
    }

    /**
     * Text of the overflow menu's entries in semantics traversal order. The menu is anchored at
     * its first entry ("New tab"), which the browser screen behind it never shows as text; the
     * suffix from there is the menu alone, so the browser's own "Downloads" bottom-bar item is
     * not mixed in.
     */
    private fun overflowMenuLabels(): List<String> {
        val texts = allTexts()
        val start = texts.indexOf(string(R.string.browser_new_tab))
        if (start < 0) return emptyList()
        return texts.drop(start).fold(mutableListOf<String>()) { acc, label ->
            // A merged parent and its child can repeat the same text; keep one.
            if (acc.lastOrNull() != label) acc.add(label)
            acc
        }
    }

    private fun allTexts(): List<String> =
        composeRule.onAllNodes(SemanticsMatcher("every semantics node") { true })
            .fetchSemanticsNodes()
            .flatMap { it.textValues() }

    private fun requiredLabels(): List<String> = listOf(
        string(R.string.browser_new_tab),
        string(R.string.browser_new_incognito_tab),
        string(R.string.browser_open_downloads),
        string(R.string.browser_reload),
        string(R.string.browser_share_page),
        string(R.string.browser_site_protection),
        string(R.string.browser_fullscreen),
    )

    private fun SemanticsNode.textValues(): List<String> =
        config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()

    private fun string(resId: Int, vararg args: Any): String =
        if (args.isEmpty()) {
            composeRule.activity.getString(resId)
        } else {
            composeRule.activity.getString(resId, *args)
        }

    private companion object {
        const val NODE_TIMEOUT_MS = 60_000L

        /** The first characters of "Tabs (%1$d)", the chip's label when it moves into the menu. */
        const val TABS_PREFIX = "Tabs ("
    }
}
