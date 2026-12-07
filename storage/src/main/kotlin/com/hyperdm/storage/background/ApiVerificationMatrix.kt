package com.hyperdm.storage.background

/**
 * Verify-by-inspection matrix for Assignment 15.
 *
 * Lists every behavior this assignment touches, the API range it applies to, whether
 * verification requires a device/instrumentation run, and where the corresponding JVM
 * test lives when it does not. Use [entries] to render or test the matrix; the coverage
 * check [missingCoverage] guarantees every supported API level (26–36) is accounted for.
 */
object ApiVerificationMatrix {

    data class Entry(
        val area: String,
        val apiLevels: IntRange,
        val requiresDevice: Boolean,
        val verification: String,
        val ref: String? = null,
    )

    val entries: List<Entry> = listOf(
        Entry(
            area = "MediaStore pending publication (IS_PENDING 1 -> write -> 0)",
            apiLevels = 29..36,
            requiresDevice = true,
            verification = "Instrumentation: publish a real file, assert invisible while pending, visible after commit, byte-identical.",
            ref = BackgroundExecutionPolicy.Refs.MEDIASTORE_SHARED,
        ),
        Entry(
            area = "MediaStore interrupted publication recovery (process death while pending)",
            apiLevels = 29..36,
            requiresDevice = true,
            verification = "Instrumentation: kill the process mid-copy, recover(), assert the pending row is deleted and no partial file is visible.",
            ref = BackgroundExecutionPolicy.Refs.MEDIASTORE_SHARED,
        ),
        Entry(
            area = "MediaStore RELATIVE_PATH and collection choice (Downloads vs Movies)",
            apiLevels = 29..36,
            requiresDevice = true,
            verification = "Instrumentation on API 29+ device: items land under Download/HyperDM (or Movies/HyperDM).",
            ref = BackgroundExecutionPolicy.Refs.MEDIASTORE_DOWNLOADS_API,
        ),
        Entry(
            area = "SAF folder selection and persistable URI permission",
            apiLevels = 26..36,
            requiresDevice = true,
            verification = "UI/instrumentation: ACTION_OPEN_DOCUMENT_TREE, takePersistableUriPermission, restart app, hasPermission() still true.",
            ref = BackgroundExecutionPolicy.Refs.SAF,
        ),
        Entry(
            area = "SAF permission revocation handling",
            apiLevels = 26..36,
            requiresDevice = true,
            verification = "Settings revoke the tree grant; publish() must fail with a recoverable error and the UI must prompt for a new destination.",
            ref = BackgroundExecutionPolicy.Refs.SAF,
        ),
        Entry(
            area = "SAF partial document cleanup after failed copy",
            apiLevels = 26..36,
            requiresDevice = true,
            verification = "Instrumentation with a provider that exposes a partial document during copy; assert cleanup runs when the provider permits it.",
            ref = BackgroundExecutionPolicy.Refs.SAF,
        ),
        Entry(
            area = "Foreground service start from a permitted user action",
            apiLevels = 26..36,
            requiresDevice = true,
            verification = "On-device: start from foreground per; assert background start (API 31+) throws ForegroundServiceStartNotAllowedException.",
            ref = BackgroundExecutionPolicy.Refs.FGS_BG_START,
        ),
        Entry(
            area = "startForegroundService 5-second rule",
            apiLevels = 26..28,
            requiresDevice = true,
            verification = "On-device API 26–28: delayed startForeground() must ANR/stop the service; prompt start must succeed.",
            ref = BackgroundExecutionPolicy.Refs.OREO_BACKGROUND,
        ),
        Entry(
            area = "User-initiated data transfer job scheduling while visible",
            apiLevels = 34..36,
            requiresDevice = true,
            verification = "On-device: schedule from foreground succeeds and starts immediately; scheduling from background returns an error/defers.",
            ref = BackgroundExecutionPolicy.Refs.UIDT,
        ),
        Entry(
            area = "UIDT notification and background execution",
            apiLevels = 34..36,
            requiresDevice = true,
            verification = "On-device: job keeps running when the app is backgrounded, with a system-visible notification.",
            ref = BackgroundExecutionPolicy.Refs.UIDT,
        ),
        Entry(
            area = "dataSync/mediaProcessing 6-hour budget and Service.onTimeout",
            apiLevels = 35..36,
            requiresDevice = true,
            verification = "On-device (target 35+): force the budget (device_config), assert onTimeout fires and stopSelf() within seconds avoids the fatal exception.",
            ref = BackgroundExecutionPolicy.Refs.FGS_TIMEOUT,
        ),
        Entry(
            area = "Notification channel and POST_NOTIFICATIONS (API 33+)",
            apiLevels = 33..36,
            requiresDevice = true,
            verification = "On-device: FGS/UIDT notification is visible when granted; behavior when denied is documented.",
            ref = null,
        ),
        Entry(
            area = "Filename sanitization",
            apiLevels = 26..36,
            requiresDevice = false,
            verification = "JVM: FilenameSanitizerTest (control chars, forbidden chars, length cap, uniqueness).",
        ),
        Entry(
            area = "MIME inference",
            apiLevels = 26..36,
            requiresDevice = false,
            verification = "JVM: MimeTypesTest (table, fallback, platform lookup hook).",
        ),
        Entry(
            area = "Destination selection rules (MediaStore vs SAF vs app-private)",
            apiLevels = 26..36,
            requiresDevice = false,
            verification = "JVM: DestinationSelectorTest.",
        ),
        Entry(
            area = "Publication interruption-state machine",
            apiLevels = 26..36,
            requiresDevice = false,
            verification = "JVM: PublicationStateMachineTest.",
        ),
        Entry(
            area = "Byte-identical stream copy",
            apiLevels = 26..36,
            requiresDevice = false,
            verification = "JVM: ByteStreamCopyTest.",
        ),
        Entry(
            area = "Background policy mode selection",
            apiLevels = 26..36,
            requiresDevice = false,
            verification = "JVM: BackgroundExecutionPolicyTest.",
        ),
    )

    /** API levels with no matrix entry (26..36); returns the missing ranges. */
    fun missingCoverage(minApi: Int = 26, maxApi: Int = 36): List<IntRange> {
        val covered = entries.flatMap { it.apiLevels.toList() }.toSet()
        val missing = (minApi..maxApi).filter { it !in covered }
        if (missing.isEmpty()) return emptyList()
        val ranges = mutableListOf<IntRange>()
        var start = missing.first()
        var prev = start
        for (api in missing.drop(1)) {
            if (api == prev + 1) {
                prev = api
            } else {
                ranges += start..prev
                start = api
                prev = api
            }
        }
        ranges += start..prev
        return ranges
    }

    @Suppress("unused")
    private fun deviceEntries(): List<Entry> = entries.filter { it.requiresDevice }
}
