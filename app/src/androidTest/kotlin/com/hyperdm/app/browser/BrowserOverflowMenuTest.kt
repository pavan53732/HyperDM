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
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Instrumentation gate for the 1DM+-aligned browser overflow panel.
 *
 * Scrolls `browser_overflow_list` from top to bottom and verifies that all 51 1DM+ entries
 * (including the 7 toggles and dynamic host-templated items) appear in their exact 1..51 order.
 */
@RunWith(AndroidJUnit4::class)
class BrowserOverflowMenuTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    private val notificationPermissionRule: TestRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TestRule { base, _ -> base }
        }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notificationPermissionRule).around(composeRule)

    @Test
    fun overflowMenu_showsAll51Entries_inExact1dmOrder() {
        skipOnboardingIfShown()
        clickByContentDescription(string(R.string.browser_more_options))

        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag("browser_overflow_list")).fetchSemanticsNodes().isNotEmpty()
        }

        val collected = collectAllMenuLabelsByScrolling()
        val expectedMatchers = expected51EntryMatchers()

        var cursor = -1
        expectedMatchers.forEachIndexed { idx, (name, matcher) ->
            val foundAt = (cursor + 1 until collected.size).firstOrNull { matcher(collected[it]) }
            assertTrue(
                "Missing or out-of-order item #${idx + 1} ($name) after index $cursor; collected=${collected.size}",
                foundAt != null,
            )
            cursor = foundAt!!
        }
    }

    private fun skipOnboardingIfShown() {
        val skipMatcher = hasText(string(R.string.onboarding_skip))
        val overflowMatcher = hasContentDescription(string(R.string.browser_more_options))
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(skipMatcher).fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodes(overflowMatcher).fetchSemanticsNodes().isNotEmpty()
        }
        val skipNodes = composeRule.onAllNodes(skipMatcher).fetchSemanticsNodes()
        if (skipNodes.isNotEmpty()) {
            composeRule.onAllNodes(skipMatcher).onFirst().performClick()
        }
    }

    private fun collectAllMenuLabelsByScrolling(): List<String> {
        val seen = mutableListOf<String>()
        fun recordVisible() {
            overflowMenuLabels().forEach { label ->
                if (label !in seen) seen.add(label)
            }
        }

        recordVisible()
        repeat(MAX_SCROLL_SWIPES) {
            val before = seen.size
            val lastBefore = seen.lastOrNull()
            composeRule.onNodeWithTag("browser_overflow_list").performTouchInput { swipeUp() }
            composeRule.waitForIdle()
            recordVisible()
            if (seen.size == before && seen.lastOrNull() == lastBefore &&
                seen.any { it == string(R.string.about_title) || it == string(R.string.browser_fullscreen) }
            ) {
                return seen
            }
        }
        return seen
    }

    private fun clickByContentDescription(label: String) {
        val description = hasContentDescription(label)
        val target = hasClickAction() and (description or hasAnyDescendant(description))
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(target).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(target).onFirst().performClick()
    }

    private fun overflowMenuLabels(): List<String> {
        val texts = allTexts()
        val start = texts.indexOf(string(R.string.browser_new_tab))
        if (start < 0) return emptyList()
        return texts.drop(start).fold(mutableListOf()) { acc, label ->
            if (acc.lastOrNull() != label) acc.add(label)
            acc
        }
    }

    private fun allTexts(): List<String> =
        composeRule.onAllNodes(SemanticsMatcher("every semantics node") { true })
            .fetchSemanticsNodes()
            .flatMap { it.textValues() }

    private fun expected51EntryMatchers(): List<Pair<String, (String) -> Boolean>> {
        fun exact(resId: Int): Pair<String, (String) -> Boolean> {
            val expected = string(resId)
            return expected to { it == expected }
        }
        val desktopLabel = string(R.string.browser_desktop_site)
        val mobileLabel = string(R.string.browser_mobile_site)
        val forceContextPrefix = string(R.string.browser_force_context_menu, "").trimEnd()

        return listOf(
            exact(R.string.browser_new_tab),
            exact(R.string.browser_new_incognito_tab),
            exact(R.string.browser_open_downloads),
            exact(R.string.vault_title),
            exact(R.string.privacy_secured_dns),
            exact(R.string.browser_remember_exit),
            exact(R.string.browser_exit_browser),
            exact(R.string.browser_block_ads),
            exact(R.string.browser_disable_adblocker_site),
            exact(R.string.browser_hide_element),
            exact(R.string.browser_capture_audio_video),
            exact(R.string.browser_page_resources),
            exact(R.string.browser_translate_page),
            exact(R.string.browser_open_in_app),
            exact(R.string.browser_scan_qr),
            exact(R.string.browser_import_cookies),
            exact(R.string.browser_login_external_browser),
            exact(R.string.browser_clone_tab),
            exact(R.string.wave9_grabber_title),
            exact(R.string.browser_history),
            exact(R.string.browser_clipboard_links),
            exact(R.string.browser_clear_browsing_data),
            exact(R.string.browser_read_aloud),
            exact(R.string.browser_force_video_fullscreen),
            exact(R.string.browser_enter_pip),
            exact(R.string.browser_background_play),
            exact(R.string.browser_view_page_source),
            exact(R.string.browser_view_page_source_with),
            exact(R.string.browser_print_page),
            exact(R.string.browser_save_page),
            exact(R.string.wave8_sp_title),
            exact(R.string.browser_find_in_page),
            exact(R.string.browser_copy_link),
            exact(R.string.browser_copy_all_links),
            exact(R.string.browser_add_to_homescreen),
            exact(R.string.browser_bookmarks),
            exact(R.string.browser_share_page),
            exact(R.string.browser_share_to_browser),
            exact(R.string.browser_dark_mode),
            "Desktop/Mobile site" to { it == desktopLabel || it == mobileLabel },
            exact(R.string.browser_enable_javascript),
            exact(R.string.browser_add_bookmark),
            exact(R.string.browser_add_to_shortcuts),
            exact(R.string.browser_bookmark_all_tabs),
            exact(R.string.w14_reader_open),
            "Force context menu" to { it.startsWith(forceContextPrefix) },
            exact(R.string.browser_manage_adblock_filters),
            exact(R.string.site_settings_action),
            exact(R.string.usr_title),
            exact(R.string.settings_title),
            exact(R.string.about_title),
        )
    }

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
        const val MAX_SCROLL_SWIPES = 18
    }
}
