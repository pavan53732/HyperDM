package com.hyperdm.app.regressions

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.downloads.DownloadForegroundService
import com.hyperdm.app.downloads.NotificationChannels
import com.hyperdm.app.features.notifications.DownloadNotificationChannels
import com.hyperdm.app.features.notifications.DownloadNotificationCommandRouter
import com.hyperdm.app.features.notifications.DownloadNotificationCommands
import com.hyperdm.app.features.notifications.DownloadNotificationIdlePolicy
import com.hyperdm.app.features.notifications.DownloadNotificationPlanner
import com.hyperdm.app.features.notifications.DownloadNotificationPreferences
import com.hyperdm.app.features.notifications.JobDownloadNotificationCommand
import com.hyperdm.app.features.notifications.NotificationChannelKind
import com.hyperdm.app.features.notifications.NotificationControl
import com.hyperdm.app.features.scheduler.ScheduledJob
import com.hyperdm.app.features.scheduler.SchedulerAlarmScheduler
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.DownloadState.ACTION_REQUIRED
import com.hyperdm.downloads.DownloadState.CANCELLED
import com.hyperdm.downloads.DownloadState.COMPLETED
import com.hyperdm.downloads.DownloadState.FAILED
import com.hyperdm.downloads.DownloadState.FINALIZING
import com.hyperdm.downloads.DownloadState.HELD
import com.hyperdm.downloads.DownloadState.PAUSED
import com.hyperdm.downloads.DownloadState.QUEUED
import com.hyperdm.downloads.DownloadState.RETRY_PENDING
import com.hyperdm.downloads.DownloadState.RUNNING
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.downloads.TransferResult
import com.hyperdm.storage.background.BackgroundExecutionPolicy
import com.hyperdm.storage.background.BackgroundExecutionPolicy.Decision
import com.hyperdm.storage.background.BackgroundExecutionPolicy.Mode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowService
import java.io.File
import java.nio.file.Files

/**
 * Wave 15 regression coverage for the v20/v21 notification and OS behaviors (catalog
 * 2.26.9 / 2.26.10, plan row `W15-04`):
 *
 * - Android 15 (API 35) and Android 16 (API 36) notification idle/update policy: the idle
 *   policy object, the planner's idle message, and the foreground service's stopping rules.
 * - Lock-screen behavior: notifications hidden (secret) by default and exposed publicly only
 *   when the user turns the lock-screen option on; progress/service notifications are silent
 *   by importance and update without re-alerting (`setOnlyAlertOnce`).
 * - OS background limits on API 35/36: the `BackgroundExecutionPolicy` decisions and the
 *   scheduler's exact-alarm fallback (`setExactAndAllowWhileIdle` when allowed,
 *   `setAndAllowWhileIdle` when exact alarms are denied).
 *
 * API 36 is exercised through the code's own API-level parameters and decision functions
 * because Robolectric 4.14.1 only ships SDK definitions up to API 35 (see
 * `src/test/resources/robolectric.properties`).
 */

/** Pure JVM decision-logic regressions: no Android runtime required. */
class NotificationOsPolicyRegressionTest {

    @Test
    fun `api 35 and 36 keep the foreground notification for every active download state`() {
        val activeStates = listOf(QUEUED, HELD, RUNNING, PAUSED, RETRY_PENDING, FINALIZING)
        for (api in listOf(35, 36)) {
            for (state in activeStates) {
                assertThat(DownloadNotificationIdlePolicy.stopForeground(listOf(job("a", state)), api))
                    .isFalse()
            }
            assertThat(DownloadNotificationIdlePolicy.stopForeground(emptyList(), api)).isTrue()
        }
    }

    @Test
    fun `terminal states are idle from api 35 while pre-35 builds keep the legacy notification`() {
        val terminalStates = listOf(COMPLETED, FAILED, CANCELLED, ACTION_REQUIRED)
        for (api in listOf(35, 36)) {
            for (state in terminalStates) {
                assertThat(DownloadNotificationIdlePolicy.stopForeground(listOf(job("a", state)), api))
                    .isTrue()
            }
        }
        for (api in listOf(26, 33, 34)) {
            assertThat(DownloadNotificationIdlePolicy.stopForeground(emptyList(), api)).isFalse()
            assertThat(DownloadNotificationIdlePolicy.stopForeground(listOf(job("a", COMPLETED)), api))
                .isFalse()
        }
    }

    @Test
    fun `a paused or held job mixed with completed jobs keeps the api 36 notification alive`() {
        assertThat(
            DownloadNotificationIdlePolicy.stopForeground(
                listOf(job("done", COMPLETED), job("paused", PAUSED)),
                36,
            ),
        ).isFalse()
        assertThat(
            DownloadNotificationIdlePolicy.stopForeground(
                listOf(job("done", FAILED), job("held", HELD)),
                36,
            ),
        ).isFalse()
        assertThat(
            DownloadNotificationIdlePolicy.stopForeground(
                listOf(job("done", COMPLETED), job("cancelled", CANCELLED)),
                36,
            ),
        ).isTrue()
    }

    @Test
    fun `planner reports the android 16 idle message and hides lock screen content by default`() {
        val model = DownloadNotificationPlanner().plan(listOf(job("done", COMPLETED)))

        assertThat(model.showIdleMessage).isTrue()
        assertThat(model.jobs).isEmpty()
        assertThat(model.summary.visibleOnLockScreen).isFalse()
        assertThat(model.summary.channel).isEqualTo(NotificationChannelKind.DOWNLOADS)
        assertThat(model.summary.controls).isEmpty()
        assertThat(model.summary.progressPercent).isNull()
    }

    @Test
    fun `planner exposes lock screen content only when the v20 option is enabled`() {
        val hidden = DownloadNotificationPlanner(showOnLockScreen = false)
            .plan(listOf(job("run", RUNNING, downloaded = 40, total = 80)))
        val visible = DownloadNotificationPlanner(showOnLockScreen = true)
            .plan(listOf(job("run", RUNNING, downloaded = 40, total = 80)))

        assertThat(hidden.summary.visibleOnLockScreen).isFalse()
        assertThat(hidden.showIdleMessage).isFalse()
        assertThat(visible.summary.visibleOnLockScreen).isTrue()
        assertThat(visible.summary.progressPercent).isEqualTo(50)
        assertThat(visible.summary.controls)
            .containsExactly(NotificationControl.START_ALL, NotificationControl.STOP_ALL)
        assertThat(visible.jobs.single().progressPercent).isEqualTo(50)
    }

    @Test
    fun `notification command router dispatches resume start all and stop all`() = runBlocking {
        val commands = RecordingCommands()
        val router = DownloadNotificationCommandRouter(commands)

        router.dispatch(JobDownloadNotificationCommand("job-7", NotificationControl.RESUME))
        router.dispatch(JobDownloadNotificationCommand(null, NotificationControl.START_ALL))
        router.dispatch(JobDownloadNotificationCommand(null, NotificationControl.STOP_ALL))

        assertThat(commands.calls).containsExactly("resume:job-7", "startAll", "stopAll").inOrder()
    }

    @Test
    fun `notification command router rejects resume without job id and ignores pause and cancel`() =
        runBlocking {
            val commands = RecordingCommands()
            val router = DownloadNotificationCommandRouter(commands)

            val failure = runCatching {
                router.dispatch(JobDownloadNotificationCommand(null, NotificationControl.RESUME))
            }.exceptionOrNull()
            router.dispatch(JobDownloadNotificationCommand("job-7", NotificationControl.PAUSE))
            router.dispatch(JobDownloadNotificationCommand("job-7", NotificationControl.CANCEL))

            assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
            // A malformed resume or a pause/cancel tap never reaches the queue adapter.
            assertThat(commands.calls).isEmpty()
        }

    @Test
    fun `api 35 and 36 user triggered visible transfers still choose user initiated jobs`() {
        for (api in listOf(35, 36)) {
            val decision = BackgroundExecutionPolicy.forLongTransfer(
                apiLevel = api,
                userTriggered = true,
                appVisible = true,
            )
            val spec = (decision as Decision.Schedule).spec
            assertThat(spec.mode).isEqualTo(Mode.USER_INITIATED_JOB)
            assertThat(spec.manifestPermissions).contains("android.permission.RUN_USER_INITIATED_JOBS")
            assertThat(api).isAtLeast(spec.minApi)
            assertThat(spec.immediateStart).isTrue()
        }
        assertThat(BackgroundExecutionPolicy.API_TARGET).isEqualTo(36)
    }

    @Test
    fun `api 35 and 36 hide the app while user triggered transfers defer instead of starting`() {
        for (api in listOf(35, 36)) {
            val decision = BackgroundExecutionPolicy.forLongTransfer(
                apiLevel = api,
                userTriggered = true,
                appVisible = false,
            )
            val defer = decision as Decision.Defer
            assertThat(defer.hint.mode).isEqualTo(Mode.USER_INITIATED_JOB)
            assertThat(defer.reason).contains("visible")
        }
    }

    @Test
    fun `api 35 and 36 non user triggered transfers stay on work manager`() {
        for (api in listOf(35, 36)) {
            val decision = BackgroundExecutionPolicy.forLongTransfer(
                apiLevel = api,
                userTriggered = false,
                appVisible = true,
            )
            assertThat((decision as Decision.Schedule).spec.mode).isEqualTo(Mode.WORK_MANAGER)
        }
    }

    @Test
    fun `api 35 and 36 media processing keeps the android 15 media type`() {
        for (api in listOf(35, 36)) {
            val spec = BackgroundExecutionPolicy.forMediaProcessing(api)
            assertThat(spec.mode).isEqualTo(Mode.FOREGROUND_SERVICE_MEDIA_PROCESSING)
            assertThat(spec.minApi).isEqualTo(BackgroundExecutionPolicy.API_ANDROID_15)
            assertThat(spec.immediateStart).isTrue()
        }
        assertThat(BackgroundExecutionPolicy.forMediaProcessing(34).mode)
            .isEqualTo(Mode.FOREGROUND_SERVICE_DATA_SYNC)
    }

    private class RecordingCommands : DownloadNotificationCommands {
        val calls = mutableListOf<String>()

        override suspend fun resume(id: String) {
            calls += "resume:$id"
        }

        override suspend fun startAll() {
            calls += "startAll"
        }

        override suspend fun stopAll() {
            calls += "stopAll"
        }
    }

    private fun job(
        id: String,
        state: DownloadState,
        downloaded: Long = 0,
        total: Long = 0,
    ) = DownloadJob(
        id = id,
        url = "https://example.test/$id",
        hostLabel = "example.test",
        fileName = "$id.bin",
        state = state,
        totalBytes = total,
        downloadedBytes = downloaded,
        tempPath = null,
        publishedUri = null,
        destination = null,
        errorReason = null,
        createdAt = 0,
        updatedAt = 0,
    )
}

/**
 * Robolectric regressions for the notification channels, the foreground service notifications,
 * the lock-screen policy and the scheduler alarm fallback. Runs on API 35 (Android 15), the
 * highest SDK Robolectric 4.14.1 supports; the same channel/service code targets API 36.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationOsRuntimeRegressionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tempDir = Files.createTempDirectory("hyperdm-w1504").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun `wave6 display channels keep progress and service channels silent by importance`() {
        DownloadNotificationChannels.ensure(context)
        val manager = context.getSystemService(NotificationManager::class.java)

        val progress = requireNotNull(manager.getNotificationChannel(DownloadNotificationChannels.TRANSIENT))
        val completions = requireNotNull(manager.getNotificationChannel(DownloadNotificationChannels.COMPLETED))
        val service = requireNotNull(manager.getNotificationChannel(DownloadNotificationChannels.FOREGROUND))
        val scheduler = requireNotNull(manager.getNotificationChannel(DownloadNotificationChannels.SCHEDULER))
        val other = requireNotNull(manager.getNotificationChannel(DownloadNotificationChannels.OTHER))

        // IMPORTANCE_LOW and below are the Android levels that never make a sound.
        assertThat(progress.importance).isEqualTo(NotificationManager.IMPORTANCE_LOW)
        assertThat(service.importance).isEqualTo(NotificationManager.IMPORTANCE_MIN)
        assertThat(scheduler.importance).isEqualTo(NotificationManager.IMPORTANCE_LOW)
        assertThat(progress.importance).isAtMost(NotificationManager.IMPORTANCE_LOW)
        assertThat(service.importance).isAtMost(NotificationManager.IMPORTANCE_LOW)
        // Completions and other notices may alert once; they are the user-facing events.
        assertThat(completions.importance).isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)
        assertThat(other.importance).isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)
        assertThat(progress.id).isEqualTo("downloads_transient_wave6")
        assertThat(service.id).isEqualTo("downloads_service_wave6")
    }

    @Test
    fun `lock screen preference defaults to secret and round trips through preferences`() {
        val preferences = DownloadNotificationPreferences(context)

        assertThat(preferences.lockScreenVisibility())
            .isEqualTo(Notification.VISIBILITY_SECRET)

        preferences.setShowOnLockScreen(true)
        assertThat(preferences.lockScreenVisibility())
            .isEqualTo(Notification.VISIBILITY_PUBLIC)

        preferences.setShowOnLockScreen(false)
        assertThat(preferences.lockScreenVisibility())
            .isEqualTo(Notification.VISIBILITY_SECRET)
    }

    @Test
    fun `lock screen visibility sync updates existing channels in both directions`() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val ids = listOf(
            NotificationChannels.DOWNLOADS,
            NotificationChannels.SERVICE,
            NotificationChannels.EVENTS,
        )

        DownloadForegroundService.syncLockScreenVisibility(context, showOnLockScreen = true)
        for (id in ids) {
            val channel = requireNotNull(manager.getNotificationChannel(id)) { "missing channel $id" }
            assertThat(channel.lockscreenVisibility).isEqualTo(Notification.VISIBILITY_PUBLIC)
        }

        // Existing channels must flip back, not stay public because only creation happened.
        DownloadForegroundService.syncLockScreenVisibility(context, showOnLockScreen = false)
        for (id in ids) {
            val channel = requireNotNull(manager.getNotificationChannel(id)) { "missing channel $id" }
            assertThat(channel.lockscreenVisibility).isEqualTo(Notification.VISIBILITY_SECRET)
        }

        // Channel importances survive the visibility update.
        assertThat(manager.getNotificationChannel(NotificationChannels.DOWNLOADS).importance)
            .isEqualTo(NotificationManager.IMPORTANCE_LOW)
        assertThat(manager.getNotificationChannel(NotificationChannels.SERVICE).importance)
            .isEqualTo(NotificationManager.IMPORTANCE_MIN)
        assertThat(manager.getNotificationChannel(NotificationChannels.EVENTS).importance)
            .isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)
    }

    @Test
    fun `android 15 foreground start notification is silent on updates and secret on the lock screen`() {
        val repo = FakeJobRepository()
        val queue = newQueue(repo)
        setActiveCount(queue, 1)

        val controller = createService(queue, repo, preferences = null)
        val service = controller.get()
        try {
            val shadow = Shadow.extract<ShadowService>(service)
            assertThat(shadow.lastForegroundNotificationId).isEqualTo(4201)
            val notification = requireNotNull(shadow.lastForegroundNotification)

            // No repeated alert on updates: ongoing plus alert-once, low priority.
            assertThat(notification.flags and Notification.FLAG_ONGOING_EVENT)
                .isEqualTo(Notification.FLAG_ONGOING_EVENT)
            assertThat(notification.flags and Notification.FLAG_ONLY_ALERT_ONCE)
                .isEqualTo(Notification.FLAG_ONLY_ALERT_ONCE)
            assertThat(notification.priority).isEqualTo(Notification.PRIORITY_LOW)
            assertThat(notification.channelId).isEqualTo(NotificationChannels.DOWNLOADS)
            assertThat(notification.visibility).isEqualTo(Notification.VISIBILITY_SECRET)

            // The starting notice is indeterminate until a transfer reports sizes.
            assertThat(notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
                .isTrue()

            // Default option hides every channel from the lock screen.
            val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            for (id in listOf(
                NotificationChannels.DOWNLOADS,
                NotificationChannels.SERVICE,
                NotificationChannels.EVENTS,
            )) {
                assertThat(requireNotNull(manager.getNotificationChannel(id)).lockscreenVisibility)
                    .isEqualTo(Notification.VISIBILITY_SECRET)
            }
            assertThat(manager.getNotificationChannel(NotificationChannels.DOWNLOADS).importance)
                .isEqualTo(NotificationManager.IMPORTANCE_LOW)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `lock screen option makes the foreground notification and channels public`() {
        val repo = FakeJobRepository()
        val queue = newQueue(repo)
        setActiveCount(queue, 1)
        val preferences = StaticPreferences(TransferPreferencesModel(showOnLockScreen = true))

        val controller = createService(queue, repo, preferences = preferences)
        val service = controller.get()
        try {
            val shadow = Shadow.extract<ShadowService>(service)
            val notification = requireNotNull(shadow.lastForegroundNotification)
            assertThat(notification.visibility).isEqualTo(Notification.VISIBILITY_PUBLIC)

            val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            for (id in listOf(
                NotificationChannels.DOWNLOADS,
                NotificationChannels.SERVICE,
                NotificationChannels.EVENTS,
            )) {
                assertThat(requireNotNull(manager.getNotificationChannel(id)).lockscreenVisibility)
                    .isEqualTo(Notification.VISIBILITY_PUBLIC)
            }
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `running download progress update is silent ongoing secret and carries pause and cancel`() {
        val repo = FakeJobRepository().apply {
            seed(job("job-r", RUNNING, downloaded = 10, total = 100))
        }
        val queue = newQueue(repo)
        setActiveCount(queue, 1)

        val controller = createService(queue, repo, preferences = null)
        val service = controller.get()
        try {
            val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notifications = shadowOf(manager).allNotifications
            val jobNotification = notifications.firstOrNull { n ->
                n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "job-r.mp4"
            }
            assertThat(jobNotification).isNotNull()
            val notification = jobNotification!!

            // In-flight progress must not re-alert on every update (Android 15+ cooldown-safe).
            assertThat(notification.flags and Notification.FLAG_ONGOING_EVENT)
                .isEqualTo(Notification.FLAG_ONGOING_EVENT)
            assertThat(notification.flags and Notification.FLAG_ONLY_ALERT_ONCE)
                .isEqualTo(Notification.FLAG_ONLY_ALERT_ONCE)
            assertThat(notification.priority).isEqualTo(Notification.PRIORITY_LOW)
            assertThat(notification.channelId).isEqualTo(NotificationChannels.DOWNLOADS)
            assertThat(notification.visibility).isEqualTo(Notification.VISIBILITY_SECRET)

            // Progress is determinate for a sized transfer.
            assertThat(notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX)).isEqualTo(100)
            assertThat(notification.extras.getInt(Notification.EXTRA_PROGRESS)).isEqualTo(10)
            assertThat(notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
                .isFalse()

            // Per-job actions stay on by default and offer Pause and Cancel for a running job.
            val actions = requireNotNull(notification.actions)
            assertThat(actions).hasLength(2)
            assertThat(actions.map { it.title.toString() })
                .containsExactly("Pause job-r.mp4", "Cancel job-r.mp4")
                .inOrder()

            // The summary notification keeps Start all / Stop all and the same silent flags.
            val summary = shadowOf(manager).getNotification(4201)
            assertThat(summary).isNotNull()
            assertThat(summary.flags and Notification.FLAG_ONLY_ALERT_ONCE)
                .isEqualTo(Notification.FLAG_ONLY_ALERT_ONCE)
            assertThat(requireNotNull(summary.actions).map { it.title.toString() })
                .containsExactly("Start all", "Stop all")
                .inOrder()
            assertThat(summary.extras.getInt(Notification.EXTRA_PROGRESS)).isEqualTo(10)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `api 35 typed onTimeout overload stops the foreground service immediately`() {
        val repo = FakeJobRepository().apply {
            seed(job("job-r", RUNNING))
        }
        val service = attachedService(newQueue(repo), repo)
        val shadow = Shadow.extract<ShadowService>(service)

        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        assertThat(shadow.isForegroundStopped).isTrue()
        assertThat(shadow.isStoppedBySelf).isTrue()
    }

    @Test
    fun `api 35 typed onTimeout overload also stops promptly for a media processing timeout`() {
        val repo = FakeJobRepository()
        val service = attachedService(newQueue(repo), repo)
        val shadow = Shadow.extract<ShadowService>(service)

        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)

        assertThat(shadow.isForegroundStopped).isTrue()
        assertThat(shadow.isStoppedBySelf).isTrue()
    }

    @Test
    fun `scheduler falls back to an inexact while idle alarm when exact alarms are denied`() {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val scheduler = SchedulerAlarmScheduler(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val item = scheduledJob("s1", runAtEpochMs = 4_000_000_000_000L)

        assertThat(scheduler.schedule(item)).isTrue()

        val shadowAlarms = shadowOf(alarmManager).scheduledAlarms
        assertThat(shadowAlarms).hasSize(1)
        val scheduled = shadowAlarms.single()
        assertThat(scheduled.type).isEqualTo(AlarmManager.RTC_WAKEUP)
        assertThat(scheduled.triggerAtTime).isEqualTo(item.runAtEpochMs)
        // SetAndAllowWhileIdle: allow-while-idle with the heuristic window, not an exact alarm.
        // WINDOW_HEURISTIC is @hide in the SDK (AlarmManager.WINDOW_HEURISTIC == -1).
        assertThat(scheduled.isAllowWhileIdle).isTrue()
        assertThat(scheduled.windowLengthMs).isEqualTo(WINDOW_HEURISTIC)
        assertThat(scheduled.windowLengthMs).isNotEqualTo(WINDOW_EXACT)
    }

    @Test
    fun `scheduler uses an exact while idle alarm when exact alarms are allowed`() {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val scheduler = SchedulerAlarmScheduler(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val item = scheduledJob("s2", runAtEpochMs = 4_000_000_000_000L)

        assertThat(scheduler.schedule(item)).isTrue()

        val shadowAlarms = shadowOf(alarmManager).scheduledAlarms
        assertThat(shadowAlarms).hasSize(1)
        val scheduled = shadowAlarms.single()
        assertThat(scheduled.type).isEqualTo(AlarmManager.RTC_WAKEUP)
        assertThat(scheduled.triggerAtTime).isEqualTo(item.runAtEpochMs)
        // SetExactAndAllowWhileIdle: exact window and still allowed through doze.
        assertThat(scheduled.windowLengthMs).isEqualTo(WINDOW_EXACT)
        assertThat(scheduled.isAllowWhileIdle).isTrue()
    }

    @Test
    fun `scheduler skips disabled or past jobs and cancel removes the pending alarm`() {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val scheduler = SchedulerAlarmScheduler(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val item = scheduledJob("s3", runAtEpochMs = 4_000_000_000_000L)
        val shadow = shadowOf(alarmManager)

        assertThat(scheduler.schedule(item.copy(enabled = false))).isFalse()
        assertThat(scheduler.schedule(item.copy(runAtEpochMs = 0L))).isFalse()
        assertThat(shadow.scheduledAlarms).isEmpty()

        assertThat(scheduler.schedule(item)).isTrue()
        assertThat(shadow.scheduledAlarms).hasSize(1)

        scheduler.cancel(item)
        assertThat(shadow.scheduledAlarms).isEmpty()
    }

    @Test
    fun `rescheduling twice keeps one alarm per scheduled job`() {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val scheduler = SchedulerAlarmScheduler(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val first = scheduledJob("a", runAtEpochMs = 4_000_000_000_000L)
        val second = scheduledJob("b", runAtEpochMs = 4_000_000_500_000L)

        scheduler.reschedule(listOf(first, second))
        scheduler.reschedule(listOf(first, second))

        val shadowAlarms = shadowOf(alarmManager).scheduledAlarms
        assertThat(shadowAlarms).hasSize(2)
        assertThat(shadowAlarms.map { it.triggerAtTime })
            .containsExactly(first.runAtEpochMs, second.runAtEpochMs)
    }

    // ---- Helpers -------------------------------------------------------------------------

    /** `AlarmManager.WINDOW_EXACT` (0) and `WINDOW_HEURISTIC` (-1) are hidden SDK constants. */
    private companion object {
        const val WINDOW_EXACT = 0L
        const val WINDOW_HEURISTIC = -1L
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> serviceConstant(name: String): T {
        val field = DownloadForegroundService::class.java.declaredFields
            .firstOrNull { it.name == name }
            ?: error("No static field named $name on ${DownloadForegroundService::class.java.name}")
        field.isAccessible = true
        return field.get(null) as T
    }

    private fun scheduledJob(id: String, runAtEpochMs: Long) = ScheduledJob(
        id = id,
        url = "https://example.test/$id.bin",
        fileName = "$id.bin",
        runAtEpochMs = runAtEpochMs,
        createdAt = 1L,
    )

    private fun job(
        id: String,
        state: DownloadState,
        downloaded: Long = 0,
        total: Long = 0,
    ) = DownloadJob(
        id = id,
        url = "https://example.test/$id",
        hostLabel = "example.test",
        fileName = "$id.mp4",
        state = state,
        totalBytes = total,
        downloadedBytes = downloaded,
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
        preferences: TransferPreferencesProvider?,
    ): org.robolectric.android.controller.ServiceController<DownloadForegroundService> {
        val controller = Robolectric.buildService(DownloadForegroundService::class.java)
        val service = controller.get()
        injectField(service, "queue", queue)
        injectField(service, "repo", repo)
        injectField(service, "scope", CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()))
        if (preferences != null) injectField(service, "preferences", preferences)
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
     * skips dependency injection (same bypass as `DownloadForegroundServiceRobolectricTest`).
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

    private class StaticPreferences(private val model: TransferPreferencesModel) :
        TransferPreferencesProvider {
        override fun current(): TransferPreferencesModel = model
    }

    private class FakeJobRepository : DownloadJobRepository {
        private val jobs = MutableStateFlow<Map<String, DownloadJob>>(emptyMap())

        fun seed(vararg seeded: DownloadJob) {
            jobs.value = jobs.value + seeded.associateBy { it.id }
        }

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
}
