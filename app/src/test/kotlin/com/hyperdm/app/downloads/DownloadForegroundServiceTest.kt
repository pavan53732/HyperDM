package com.hyperdm.app.downloads

import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.MainActivity
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowService
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory

/**
 * JVM contract tests for [DownloadForegroundService] that need no Android runtime.
 *
 * These pin the active/pauseable state sets, the notification channel/id and action names, and
 * the manifest foreground-service declaration. The runtime scenarios (foreground start with the
 * `dataSync` type, the notification and its Pause/Cancel actions, the `MainActivity` content
 * intent, the pause/cancel dispatch and the stop-when-idle logic) run under Robolectric in
 * [DownloadForegroundServiceRobolectricTest], in this same file.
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

/**
 * Robolectric behavior tests for [DownloadForegroundService] on API 35 (the highest SDK that
 * Robolectric 4.14.1 supports; see `src/test/resources/robolectric.properties`).
 *
 * What is real: the production service code (`onCreate`, `onStartCommand`, notification and
 * pending-intent building, `startInForeground`), [DownloadQueue]'s pause/cancel/active-count
 * logic, and Android's notification/channel/shadow-service behavior.
 *
 * What is simulated: only the injected ports are test doubles - [DownloadJobRepository]
 * (in-memory [MutableStateFlow]), [OutputPublisher] (no-op) and [DirectTransfer] (fails if it
 * ever runs, since no transfer is started here). Hilt injection is bypassed by setting the
 * generated base class's `injected` flag, because `hilt-android-testing` is not available in
 * the offline dependency cache; the two injected fields are then filled by reflection.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadForegroundServiceRobolectricTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        // The service's scope is created with Dispatchers.Main; make it run eagerly and inline.
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tempDir = Files.createTempDirectory("hyperdm-fgs").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun `onCreate enters the foreground with the data sync type and the pause cancel notification`() {
        val repo = FakeJobRepository()
        val queue = newQueue(repo)
        // One active job keeps the service in the foreground while its notification is inspected.
        setActiveCount(queue, 1)

        val controller = createService(queue, repo)
        val service = controller.get()
        try {
            val shadow = Shadow.extract<ShadowService>(service)
            assertThat(shadow.lastForegroundNotificationId).isEqualTo(4201)
            val notification = requireNotNull(shadow.lastForegroundNotification)

            val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = manager.getNotificationChannel("hyperdm_downloads")
            assertThat(channel).isNotNull()
            assertThat(channel.importance).isEqualTo(NotificationManager.IMPORTANCE_LOW)

            val actions = requireNotNull(notification.actions)
            assertThat(actions.map { it.title.toString() }).containsExactly("Start all", "Pause all", "Stop all").inOrder()

            val startIntent = requireNotNull(actions[0].actionIntent)
            val pauseIntent = requireNotNull(actions[1].actionIntent)
            val cancelIntent = requireNotNull(actions[2].actionIntent)
            assertThat(shadowOf(startIntent).savedIntent.action)
                .isEqualTo(serviceConstant<String>("ACTION_START"))
            assertThat(shadowOf(pauseIntent).savedIntent.action)
                .isEqualTo(serviceConstant<String>("ACTION_PAUSE"))
            assertThat(shadowOf(pauseIntent).savedIntent.component?.className)
                .isEqualTo(DownloadForegroundService::class.java.name)
            assertThat(shadowOf(cancelIntent).savedIntent.action)
                .isEqualTo(serviceConstant<String>("ACTION_CANCEL"))

            val contentIntent = requireNotNull(notification.contentIntent)
            assertThat(shadowOf(contentIntent).savedIntent.component?.className)
                .isEqualTo(MainActivity::class.java.name)

            val type = ShadowService::class.java
                .getDeclaredMethod("getForegroundServiceType")
                .apply { isAccessible = true }
                .invoke(shadow) as Int
            assertThat(type).isEqualTo(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `service leaves the foreground and stops itself when the last download finishes`() {
        val repo = FakeJobRepository()
        val queue = newQueue(repo)
        setActiveCount(queue, 1)

        val controller = createService(queue, repo)
        val service = controller.get()
        try {
            val shadow = Shadow.extract<ShadowService>(service)
            assertThat(shadow.isStoppedBySelf).isFalse()
            assertThat(shadow.isForegroundStopped).isFalse()

            setActiveCount(queue, 0)

            assertThat(shadow.isForegroundStopped).isTrue()
            assertThat(shadow.notificationShouldRemoved).isTrue()
            assertThat(shadow.isStoppedBySelf).isTrue()
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `onTimeout stops the service immediately`() {
        val repo = FakeJobRepository()
        val service = attachedService(newQueue(repo), repo)
        val shadow = Shadow.extract<ShadowService>(service)

        // The platform kills the process if the service lingers; stopping must not wait on
        // repository or transfer work. Pausing the runners is covered in :downloads.
        service.onTimeout(1)

        assertThat(shadow.isForegroundStopped).isTrue()
        assertThat(shadow.isStoppedBySelf).isTrue()
    }

    @Test
    fun `ACTION_PAUSE pauses pauseable jobs and leaves finalizing publication alone`() {
        val repo = FakeJobRepository().apply {
            seed(
                downloadJob("running", DownloadState.RUNNING),
                downloadJob("queued", DownloadState.QUEUED),
                downloadJob("retrying", DownloadState.RETRY_PENDING),
                downloadJob("finalizing", DownloadState.FINALIZING),
                downloadJob("completed", DownloadState.COMPLETED),
            )
        }
        val service = attachedService(newQueue(repo), repo)

        service.onStartCommand(
            Intent(service, DownloadForegroundService::class.java)
                .setAction(serviceConstant<String>("ACTION_PAUSE")),
            0,
            1,
        )

        assertThat(repo.stateOf("running")).isEqualTo(DownloadState.PAUSED)
        assertThat(repo.stateOf("queued")).isEqualTo(DownloadState.PAUSED)
        assertThat(repo.stateOf("retrying")).isEqualTo(DownloadState.PAUSED)
        assertThat(repo.stateOf("finalizing")).isEqualTo(DownloadState.FINALIZING)
        assertThat(repo.stateOf("completed")).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `ACTION_CANCEL removes cancellable active jobs and keeps finalizing publication`() {
        val repo = FakeJobRepository().apply {
            seed(
                downloadJob("running", DownloadState.RUNNING),
                downloadJob("queued", DownloadState.QUEUED),
                downloadJob("retrying", DownloadState.RETRY_PENDING),
                downloadJob("finalizing", DownloadState.FINALIZING),
                downloadJob("completed", DownloadState.COMPLETED),
            )
        }
        val service = attachedService(newQueue(repo), repo)

        service.onStartCommand(
            Intent(service, DownloadForegroundService::class.java)
                .setAction(serviceConstant<String>("ACTION_CANCEL")),
            0,
            1,
        )

        assertThat(repo.contains("running")).isFalse()
        assertThat(repo.contains("queued")).isFalse()
        assertThat(repo.contains("retrying")).isFalse()
        // Publication is non-cancellable, so the queue keeps the FINALIZING job.
        assertThat(repo.stateOf("finalizing")).isEqualTo(DownloadState.FINALIZING)
        assertThat(repo.stateOf("completed")).isEqualTo(DownloadState.COMPLETED)
    }

    // ---- Test doubles and helpers -------------------------------------------------------

    private class FakeJobRepository : DownloadJobRepository {
        private val jobs = MutableStateFlow<Map<String, DownloadJob>>(emptyMap())

        fun seed(vararg seeded: DownloadJob) {
            jobs.value = jobs.value + seeded.associateBy { it.id }
        }

        fun stateOf(id: String): DownloadState? = jobs.value[id]?.state

        fun contains(id: String): Boolean = jobs.value.containsKey(id)

        override suspend fun upsert(job: DownloadJob) {
            jobs.update { it + (job.id to job) }
        }

        override suspend fun get(id: String): DownloadJob? = jobs.value[id]

        override suspend fun getAll(): List<DownloadJob> = jobs.value.values.toList()

        override fun observeAll(): Flow<List<DownloadJob>> = jobs.map { it.values.toList() }

        override suspend fun remove(id: String) {
            jobs.update { it - id }
        }
    }

    private object NoopPublisher : OutputPublisher {
        override suspend fun publish(
            tempFile: File,
            job: DownloadJob,
            stage: suspend (String) -> Unit,
        ): String = "content://hyperdm.test/${job.id}"

        override suspend fun recover(uri: String, expectedBytes: Long): Boolean = true
    }

    /** No transfer is started by these tests; fail loudly if that ever changes. */
    private class UnusedDirectTransfer : DirectTransfer(HttpClient()) {
        override suspend fun run(
            job: DownloadJob,
            file: File,
            onProgress: suspend (downloaded: Long, total: Long) -> Unit,
        ): TransferResult = error("The fake transfer must not run in these tests")
    }

    private fun downloadJob(id: String, state: DownloadState) = DownloadJob(
        id = id,
        url = "https://example.test/$id",
        hostLabel = "example.test",
        fileName = "$id.mp4",
        state = state,
        totalBytes = 100,
        downloadedBytes = 10,
        tempPath = null,
        publishedUri = null,
        destination = null,
        errorReason = null,
        createdAt = 0,
        updatedAt = 0,
    )

    private fun newQueue(repo: DownloadJobRepository): DownloadQueue =
        DownloadQueue(
            repo = repo,
            publisher = NoopPublisher,
            transfer = UnusedDirectTransfer(),
            prefs = object : TransferPreferencesProvider {
                override fun current() = TransferPreferencesModel(maxConcurrent = 1)
            },
            tempDir = tempDir,
            scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()),
        )

    /** Builds and attaches the service without running onCreate (so Hilt is never involved). */
    private fun attachedService(
        queue: DownloadQueue,
        repo: DownloadJobRepository,
    ): DownloadForegroundService {
        val service = Robolectric.buildService(DownloadForegroundService::class.java).get()
        injectField(service, "queue", queue)
        injectField(service, "repo", repo)
        injectField(service, "scope", CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()))
        return service
    }

    /** Attaches the service and runs the real onCreate after bypassing Hilt injection. */
    private fun createService(
        queue: DownloadQueue,
        repo: DownloadJobRepository,
    ): ServiceController<DownloadForegroundService> {
        val controller = Robolectric.buildService(DownloadForegroundService::class.java)
        val service = controller.get()
        injectField(service, "queue", queue)
        injectField(service, "repo", repo)
        injectField(service, "scope", CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()))
        skipHiltInjection(service)
        controller.create()
        return controller
    }

    private fun injectField(service: DownloadForegroundService, name: String, value: Any) {
        DownloadForegroundService::class.java
            .getDeclaredField(name)
            .apply { isAccessible = true }
            .set(service, value)
    }

    /**
     * Sets the `injected` flag of Hilt's generated base class so its [Service.onCreate] override
     * skips dependency injection. This replaces `hilt-android-testing`, which is not cached for
     * an offline build.
     */
    private fun skipHiltInjection(service: Service) {
        var type: Class<*>? = service.javaClass
        while (type != null) {
            val injected = type.declaredFields.firstOrNull {
                it.name == "injected" && it.type == Boolean::class.javaPrimitiveType
            }
            if (injected != null) {
                injected.isAccessible = true
                injected.setBoolean(service, true)
                return
            }
            type = type.superclass
        }
        error("No Hilt `injected` flag found on ${service.javaClass.name}")
    }

    /** Drives the real queue's active-count flow; it has no public setter. */
    @Suppress("UNCHECKED_CAST")
    private fun setActiveCount(queue: DownloadQueue, count: Int) {
        val field = DownloadQueue::class.java
            .getDeclaredField("_activeCount")
            .apply { isAccessible = true }
        (field.get(queue) as MutableStateFlow<Int>).value = count
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> serviceConstant(name: String): T {
        val field = DownloadForegroundService::class.java.declaredFields
            .firstOrNull { it.name == name }
            ?: error("No static field named $name on ${DownloadForegroundService::class.java.name}")
        field.isAccessible = true
        return field.get(null) as T
    }
}
