package com.hyperdm.app.downloads

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.hyperdm.app.FixtureServer
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * End-to-end instrumentation gate for the direct MP4 flow, using only local fixtures.
 *
 * The debug build's in-app [FixtureServer] serves `test_page.html`, which embeds one playable
 * MP4 (`media.mp4`, same origin). The test:
 *  0. closes tabs restored from an earlier run, so no stale tab can receive this page's media,
 *  1. lets the debug auto-open load the fixture page in the only tab,
 *  2. waits for HyperDM to confirm the MP4 and offer it in the native download sheet,
 *  3. submits the download from the sheet,
 *  4. waits until the transfer publishes a visible file into the configured destination
 *     (MediaStore Downloads on API 29+, a SAF tree when one is chosen, app-private otherwise),
 *  5. proves the published bytes are identical to the fixture by SHA-256, and
 *  6. finds the job on the Downloads screen and checks it reports Completed.
 *
 * The URL is only ever used as input; assertions and failure messages name files, states and
 * hashes, never the address.
 *
 * Run on the connected physical phone `ZA223MZ5LX` (arm64-v8a) only, never an emulator, with
 * the instrumentation runner class argument naming this test class.
 */
@RunWith(AndroidJUnit4::class)
class DirectMp4FlowTest {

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

    private val targetContext: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val resolver
        get() = targetContext.contentResolver

    /** The same persisted publication destination the app's download screens use. */
    private val destinationStore: DownloadDestinationStore by lazy {
        DownloadDestinationStore(targetContext)
    }

    @Test
    fun directMp4_isOfferedInSheet_andPublishedByteIdentical() {
        val fixtureBytes = readFixture()
        val fixtureHash = sha256(fixtureBytes)
        val fixtureSize = fixtureBytes.size.toLong()

        val fixturePage = FixtureServer.start(targetContext)
            ?: error("The debug fixture server did not start")

        // 0. Start from a clean tab list. A restored tab from an earlier run must not receive
        // this page's media messages (they carry no sender session), and loading the page a
        // second time serves the media from Gecko's in-memory cache without a confirmed wire
        // response. Returning to the empty browser lets the debug auto-open load it once.
        resetTabs()

        // 2. The selected tab's MP4 is confirmed: the toolbar's media entry counts it.
        awaitNode(downloadMediaEntry(), timeoutMs = DETECTION_TIMEOUT_MS)
        composeRule.onNode(downloadMediaEntry() and hasClickAction()).performClick()

        // 3. The native sheet offers the confirmed video with a Download now action.
        val downloadNow = label(R.string.sheet_download_now)
        awaitNode(hasText(downloadNow), timeoutMs = SHEET_TIMEOUT_MS)
        composeRule.onNodeWithText(downloadNow).assertExists()

        // Snapshot the destination before enqueueing so a file from an earlier run can never be
        // mistaken for this transfer.
        val baseline = listDestinationEntries().mapTo(HashSet()) { it.key }

        composeRule.onNodeWithText(downloadNow).performClick()

        // 4. Submission closes the sheet.
        composeRule.waitUntil(SHEET_TIMEOUT_MS) {
            composeRule.onAllNodes(hasText(downloadNow)).fetchSemanticsNodes().isEmpty()
        }

        // 5. Follow the transfer on the Downloads screen.
        composeRule.onNode(hasText(label(R.string.downloads)) and hasClickAction()).performClick()

        // 6. Publication: a new visible file in the configured destination, byte-identical.
        val published = awaitPublishedCopy(baseline, fixtureHash, fixtureSize)
        if (published.sizeBytes > 0) {
            // Some document providers do not report a size; the hash is the real proof.
            assertEquals("Published file must keep the fixture size", fixtureSize, published.sizeBytes)
        }
        assertEquals("Published file bytes must match the fixture", fixtureHash, sha256Of(published))

        // 7. The Downloads UI lists the same file as Completed.
        val searchToken = searchTokenOf(published)
        filterDownloadsByName(searchToken)
        awaitNode(
            hasText(searchToken, substring = true) and
                hasText(label(R.string.downloads_state_completed), substring = true),
            timeoutMs = UI_TIMEOUT_MS,
        )
    }

    // ------------------------------------------------------------------------ test isolation

    /**
     * Closes every tab restored from an earlier connected-test run before this flow starts.
     *
     * App data survives between runs, so a tab restored from a previous process can be selected
     * when the fixture page is opened. The extension's background messages carry no sender
     * session, so the app attributes their media to the selected tab; a stale tab (possibly
     * pointing at a dead fixture port) would then receive this page's media. The switcher's own
     * Close all, with its confirmation, removes them exactly like a user would.
     */
    private fun resetTabs() {
        awaitNode(
            hasContentDescription(label(R.string.browser_address_label)),
            timeoutMs = GECKO_TIMEOUT_MS,
        )
        openTabSwitcher()
        closeAllTabsThroughDialog()
        drainDelayedRestores()
        composeRule.onNodeWithContentDescription(label(R.string.tabs_back)).performClick()
    }

    /**
     * Tab restoration from disk can finish well after Gecko startup and re-add a tab after the
     * first Close all, stealing selection in the middle of this flow. Keep closing until the
     * switcher has stayed empty for a full stability window (bounded).
     */
    private fun drainDelayedRestores() {
        val deadline = SystemClock.uptimeMillis() + RESTORE_DRAIN_TIMEOUT_MS
        var emptySince = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(TAB_POLL_MS)
            if (showsNoTabs()) {
                if (SystemClock.uptimeMillis() - emptySince >= STABLE_EMPTY_MS) return
            } else {
                closeAllTabsThroughDialog()
                emptySince = SystemClock.uptimeMillis()
            }
        }
    }

    /** Opens the tab switcher from the toolbar chip, or from the overflow on narrow screens. */
    private fun openTabSwitcher() {
        val countPrefix = label(R.string.browser_tabs_count, 0).substringBefore('(')
        val chip = hasContentDescription(countPrefix, substring = true)
        if (composeRule.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNode(chip).performClick()
        } else {
            composeRule.onNodeWithContentDescription(label(R.string.browser_more_options))
                .performClick()
            val tabsItem = hasText(countPrefix, substring = true) and hasClickAction()
            awaitNode(tabsItem)
            composeRule.onNode(tabsItem).performClick()
        }
        // The switcher title can be either "Tabs (N)" or "N / M tabs" depending on the
        // selected tab, so wait on its stable top-bar action instead of title text.
        awaitNode(hasContentDescription(label(R.string.tabs_more_actions)))
    }

    /** Runs the switcher's Close all action and confirms the dialog. */
    private fun closeAllTabsThroughDialog() {
        if (showsNoTabs()) return
        composeRule.onNodeWithContentDescription(label(R.string.tabs_more_actions)).performClick()
        val closeAll = label(R.string.tabs_close_all)
        val closeAllAction = hasText(closeAll) and hasClickAction()
        awaitNode(closeAllAction)
        composeRule.onNode(closeAllAction).performClick()
        awaitNode(hasText(label(R.string.tabs_close_all_title)))
        // The menu entry and the dialog button share the label; wait for the menu to leave
        // the semantics tree so the click below targets the confirmation.
        composeRule.waitUntil(UI_TIMEOUT_MS) {
            composeRule.onAllNodes(hasText(label(R.string.tabs_select_tabs)))
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNode(closeAllAction).performClick()
        composeRule.waitUntil(UI_TIMEOUT_MS) { showsNoTabs() }
    }

    private fun showsNoTabs(): Boolean =
        composeRule.onAllNodes(hasText(label(R.string.tabs_no_tabs)))
            .fetchSemanticsNodes().isNotEmpty()



    // ------------------------------------------------------------------------------- fixture

    private fun readFixture(): ByteArray =
        targetContext.assets.open(FIXTURE_ASSET).use { it.readBytes() }

    // --------------------------------------------------------------------------- Compose waits

    /** Waits (with a generous timeout) until at least one node matches [matcher]. */
    private fun awaitNode(matcher: SemanticsMatcher, timeoutMs: Long = UI_TIMEOUT_MS) {
        try {
            composeRule.waitUntil(timeoutMs) {
                composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(
                "timed out waiting for $matcher; descriptions: ${allDescriptions()}",
                timeout,
            )
        }
    }

    private fun allDescriptions(): List<String> =
        composeRule.onAllNodes(SemanticsMatcher("every semantics node") { true })
            .fetchSemanticsNodes()
            .flatMap { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }

    /** Resolves an app string so a label change never breaks the test. */
    private fun label(resId: Int, vararg args: Any): String =
        targetContext.getString(resId, *args)

    /**
     * Matches the browser toolbar's media entry once it counts at least one confirmed video.
     *
     * The labels are generated from the app's own string resource for counts
     * 1..[MAX_EXPECTED_MEDIA], so a wording change does not break the test and the zero count
     * is the only excluded case.
     */
    private fun downloadMediaEntry(): SemanticsMatcher {
        val confirmedLabels = (1..MAX_EXPECTED_MEDIA).map {
            label(R.string.browser_download_media, it)
        }.toSet()
        return SemanticsMatcher("download media entry with a confirmed video") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.any { description -> description in confirmedLabels } == true
        }
    }

    // ----------------------------------------------------------------------- Downloads screen

    /** Filters the downloads list down to [name] so its row is on screen regardless of history. */
    private fun filterDownloadsByName(name: String) {
        composeRule.onNodeWithContentDescription(label(R.string.downloads_action_search))
            .performClick()
        composeRule.waitUntil(UI_TIMEOUT_MS) {
            composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1
        }
        composeRule.onNode(hasSetTextAction()).performTextInput(name)
    }

    /**
     * The stem of the published name, used as the downloads search query.
     *
     * A provider may append a duplicate suffix (" (2)") or drop a leading dot that the job's
     * own file name still has, so the extension and that suffix are removed before matching:
     * the stem is a substring of the job name in every one of those cases.
     */
    private fun searchTokenOf(entry: DestinationEntry): String {
        val withoutDuplicate =
            entry.displayName.replace(Regex(" \\(\\d+\\)(?=\\.[^.]*$|$)"), "")
        return withoutDuplicate.substringBeforeLast('.').ifBlank { withoutDuplicate }
    }

    // ------------------------------------------------------------------ destination discovery

    /**
     * A visible file in the publication destination, described by what the app persisted:
     * [DownloadDestinationStore] chooses between a SAF tree and the default destination, and
     * the entries mirror the storage module's publication contracts.
     */
    private data class DestinationEntry(
        val key: String,
        val displayName: String,
        val sizeBytes: Long,
        val openStream: () -> InputStream,
    )

    /**
     * Polls the configured destination until a file that was not in [baseline] has the expected
     * size and SHA-256. The hash is the completion proof: a partially written file can never
     * match it, whichever destination is active.
     */
    private fun awaitPublishedCopy(
        baseline: Set<String>,
        expectedHash: String,
        expectedSize: Long,
    ): DestinationEntry {
        val deadline = SystemClock.elapsedRealtime() + PUBLISH_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val candidates = listDestinationEntries().filter { entry ->
                entry.key !in baseline &&
                    (entry.sizeBytes == expectedSize || entry.sizeBytes <= 0L)
            }
            for (entry in candidates) {
                if (sha256Of(entry) == expectedHash) return entry
            }
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        throw AssertionError(
            "Timed out after ${PUBLISH_TIMEOUT_MS}ms waiting for the fixture MP4 to be " +
                "published in the configured download destination",
        )
    }

    /** Every visible file in the destination the app would publish into right now. */
    private fun listDestinationEntries(): List<DestinationEntry> {
        val destination = destinationStore.current()
        return when {
            destination == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                mediaStoreEntries()

            destination == null -> privateEntries()

            else -> safEntries(destination.removePrefix(SAF_KEY_PREFIX))
        }
    }

    /** Default destination on API 29+: the Downloads collection under `Download/HyperDM`. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreEntries(): List<DestinationEntry> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.IS_PENDING,
        )
        val entries = mutableListOf<DestinationEntry>()
        resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, null, null, null)
            ?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                val pendingColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_PENDING)
                while (cursor.moveToNext()) {
                    // Pending rows are staging output, never a finished download.
                    if (cursor.getInt(pendingColumn) != 0) continue
                    val relativePath = cursor.getString(pathColumn)?.trimEnd('/') ?: continue
                    if (relativePath != DEFAULT_MEDIASTORE_FOLDER) continue
                    val id = cursor.getLong(idColumn)
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        id,
                    )
                    entries += DestinationEntry(
                        key = "mediastore:$id",
                        displayName = cursor.getString(nameColumn) ?: "download-$id",
                        sizeBytes = cursor.getLong(sizeColumn),
                        openStream = {
                            resolver.openInputStream(uri)
                                ?: error("Could not open the published MediaStore file")
                        },
                    )
                }
            }
        return entries
    }

    /** Default destination on API 26-28: the app-private completed-downloads tree. */
    private fun privateEntries(): List<DestinationEntry> {
        val root = File(targetContext.filesDir, PRIVATE_DOWNLOAD_DIR)
        if (!root.isDirectory) return emptyList()
        return root.walkTopDown()
            .filter { it.isFile }
            .map { file ->
                DestinationEntry(
                    key = "file:${file.absolutePath}",
                    displayName = file.name,
                    sizeBytes = file.length(),
                    openStream = { file.inputStream() },
                )
            }
            .toList()
    }

    /** User-chosen SAF tree: publication creates the file directly under the tree root. */
    private fun safEntries(treeUri: String): List<DestinationEntry> {
        val tree = Uri.parse(treeUri)
        val treeDocumentId = runCatching {
            DocumentsContract.getTreeDocumentId(tree)
        }.getOrNull() ?: return emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val entries = mutableListOf<DestinationEntry>()
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            )
            val nameColumn = cursor.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            )
            val sizeColumn = cursor.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_SIZE,
            )
            while (cursor.moveToNext()) {
                val documentId = cursor.getString(idColumn) ?: continue
                val documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
                entries += DestinationEntry(
                    key = "saf:$documentId",
                    displayName = cursor.getString(nameColumn) ?: documentId,
                    sizeBytes = if (cursor.isNull(sizeColumn)) 0L else cursor.getLong(sizeColumn),
                    openStream = {
                        resolver.openInputStream(documentUri)
                            ?: error("Could not open the published SAF document")
                    },
                )
            }
        }
        return entries
    }

    // ------------------------------------------------------------------------------ hashing

    private fun sha256Of(entry: DestinationEntry): String =
        entry.openStream().use { sha256(it) }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(HASH_BUFFER_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { byte ->
        (byte.toInt() and 0xff).toString(16).padStart(2, '0')
    }

    private companion object {
        const val FIXTURE_ASSET = "hyperdm-fixtures/media.mp4"

        /** Matches the key prefix of the routing publisher's persisted SAF destination. */
        const val SAF_KEY_PREFIX = "saf:"

        /** MediaStorePublisher publishes into this relative path by default. */
        val DEFAULT_MEDIASTORE_FOLDER: String =
            "${Environment.DIRECTORY_DOWNLOADS}/HyperDM"

        /** MediaStorePublisher's app-private destination on API 26-28. */
        const val PRIVATE_DOWNLOAD_DIR = "completed_downloads"

        const val HASH_BUFFER_BYTES = 8 * 1024
        const val POLL_INTERVAL_MS = 500L

        /** How long a restored tab may still surface after startup before the drain gives up. */
        const val RESTORE_DRAIN_TIMEOUT_MS = 30_000L

        /** The switcher must stay empty this long before the tab list is trusted. */
        const val STABLE_EMPTY_MS = 5_000L
        const val TAB_POLL_MS = 1_000L

        /** Upper bound for generated count labels; the fixture page has one video. */
        const val MAX_EXPECTED_MEDIA = 32

        /** Gecko startup and the first page load on a cold phone start are slow. */
        const val GECKO_TIMEOUT_MS = 60_000L

        /** Time for the page to load and its MP4 to be observed and confirmed. */
        const val DETECTION_TIMEOUT_MS = 180_000L

        const val SHEET_TIMEOUT_MS = 30_000L

        /** Transfer plus publication into MediaStore / SAF / app-private storage. */
        const val PUBLISH_TIMEOUT_MS = 240_000L

        const val UI_TIMEOUT_MS = 60_000L
    }
}
