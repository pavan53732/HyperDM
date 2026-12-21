package com.hyperdm.app

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Guards the edge-to-edge layout on a real device.
 *
 * MainActivity used to pad the NavHost for system bars and BrowserScreen did it again, leaving an
 * empty band above the toolbar. The toolbar must now reach the physical top of the screen and the
 * bottom navigation must reach the physical bottom, with only their contents kept inside the
 * safe area.
 */
@RunWith(AndroidJUnit4::class)
class EdgeToEdgeLayoutTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    // MainActivity asks for POST_NOTIFICATIONS on API 33+; grant it before the UI is composed so
    // the system dialog cannot cover the bottom bar during the bounds assertion.
    private val notificationRule: TestRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TestRule { base, _ -> base }
        }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notificationRule).around(composeRule)

    @Test
    fun browserChromePaintsUnderSystemBars() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("browser_toolbar").assertExists()

        val toolbar = composeRule.onNodeWithTag("browser_toolbar")
            .fetchSemanticsNode().boundsInWindow
        val bottomBar = composeRule.onNodeWithTag("app_bottom_nav")
            .fetchSemanticsNode().boundsInWindow
        val screenHeight = composeRule.activity.resources.displayMetrics.heightPixels.toFloat()

        assertEquals("toolbar must paint under the status bar", 0f, toolbar.top, 0.5f)
        assertEquals(
            "bottom navigation must reach the gesture area",
            screenHeight,
            bottomBar.bottom,
            0.5f,
        )
    }
}
