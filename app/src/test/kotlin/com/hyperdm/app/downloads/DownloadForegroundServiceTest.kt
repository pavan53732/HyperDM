package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadState
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * JVM contract tests for [DownloadForegroundService].
 *
 * The service's runtime behavior cannot be exercised from the app unit-test source set yet:
 *
 * - `org.robolectric:robolectric` is pinned in `gradle/libs.versions.toml` but is not declared in
 *   `app/build.gradle.kts` `testImplementation` (which only adds junit, truth and
 *   kotlinx-coroutines-test), so a `RobolectricTestRunner` test would not compile here.
 * - The service is `@AndroidEntryPoint` and receives [com.hyperdm.downloads.DownloadQueue] and
 *   [com.hyperdm.downloads.DownloadJobRepository] through Hilt field injection. This module has no
 *   `hilt-android-testing` dependency and no `@HiltAndroidTest`/`HiltTestApplication` setup, so
 *   `onCreate` would touch uninitialized `lateinit` fields even under Robolectric.
 * - Everything that would be asserted at runtime (notification building, pending intents, the
 *   foreground type, the pause/cancel dispatch and the stop-when-idle logic) is private, and the
 *   only public helper, `DownloadForegroundService.start(Context)`, needs a real `Context`.
 *
 * Blocked scenarios, to be written once those dependencies are added:
 * 1. `onCreate` starts foreground with `FOREGROUND_SERVICE_TYPE_DATA_SYNC` on API 29+ and creates
 *    the `hyperdm_downloads` channel with a notification carrying Pause and Cancel actions.
 * 2. `ACTION_PAUSE` pauses running/queued/retry-pending jobs (a finalizing job is not pauseable).
 * 3. `ACTION_CANCEL` cancels every active job.
 * 4. When `queue.activeCount` reaches 0 the service stops foreground and stops itself.
 * 5. The notification content intent points at `com.hyperdm.app.MainActivity`.
 *
 * Until then, these tests pin the observable JVM-side contract: the active/pauseable state sets,
 * the notification channel/id and action names, and the manifest foreground-service declaration.
 */
class DownloadForegroundServiceTest {

    private val serviceClass = DownloadForegroundService::class.java

    /**
     * Reads a private companion constant. Kotlin emits companion `const val`/`val` backing fields
     * as static fields on the outer class; the Companion fallback keeps this working if codegen
     * changes.
     */
    private fun companionValue(name: String): Any? {
        serviceClass.declaredFields.firstOrNull { it.name == name }?.let { field ->
            field.isAccessible = true
            return field.get(null)
        }
        val companionClass = serviceClass.declaredClasses.firstOrNull { it.simpleName == "Companion" }
            ?: error("No Companion object on ${serviceClass.name}")
        val companion = serviceClass.getDeclaredField("Companion").apply { isAccessible = true }.get(null)
        val field = companionClass.declaredFields.firstOrNull { it.name == name }
            ?: error("No field named $name on ${serviceClass.name} or its Companion")
        field.isAccessible = true
        return field.get(companion)
    }

    @Suppress("UNCHECKED_CAST")
    private fun states(name: String): Set<DownloadState> =
        companionValue(name) as Set<DownloadState>

    @Test
    fun `active states keep the service in the foreground for every in-flight transfer state`() {
        assertThat(states("ACTIVE_STATES")).containsExactly(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
            DownloadState.FINALIZING,
        )
    }

    @Test
    fun `pauseable states cover active transfers but never a finalizing job`() {
        val active = states("ACTIVE_STATES")
        val pauseable = states("PAUSEABLE_STATES")

        assertThat(pauseable).containsExactly(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
        )
        // Every pauseable job is active, but publication (FINALIZING) must never be paused.
        assertThat(active).containsAtLeastElementsIn(pauseable)
        assertThat(active).contains(DownloadState.FINALIZING)
        assertThat(pauseable).doesNotContain(DownloadState.FINALIZING)
    }

    @Test
    fun `pause and cancel actions are distinct stable service actions`() {
        val pause = companionValue("ACTION_PAUSE")
        val cancel = companionValue("ACTION_CANCEL")

        assertThat(pause).isEqualTo("com.hyperdm.app.downloads.PAUSE")
        assertThat(cancel).isEqualTo("com.hyperdm.app.downloads.CANCEL")
        assertThat(pause).isNotEqualTo(cancel)
    }

    @Test
    fun `notification uses the downloads channel and a stable id`() {
        assertThat(companionValue("CHANNEL_ID")).isEqualTo("hyperdm_downloads")
        assertThat(companionValue("NOTIFICATION_ID")).isEqualTo(4201)
    }

    @Test
    fun `manifest declares the service as data sync with the matching permission`() {
        // AGP runs unit tests with the module directory as the working directory; skip rather
        // than fail if that ever changes.
        val manifest = File("src/main/AndroidManifest.xml")
        assumeTrue("AndroidManifest.xml is not visible from ${manifest.absolutePath}", manifest.isFile)

        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)

        val services = document.getElementsByTagName("service")
        val service = (0 until services.length)
            .map { services.item(it) as Element }
            .firstOrNull { it.getAttribute("android:name") == ".downloads.DownloadForegroundService" }
        assertThat(service).isNotNull()
        assertThat(service!!.getAttribute("android:foregroundServiceType")).isEqualTo("dataSync")

        val permissions = document.getElementsByTagName("uses-permission")
        val permissionNames = (0 until permissions.length)
            .map { (permissions.item(it) as Element).getAttribute("android:name") }
        assertThat(permissionNames).contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
    }
}
