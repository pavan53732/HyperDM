package com.hyperdm.app.downloads

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.hyperdm.app.HyperDMApp
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Instrumentation gate for the Downloads home screen, driven through the real app.
 *
 * Rows are seeded through the app's own [DownloadJobRepository] (the singleton the production
 * [DownloadQueue] was built with), not by faking UI text: the screen observes the same Room
 * flow a user's transfers would update. Jobs already on the device are parked during the test
 * and restored afterwards, and the seeded rows are removed in [restoreDownloadsState].
 *
 * Assumptions: the test runs on the debug app with the real Hilt graph (no test graph exists in
 * this project), and no transfer is running on the device while it runs.
 */
@RunWith(AndroidJUnit4::class)
class DownloadsHomeTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    // MainActivity asks for POST_NOTIFICATIONS on API 33+; grant it up front so the system
    // dialog cannot sit in front of the Compose UI.
    private val notificationPermissionRule: TestRule =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TestRule { base, _ -> base }
        }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(notificationPermissionRule).around(composeRule)

    private lateinit var repository: DownloadJobRepository
    private lateinit var orderPrefs: SharedPreferences
    private var parkedJobs: List<DownloadJob> = emptyList()
    private val seededIds = mutableListOf<String>()

    @Before
    fun prepareDownloadsState() {
        val app = composeRule.activity.application as HyperDMApp
        val queue = app.queue
        repository = downloadRepository(queue)
        // Finish the queue's own recovery before seeding: a later recover() is then a no-op
        // and can no longer rewrite the seeded QUEUED rows to PAUSED.
        runBlocking { queue.recover() }
        // Park whatever an earlier run left behind so counts in this test are deterministic.
        parkedJobs = runBlocking { repository.getAll() }
        runBlocking { parkedJobs.forEach { repository.remove(it.id) } }
        orderPrefs = app.getSharedPreferences(ORDER_PREFS, Context.MODE_PRIVATE)
        orderPrefs.edit().clear().commit()
    }

    @After
    fun restoreDownloadsState() {
        if (::repository.isInitialized) {
            runBlocking {
                seededIds.forEach { repository.remove(it) }
                parkedJobs.forEach { repository.upsert(it) }
            }
        }
        if (::orderPrefs.isInitialized) orderPrefs.edit().clear().commit()
    }

    @Test
    fun downloadsHome_toolbarSearchSortSelectionAndBulkPause_workOnRealJobs() {
        openDownloads()
        seedJobs().forEach { awaitText(it.fileName) }

        assertToolbarIcons()
        assertSearchFiltersByName()
        assertSortReordersRows()
        assertLongPressSelectAllAndBulkPause()
    }

    // -----------------------------------------------------------------------------------------
    // Assertions
    // -----------------------------------------------------------------------------------------

    /** The five home toolbar actions, matched by their content descriptions. */
    private fun assertToolbarIcons() {
        listOf(
            R.string.downloads_action_search,
            R.string.downloads_action_sort,
            R.string.downloads_action_open_browser,
            R.string.downloads_action_add_torrent,
            R.string.downloads_action_more,
        ).forEach { labelRes ->
            composeRule.onNodeWithContentDescription(string(labelRes)).assertExists()
        }
    }

    private fun assertSearchFiltersByName() {
        composeRule.onNodeWithContentDescription(string(R.string.downloads_action_search))
            .performClick()
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput(BETA)

        awaitTextGone(ALPHA)
        awaitTextGone(GAMMA)
        // The search field itself echoes the query, so match the row, not any text node.
        composeRule.onNode(hasText(BETA) and notAnEditableField()).assertExists()

        composeRule.onNodeWithContentDescription(string(R.string.downloads_search_clear))
            .performClick()
        awaitText(ALPHA)
        awaitText(GAMMA)
    }

    private fun assertSortReordersRows() {
        // Default order is newest first: gamma was updated last, alpha first.
        awaitRowOrder(listOf(GAMMA, BETA, ALPHA))

        openSortMenu()
        clickEntryWithText(string(R.string.downloads_sort_name))
        awaitRowOrder(listOf(ALPHA, BETA, GAMMA))

        openSortMenu()
        clickEntryWithText(string(R.string.downloads_sort_newest))
        awaitRowOrder(listOf(GAMMA, BETA, ALPHA))
    }

    private fun assertLongPressSelectAllAndBulkPause() {
        composeRule.onNodeWithText(ALPHA).performTouchInput { longClick() }
        awaitText(string(R.string.downloads_selection_count, 1))

        composeRule.onNodeWithContentDescription(string(R.string.downloads_selection_select_all))
            .performClick()
        awaitText(string(R.string.downloads_selection_count, SEED_NAMES.size))

        composeRule.onNodeWithContentDescription(string(R.string.downloads_selection_pause))
            .performClick()
        // The pause is persisted first (source of truth)...
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            runBlocking {
                repository.getAll().filter { it.id in seededIds }
                    .all { it.state == DownloadState.PAUSED }
            }
        }
        // ...then bounce the lifecycle: the row list is collected with
        // collectAsStateWithLifecycle over a WhileSubscribed flow, so a stopped collector can
        // leave the last snapshot on screen. Re-entering STARTED/RESUMED re-subscribes.
        composeRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        composeRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
        // A paused row offers "Resume download" (and no longer "Pause download").
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodesWithContentDescription(string(R.string.downloads_action_resume))
                .fetchSemanticsNodes().size == SEED_NAMES.size
        }
        composeRule.onAllNodesWithContentDescription(string(R.string.downloads_action_resume))
            .assertCountEquals(SEED_NAMES.size)
        composeRule.onAllNodesWithContentDescription(string(R.string.downloads_action_pause))
            .assertCountEquals(0)
        composeRule.onNodeWithText(string(R.string.downloads_selection_count, SEED_NAMES.size))
            .assertDoesNotExist()
    }

    // -----------------------------------------------------------------------------------------
    // Seeding and navigation
    // -----------------------------------------------------------------------------------------

    private fun openDownloads() {
        val label = hasText(string(R.string.downloads))
        // Depending on how the entry merges its label, the text sits on the clickable node
        // itself or on a child; accept either instead of relying on one semantics shape.
        val entry = hasClickAction() and (label or hasAnyDescendant(label))
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty()
        }
        // The start page and the bottom bar can both offer "Downloads"; either opens the route.
        composeRule.onAllNodes(entry).onFirst().performClick()
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(hasContentDescription(string(R.string.downloads_action_search)))
                .fetchSemanticsNodes().isNotEmpty()
        }
        // Let the navigation transition finish: while the browser is still fading out, both
        // toolbars are composed and "More options" would match twice.
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodesWithContentDescription(string(R.string.downloads_action_more))
                .fetchSemanticsNodes().size == 1
        }
    }

    /**
     * Inserts three deterministic jobs through the app's repository. They stay QUEUED: nothing
     * starts a transfer for a row that was written directly, and QUEUED is a pauseable state.
     */
    private fun seedJobs(): List<DownloadJob> {
        val base = System.currentTimeMillis() - 60_000L
        val seeds = listOf(
            seedJob(ALPHA, totalBytes = 1_000_000L, timestamp = base + 1_000L),
            seedJob(BETA, totalBytes = 2_000_000L, timestamp = base + 2_000L),
            seedJob(GAMMA, totalBytes = 500_000L, timestamp = base + 3_000L),
        )
        runBlocking { seeds.forEach { repository.upsert(it) } }
        seededIds += seeds.map { it.id }
        return seeds
    }

    private fun seedJob(fileName: String, totalBytes: Long, timestamp: Long) = DownloadJob(
        id = UUID.randomUUID().toString(),
        // A reserved, non-routable host: the row only shows the file name, and nothing here
        // ever starts a transfer.
        url = "https://fixture.invalid/files/$fileName",
        hostLabel = "fixture.invalid",
        fileName = fileName,
        state = DownloadState.QUEUED,
        totalBytes = totalBytes,
        downloadedBytes = 0L,
        tempPath = null,
        publishedUri = null,
        destination = null,
        errorReason = null,
        createdAt = timestamp,
        updatedAt = timestamp,
    )

    /**
     * The production repository the app's [DownloadQueue] holds. The project ships no Hilt
     * test graph, so the real singleton is read from the queue field instead of building a
     * parallel database: the screen then observes exactly the state a real transfer writes.
     */
    private fun downloadRepository(queue: DownloadQueue): DownloadJobRepository {
        val field = DownloadQueue::class.java.declaredFields.firstOrNull { candidate ->
            DownloadJobRepository::class.java.isAssignableFrom(candidate.type)
        } ?: error("DownloadQueue holds no DownloadJobRepository field")
        field.isAccessible = true
        return field.get(queue) as DownloadJobRepository
    }

    // -----------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------

    private fun openSortMenu() {
        composeRule.onNodeWithContentDescription(string(R.string.downloads_action_sort))
            .performClick()
        awaitText(string(R.string.downloads_sort_name))
    }

    /**
     * Clicks a menu entry by its label. Depending on how the entry merges its text, the label
     * sits on the clickable node itself or on a child, so both shapes are accepted.
     */
    private fun clickEntryWithText(label: String) {
        val text = hasText(label)
        val entry = hasClickAction() and (text or hasAnyDescendant(text))
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(entry).onFirst().performClick()
    }

    /** Excludes the search field, which carries the typed query as editable text. */
    private fun notAnEditableField(): SemanticsMatcher =
        SemanticsMatcher("not an editable field") { node ->
            node.config.getOrNull(SemanticsActions.SetText) == null
        }

    private fun awaitText(text: String) {
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTextGone(text: String) {
        composeRule.waitUntil(NODE_TIMEOUT_MS) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun awaitRowOrder(expected: List<String>) {
        composeRule.waitUntil(NODE_TIMEOUT_MS) { rowNamesInOrder() == expected }
        assertEquals(expected, rowNamesInOrder())
    }

    /** Row file names in semantics-tree order; section headers and meta lines do not match. */
    private fun rowNamesInOrder(): List<String> =
        allTextValues().filter { it in SEED_NAMES }.distinct()

    private fun allTextValues(): List<String> =
        composeRule.onAllNodes(SemanticsMatcher("every semantics node") { true })
            .fetchSemanticsNodes()
            .flatMap { it.textValues() }

    private fun SemanticsNode.textValues(): List<String> =
        config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()

    private fun string(resId: Int, vararg args: Any): String =
        if (args.isEmpty()) {
            composeRule.activity.getString(resId)
        } else {
            composeRule.activity.getString(resId, *args)
        }

    private companion object {
        /** Gecko startup on an emulator can take tens of seconds before the app UI settles. */
        const val NODE_TIMEOUT_MS = 60_000L
        const val ORDER_PREFS = "download_order"

        const val ALPHA = "alpha-report.pdf"
        const val BETA = "beta-video.mp4"
        const val GAMMA = "gamma-notes.txt"
        val SEED_NAMES = listOf(ALPHA, BETA, GAMMA)
    }
}
