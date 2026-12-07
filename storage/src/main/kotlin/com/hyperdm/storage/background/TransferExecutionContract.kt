package com.hyperdm.storage.background

/**
 * Execution contract between the transfer layer (`:downloads`) and the background
 * executors (JobScheduler service, foreground service, WorkManager worker) that
 * `:app` wires in.
 *
 * The policy in [BackgroundExecutionPolicy] selects a [BackgroundExecutionPolicy.Spec];
 * an executor bound to that spec drives one job, keeps its lifecycle state separate from
 * the persisted download job, and reports through [TransferRunnerHost] so the queue can
 * persist progress and recover from stops.
 */
interface TransferScheduler {
    /** Schedules [jobId] under [spec] with [constraints] (constraints apply to job-based modes). */
    fun schedule(jobId: String, spec: BackgroundExecutionPolicy.Spec, constraints: BackgroundExecutionPolicy.ConstraintSet)

    /** Cancels a scheduled or running job; the executor stops the runner and cleans up. */
    fun cancel(jobId: String)
}

/**
 * Host callbacks an executed transfer receives. Implementations are provided by the
 * transfer layer; executors must call them on the relevant lifecycle events.
 */
interface TransferRunnerHost {
    suspend fun onProgress(downloadedBytes: Long, totalBytes: Long)

    /** API 35+: the system is about to stop this service (Service.onTimeout). Stop promptly and recover. */
    fun onSystemTimeout()

    /** The system stopped the job (user, budget, or scheduling); stop the runner and recover from checkpoint. */
    fun stopAndRecover()
}

/** Runs one transfer under a background-execution mode. Implemented per mode in `:app`. */
interface TransferExecutor {
    val supportedModes: Set<BackgroundExecutionPolicy.Mode>

    /**
     * Executes [work] under this executor's process context. The executor guarantees:
     *  - the process stays eligible for the mode's lifetime (notification for UIDT/FGS),
     *  - [host] callbacks fire on progress/system stop,
     *  - when [host.stopAndRecover] is called, [work] is cancelled and the caller's
     *    checkpoint is persisted (recovery is the transfer layer's job).
     */
    suspend fun execute(work: suspend () -> Unit, host: TransferRunnerHost)
}
