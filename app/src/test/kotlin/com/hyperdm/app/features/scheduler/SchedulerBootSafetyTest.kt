package com.hyperdm.app.features.scheduler

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Boot-time recovery must not start the `dataSync` foreground service.
 *
 * `SchedulerRunService` is declared with `foregroundServiceType="dataSync"`. On API 34+ a
 * `BOOT_COMPLETED` broadcast may not start such a service; doing so raises
 * `ForegroundServiceStartNotAllowedException` and kills the process. `SchedulerRecoveryReceiver`
 * therefore only re-registers `AlarmManager` alarms, and a later alarm broadcast (an allowed
 * exemption) is what may start the service. These tests prove the receiver requests no service
 * start for any action it handles.
 *
 * Tested at SDK 35, not 36: Robolectric 4.14.1 ships no SDK 36 runtime, so a 36 pin would fail
 * at class initialisation for reasons unrelated to this bug. The platform restriction this
 * guards against begins at API 34, so 35 is a valid proxy for the manifest's `targetSdk = 36`.
 *
 * What these tests prove: for each supported action the receiver runs (`goAsync` was taken, so
 * the dispatch was not vacuous) and no service start is recorded.
 *
 * What they cannot prove: Robolectric does not enforce protected-broadcast sender restrictions,
 * so the system-only nature of `BOOT_COMPLETED` is simulated rather than real; and because the
 * test application has no Hilt graph, `restoreAlarms()` is never reached — the receiver's own
 * `try/catch` swallows the missing-graph failure. Alarm re-registration and the eventual
 * `SchedulerAlarmReceiver` service start are covered elsewhere, not here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SchedulerBootSafetyTest {

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val registered = mutableListOf<BroadcastReceiver>()

    @After
    fun unregisterReceivers() {
        registered.forEach { receiver -> runCatching { application.unregisterReceiver(receiver) } }
        registered.clear()
    }

    @Test
    fun `boot completed does not start a foreground service`() {
        assertNoServiceStartOn(Intent.ACTION_BOOT_COMPLETED)
    }

    @Test
    fun `package replaced does not start a foreground service`() {
        assertNoServiceStartOn(Intent.ACTION_MY_PACKAGE_REPLACED)
    }

    @Test
    fun `time set does not start a foreground service`() {
        assertNoServiceStartOn("android.intent.action.TIME_SET")
    }

    @Test
    fun `timezone changed does not start a foreground service`() {
        assertNoServiceStartOn("android.intent.action.TIMEZONE_CHANGED")
    }

    /**
     * Guards the source layout so the removed boot receiver cannot come back by name, and so the
     * assertions above cannot pass by scanning nothing.
     */
    @Test
    fun `scheduler receivers contain no boot-time foreground service start`() {
        val dir = schedulerSourceDir()
        val receiverSources = dir.listFiles { file -> file.isFile && file.name.endsWith("Receiver.kt") }
            .orEmpty()
        assertThat(receiverSources).isNotEmpty()

        val bootReceivers = dir.listFiles { file -> file.isFile && file.name.endsWith("BootReceiver.kt") }
            .orEmpty()
        assertThat(bootReceivers.map { it.name }).isEmpty()
        // A future failure here means a boot receiver was re-introduced. `BOOT_COMPLETED` may not
        // start a `dataSync` foreground service on API 34+, so recovery belongs in
        // SchedulerRecoveryReceiver, which re-registers alarms only.

        val recovery = receiverSources.firstOrNull { it.name == "SchedulerRecoveryReceiver.kt" }
        assertThat(recovery).isNotNull()
        val source = requireNotNull(recovery).readText()

        // Non-vacuity: the file we are asserting about is really the recovery receiver.
        assertThat(source).contains("class SchedulerRecoveryReceiver")
        assertThat(source).contains("restoreAlarms")

        // SchedulerAlarmReceiver legitimately starts the service from an alarm broadcast, which is
        // an allowed exemption, so only the recovery receiver is held to this rule.
        assertThat(source).doesNotContain("startForegroundService")
        assertThat(source).doesNotContain("startForeground")
    }

    private fun assertNoServiceStartOn(action: String) {
        val receiver = SchedulerRecoveryReceiver()
        application.registerReceiver(
            receiver,
            IntentFilter(action),
            null,
            null,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registered += receiver

        application.sendBroadcast(Intent(action))
        shadowOf(Looper.getMainLooper()).idle()

        // Proves onReceive actually ran and took the asynchronous path; without this the
        // "no service started" assertion below would pass simply because nothing happened.
        assertThat(shadowOf(receiver).wentAsync()).isTrue()

        assertThat(shadowOf(application).nextStartedService).isNull()
    }

    /**
     * Resolves the scheduler source directory from the test working directory (the module dir
     * under Gradle, but the repository root under some IDE runners), failing loudly rather than
     * silently skipping when it cannot be found.
     */
    private fun schedulerSourceDir(): File {
        val relative = "src/main/kotlin/com/hyperdm/app/features/scheduler"
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            listOf(File(dir, relative), File(dir, "app/$relative")).forEach { candidate ->
                if (candidate.isDirectory) return candidate
            }
            dir = dir.parentFile
        }
        throw AssertionError(
            "Cannot locate scheduler sources ($relative) from ${System.getProperty("user.dir")}",
        )
    }
}
