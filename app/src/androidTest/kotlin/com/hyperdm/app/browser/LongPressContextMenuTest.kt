package com.hyperdm.app.browser

import android.Manifest
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.hyperdm.app.FixtureServer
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
 * On-device gate for the long-press context menu (link and media variants).
 *
 * The test drives the real [MainActivity] against the debug [FixtureServer] fixtures:
 * - [LINKS_PAGE] carries one plain anchor. A long press must raise the six link rows in
 *   1DM order, and the incognito row must create a tab the app itself marks private.
 * - [TEST_PAGE] carries the fixture video. A long press must raise only Download and Preview.
 * - Logcat is cleared before the link interaction and scanned afterwards: neither the
 *   fixture URL nor its host:port may appear. Failure messages never echo the URL.
 *
 * Isolation and readiness:
 * - Each test first closes every tab through the tab switcher's own Close all. Tabs survive
 *   between runs (ordinary ones are restored from disk) and a restored tab can point at a
 *   fixture port that died with the previous process, so nothing is assumed about the
 *   initial list - it is driven to empty through the app's UI before the fixture opens.
 * - The fixture URL is queued while the switcher still covers the browser, and the address
 *   field showing its path is the gate that the selected tab is the one this test opened.
 * - The anchor node (with real bounds) and the toolbar's confirmed-media count are the
 *   content gates. GeckoView's accessibility WebView node often has text=null even after
 *   PageStop, so page titles are never used for readiness.
 * - A press that misses (stale layout bounds, hidden media controls, a window that moved)
 *   is detected by the menu not appearing; the point is then recomputed from the live tree
 *   and the press retried. The menu is always the app's real GeckoView-driven sheet.
 *
 * Assumptions:
 * - The UiAutomation accessibility tree supplies the bounds used to aim the touch, so no
 *   screen-size or density constants are baked in for the link; the video point is derived
 *   from the native media controls when present.
 * - The context-menu rows are Compose semantics nodes inside the modal sheet; their order is
 *   read from the tree by vertical position, never from fixed indices.
 * - The fixture page is opened through the browser's own pending-URL handoff (the same path
 *   ACTION_VIEW uses) instead of typing into the address bar, which keeps the test free of
 *   IME timing.
 *
 * Run on a booted emulator or device with:
 * `gradlew.bat :app:connectedDebugAndroidTest`
 * `-Pandroid.testInstrumentationRunnerArguments.class=com.hyperdm.app.browser.LongPressContextMenuTest`
 */
@RunWith(AndroidJUnit4::class)
class LongPressContextMenuTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    // MainActivity asks for POST_NOTIFICATIONS on API 33+; grant it so the system dialog
    // cannot sit in front of the browser. Older platforms have nothing to grant.
    private val notificationPermissionRule: TestRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TestRule { base, _ -> base }
        }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notificationPermissionRule).around(composeRule)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val uiAutomation get() = instrumentation.uiAutomation

    @Test
    fun linkLongPress_ordersLinkRows_andIncognitoRowCreatesPrivateTab() {
        val baseUrl = fixtureBaseUrl()
        openFixturePage("$baseUrl$LINKS_PAGE", LINKS_PAGE)

        clearLogcat()
        val rows = pressUntilMenuRows { linkPressPoint() }
        assertEquals(
            "link context menu must show exactly 1DM's rows in order",
            LINK_MENU_ROWS,
            rows.map { it.label },
        )

        composeRule.onNodeWithText("Open in incognito tab").performClick()
        // The row dismisses the sheet and opens the link target in a new private tab. The
        // switcher is the proof: selection timing of that tab is not what this gate asserts.
        awaitMenuClosed()

        openTabSwitcher()
        // Exactly one private tab: the test starts from cleared app data (orchestrator), so
        // the incognito row is the only possible source of a private marker. The total tab
        // count is not asserted - the auto-open tab and the fixture tab already exist.
        composeRule.waitUntil(
            "the incognito row must create a tab the switcher marks as private",
            NODE_TIMEOUT_MS,
        ) { privateTabNodes() == 1 }
        assertEquals(
            "the incognito row must create exactly one tab the switcher marks as private",
            1,
            privateTabNodes(),
        )

        // Let the log buffers settle before the scan; the assertion below names no URL.
        SystemClock.sleep(LOG_SETTLE_MS)
        assertFixtureOriginAbsentFromLogcat(baseUrl)
    }

    @Test
    fun videoLongPress_showsOnlyDownloadAndPreview() {
        val baseUrl = fixtureBaseUrl()
        openFixturePage("$baseUrl$TEST_PAGE", TEST_PAGE)
        // The address updates on navigation start; the video is only rendered (and pressable)
        // once the app has confirmed it. That confirmed count is the app's own state.
        awaitConfirmedVideo()

        val rows = pressUntilMenuRows { videoPressPoint() }
        assertEquals(
            "a video long press must show only Download then Preview",
            VIDEO_MENU_ROWS,
            rows.map { it.label },
        )
        dismissContextMenu()
    }

    // ------------------------------------------------------------------ isolation

    /**
     * Drives the app to a known state - no tabs at all - and opens [url] in a fresh one.
     *
     * Tabs survive between runs (ordinary ones are restored from disk) and between tests in
     * one process (private ones too), and a restored tab can point at a fixture port that no
     * longer exists. Close all drops those records, their media catalogs and every private
     * marker, so the fixture tab opened here is the only tab the test can observe.
     *
     * The handoff is queued while the switcher still covers the browser: when the browser
     * returns, the pending URL opens and selects the fixture tab before the debug build's
     * one-shot auto-open can see an empty tab list. The address field then shows that tab's
     * URL, which proves the selected tab is this one - never a restored tab.
     */
    private fun openFixturePage(url: String, path: String) {
        openTabSwitcher()
        closeAllTabs()
        pressBack()
        // The debug build auto-opens test_page.html in the only tab once the list is empty.
        // Wait for that tab, then navigate only when it is not already the requested page:
        // loading the same media twice serves it from Gecko's cache without a confirmed wire
        // response, and the second tab would steal selection.
        awaitNode(hasNonEmptyEditableText, WEB_TIMEOUT_MS)
        if (!addressShows(path)) {
            PendingOpenUrl.set(url)
            awaitNode(addressContains(path), WEB_TIMEOUT_MS)
        }
    }

    private fun addressShows(fragment: String): Boolean =
        composeRule.onAllNodes(addressContains(fragment))
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .isNotEmpty()

    private val hasNonEmptyEditableText: SemanticsMatcher =
        SemanticsMatcher("a non-empty editable text field") { node ->
            node.config.toList().any { entry ->
                entry.key == SemanticsProperties.EditableText &&
                    (entry.value as AnnotatedString).text.isNotBlank()
            }
        }

    /** The tab switcher's Close all (plus its confirmation dialog), leaving zero tabs. */
    private fun closeAllTabs() {
        val noTabs = string(R.string.tabs_no_tabs)
        val alreadyEmpty = composeRule.onAllNodes(hasText(noTabs))
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .isNotEmpty()
        if (alreadyEmpty) return

        composeRule.onNodeWithContentDescription(string(R.string.tabs_more_actions))
            .performClick()
        composeRule.onNodeWithText(string(R.string.tabs_close_all)).performClick()
        // The closing menu and the confirmation dialog both label their action Close all;
        // wait for the dialog title, then until only the dialog's button carries that text.
        val confirmTitle = string(R.string.tabs_close_all_title)
        awaitNode(hasText(confirmTitle))
        val closeAll = string(R.string.tabs_close_all)
        composeRule.waitUntil("the Close all menu must give way to its dialog", NODE_TIMEOUT_MS) {
            composeRule.onAllNodesWithText(closeAll)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .size == 1
        }
        composeRule.onNodeWithText(closeAll).performClick()

        // The dialog's window could swallow the Back injected below, so wait it out first.
        awaitNodeGone(hasText(confirmTitle))
        awaitNode(hasText(noTabs))
        awaitNode(hasText(string(R.string.tabs_title, 0)))
    }

    // ------------------------------------------------------------------ menu rows

    /** One context-menu row: its label plus its vertical position in the sheet root. */
    private data class MenuRow(val label: String, val top: Float)

    /**
     * Every visible context-menu row, ordered by vertical position in the semantics tree.
     *
     * Rows are filtered by the labels the sheet can render, so toolbar and bottom-navigation
     * actions never count; the position sort makes the assertion independent of traversal
     * order and of any hard-coded index.
     */
    private fun menuRows(): List<MenuRow> =
        composeRule.onAllNodes(hasClickAction())
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .flatMap { node ->
                node.textLabels()
                    .filter { label -> label in MENU_LABELS }
                    .map { label -> MenuRow(label, node.boundsInRoot.top) }
            }
            .sortedBy { row -> row.top }

    /**
     * Long-presses the page until the context menu appears, recomputing the press point on
     * every attempt. One press can miss: Gecko can announce a node before it is laid out,
     * the native media controls come and go, and an injected touch lands wherever the
     * focused window is. The menu itself is the only success signal - nothing is faked.
     */
    private fun pressUntilMenuRows(computePoint: () -> PressPoint): List<MenuRow> {
        var lastPoint: PressPoint? = null
        repeat(PRESS_ATTEMPTS) {
            // A menu that appeared just after the previous wait timed out is still ours.
            if (menuRows().isNotEmpty()) return menuRows()
            val point = computePoint()
            lastPoint = point
            longPress(point)
            try {
                composeRule.waitUntil("the long-press menu must appear", MENU_TIMEOUT_MS) {
                    menuRows().isNotEmpty()
                }
                return menuRows()
            } catch (_: ComposeTimeoutException) {
                // Missed press: the next attempt re-reads the target from the live tree.
            }
        }
        throw AssertionError(
            "no context menu after $PRESS_ATTEMPTS presses, last at $lastPoint; tree:\n" +
                accessibilityTreeSummary(),
        )
    }

    private fun awaitMenuClosed() {
        composeRule.waitUntil("the long-press menu must close", NODE_TIMEOUT_MS) {
            menuRows().isEmpty()
        }
    }

    private fun dismissContextMenu() {
        if (menuRows().isEmpty()) return
        pressBack()
        awaitMenuClosed()
    }

    private fun SemanticsNode.textLabels(): List<String> =
        config.toList()
            .filter { entry -> entry.key == SemanticsProperties.Text }
            .flatMap { entry -> (entry.value as List<AnnotatedString>).map { it.text } }

    // ------------------------------------------------------------------ navigation

    private fun fixtureBaseUrl(): String {
        FixtureServer.start(instrumentation.targetContext)
        return checkNotNull(FixtureServer.baseUrl()) { "the fixture server did not start" }
    }

    private fun addressContains(fragment: String): SemanticsMatcher =
        SemanticsMatcher("the address field contains $fragment") { node ->
            node.config.toList().any { entry ->
                entry.key == SemanticsProperties.EditableText &&
                    (entry.value as AnnotatedString).text.contains(fragment)
            }
        }

    /**
     * Waits until the toolbar's media entry counts at least one confirmed video.
     *
     * The exact count is not asserted: a background-script message with no sender session is
     * attributed to the selected tab, so a late one from a page closed earlier can only
     * over-count. The press on the real video is the actual proof, and it is retried.
     */
    private fun awaitConfirmedVideo() {
        val labels = (1..MAX_EXPECTED_MEDIA).map { count ->
            string(R.string.browser_download_media, count)
        }.toHashSet()
        awaitNode(
            SemanticsMatcher("the toolbar media entry counts a confirmed video") { node ->
                node.config.toList().any { entry ->
                    entry.key == SemanticsProperties.ContentDescription &&
                        (entry.value as List<String>).any { description -> description in labels }
                }
            },
            WEB_TIMEOUT_MS,
        )
    }

    private fun awaitNode(matcher: SemanticsMatcher, timeoutMs: Long = NODE_TIMEOUT_MS) {
        composeRule.waitUntil("a node matching $matcher must appear", timeoutMs) {
            composeRule.onAllNodes(matcher)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
    }

    private fun awaitNodeGone(matcher: SemanticsMatcher, timeoutMs: Long = NODE_TIMEOUT_MS) {
        composeRule.waitUntil("no node matching $matcher may remain", timeoutMs) {
            composeRule.onAllNodes(matcher)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        }
    }

    private fun openTabSwitcher() {
        val tabChip = hasContentDescription(TABS_PREFIX, substring = true)
        val chipVisible = composeRule.onAllNodes(tabChip)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .isNotEmpty()
        if (chipVisible) {
            composeRule.onNode(tabChip).performClick()
        } else {
            // Narrow toolbars move the tab entry into the overflow.
            composeRule.onNodeWithContentDescription(string(R.string.browser_more_options))
                .performClick()
            val tabsItem = hasText(TABS_PREFIX, substring = true) and hasClickAction()
            awaitNode(tabsItem)
            composeRule.onNode(tabsItem).performClick()
        }
        // "More actions" exists only in the switcher's app bar: it distinguishes the
        // switcher from the toolbar chip and the overflow entry sharing the Tabs prefix.
        awaitNode(hasContentDescription(string(R.string.tabs_more_actions)))
    }

    private fun privateTabNodes(): Int =
        composeRule.onAllNodes(hasContentDescription(string(R.string.tabs_private_tab)))
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .size

    private fun string(resId: Int, vararg args: Any): String =
        if (args.isEmpty()) {
            composeRule.activity.getString(resId)
        } else {
            composeRule.activity.getString(resId, *args)
        }

    // ------------------------------------------------------------------ touch press

    private data class PressPoint(val x: Float, val y: Float) {
        fun inside(bounds: Rect): Boolean =
            x >= bounds.left && x <= bounds.right && y >= bounds.top && y <= bounds.bottom
    }

    /**
     * Center of the anchor's visible rectangle. The anchor node can be announced before it
     * is laid out (empty bounds), so the wait requires real bounds and the result is clamped
     * to the web view; only a page that never reports a rectangle falls back to the page.
     */
    private fun linkPressPoint(): PressPoint {
        val web = webPageBounds()
        val link = awaitAccessibilityNode("the fixture link", WEB_TIMEOUT_MS) { node ->
            nodeLabel(node).contains(LINK_TEXT) && !boundsOf(node).isEmpty
        }
        val visible = Rect(boundsOf(link)).apply { intersect(web) }
        val target = if (visible.isEmpty) web else visible
        return PressPoint(target.centerX().toFloat(), target.centerY().toFloat())
    }

    private fun videoPressPoint(): PressPoint {
        val web = webPageBounds()
        val seekBounds = findAccessibilityNodeWithin(CONTROLS_TIMEOUT_MS) { node ->
            node.className?.toString() == "android.widget.SeekBar"
        }?.let { boundsOf(it) }
        if (seekBounds != null && !seekBounds.isEmpty) {
            // Above the native control bar is the video surface; stay left of the centered
            // click-to-play overlay.
            val aboveControls = PressPoint(
                x = web.left + web.width() * 0.20f,
                y = (seekBounds.top - 2 * seekBounds.height()).toFloat(),
            )
            if (aboveControls.inside(web)) return aboveControls
        }
        // Fallback for hidden controls: the video starts after the page heading, so a point
        // 300 CSS px down (and 60 CSS px in) lands on the video surface.
        val density = instrumentation.targetContext.resources.displayMetrics.density
        val fallback = PressPoint(web.left + 60f * density, web.top + 300f * density)
        return PressPoint(
            x = fallback.x.coerceIn(web.left + 1f, web.right - 1f),
            y = fallback.y.coerceIn(web.top + 1f, web.bottom - 1f),
        )
    }

    /**
     * Injects a stationary touch: DOWN, hold past the platform long-press timeout, UP.
     * UiAutomation delivers it to the focused app window exactly like a real finger.
     */
    private fun longPress(point: PressPoint) {
        // Let pending window changes (sheet dismissal, view swap) settle first, so the
        // event is not delivered to a window that is about to lose focus.
        instrumentation.waitForIdleSync()
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            downTime,
            downTime,
            MotionEvent.ACTION_DOWN,
            point.x,
            point.y,
            0,
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        assertTrue("touch down must be injected", uiAutomation.injectInputEvent(down, true))
        down.recycle()

        SystemClock.sleep(LONG_PRESS_HOLD_MS)

        val up = MotionEvent.obtain(
            downTime,
            downTime + LONG_PRESS_HOLD_MS,
            MotionEvent.ACTION_UP,
            point.x,
            point.y,
            0,
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        assertTrue("touch up must be injected", uiAutomation.injectInputEvent(up, true))
        up.recycle()
    }

    private fun pressBack() {
        val downTime = SystemClock.uptimeMillis()
        val down = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0)
        val up = KeyEvent(downTime, downTime + 50, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0)
        assertTrue("Back must be injected", uiAutomation.injectInputEvent(down, true))
        assertTrue("Back must be injected", uiAutomation.injectInputEvent(up, true))
    }

    // ------------------------------------------------------------------ web content

    private fun webPageBounds(): Rect {
        val page = awaitAccessibilityNode("the web page", WEB_TIMEOUT_MS) { node ->
            node.className?.toString()?.contains("WebView") == true && !boundsOf(node).isEmpty
        }
        return boundsOf(page)
    }

    private fun awaitAccessibilityNode(
        description: String,
        timeoutMs: Long,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            findAccessibilityNode(predicate)?.let { return it }
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "timed out waiting for $description in the web content; tree:\n" +
                accessibilityTreeSummary(),
        )
    }

    /** Debug-only, redacted view of the active accessibility tree. */
    private fun accessibilityTreeSummary(): String {
        val lines = mutableListOf<String>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_ACCESSIBILITY_DEPTH || lines.size >= 200) return
            val redactedText = node.text?.toString()
                ?.replace(Regex("https?://\\S+"), "<url>")
                ?.take(80)
            val redactedDescription = node.contentDescription?.toString()
                ?.replace(Regex("https?://\\S+"), "<url>")
                ?.take(80)
            lines += "${"  ".repeat(depth)}$depth ${node.className} bounds=${boundsOf(node)} " +
                "text=$redactedText desc=$redactedDescription"
            for (index in 0 until node.childCount) walk(node.getChild(index), depth + 1)
        }
        walk(uiAutomation.rootInActiveWindow, 0)
        return lines.joinToString("\n")
    }

    private fun findAccessibilityNodeWithin(
        timeoutMs: Long,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            findAccessibilityNode(predicate)?.let { return it }
            SystemClock.sleep(POLL_MS)
        }
        return null
    }

    private fun findAccessibilityNode(
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? =
        searchNode(uiAutomation.rootInActiveWindow, predicate, depth = 0)

    private fun searchNode(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (node == null || depth > MAX_ACCESSIBILITY_DEPTH) return null
        if (predicate(node)) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            searchNode(child, predicate, depth + 1)?.let { return it }
        }
        return null
    }

    private fun boundsOf(node: AccessibilityNodeInfo): Rect =
        Rect().also { node.getBoundsInScreen(it) }

    private fun nodeLabel(node: AccessibilityNodeInfo): String =
        listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
            .joinToString(separator = " ")

    // ------------------------------------------------------------------ logcat

    private fun clearLogcat() {
        val descriptor = uiAutomation.executeShellCommand("logcat -c")
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    private fun readLogcat(): String {
        val descriptor = uiAutomation.executeShellCommand("logcat -d")
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader()
            .use { it.readText() }
    }

    /**
     * Fails when the fixture URL or its host:port reached logcat from the app; the message is
     * redacted. GeckoView's own engine logging prints loaded URLs under `Gecko*` tags, so those
     * engine-internal lines are out of scope - everything else (app tags, System.out) counts.
     */
    private fun assertFixtureOriginAbsentFromLogcat(baseUrl: String) {
        val fixtureUrl = "$baseUrl$LINKS_PAGE"
        val authority = baseUrl.substringAfter("://")
        // GeckoView and its content processes log loaded URLs under engine tags; that is
        // engine internals, not app diagnostics.
        val engineLine = Regex("\\s[VDIWEF] (Gecko\\w*|Isolated Web Content)\\s*:")
        val appLog = readLogcat().lineSequence()
            .filterNot { line -> engineLine.containsMatchIn(line) }
            .joinToString("\n")
        val urlLeaked = appLog.contains(fixtureUrl)
        val authorityLeaked = appLog.contains(authority)
        assertTrue(
            "logcat must not contain the fixture URL or its host:port (values redacted)",
            !urlLeaked && !authorityLeaked,
        )
    }

    private companion object {
        const val LINKS_PAGE = "/links_page.html"
        const val TEST_PAGE = "/test_page.html"
        const val LINK_TEXT = "HyperDM fixture link"

        /** Both the toolbar chip and the switcher title start their labels with this. */
        const val TABS_PREFIX = "Tabs ("

        val LINK_MENU_ROWS = listOf(
            "Download",
            "Open in new tab",
            "Open in background tab",
            "Open in incognito tab",
            "Copy link",
            "Share link",
        )
        val VIDEO_MENU_ROWS = listOf("Download", "Preview")
        val MENU_LABELS = setOf(
            "Download",
            "Open in new tab",
            "Open in background tab",
            "Open in incognito tab",
            "Copy link",
            "Share link",
            "Preview",
            "Download image",
        )

        const val NODE_TIMEOUT_MS = 60_000L
        const val WEB_TIMEOUT_MS = 60_000L
        const val CONTROLS_TIMEOUT_MS = 5_000L

        /** Upper bound for generating count labels; the fixture page has one video. */
        const val MAX_EXPECTED_MEDIA = 32

        /** How long one injected press may take to raise the menu before it is retried. */
        const val MENU_TIMEOUT_MS = 15_000L
        const val PRESS_ATTEMPTS = 3
        const val POLL_MS = 250L
        const val LONG_PRESS_HOLD_MS = 1_000L
        const val LOG_SETTLE_MS = 500L
        const val MAX_ACCESSIBILITY_DEPTH = 40
    }
}
