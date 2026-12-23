# HyperDM deep audit - 2026-12-16

Read-only audit of the browser, media, download, storage, and UI layers against
[PROJECT_PLAN.md](PROJECT_PLAN.md) and [ARCHITECTURE.md](ARCHITECTURE.md).

> **Status note (2026-12-18):** this is a point-in-time snapshot from 2026-12-16. Findings may have been fixed since; later verified results are tracked in [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md). The seven-module graph the audit covers still matches `settings.gradle.kts`. 16 KB runtime coverage remains NOT VERIFIED, and the new instrumentation gates are PENDING.
>
> **Remediation status (2026-12-22), partial:** B6 is partly addressed - `ProtectionLevelHook` is
> now constructed and consulted by the navigation guard, and Standard/Relaxed is editable on the
> Site protection screen, but the per-site network/cosmetic/overlay/JS/cookie/notification fields
> are still state only. B7 is addressed at the policy level: saved popup exceptions are consulted
> before an unsolicited popup is blocked and can be created from the protection panel. B9 (private
> download consent), B13 (ad-notice Proceed navigates) and B17 (Back in page history) are
> addressed. M1's enrichment scheduling is wired, but M2 (an HLS/DASH transfer path) remains
> open. Treat the individual rows below as the 2026-12-16 evidence.

- **Method:** three parallel read-only layer reviews (browser/engine, media pipeline,
  downloads/storage) plus a lead pass over every `:app` screen. No code was edited for this
  report and no Gradle or device run was part of it.
- **Evidence:** every entry cites `file:line`. Entries marked **verified** were re-read by the
  lead; entries marked **reported** come from a layer review and were not independently
  re-checked.
- **Baseline at audit time:** the tree built (debug + unsigned release), 935 unit tests passed, and the
  project verification gate passed on the API 37 emulator (see [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md)). Later counts are not re-asserted here.

## Verdict

The plumbing in each layer is real and tested in isolation, but several headline
capabilities are **not connected end to end**. The same pattern recurs: a well-tested model
exists beside the production path, and the production path never uses it.

1. **The browser guard is partly inert.** Ad-rule matchers are stubs, and the filter engine
   built in `:media` is never wired into the live session.
2. **Site controls do nothing.** Per-site toggles, saved popup exceptions and the protection
   level hook are not consulted by the engine, and no UI can create a record.
3. **Bookmarks and history are effectively read-only.** History is never recorded, and there
   is no way to save a bookmark.
4. **HLS/DASH can be detected but not downloaded.** Manifest enrichment is never scheduled,
   rendition chips carry the manifest URL, and `:downloads` has no manifest consumer.
5. **Pooled renderers leak state between tabs.** Navigation history and protection state
   travel with the pooled `GeckoSession`.
6. **Transfer recovery can corrupt or mislabel files.** A partial SAF document can be marked
   COMPLETED, and a resumed segmented transfer can append a segment twice.
7. **Private-tab download consent is bypassed.**

What is solid: tab limits/scheduling and private engine isolation, tab metadata persistence
(private excluded), URL redaction, the queue's pause/resume/retry state machine, Room
migrations, Wi-Fi-only and live concurrency (added this cycle), and the now-complete string
resource migration.

---

## 1. Browser and protection

| ID | Sev | Status | Finding | Evidence |
|---|---|---|---|---|
| B1 | High | verified | **Ad filtering never runs.** The live policy uses `AdRuleMatcher { false }` and `NavigationAdRuleMatcher { false }`; `FilterEngineAdapter` is referenced only by tests, and no production filter list is bundled. An ad popup can only be stopped by generic heuristics. | `browser/.../geckoview/LiveNavigationPolicyHooks.kt:95-96`; `browser/.../GeckoBrowserSession.kt:88-92`; `media/.../filter/FilterEngineAdapter.kt` |
| B2 | High | verified | **Two parallel browser stacks.** `TabManager` creates a registry `TabSession` and discards it; the production session is a raw `GeckoSession`. Everything built on `TabSession` (history recording, bookmark URL source, private-download consent, document identity) is inert. | `browser/.../tabs/TabManager.kt:133`; `browser/.../session/TabSession.kt:110`; `GeckoEngineSession` has no production reference |
| B3 | High | verified | **History is never recorded.** `recordCommittedVisit` is called only from `TabSession`, whose `attachEngine` has no production caller. Manage → History stays empty. | `browser/.../session/TabSession.kt:110`; `app/.../manage/ManageViewModel.kt:244-245` |
| B4 | High | verified | **Pooled renderers leak history and protection state.** Idle sessions are reused; on release only `about:blank` is loaded, back/forward history is not cleared, and the protection controller is keyed by the pooled renderer id and never closed. A new tab can press Back into the previous tab's pages. | `browser/.../tabs/GeckoTabEngine.kt:153-178`; `browser/.../GeckoBrowserSession.kt:82` |
| B5 | High | verified | **Trusted activation is never recorded.** `recordActivation` has no caller, so a normal cross-site link tap is classified as a script navigation and can get an approval chip; sign-in popups are not recognized as sign-in. | `browser/.../geckoview/LiveNavigationPolicyHooks.kt:164,525-533` |
| B6 | Medium | verified | **Site controls are not enforced.** Nothing reads the per-site network/cosmetic/overlay/JS/cookie/notification fields, and `ProtectionLevelHook` is never constructed. Relax also only changes labels. | `browser/.../manage/SiteControls.kt:8-15,199-212` |
| B7 | Medium | verified | **Saved popup exceptions can never be created or honored.** `savePopupException` has no production caller and the policies never consult the store; the panel has no "Allow popups to X from Y" action the architecture requires. | `browser/.../manage/SiteControls.kt:174`; `browser/.../navigation/popup/PopupPolicy.kt` |
| B8 | Medium | verified | **Permission prompt is unreachable and "Allow" cannot work.** The default policy allows only autoplay (granted silently), so no request is ever held for the banner; the manifest declares no camera, microphone or location permission. | `browser/.../permissions/HyperDmPermissionDelegate.kt:85-93,180-186`; `app/src/main/AndroidManifest.xml:5-13` |
| B9 | Medium | verified | **Private-tab download consent bypassed.** The consent gate lives only in the Manage UI; the sheet's download paths never check it, so a private tab creates a durable job and file in one tap. | `browser/.../manage/SessionPrivacy.kt:27-58`; `app/.../browser/BrowserViewModel.kt:445-461,509-516` |
| B10 | Medium | verified | **Accessibility approval timeouts not wired.** `AccessibilitySupport` has no caller and the controller uses default timeout info. | `app/.../protection/AccessibilitySupport.kt:19-38`; `browser/.../geckoview/LiveNavigationPolicyHooks.kt:444-452` |
| B11 | Medium | verified | **Relaxation never auto-restores while the screen is open.** The countdown loop captures a stale `protection` snapshot, so it cannot exit at expiry; the controller only prunes on `snapshot()`. | `app/.../browser/BrowserScreen.kt:139-148` |
| B12 | Medium | verified | **Tab restore is stale.** Saves happen only on open/close/close-all, never on navigation, title change or selection; the last active tab is not restored. | `browser/.../tabs/TabManager.kt:151,219,233,523` |
| B13 | Medium | verified | **Proceed on the ad notice does nothing.** The notice is consumed and the disposition returned, but the caller discards it and issues no navigation. (Unreachable today because of B1.) | `app/.../browser/BrowserViewModel.kt:391`; `browser/.../navigation/popup/PopupPolicy.kt:168-172` |
| B14 | Medium | verified | **Closing a loading tab does not cancel its load job**, so a scheduler slot stays held up to 20 s. | `browser/.../tabs/TabManager.kt:208-220` |
| B15 | Medium | reported | **Site keys are a bootstrap heuristic, not the pinned PSL snapshot** the architecture requires; unrelated GitHub Pages sites can be treated as same-site. | `browser/.../navigation/redirect/SiteKeyProvider.kt:18-126` |
| B16 | Low | verified | **Missing browser basics:** stop-loading, find-in-page, zoom, desktop mode, clear browsing data, JS dialogs, video fullscreen, link context menu, non-media download handoff, and drive-by download protection (its `BlockReason` is never produced). | checklist in section 5 |
| B17 | Low | verified | **System Back does not navigate page history**; the only `BackHandler` is for fullscreen, so Back exits the app instead of going back in the page. | `app/.../browser/BrowserScreen.kt:204` |
| B18 | Low | verified | **Tab-limit feedback missing in the tab switcher**; a rejected new tab closes the dialog silently. | `app/.../tabs/TabsViewModel.kt:50-60` |

## 2. Media pipeline and native sheet

| ID | Sev | Status | Finding | Evidence |
|---|---|---|---|---|
| M1 | High | verified | **Manifest enrichment is never scheduled** (`scheduleEnrichment` has no call site), so HLS/DASH never becomes downloadable and no variants, tracks, duration, size or live/DRM status reach the sheet. | `app/.../browser/BrowserViewModel.kt:544-561`; `media/.../MediaCatalog.kt:124,265-269` |
| M2 | High | verified | **Quality selection is cosmetic.** Each variant carries the manifest URL, the parsed segment plan is discarded, and `:downloads` has no HLS/DASH consumer. Choosing "720p" enqueues the playlist URL. | `media/.../manifest/ManifestEnricher.kt:79-131`; `downloads/.../DownloadQueue.kt` |
| M3 | High | verified | **The catalog is never reset on navigation.** The toolbar count and sheet keep the previous page's video until the next page emits media. | `media/.../MediaCatalog.kt:61-89` (reset/clear only in tests); `app/.../browser/BrowserViewModel.kt` |
| M4 | High | verified | **Every segment counts as a video.** Any 2xx `video/*`/`audio/*` response is a confirmed DIRECT candidate and `resourceType` is ignored, so HLS segment responses inflate `Download (N)`, Video ready and the sheet. | `browser/.../assets/extensions/hyperdm/background.js:55`; `media/.../MediaCatalog.kt:124,255-262` |
| M5 | High | verified | **AI ranking re-triggers itself forever.** Applying a model order refreshes the sheet, which re-schedules ranking; the same order is accepted again, so requests repeat every ~700 ms. | `app/.../browser/BrowserViewModel.kt:616,624-632,677-684`; `media/.../MediaCatalog.kt:221-228` |
| M6 | Medium | reported | **Session requirement is never detected**; "Session required" can never appear, and "unknown" is not shown. | `media/.../MediaCatalog.kt:139,206` |
| M7 | Medium | reported | **Host-wait, retry-later and sign-in statuses are dropped** before the sheet (no status field on sheet models). | `media/.../manifest/ManifestResolver.kt:236-241`; `app/.../downloads/SheetCandidates.kt` |
| M8 | Medium | verified | **Tracks are displayed but cannot be selected or transferred**; the job has no track fields, so subtitles/audio can never be saved or merged. | `app/.../downloads/DownloadSheetUi.kt:367-374`; `downloads/.../DownloadJob.kt:21-39` |
| M9 | Medium | verified | **Jobs carry no headers, cookies or referrer**, so a session-bound source is offered and then fails with 403. | `app/.../browser/BrowserViewModel.kt:689-709` |
| M10 | Medium | verified | **Batch confirm clears the whole selection** instead of retaining confirmed rows for review, as the architecture requires. | `app/.../browser/BrowserViewModel.kt:360-362`; `ARCHITECTURE.md:108` |
| M11 | Medium | reported | **A subframe document id supersedes the top-level document**, wiping the main page's candidates and rejecting later main-page observations. | `browser/.../observation/DocumentObserver.kt:37-38,109-135`; `background.js:52` |
| M12 | Medium | reported | **Probe and enrichment jobs are global**, so one tab's observation cancels another tab's probes. | `app/.../browser/BrowserViewModel.kt:101-104,237,524-525` |
| M13 | Medium | reported | **Declared media from an unmapped session is credited to the selected tab.** | `browser/.../HyperDMBrowser.kt:83-85`; `app/.../browser/BrowserViewModel.kt:229-231` |
| M14 | Medium | reported | **Page-declared metadata is probed automatically**, contrary to the architecture's "Finding page metadata does not issue a probe". | `app/.../browser/BrowserViewModel.kt:532-535`; `ARCHITECTURE.md:94` |
| M15 | Medium | reported | **Sheet ordering ignores catalog and AI ranking**; a short clip with more qualities can become "Main". | `downloads/.../sheet/DownloadSheetModel.kt:64-73,157-159` |
| M16 | Medium | reported | **Video ready re-fires on tab switches and is not cleared on navigation.** | `app/.../downloads/VideoReadyGate.kt:14-23`; `app/.../browser/BrowserViewModel.kt:167-168,365,614` |
| M17 | Medium | reported | **Preview gaps:** possible links cannot preview, session-bound links are previewed without credentials, and the HLS/DASH Media3 modules are not included. | `app/.../browser/BrowserViewModel.kt:487-495`; `app/build.gradle.kts:106-109` |
| M18 | Medium | reported | **Pre-Play discovery in the extension is narrower than the plan:** no JSON-LD, no `og:audio`, no MutationObserver for late `src`. | `browser/.../extensions/hyperdm/content.js:52-67`; `media/.../discovery/HtmlMediaScanner.kt` |
| M19 | Medium | reported | **Stem grouping merges distinct query-differentiated URLs** and can split one video across Ready/Possible. | `downloads/.../sheet/DownloadSheetModel.kt:140-150` |
| M20 | Medium | verified | **Audio-only media is presented and counted as a video.** | `media/.../MediaCatalog.kt:255-262`; `downloads/.../sheet/DownloadSheetModel.kt:28` |
| M21 | Low | reported | Duration/size estimates are dropped or unlabeled, track chips all use the subtitle icon, the batch cap is silent, ranking status is never shown, candidate ids are 32-bit hashes, and revealed URL state survives rebuilds. | see layer report |

## 3. Downloads, storage and background

| ID | Sev | Status | Finding | Evidence |
|---|---|---|---|---|
| D1 | High | **fixed** | **SAF recovery marks a partial document as complete.** `recover` returned true for any readable document; the queue then recorded COMPLETED and deleted the intact partial. It now requires the expected size, deletes a truncated document, and the queue passes the job's byte count. | `storage/.../media/SafTreeDestination.kt`; `downloads/.../OutputPublisher.kt`, `DownloadQueue.kt` |
| D2 | High | **fixed** | **Segmented transfers append before checkpointing**, non-atomically. The checkpoint now records each part's end offset, the executor truncates an unrecorded tail on resume, restarts when the file is shorter than recorded, and rolls back a failed append. | `downloads/.../transfer/SegmentedExecutor.kt`; tests in `SegmentedExecutorTest` |
| D3 | Medium | verified | **No storage-space check**, and disk-full `IOException` is classified as transient and retried. | `downloads/.../DirectTransfer.kt:79-81`; `downloads/.../transfer/FailureClassifier.kt:40-44` |
| D4 | Medium | verified | **ACTION_REQUIRED has no "Reopen original page"** or job rebinding, and no expiry model; Retry repeats the same failing request. | `app/.../downloads/DownloadsScreen.kt:526-531`; `downloads/.../DownloadQueue.kt:188-194` |
| D5 | Medium | **fixed** | **Revoked SAF grant is hidden behind a generic error** and the dead destination is kept. The SAF adapter now throws a typed `DestinationUnavailableException`, and the queue moves the job to ACTION_REQUIRED with a destination-specific reason while keeping the partial. The destination URI is still not cleared automatically. | `storage/.../media/SafTreeDestination.kt`; `downloads/.../OutputPublisher.kt`, `DownloadQueue.kt` |
| D6 | Medium | **partly fixed** | **Background execution policy unimplemented.** `Service.onTimeout` (API 35/36) is now overridden: active jobs are paused and the service leaves the foreground promptly. The API 34+ user-initiated data transfer job path is still not implemented. | `app/.../downloads/DownloadForegroundService.kt`; `storage/.../background/BackgroundExecutionPolicy.kt:60-119` |
| D7 | Medium | **fixed** | **A process death between MediaStore insert and staged-URI persistence orphans a pending row**; retry created a duplicate. Stale pending rows (same name, older than an hour, with a usable timestamp) are now deleted before a new insert. | `storage/.../files/MediaStorePublisher.kt` |
| D8 | Medium | reported | **The hardened MediaStore destination adapter and destination selector are unused**; the default publisher bypasses Videos placement, filename sanitizer and size verification. | `app/.../di/AppModule.kt:126-129`; `storage/.../media/DestinationSelector.kt` |
| D9 | Medium | verified | **FINALIZING jobs cannot be cancelled**, and `CANCELLED` is never written; cancelling deletes the row instead. | `downloads/.../DownloadQueue.kt:178-186`; `app/.../downloads/DownloadsScreen.kt:532-540` |
| D10 | Medium | verified | **Segments preference has no UI or persistence**, so multi-connection downloads cannot be enabled. | `storage/.../preferences/DataStoreTransferPreferences.kt:20-41`; `downloads/.../TransferPreferences.kt` |
| D11 | Low | reported | Raw source URLs are stored in plaintext (mitigated by backup exclusion and no rendering); retry after a publication-only failure re-downloads; Wi-Fi-parked jobs leave no notification; opening a completed file assumes `video/*`; a second `HttpClient` exists in the preview fallback; Room schemas are not exported; API 26-28 atomic move has no fallback; `load()` can race `update()`. | see layer report |

## 4. UI/UX and accessibility

Screens reviewed: browser toolbar and start page, tab switcher, download sheet, downloads, manage (bookmarks/history/private/import/batch/sites), settings hub, AI ranking, site protection, transfers, about, protection panel and banners.

- **Rendering:** every screen renders correctly at 1080x2400 (API 37) and the layout is built for 360 dp with wrapping/ellipsis. Verified with screenshots during this cycle (start page, About, share chooser, protection panel, Settings, AI ranking, Site protection, Manage import, Downloads, Transfers).
- **Touch targets and color-only state:** no sub-48 dp interactive target was found; state is always carried by text as well as color.
- **Dead ends (verified):** About → "Open-source licenses" is clickable with a chevron but does nothing; the Settings hub row is not clickable; Manage import "Open in browser"/"Download file" are permanently disabled; the tab switcher "new tab" dialog can silently do nothing at the tab cap; an empty address-bar Go opens a duplicate tab.
- **Toolbar breakpoint (verified from code):** the non-compact toolbar starts at 480 dp, where seven 48 dp icon buttons plus the tab chip leave roughly 50-70 dp for the address field. The share icon added this cycle makes it tighter. A 600-720 dp threshold would be safer.
- **Protection panel accessibility (reported):** no focus management or pane semantics, and system Back navigates the page behind it instead of closing it.
- **Localization (verified):** every `:app` user-visible string is now a resource. Remaining English literals are in model defaults, `:downloads` error reasons and `TabManager` failure reasons, which are rendered directly.

## 5. Browser basics checklist

| Capability | State |
|---|---|
| Address/search, back/forward, reload, tabs, tab restore, page sharing, private tabs | Wired (restore is stale, back/forward state can leak across pooled tabs) |
| Bookmarks save / reopen | Missing |
| History record / reopen | Broken / missing |
| Non-media download handoff | Missing |
| Find in page, zoom, desktop mode, clear data, JS dialogs, video fullscreen, context menu | Missing |
| Drive-by download safeguard | Model exists, never produced |
| System Back for page history | Missing |

## 6. Verified working

- Tab limits and scheduling (1000-tab cap, 4 loads, 6 live renderers, pinning, preemption) and the emulator 1000-tab stress (1000/1000 ready, maxLive 6, no over-cap).
- Private engine isolation (`usePrivateMode`, per-tab context, storage cleared on close) and private tabs excluded from persistence.
- Tab metadata codec and atomic file store.
- URL redaction in the sheet, banners, permission prompts and site labels; no URL logging in production paths; Gecko console output debug-only; backup and device transfer excluded.
- Confirmed media is never demoted; model ranking cannot invent candidates; ranking payload is metadata-only.
- Probe hygiene (two concurrent, one per URL per document, signature validation).
- Queue pause/resume/retry with validated resume, restart reconciliation, retry bounds, MediaStore pending publication, SAF persistence, Wi-Fi-only and live concurrency.
- Room migrations 1→2→3 preserve data; durable site controls persist (though the engine ignores them).
- All string resources in `:app`.

## 7. Suggested fix order

1. **Correctness and data loss:** D1 (SAF recovery), D2 (segmented checkpoint), B4 (pooled session history/protection), M5 (ranking loop).
2. **Make the guard real:** B1 + wire `FilterEngineAdapter` with a pinned list, B5 (activation), B6/B7 (enforce site controls and exceptions), B3 (history recording).
3. **Make media downloadable:** M1 (schedule enrichment) + M2 (variant URLs and an HLS/DASH transfer path) + M4 (segment filtering) + M3 (catalog reset).
4. **Private-mode and permissions:** B9 (consent gate), B8 (permission backends).
5. **Background and recovery:** D6 (`onTimeout`, UIDT), D4 (reopen/rebind), D5 (revoked SAF).
6. **UX polish:** U-series dead ends, B17 (Back), toolbar breakpoint, accessibility panel semantics.

## Limits

- Static analysis only. Platform behaviors (Room validation, MediaStore/SAF semantics, FGS timeout, GeckoView's own Back handling) are reasoned from code and documentation, not observed in this report.
- Findings marked **reported** carry a layer reviewer's evidence and were not each re-read by the lead.
- No physical device other than API 37 was available, and 16 KB pages remain untestable on the installed 4 KB images.
