package com.hyperdm.app

import android.Manifest
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Instrumentation smoke test for the real [MainActivity] wiring.
 *
 * It launches the debug app on a device or emulator and checks only UI that does not depend on
 * a loaded page: the browser toolbar, the tab switcher, and the bottom navigation. The debug
 * fixture server may start on its own (it is localhost-only), but nothing here waits for it or
 * for Gecko content, so the test is hermetic and does not need network access or fixtures.
 * Gecko startup is slow on emulators, so the waits are deliberately generous.
 *
 * Run on the API 37 AVD (`Medium_Phone_API_37.0`) with:
 * `gradlew.bat :app:connectedDebugAndroidTest`
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    // MainActivity asks for POST_NOTIFICATIONS on API 33+; grant it up front so the system
    // dialog cannot sit in front of the Compose UI. Older platforms have no runtime permission
    // to grant, so the rule is a no-op there.
    private val notificationPermissionRule: TestRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TestRule { base, _ -> base }
        }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notificationPermissionRule).around(composeRule)

    @Test
    fun toolbar_tabSwitcher_andBottomNavigation_areReachable() {
        // Browser toolbar: the address pill is always present.
        awaitNode(hasContentDescription("Address"))
        composeRule.onNodeWithContentDescription("Address").assertIsDisplayed()

        // The tab-count chip only appears at >= 420 dp. On a narrower device the same
        // action moves into the overflow menu, so use whichever entry point exists.
        val tabChip = hasContentDescription("Tabs (", substring = true)
        val moreOptions = hasContentDescription("More options")
        composeRule.waitUntil(timeoutMillis = NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(tabChip).fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodes(moreOptions).fetchSemanticsNodes().isNotEmpty()
        }
        if (composeRule.onAllNodes(tabChip).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNode(tabChip).performClick()
        } else {
            composeRule.onNode(moreOptions).performClick()
            awaitNode(hasText("Tabs (", substring = true) and hasClickAction())
            composeRule.onNode(hasText("Tabs (", substring = true) and hasClickAction())
                .performClick()
        }
        awaitNode(hasText("Tabs (", substring = true))
        composeRule.onNodeWithText("Tabs (", substring = true).assertIsDisplayed()

        // The bottom bar is hidden on the tab switcher, so go back to the browser first.
        composeRule.onNodeWithContentDescription("Back").performClick()
        awaitNode(bottomNavItem("Downloads"))

        // Bottom navigation: Downloads. Match Role.Tab: the Downloads screen also has a
        // "Settings" button of its own, so plain text + click would be ambiguous.
        composeRule.onNode(bottomNavItem("Downloads")).performClick()
        awaitNode(hasTextWithoutClickAction("Downloads"))
        composeRule.onNode(hasTextWithoutClickAction("Downloads")).assertIsDisplayed()

        // Bottom navigation: Settings.
        composeRule.onNode(bottomNavItem("Settings")).performClick()
        awaitNode(hasTextWithoutClickAction("Settings"))
        composeRule.onNode(hasTextWithoutClickAction("Settings")).assertIsDisplayed()
    }

    /** A bottom-navigation destination: its label text plus the Tab role. */
    private fun bottomNavItem(label: String): SemanticsMatcher =
        hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    /** Waits (with a generous timeout) until at least one node matches [matcher]. */
    private fun awaitNode(matcher: SemanticsMatcher) {
        composeRule.waitUntil(timeoutMillis = NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /**
     * Matches a text node that is not itself clickable. A bottom-navigation label and the
     * screen title can share the same text, and only the navigation item has a click action.
     */
    private fun hasTextWithoutClickAction(text: String): SemanticsMatcher =
        SemanticsMatcher("text \"$text\" without a click action") { node ->
            val entries = node.config.toList()
            val hasText = entries
                .filter { it.key == SemanticsProperties.Text }
                .flatMap { it.value as List<AnnotatedString> }
                .any { it.text == text }
            val hasClick = entries.any { it.key == SemanticsActions.OnClick }
            hasText && !hasClick
        }

    private companion object {
        /** Gecko startup on an emulator can take tens of seconds. */
        const val NODE_TIMEOUT_MS = 60_000L
    }
}
