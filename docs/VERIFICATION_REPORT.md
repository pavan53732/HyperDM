# HyperDM verification report

Date: 2026-12-08 · Branch: `main` · Base commit: `aceddb5`

All work is local (no commit, no push). Results below are from this machine only.

## Environment

- Windows 11, Microsoft JDK 21 (`jdk-21.0.9.10-hotspot`), Android SDK at `%LOCALAPPDATA%/Android/Sdk`
- Gradle wrapper 8.11.1, AGP 8.10.1, Kotlin/Compose 2.2.21, compile/target SDK 36, min SDK 26
- GeckoView `130.0.20240913135723`
- Emulator: `Medium_Phone_API_37.0`, serial `emulator-5554`, API 37, x86_64, **page size 4096**

## Build and unit tests

`gradlew.bat testDebugUnitTest :app:assembleDebug` → **BUILD SUCCESSFUL**

| Module | Tests | Failures | Errors |
|---|---:|---:|---:|
| core | 2 | 0 | 0 |
| browser | 294 | 0 | 0 |
| media | 363 | 0 | 0 |
| downloads | 90 | 0 | 0 |
| storage | 68 | 0 | 0 |
| app | 112 | 0 | 0 |
| **Total** | **929** | **0** | **0** |

New suites integrated in this pass (all executed, none skipped):

- `browser/src/test/.../geckoview/LiveNavigationPolicyHooksTest.kt` — 8 tests (popup blocking/approval, sign-in allow, popup fallback, ad notice, document-change invalidation, redirect hops, external launch).
- `media/src/test/.../manifest/ManifestResolverTest.kt` — 15 tests (HLS/DASH ready, live/DRM/encryption unsupported, status mapping, cap, redaction, context passthrough).
- `media/src/test/.../ranking/LiveRankingCoordinatorTest.kt` — 16 tests (permutation validation, outdated snapshot, fallback, metadata-only request).
- `media/src/test/.../MediaCatalogTest.kt` — 9 tests (document attribution, stale-document rejection, model-order apply/ignore/drop).

`gradlew.bat :app:assembleRelease` → **BUILD SUCCESSFUL** (unsigned, no minify).

## APK verification

| Check | Debug | Release |
|---|---|---|
| Path | `app/build/outputs/apk/debug/app-debug.apk` | `app/build/outputs/apk/release/app-release-unsigned.apk` |
| Size | 649,238,726 B | 626,248,816 B |
| SHA-256 | `08367091501886b33894bb3bf6620d49abffdd37d1ca6afb0b7b01860e8f7972` | `efd67eb8788837e89a37b8a0d9bc393dea208e74bc7f25944ec64d6bbcbb798a` |
| Signature | Valid, `CN=Android Debug` (cert SHA-256 `4e8012…b307`) | Unsigned (expected) |
| ZIP alignment (`zipalign -c -P 16 -v 4`) | Pass | Pass |
| ABIs | arm64-v8a, armeabi-v7a, x86, x86_64 | same |

### 16 KB page compatibility: blocked

- Every GeckoView native library in the APK (48 libraries, including `libxul.so`, `libnss3.so`, `libmozglue.so`) has `PT_LOAD p_align = 4096`. ZIP alignment is fine; **ELF LOAD alignment is not 16 KB compatible**.
- A cached GeckoView `161.0.20261118180411` AAR was inspected: its native libs have minimum `p_align = 16384`, so an upgrade would fix the ELF check.
- Upgrading was attempted and reverted: GeckoView 161 pulls `androidx.core 1.19.1`, `lifecycle 2.11.0`, `media3 1.11.1` and `kotlin-stdlib 2.4.21`, which require **AGP 9.1.0+, compileSdk 37, and a newer Kotlin**. That is a platform migration, not a version bump; the pin stays at 130.
- **Runtime 16 KB support is unverified and must not be claimed.** The only AVD uses 4 KB pages, so it cannot exercise a 16 KB device.

## Emulator regression (API 37, `emulator-5554`)

Controlled fixture page (`http://127.0.0.1:34865/test_page.html`, served by the debug `FixtureServer`) with one 46,609-byte H.264/AAC MP4.

1. **Detection:** page loaded, "Video ready" banner shown, Download count = 1.
2. **Download:** sheet listed `127.0.0.1/… · 47 KB`; "Download now" → job `COMPLETED` on the Downloads screen.
3. **Publication:** `/sdcard/Download/HyperDM/video-1796673345218.mp4`, pulled and hashed:
   `1b76ed649fc8cf6f29ff01c866f20e077b97a135a112f8cabac0a5f081f45fee` — **matches the source asset**.
4. **Playback:** "Open" launched `com.google.android.apps.photos` (`HostPhotoPagerActivity`); no AndroidRuntime crash.
5. **Held job:** "Save for later" → `HELD`; Downloads → "Download now" → `COMPLETED`; second file published (`video-1796673705204.mp4`).
6. **Service lifecycle:** after completion no HyperDM foreground service remains and no download notification is posted; channel `hyperdm_downloads` is registered.
7. **SAF destination:** Downloads → Change → system folder picker → created and selected `Download/HyperDM/SafTest` → label showed `Save to: Download/HyperDM/SafTest`. A new download was written to that tree (`video-1796679840582.mp4`) and its SHA-256 matched the source. "Default" restored `Downloads/HyperDM`.

### Defects found and fixed by these runs

- `SafTreeDestination.publish` passed the bare tree URI to `DocumentsContract.createDocument`, which the DocumentsProvider rejects (`IllegalArgumentException: Invalid URI`), failing every SAF publication. It now resolves the tree's document URI with `buildDocumentUriUsingTree`. There is no unit test for this adapter (no Robolectric in `:storage`); the fix is verified on-device only.
- `RoutingOutputPublisher` initially routed only `saf:`-prefixed destinations, but the picker stores the raw tree URI, so the first SAF download silently went to MediaStore. It now accepts both forms.

No `FATAL EXCEPTION` / `AndroidRuntime` crash occurred during the run. GeckoView logs `No listener for GeckoView:ContentPermission`, because no `permissionDelegate` is installed yet.

## 1,000-tab reliability (`docs/TAB_STRESS_PLAN.md`)

Emulator: `Medium_Phone_API_37.0`, serial `emulator-5554`, API 37, x86_64, 4,006,180 kB RAM
(~3.9 GB), **4 KB pages**. Harness: `tools/stress/run_tab_stress.sh <count> <mode> [extras]`,
which launches the debug app with `stress_*` intent extras, reads `HYPERDM_STRESS` logcat
lines, and independently recounts distinct page-ready markers.

Every fixture page carries a unique `STRESS-<id>-READY` document title; completion means
that marker was observed through GeckoView's title callback, not that a request was made.

| Run | accepted | ready | distinct markers | failed | closed | max live | max queued | peak PSS | elapsed |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 100 fast | 100 | 100 | 100 | 0 | 0 | 6 | 100 | 279,010 KB | 7.3 s |
| 500 fast | 500 | 500 | 500 | 0 | 0 | 6 | 500 | 294,154 KB | 14.1 s |
| 1,000 fast (one burst) | 1000 | 1000 | 1000 | 0 | 0 | 6 | 1000 | 284,946 KB | 23.7 s |
| 100 mixed + switch/close-5/pressure/retry | 100 | 91 | 91 | 4 | 5 | 7 | 100 | 254,271 KB | 76.1 s |

The mixed run used 1/20 timeout pages, 1/7 heavy (~200 KB, 2,000 DOM rows), 1/5 slow
(300 ms) and the rest fast. All 100 are accounted for (91 ready + 4 failed + 5 closed).
Its selected-tab switch measured `switchSelectMs=639` (the `select()` call) and
`switchReadyMs=20,061` (until the switched tab was ready - it was queued behind a
20 s timeout fixture). Start PSS was ~105 MB in every run.

Additional checks:

- **Restart / restore:** after the 1,000-tab run, force-stop + relaunch restored 100
  ordinary tabs (`Tabs (100)`), metadata file 101 lines (header + 100). Restored tabs are
  suspended and reload on demand; private tabs are never written.
- **Close all:** the tab switcher's "Close all" showed `No tabs open`, `Tabs (0)`, and the
  metadata file contained only the version header.
- **Limit feedback:** the manager caps at 1,000 and emits `TabEvent.LimitReached`; a
  1,001st request is rejected rather than dropped (TabManagerTest).
- **Memory pressure:** `stress_pressure` calls `suspendInactive()` mid-run; the run still
  completed with all tabs accounted for.
- **Close during load:** 5 loading/queued tabs were closed; their results were discarded
  and the remaining run completed.
- **Renderer crash:** covered by JVM tests (crash → FAILED → retry recovers). On-device
  induction by `run-as ... kill -9` of Gecko content processes did not surface an
  `onCrash` event (Gecko restarts content processes), so the live crash path is
  **unverified on-device**; the app survived the kills.

### Startup defect found and fixed

Injecting the tab manager (and through it the Gecko runtime) in `Application.onCreate`
made the app die silently with SIGKILL ~7 s after every launch on this AVD (no Java
exception, no OOM: RSS ~406 MB with ~2 GB available, main thread idle). The same APK with
the manager constructed from the browser Activity is stable. `HyperDMApp` no longer
touches the tab manager; the browser screen restores tabs and registers the
memory-pressure bridge (`TabMemoryPressure`).

### Limits and tradeoffs (measured)

- `maxTabs=1000`, `maxLoading=4`, `maxLiveSessions=6`, per-load timeout 20 s.
- **Live-session overshoot:** measured `maxLive=7` in the mixed scenario and 9 after
  forced process kills, versus the configured 6. Eviction only reclaims idle loaded
  renderers, so when every resident renderer is loading a new session may be added
  temporarily. PSS stayed ~254-304 MB.
- Renderers are pooled (`GeckoTabEngineFactory`): a released session is navigated to
  `about:blank` and reused, so the app owns a constant number of Gecko sessions instead
  of spawning a process per tab. Before pooling, bursts churned hundreds of Gecko
  processes.
- **No history/JavaScript preservation across suspension:** GeckoView 130 exposes
  `restoreState` but no way to obtain a `SessionState`, so a suspended tab restores by
  reloading its URL. This matches the plan's "where GeckoView supports it".
- In mixed runs a timeout error page can be counted ready without a marker; the marker
  count is the strict measure and is reported separately.
- **Physical phone coverage is still needed** for real low-memory kills, a 16 KB-page
  device, and vendor Gecko builds. The emulator gives scoped evidence only.

### Milestone 1 hardening (2026-12-09/10)

- **Baseline reproduced:** 736 unit tests green (245 browser incl. the new admission and persistence suites), 1,000-tab gate 1000/1000 markers.
- **Renderer admission is now a hard cap.** `ensureEngineLocked` evicts idle loaded renderers first and otherwise refuses admission instead of creating an extra engine; the engine pool closes overflow sessions and reports its open-session count (`TabManager.rendererCount()`). Measured `maxLiveOverCap=0` on the 100/500/1,000 runs (previously 7 live with a cap of 6).
- **Selected-tab preemption.** The scheduler exposes running ids; `select()` queues the selected tab first and preempts the oldest non-selected load, which is re-queued by its cancellation handler (its slot is released exactly once). Before/after on the mixed scenario: `switchSelectMs` 639 → **168 ms**, `switchReadyMs` 20,061 → **3,583 ms**, with `switchLoadStartMs=3,059 ms`.
- **1,000-tab regression gate after hardening:** accepted=1000, ready=1000, **distinctMarkers=1000**, unmarked=0, failed=0, maxLive=6, maxLiveOverCap=0, peak PSS 284,120 KB, 21.3 s.
- **Limit:** a 1,005-tab burst gave accepted=1000, rejected=5.
- **Restart:** force-stop + relaunch restored `Tabs (1000)` (metadata file 1,001 lines); Close all produced `Tabs (0)` and a header-only file.
- **Mixed 100 with switch/close-5/pressure/retry:** ready 90, unmarked 1, failed 4, closed 5 (all 100 accounted for), maxLive 4, retried 23.
- **Downloads are independent of tabs:** a HELD job survived leaving and closing tabs and was promoted to COMPLETED afterwards, publishing the file.
- **Renderer crash on-device:** `run-as … kill -9` of Gecko content processes did not surface an `onCrash` event (Gecko restarts them); the app survived. Crash → FAILED → retry is covered by JVM tests only.
- **Selected-tab display fix:** a renderer replacement did not change entry metadata, so the attached engine could go stale; `rendererGeneration` now drives the UI attachment.

## UI redesign from the 1DM reference pass

- **Reference captures:** 25 1DM+ screens in `captures/1dm/` (PNG + UI Automator XML), indexed in `captures/1dm/NOTES.md`; `DESIGN_TOKENS.md` (159 colors, 131 dimensions, 517 layouts: primary `#5E35B1`, tab indicator `#FFD54F`, 64 dp download rows, 48 dp targets, 5 dp grid); `SCREEN_MAP.md` (52 activities, 51 menus, 517 layouts, suggested capture tour).
- **Current-UI inventory:** `captures/hyperdm/CURRENT_UI_INVENTORY.md` (6 Compose surfaces, 4 unused protection components, top-5 priorities).
- **Implemented in HyperDM:**
  - Material 3 design system (`HyperDMTheme`): violet/teal/amber palette, typography weights, shape scale.
  - Downloads screen rebuilt: destination bar, filter chips with live counts, job cards with state icon, progress, size and actions, designed empty state.
  - Browser chrome consolidated: one compact toolbar (back/forward/reload, full-width address pill with IME Go, download, tab-count chip); the duplicate URL row is gone.
  - Edge-to-edge rendering; bottom navigation now reflects the selected destination and pushes no duplicate back-stack entries.
  - Back/forward/reload enabled states, honest "Page failed to load" + Retry, and the renderer-generation attachment fix.
- **Rebuilt-screen captures:** `captures/hyperdm/01…15`.
- **Remaining UI priorities (not done):** settings hub, browser overflow/site indicator/shield wired to the protection panel, downloads add-link FAB, tab-switcher new-tab/multi-select, shared status colors/components, string resources, and a 360 dp layout pass.

## Milestone 2 batch (2026-12-10)

Five subagents were launched in parallel with disjoint file ownership and all five completed: permission delegate, protection banners, protection panel, tab-switcher actions, and the media-attribution investigation.

- **GeckoView permission delegate:** `HyperDmPermissionDelegate` (`browser/.../permissions/`) is wired into `GeckoBrowserSession`. Default policy allows autoplay (so controlled MP4 playback keeps working) and denies geolocation, notifications, persistent storage and capture; held requests expose a host-only prompt that can be answered once. 12 unit tests.
- **Protection UI:** `ProtectionBannerColumn` is wired into `BrowserScreen` for popup approvals, ad notices, same-tab hand-offs and external launches, with approve/dismiss/proceed actions. The protection panel (blocks, approvals, relaxation countdown, Undo, Relax/Standard) and the relaxed-site bar are wired through a shield button; expiry is re-evaluated by a ticker. 9 + 9 unit tests.
- **Tab switcher:** new-tab dialog with URL plus private-tab switch, multi-select close, confirmed Close all, and an overflow menu; the keyed virtualized list is unchanged.
- **Media attribution:** `docs/MEDIA_ATTRIBUTION_PLAN.md` - per-tab catalogs keyed by Gecko ids, the stale-document-set poisoning bug (`reset(null)` permanently rejects a document), the missing in-tab document reset, and the four incompatible id spaces; recommends per-tab catalogs first, content-script enumeration as fallback. Not implemented yet.
- **Renderer crash on-device:** not reproducible. Loading `about:crashcontent` left the tab `LOADING` with `crashEvents=0`, and `kill -9` of Gecko content processes did not surface `onCrash` (Gecko restarts them); the app survived both. Crash → FAILED → retry remains JVM-verified only.
- **Final 1,000-tab gate on the integrated build:** accepted=1000, ready=1000, distinctMarkers=1000, unmarked=0, failed=0, maxLive=6, maxLiveOverCap=0, peak PSS 278,208 KB, 48.5 s.

## Per-tab media catalog and UI inventory batch (2026-12-10)

Nine subagents were launched in parallel with disjoint file ownership and all nine completed: catalog hardening, catalog registry, observation-to-tab attribution, settings hub, downloads add-link dialog, protection UI polish, tab-switcher polish, AI-ranking polish, and Manage-screen completion.

- **MediaCatalog:** a new document in the same tab is now adopted instead of ignored; the stale-document set is bounded (16, FIFO); `clear()` drops a closed tab's media without poisoning the next document; model ordering still cleared on change. 14 tests.
- **MediaCatalogRegistry:** one bounded (32, LRU) catalog per tab, `observe` routed by tab id, `clear`/`prune`/`active`, no lock held across suspension. 12 tests.
- **Attribution:** the extension message sender's Gecko session is mapped to the HyperDM tab id and stamped on observations (never Gecko's numeric id); the mapping is unregistered on session close and rebound per pooled lease. Unknown senders fall back to the selected tab rather than dropping media.
- **BrowserViewModel:** observations and ranking now operate on the selected tab's own catalog; switching tabs no longer resets media; closed tabs are pruned.
- **UI inventory items:** Settings hub with navigation; Downloads FAB + add-link dialog; tab switcher new-tab (URL + private) dialog, multi-select close, confirmed Close all; protection banners/panel wired with 360 dp and accessibility passes; AI-ranking and Manage screens polished (placeholder controls wired or explicitly disabled).
- **On-device per-tab check (API 37):** fixture tab `Download (1)`, example.com tab `Download (0)`, then switching back to the fixture tab showed `Download (1)` again without a reload.
- **Address bar fix:** focusing the pill no longer edits the current URL in place, and a submitted URL selects its new tab.
- **Known gap:** media served from Gecko's cache is still not re-observed after a process restart, and per-tab catalogs are in-memory only; the content-script fallback from `docs/MEDIA_ATTRIBUTION_PLAN.md` is not implemented yet.

Git: commit `9125191` ("Integrate 1000-tab manager, guard wiring, SAF destination and UI overhaul") was pushed to `origin/main` at the user's request; the work in this batch is uncommitted.

## Final parallel batch (2026-12-10)

Ten subagents were launched in parallel; eight completed directly and two (release R8, privacy audit) hit API failures and were resumed successfully. Another two agents were launched afterwards for the privacy fixes.

- **Page-declared media:** the built-in extension now has a content script that enumerates `<video>/<audio>/<source>`/`og:video` on page show; the background script forwards it; `HyperDMBrowser.declaredMedia` maps it (status 0, no response) and `MediaCatalog.observeDeclared` catalogs it as unconfirmed (never counted as a confirmed download). 8 + 8 tests.
- **Permission prompt UI:** `PermissionPromptBanner` + pure model (host-only, sensitive kinds highlighted). Wired to the delegate's new `heldRequest` flow.
- **Browser 360 dp/a11y:** adaptive toolbar (compact mode moves reload/protection/download into an overflow at < 480 dp), 48 dp targets, content descriptions, loading state description.
- **R8 release hardening:** release now enables minification + resource shrinking with keep rules for GeckoView/JNI, native messaging, Hilt, Room, coroutines, OkHttp/JSON; the debug build is unchanged. Missing snakeyaml `java.beans` warnings were suppressed with documented `-dontwarn` rules. Release is still unsigned (no signing material).
- **HLS/DASH fixtures:** `/hls/master.m3u8`, VOD media playlists, segments, live and DRM playlists; `/dash/manifest.mpd`, live MPD and segments, with correct content types.
- **Transfer recovery tests:** interrupted transfer keeps the partial file and resumes on retry; recover pauses RUNNING/QUEUED jobs without duplicating transfers; finalizing reconciliation; cancel cannot be resurrected; pause/resume keeps the id; concurrency cap; tab-independent completion.
- **16 KB plan (`docs/SIXTEEN_KB_PLAN.md`):** **deferred** - GeckoView 161 requires compileSdk 37 (its AAR metadata says minCompileSdk=37), AGP 9.1 is not cached, there is no android-37 platform, and no 16 KB system image is installed. GeckoView 161 is 16 KB aligned for arm64/x86_64; 130 is 4 KB everywhere.
- **Foreground-service tests:** behavior tests now run under Robolectric on **API 35** (Robolectric 4.14.1's newest SDK): foreground start with the `dataSync` type, notification channel/actions and `MainActivity` content intent, `ACTION_PAUSE`, `ACTION_CANCEL`, and stop when `activeCount` reaches 0, with only the injected ports simulated. **API 37 device coverage of those scenarios is still pending.**
- **Privacy audit (`docs/PRIVACY_AUDIT.md`):** 32 findings (19 OK, 9 review, 4 fix). Fixed: Gecko console output now debug-only, `allowBackup=false` (Auto Backup excluded), and download headers/referrer are no longer persisted or read back. Ranking candidate ids are now salted per catalog (no URL-hash correlation). **Private tabs are now engine-private:** private tabs get a `usePrivateMode` Gecko session with a unique session context, the context storage is cleared on close, and private renderers are never returned to the shared pool. Remaining gap: the shared Gecko runtime/profile still exists, and private-tab media observations still reach the in-memory catalog (documented in the audit).
- **Verification runner:** `tools/verify/run_all_checks.sh` (environment, Gradle tests, test-count gate, signature, ZIP alignment, hashes, optional emulator stress).

## Milestone integration batch (2026-12-11)

Ten subagents were launched in parallel with disjoint ownership; all ten completed and were integrated by the lead (one compile fix per stream where interfaces disagreed):

- **Manage on the real registry:** `ManageViewModel` is now Hilt-provided over the same `TabRegistry` as `TabManager`; the history recorder attaches once and records ordinary committed visits only.
- **Bookmarks/history persistence:** Room tables for bookmarks and history (schema v2 with a real `MIGRATION_1_2`, download jobs preserved), persistence ports in `:browser`, stores survive restart, private visits never persisted.
- **Manifest enrichment:** `ManifestEnricher` maps HLS/DASH `ManifestResolution` to variants/tracks/availability with a redacted status, preserving the authorized `RequestContext`.
- **Segmented transfers:** range-based transfers behind a `segments` preference with proven range support, 416/200 fallback, resumable checkpoints and segment failure reasons.
- **Probe pipeline:** `MediaProber` over `DiscoveryStore`/`ProbeEligibility`: bounded (2), duplicate-suppressed, signed/session URLs skipped, confirmed candidates never demoted.
- **Privacy round 2:** `dataExtractionRules` for device transfer; FileProvider narrowed to `completed_downloads/` only.
- **Media preview:** Media3 preview in the sheet backed by a `:core`-client `DataSource`, disabled for non-reusable sources, no disk cache.
- **Instrumentation tests:** `androidTest` source set with a Compose smoke test for the toolbar, tab switcher and bottom navigation; run with `gradlew.bat :app:connectedDebugAndroidTest`.
- **Site controls:** screen for per-site overrides, relaxation countdown/Undo and saved popup exceptions, reachable from the Settings hub.
- **Document identity:** `DocumentObserver` reconciles in Gecko's id space, adopts new documents, rejects superseded ones, bounds per-tab state and drops state for unregistered tabs.

Verification after integration: **929 unit tests, 0 failures**; debug and R8 release APKs build. Wired after integration: `MediaProber` (document-scoped, bounded, unauthenticated) and `ManifestEnricher` (HLS/DASH renditions merged into the sheet); `ACTION_VIEW` links now open in the browser. Still not wired: the Media3 preview is not passed from `BrowserScreen`; `SiteControlStore` is a singleton shared by Manage and the site-controls screen but is memory-only; the instrumentation test has not run on a device yet.

## Navigation guard

`LiveNavigationPolicyHooks` is now composed into the live `GeckoBrowserSession` (popup context, per-tab `TabProtectionController`, router hooks for load requests, new sessions, and external responses).

- Direct navigation to `https://example.com` was allowed.
- A user click on the page's cross-site "Learn more" link navigated to `https://iana.org/help/example-domains` (ordinary browsing is not blocked).
- Popup blocking/approval and external-launch behavior are covered by the 8 unit tests; no popup fixture was driven on-device.
- The browser now surfaces popup approvals, ad notices, same-tab hand-offs and external-app launches as banners with explicit actions, so a blocked request is never a dead end.

## AI ranking and privacy

- `MediaCatalog.rankWithModel` only accepts a permutation of existing IDs; a model result can never add, remove, or rewrite a candidate. It is cleared on any new observation or reset.
- `BrowserViewModel` runs ranking best-effort with a 700 ms quiet period, sends only opaque IDs plus fixed metadata fields (`RankingRequestBuilder`), and falls back to local ranking on any failure. The credential stays in the transport, never in `LiveRankingConfig` or status text.
- `OkHttpRankingTransport` enforces HTTPS (cleartext only for keyless loopback) and never sends cookies, referrer, or browser headers.
- The AI settings screen renders on-device (enable toggle, Base URL, Model ID, key state, test status). No live endpoint was configured, so no real model request was made.

## Known gaps / observations

- **16 KB runtime:** blocked as above; needs a 16 KB AVD/device after a GeckoView upgrade.
- **Cached media:** the extension's content script now enumerates page-declared `video`/`audio`/`source`/`og:video` on page show (unconfirmed entries), but whether a cached HTTP response yields a confirmed candidate after a process restart is unverified - per-tab catalogs are in-memory only.
- **Approval UI:** popup approval, ad notice, hand-off and external-launch are all surfaced through `ProtectionBannerColumn`; the protection panel shows blocked events and temporary relaxation with Undo.
- **SAF revocation** is handled in code (`hasPermission()` → clear failure reason) but was not exercised at runtime; there is also no unit test for the SAF adapter.
- **Permission delegate:** content permissions are handled (autoplay allowed; sensitive capabilities denied by default; held requests are answerable once). On-device grant/deny/dismiss fixtures are pending.
- **Release signing:** the release is R8-minified and shrunk but **unsigned**; signing material is not in the repository.
- **No androidTest sources:** on-device checks were driven through adb/UI Automator, not instrumentation tests.
- **Renderer crash recovery:** JVM-tested only; on-device induction (about:crashcontent, killing content processes) did not surface `onCrash`, so live recovery stays unverified.
- **Physical-device coverage:** run on a Motorola Edge 70 Pro (API 37, arm64-v8a, 4 KB pages, 11.7 GB RAM) on 2026-12-11: instrumentation smoke test PASS; 1000-tab burst 1000/1000 markers, maxLive 6, over-cap 0, peak PSS 420 MB, 9.9 s; mixed 100 with switch/close/pressure/retry 91 marked ready + 4 failed + 5 closed (all accounted), maxLive 5, over-cap 0, selection 6 ms, load start 543 ms. 16 KB pages are still not testable on this phone (4 KB).
- Only API 37 was exercised on device; API 26 behavior is untested at runtime.
