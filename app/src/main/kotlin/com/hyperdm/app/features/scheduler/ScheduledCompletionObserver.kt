package com.hyperdm.app.features.scheduler

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Waits for the exact enqueued job. Failure never removes the transfer's list record. */
class ScheduledCompletionObserver(
    private val jobs: Flow<List<DownloadJob>>,
    private val automation: CompletionAutomation,
) {
    suspend fun observe(id:String,options:CompletionAutomationOptions):CompletionResult{
        val result=withTimeoutOrNull(OBSERVATION_TIMEOUT_MS){
            jobs.first{list->list.any{it.id==id&&it.state in terminal}}
        }?.firstOrNull{it.id==id}?:return CompletionResult.RetainedForRetry
        if(result.state!=DownloadState.COMPLETED)return CompletionResult.RetainedForRetry
        return automation.apply(result,options)
    }
    private companion object{
        const val OBSERVATION_TIMEOUT_MS=24*60*60*1000L
        val terminal=setOf(
            DownloadState.COMPLETED,DownloadState.FAILED,DownloadState.CANCELLED,
            DownloadState.ACTION_REQUIRED,
        )
    }
}
