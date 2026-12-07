package com.hyperdm.storage.background

/**
 * Background-execution policy for transfers, encoded from the official Android guidance
 * referenced in [Refs]. This is data, not platform logic: it selects an execution mode
 * per API level and states the requirements (manifest permissions, scheduling visibility,
 * budget notes). The executor in `:downloads`/`:app` turns a [Spec] into a JobScheduler /
 * foreground-service / WorkManager implementation.
 *
 * Platform behaviors (budgets, exemptions, launches) are device-verified; see
 * [ApiVerificationMatrix] for what must be checked on-device vs in JVM tests.
 */
object BackgroundExecutionPolicy {

    enum class Mode {
        /** API 34+ user-initiated data transfer job (JobScheduler). */
        USER_INITIATED_JOB,
        /** Foreground service type `dataSync`, API 26+ (typed enforcement from API 34). */
        FOREGROUND_SERVICE_DATA_SYNC,
        /** Foreground service type `mediaProcessing`, API 35+ (Android 15). */
        FOREGROUND_SERVICE_MEDIA_PROCESSING,
        /** WorkManager for deferrable, interruptible work. */
        WORK_MANAGER,
    }

    data class Spec(
        val mode: Mode,
        val minApi: Int,
        val manifestPermissions: List<String>,
        /** UIDT jobs can only be scheduled while the app is visible (or an allowed condition). */
        val requiresVisibleAppToSchedule: Boolean = false,
        val immediateStart: Boolean = false,
        val notes: List<String> = emptyList(),
    )

    sealed class Decision {
        data class Schedule(val spec: Spec) : Decision()
        data class Defer(val reason: String, val hint: Spec) : Decision()
    }

    const val API_OREO = 26
    const val API_ANDROID_10 = 29
    const val API_ANDROID_12 = 31
    const val API_ANDROID_14 = 34
    const val API_ANDROID_15 = 35
    const val API_TARGET = 36

    /**
     * Long user-visible transfers (the "Download now" flow).
     *
     * - API 34+, user-triggered: user-initiated data transfer job. Must be scheduled while
     *   the app is visible; starts immediately; requires a notification; runs even when
     *   the app is backgrounded. Only the documented constraint subset is allowed.
     * - API 26–33, user-triggered: `dataSync` foreground service, started from the user
     *   action (on API 31+ background starts are banned; on API 26–28 use
     *   `startForegroundService` and call `startForeground` within 5 seconds).
     * - Not user-triggered (e.g. auto-download from a page): WorkManager; network
     *   transfers that are not explicitly started by the user belong in WorkManager.
     */
    fun forLongTransfer(apiLevel: Int, userTriggered: Boolean, appVisible: Boolean): Decision {
        if (!userTriggered) {
            return Decision.Schedule(
                Spec(
                    mode = Mode.WORK_MANAGER,
                    minApi = API_OREO,
                    manifestPermissions = emptyList(),
                    notes = listOf(
                        "Background-initiated transfers go through WorkManager; keep tasks short and interruptible.",
                        "Expedited work is available for immediate needs (subject to its own restrictions).",
                        "Long-running WorkManager workers surface as a foreground service and inherit FGS restrictions.",
                        "Ref: ${Refs.DATA_TRANSFER_OPTIONS}",
                    ),
                ),
            )
        }
        if (apiLevel >= API_ANDROID_14) {
            val spec = Spec(
                mode = Mode.USER_INITIATED_JOB,
                minApi = API_ANDROID_14,
                manifestPermissions = listOf("android.permission.RUN_USER_INITIATED_JOBS"),
                requiresVisibleAppToSchedule = true,
                immediateStart = true,
                notes = listOf(
                    "Schedule only while the app is visible (or an allowed background-start condition); " +
                        "a task in Recents alone is not enough.",
                    "The system shows the job's notification and may run the job while the app is in the background.",
                    "Only the documented constraint subset is allowed (network type, estimated bytes, charging, " +
                        "storage-not-low, battery-not-low, backoff, persisted, clip data, namespace).",
                    "No Jetpack library wraps UIDT jobs; gate by API level.",
                    "Ref: ${Refs.UIDT}",
                ),
            )
            return if (appVisible) Decision.Schedule(spec)
            else Decision.Defer("User-initiated jobs require the app to be visible; schedule when the app is foregrounded.", spec)
        }
        val syncSpec = Spec(
            mode = Mode.FOREGROUND_SERVICE_DATA_SYNC,
            minApi = API_OREO,
            manifestPermissions = listOf(
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            ),
            immediateStart = true,
            notes = listOf(
                "Start from a permitted user action / while the app is foregrounded.",
                if (apiLevel >= API_ANDROID_12) {
                    "API 31+: starting a foreground service from the background throws " +
                        "ForegroundServiceStartNotAllowedException unless an exemption applies."
                } else {
                    "API 26–28: use startForegroundService() and call startForeground() within 5 seconds " +
                        "(otherwise ANR/service stop)."
                },
                "For apps targeting API 35+ on Android 15+, dataSync services share a 6-hour/24-hour budget; " +
                    "implement Service.onTimeout() and stop promptly.",
                "Refs: ${Refs.FGS_BG_START}, ${Refs.FGS_TYPES}, ${Refs.FGS_TIMEOUT}, ${Refs.OREO_BACKGROUND}",
            ),
        )
        return Decision.Schedule(syncSpec)
    }

    /**
     * Media processing such as remuxing/merging (the future `:downloads` processing step).
     * `mediaProcessing` exists since API 35; below that, processing falls back to `dataSync`
     * (subject to the same 6-hour budget when targeting API 35+).
     */
    fun forMediaProcessing(apiLevel: Int): Spec =
        if (apiLevel >= API_ANDROID_15) {
            Spec(
                mode = Mode.FOREGROUND_SERVICE_MEDIA_PROCESSING,
                minApi = API_ANDROID_15,
                manifestPermissions = listOf(
                    "android.permission.FOREGROUND_SERVICE",
                    "android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING",
                ),
                immediateStart = true,
                notes = listOf(
                    "mediaProcessing services share a 6-hour/24-hour budget with dataSync; implement " +
                        "Service.onTimeout() and call stopSelf() promptly.",
                    "Refs: ${Refs.FGS_TYPES}, ${Refs.FGS_TIMEOUT}",
                ),
            )
        } else {
            Spec(
                mode = Mode.FOREGROUND_SERVICE_DATA_SYNC,
                minApi = API_OREO,
                manifestPermissions = listOf(
                    "android.permission.FOREGROUND_SERVICE",
                    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                ),
                immediateStart = true,
                notes = listOf(
                    "mediaProcessing is not available before API 35; use dataSync and keep processing bounded.",
                    "Ref: ${Refs.FGS_TYPES}",
                ),
            )
        }

    /** Deferrable reconciliation after restart, or bounded retries: WorkManager on every supported API. */
    fun forReconciliation(): Spec = Spec(
        mode = Mode.WORK_MANAGER,
        minApi = API_OREO,
        manifestPermissions = emptyList(),
        notes = listOf(
            "Reconciliation must be idempotent: the system may cancel and retry Jobs.",
            "Ref: ${Refs.DATA_TRANSFER_OPTIONS}",
        ),
    )

    enum class NetworkRequirement { CONNECTED, UNMETERED, NONE }

    data class ConstraintSet(
        val network: NetworkRequirement = NetworkRequirement.NONE,
        val requiresCharging: Boolean = false,
        val requiresStorageNotLow: Boolean = false,
        val estimatedBytes: Long = 0L,
        val backoffExponential: Boolean = true,
        val persisted: Boolean = false,
        val importantWhileForeground: Boolean = false,
    )

    /** Human-readable keys of constraints a mode accepts; used for validation and documentation. */
    fun supportedConstraintFlags(mode: Mode): Set<String> = when (mode) {
        Mode.USER_INITIATED_JOB -> setOf(
            "network", "estimatedBytes", "minimumNetworkChunkBytes", "batteryNotLow",
            "charging", "storageNotLow", "backoffExponential", "persisted", "clipData", "namespace",
        )
        Mode.WORK_MANAGER -> setOf(
            "network", "charging", "storageNotLow", "backoffExponential", "importantWhileForeground",
        )
        else -> emptySet() // foreground services take no JobInfo-style constraints
    }

    /** Returns a message for each constraint [constraints] sets that [mode] does not allow. */
    fun validateConstraints(mode: Mode, constraints: ConstraintSet): List<String> {
        val allowed = supportedConstraintFlags(mode)
        if ("network" !in allowed && constraints.network != NetworkRequirement.NONE) {
            return listOf("network constraints are not supported for $mode")
        }
        if ("charging" !in allowed && constraints.requiresCharging) return listOf("charging is not supported for $mode")
        if ("storageNotLow" !in allowed && constraints.requiresStorageNotLow) return listOf("storageNotLow is not supported for $mode")
        if ("backoffExponential" !in allowed && !constraints.backoffExponential) return listOf("backoff policy is not supported for $mode")
        if ("persisted" !in allowed && constraints.persisted) return listOf("persisted is not supported for $mode")
        if ("importantWhileForeground" !in allowed && constraints.importantWhileForeground) {
            return listOf("importantWhileForeground is not supported for $mode")
        }
        return emptyList()
    }

    object Refs {
        const val MEDIASTORE_SHARED = "https://developer.android.com/training/data-storage/shared/media"
        const val SAF = "https://developer.android.com/training/data-storage/shared/documents-files"
        const val UIDT = "https://developer.android.com/develop/background-work/background-tasks/uidt"
        const val DATA_TRANSFER_OPTIONS = "https://developer.android.com/develop/background-work/background-tasks/data-transfer-options"
        const val FGS_TYPES = "https://developer.android.com/develop/background-work/services/fgs/service-types"
        const val FGS_TIMEOUT = "https://developer.android.com/develop/background-work/services/fgs/timeout"
        const val FGS_BG_START = "https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start"
        const val OREO_BACKGROUND = "https://developer.android.com/about/versions/oreo/background"
        const val MEDIASTORE_DOWNLOADS_API = "https://developer.android.com/reference/android/provider/MediaStore.Downloads"
    }
}
