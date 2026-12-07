package com.hyperdm.storage.background

import com.google.common.truth.Truth.assertThat
import com.hyperdm.storage.background.BackgroundExecutionPolicy.ConstraintSet
import com.hyperdm.storage.background.BackgroundExecutionPolicy.Decision
import com.hyperdm.storage.background.BackgroundExecutionPolicy.Mode
import com.hyperdm.storage.background.BackgroundExecutionPolicy.NetworkRequirement
import org.junit.Test

class BackgroundExecutionPolicyTest {

    @Test
    fun `api 34 or higher user-triggered visible transfers use user-initiated jobs`() {
        for (api in listOf(34, 35, 36)) {
            val decision = BackgroundExecutionPolicy.forLongTransfer(api, userTriggered = true, appVisible = true)
            val spec = decision as Decision.Schedule
            assertThat(spec.spec.mode).isEqualTo(Mode.USER_INITIATED_JOB)
            assertThat(spec.spec.manifestPermissions).contains("android.permission.RUN_USER_INITIATED_JOBS")
            assertThat(spec.spec.requiresVisibleAppToSchedule).isTrue()
            assertThat(spec.spec.immediateStart).isTrue()
        }
    }

    @Test
    fun `api 34 user-triggered but not visible defers until foreground`() {
        val decision = BackgroundExecutionPolicy.forLongTransfer(34, userTriggered = true, appVisible = false)
        val defer = decision as Decision.Defer
        assertThat(defer.hint.mode).isEqualTo(Mode.USER_INITIATED_JOB)
        assertThat(defer.reason).contains("visible")
    }

    @Test
    fun `api 26 through 33 user-triggered transfers use a dataSync foreground service`() {
        for (api in listOf(26, 28, 29, 31, 33)) {
            val decision = BackgroundExecutionPolicy.forLongTransfer(api, userTriggered = true, appVisible = true)
            val spec = (decision as Decision.Schedule).spec
            assertThat(spec.mode).isEqualTo(Mode.FOREGROUND_SERVICE_DATA_SYNC)
            assertThat(spec.manifestPermissions).contains("android.permission.FOREGROUND_SERVICE")
            assertThat(spec.manifestPermissions).contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
        }
    }

    @Test
    fun `api 26 to 28 notes call out the five second startForeground rule`() {
        val decision = BackgroundExecutionPolicy.forLongTransfer(26, userTriggered = true, appVisible = true)
        val notes = (decision as Decision.Schedule).spec.notes.joinToString(" ")
        assertThat(notes).contains("startForeground()")
        assertThat(notes).contains("5 seconds")
    }

    @Test
    fun `api 31 and higher notes call out the background-start ban`() {
        val decision = BackgroundExecutionPolicy.forLongTransfer(31, userTriggered = true, appVisible = true)
        val notes = (decision as Decision.Schedule).spec.notes.joinToString(" ")
        assertThat(notes).contains("ForegroundServiceStartNotAllowedException")
    }

    @Test
    fun `non-user-triggered transfers use WorkManager on every supported api`() {
        for (api in listOf(26, 29, 34, 36)) {
            val decision = BackgroundExecutionPolicy.forLongTransfer(api, userTriggered = false, appVisible = true)
            assertThat((decision as Decision.Schedule).spec.mode).isEqualTo(Mode.WORK_MANAGER)
        }
    }

    @Test
    fun `media processing uses the mediaProcessing type only on api 35 or higher`() {
        assertThat(BackgroundExecutionPolicy.forMediaProcessing(35).mode).isEqualTo(Mode.FOREGROUND_SERVICE_MEDIA_PROCESSING)
        assertThat(BackgroundExecutionPolicy.forMediaProcessing(36).mode).isEqualTo(Mode.FOREGROUND_SERVICE_MEDIA_PROCESSING)
        assertThat(BackgroundExecutionPolicy.forMediaProcessing(34).mode).isEqualTo(Mode.FOREGROUND_SERVICE_DATA_SYNC)
        assertThat(BackgroundExecutionPolicy.forMediaProcessing(26).mode).isEqualTo(Mode.FOREGROUND_SERVICE_DATA_SYNC)
    }

    @Test
    fun `reconciliation always uses WorkManager`() {
        assertThat(BackgroundExecutionPolicy.forReconciliation().mode).isEqualTo(Mode.WORK_MANAGER)
        assertThat(BackgroundExecutionPolicy.forReconciliation().minApi).isEqualTo(26)
    }

    @Test
    fun `user-initiated jobs accept only documented constraints`() {
        val ok = ConstraintSet(
            network = NetworkRequirement.UNMETERED,
            requiresCharging = true,
            requiresStorageNotLow = true,
            estimatedBytes = 100_000_000L,
        )
        assertThat(BackgroundExecutionPolicy.validateConstraints(Mode.USER_INITIATED_JOB, ok)).isEmpty()

        val forbidden = ConstraintSet(importantWhileForeground = true)
        assertThat(BackgroundExecutionPolicy.validateConstraints(Mode.USER_INITIATED_JOB, forbidden)).isNotEmpty()
    }

    @Test
    fun `WorkManager accepts importantWhileForeground`() {
        val set = ConstraintSet(importantWhileForeground = true, network = NetworkRequirement.CONNECTED)
        assertThat(BackgroundExecutionPolicy.validateConstraints(Mode.WORK_MANAGER, set)).isEmpty()
    }

    @Test
    fun `foreground service modes accept no job constraints`() {
        val set = ConstraintSet(network = NetworkRequirement.CONNECTED)
        assertThat(BackgroundExecutionPolicy.validateConstraints(Mode.FOREGROUND_SERVICE_DATA_SYNC, set)).isNotEmpty()
        assertThat(BackgroundExecutionPolicy.validateConstraints(Mode.FOREGROUND_SERVICE_MEDIA_PROCESSING, set)).isNotEmpty()
    }
}
