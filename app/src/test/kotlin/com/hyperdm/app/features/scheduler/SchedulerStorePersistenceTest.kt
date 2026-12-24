package com.hyperdm.app.features.scheduler

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SchedulerStorePersistenceTest {
    @Test fun persistsActionsRetryAndCompletionAndRestoresWithoutResurrection()=runTest{
        val store=SchedulerStore(ApplicationProvider.getApplicationContext());store.clear()
        val at=System.currentTimeMillis()+60_000
        assertThat(store.addWithCompletion("https://example.com/a","a",at,ScheduledAction.OPEN_URL,false,CompletionAutomationOptions("renamed.mp4",null,true))).isTrue()
        val saved=store.snapshot().single()
        assertThat(saved.action).isEqualTo(ScheduledAction.OPEN_URL)
        assertThat(saved.retryOnFailure).isFalse()
        assertThat(saved.completion.removeLink).isTrue()
        store.restoreAlarms();assertThat(store.snapshot().map{it.id}).containsExactly(saved.id)
        store.remove(saved.id);store.restoreAlarms();assertThat(store.snapshot()).isEmpty()
    }
}
