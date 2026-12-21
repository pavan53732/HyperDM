# 1DM depth parity — maintenance notes

Depth and hardening stream (areas A–E) for the download editor, download rows, foreground
notification, settings search, manage hub, accessibility and component contracts. All UI
strings and code here are original to HyperDM; no asset, layout, font or drawable is copied
from the reference APK.

## Area A — Download editor (`AddLinkSheet`)

- `app/src/main/kotlin/com/hyperdm/app/downloads/AddLinkSheet.kt` replaces the old sheet in
  `DownloadsScreen.kt`.
- Fields: editable link with copy/share actions (48 dp), referrer page link, save-as name with
  detected extension, detected size from a real HEAD probe (`DownloadsViewModel.probeLink`),
  destination path with inline free space, wrapping option chips, parts slider 1–32,
  download/upload speed-limit sliders, and a 48 dp bottom action bar ADD / CANCEL / CONNECT.
- CONNECT runs the HEAD probe first and adds the job only when the server answers. ADD adds
  immediately. CANCEL dismisses.
- Option chips write the real `TransferPreferencesModel` through
  `TransferPreferencesEditor.save(...)`; the queue reloads preferences at once:
  - `wifiOnly` — read by `DownloadQueue.startLocked`;
  - `segments` (parts 1–32) — read by `DownloadQueue.runTransfer`;
  - `retryOnFailure` — read by `DownloadQueue.execute` before retrying transient failures;
  - `hiddenFile` — applied when the job name is created (leading dot);
  - `useProxy`, `advancedMethod`, `downloadLimitKbps`, `uploadLimitKbps` — persisted in
    DataStore and exposed to the queue. The transfer engine does not throttle bytes and uses
    the platform proxy configuration, so the limit/proxy values are stored preferences, not
    per-connection shaping.
- Privacy: the raw link is used only in memory for the job and for explicit copy/share. It is
  never logged or put in diagnostics. The properties dialog shows the host label only.

## Area B — Download rows and foreground notification

- Row overflow (`DownloadsScreen.kt`, `JobRow`): Move up, Move down, Resume, Refresh link,
  Change settings, Redownload, Copy link, Remove, Properties. Order is persisted in
  `download_order` SharedPreferences through `DownloadsViewModel.moveJob`; Remove asks for
  confirmation; Change settings opens the editor prefilled and re-queues on save.
- `DownloadForegroundService`: summary notification (id 4201) with aggregate progress and one
  `InboxStyle` line per active job; one per-job notification per active job with progress
  and per-job Pause/Cancel intents (`ACTION_PAUSE_JOB`, `ACTION_CANCEL_JOB`, `EXTRA_JOB_ID`).
  Channel stays `hyperdm_downloads` at `IMPORTANCE_LOW`; foreground type stays `dataSync`.
- Deep link contract for the notification tap: the content intent targets `MainActivity` with
  action `com.hyperdm.app.downloads.OPEN_DOWNLOADS` and string extra
  `hyperdm.open.destination = "downloads"`. `MainActivity.kt` is owned by the navigation
  stream; it must read `intent.action == DownloadForegroundService.ACTION_OPEN_DOWNLOADS`
  (in `onCreate` and `onNewIntent`) and select the `downloads` route. This stream does not
  edit `MainActivity.kt`.

## Area C — Settings search and Manage hub

- `SettingsHubScreen.kt`: toolbar search action (48 dp) opens a `ModalBottomSheet` that
  filters every `settingsItems(...)` row by label and subtitle; tapping a row closes the
  sheet and runs its navigation action.
- `ManageScreens.kt`: `ManageScreen(viewModel)` is now a titled hub (purple 56 dp toolbar,
  card row per section with icon, label, subtitle and count). Each section opens a sub-page
  with a back arrow in the toolbar.
- `ManageViewModel`: bookmark and history queries are split (`bookmarkQuery`,
  `historyQuery`, `onBookmarkQueryChange`, `onHistoryQueryChange`); batch search is local.
- Disabled stub buttons ("Open in browser", "Download file" with `UnavailableAction`) were
  removed; the imported-link card now tells the user to continue in the Browser tab.
- History Clear and per-row Remove (bookmarks and history) ask for confirmation.

## Area D — Accessibility

- 48 dp touch targets on toolbar actions, row overflow, sheet actions, chips and buttons.
- Selected/role semantics on tabs, list rows, chips, checkboxes and switches.
- Progress `stateDescription` on download rows, batch progress and approval countdown.
- `HorizontalDivider` everywhere; deprecated filled icons replaced with AutoMirrored
  (`OpenInNew`, `InsertDriveFile`, `CallSplit`, `ArrowBack`).

## Area E — Contract for Hermes

`features/` was created by the navigation stream during this pass, but no
`DownloadCategoryFilter` interface existed when checked, so no implementation was added.
No file outside this stream's ownership was created. If Hermes defines
`com.hyperdm.features.DownloadCategoryFilter`, implement it in `:downloads` with this
compatible shape:

```kotlin
package com.hyperdm.downloads

import kotlinx.coroutines.flow.Flow

/**
 * Category filter over download jobs, compatible with the features module contract.
 * Implementation lives in :downloads and reads DownloadState plus the file extension.
 */
interface DownloadCategoryFilter {
    val categories: List<DownloadCategory>
    fun filter(jobs: List<DownloadJob>, category: DownloadCategory, query: String = ""): List<DownloadJob>
    fun counts(jobs: List<DownloadJob>): Map<DownloadCategory, Int>
}

enum class DownloadCategory(val labelRes: Int) {
    ALL(0), RUNNING(0), FINISHED(0), ERROR(0),
    VIDEO(0), AUDIO(0), IMAGE(0), DOCUMENT(0), ARCHIVE(0), APK(0), OTHER(0),
}

class DefaultDownloadCategoryFilter : DownloadCategoryFilter {
    override val categories = DownloadCategory.entries
    override fun filter(
        jobs: List<DownloadJob>,
        category: DownloadCategory,
        query: String,
    ): List<DownloadJob> = jobs
    override fun counts(jobs: List<DownloadJob>): Map<DownloadCategory, Int> =
        DownloadCategory.entries.associateWith { 0 }
}
```

Scheduling: this stream did not add scheduling, so there is no `schedulerJobs()` stream.
Hermes now owns `app/src/main/kotlin/com/hyperdm/app/features/scheduler/SchedulerStore.kt`.
If scheduling is moved to `:downloads` later, expose it from there as:

```kotlin
fun schedulerJobs(): kotlinx.coroutines.flow.Flow<List<DownloadJob>>
```

## Integration closure (Hermes lane)

- `DownloadCategoryFilter` contract: defined in Hermes lane as
  `app/src/main/kotlin/com/hyperdm/app/features/drawer/DownloadCategoryFilter.kt`
  (`interface DownloadCategoryFilter` + `DefaultDownloadCategoryFilter`), using Hermes's
  existing `DownloadCategory` enum (EVERYTHING, TORRENTS, ...). `CategoryDownloadsScreen`
  filters through it. No duplicate enum was created in `:downloads`.
- Notification deep link: `MainActivity` now consumes
  `DownloadForegroundService.ACTION_OPEN_DOWNLOADS` with
  `EXTRA_OPEN_DESTINATION == DESTINATION_DOWNLOADS` in `onCreate`/`onNewIntent` and routes to
  the Downloads destination via `PendingDestination`.
- `schedulerJobs()` was not added to `:downloads`; scheduling stays in
  `features/scheduler/SchedulerStore.kt` as documented above.

STATUS: complete; integrated and device-verified by the Hermes lane.
