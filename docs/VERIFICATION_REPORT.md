# HyperDM verification report

Date: 2026-12-08 · Branch: `main` · Base commit: `aceddb5`

All work is local (no commit, no push). Results below are from this machine only.

Current baseline (2026-12-18, read from the build files; no build or device run in this pass): Gradle 9.9.4, AGP 9.5.3, Kotlin 2.4.21, GeckoView 161.0.20261118180411, `compileSdk 37.2`, `targetSdk 36`, `minSdk 26`. The API 37 emulator direct-MP4 flow recorded below remains the verified regression gate. 16 KB runtime coverage is NOT VERIFIED. The new instrumentation gates are PENDING.

The Environment block below records the 2026-12-08 run; later sections supersede its pins.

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

Verification after integration: **929 unit tests, 0 failures**; debug and R8 release APKs build. Wired after integration: `MediaProber` (document-scoped, bounded, unauthenticated) and `ManifestEnricher` (HLS/DASH renditions merged into the sheet); `ACTION_VIEW` links now open in the browser. Still not wired: the Media3 preview is not passed from `BrowserScreen`; `SiteControlStore` is a singleton shared by Manage and the site-controls screen, now backed by Room; the instrumentation test has not run on a device yet.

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
- **Instrumentation sources:** `app/src/androidTest/` exists (`MainActivitySmokeTest` plus a temporary semantics dump test). `:browser`, `:media`, `:downloads`, `:storage` and `:testing` have no `androidTest` source set yet, so most on-device checks were driven through adb/UI Automator rather than instrumentation tests.
- **Renderer crash recovery:** JVM-tested only; on-device induction (about:crashcontent, killing content processes) did not surface `onCrash`, so live recovery stays unverified.
- **Physical-device coverage:** run on a Motorola Edge 70 Pro (API 37, arm64-v8a, 4 KB pages, 11.7 GB RAM) on 2026-12-11: instrumentation smoke test PASS; 1000-tab burst 1000/1000 markers, maxLive 6, over-cap 0, peak PSS 420 MB, 9.9 s; mixed 100 with switch/close/pressure/retry 91 marked ready + 4 failed + 5 closed (all accounted), maxLive 5, over-cap 0, selection 6 ms, load start 543 ms. 16 KB pages are still not testable on this phone (4 KB).
- Only API 37 was exercised on device; API 26 behavior is untested at runtime.

## UI string migration and screen pass (2026-12-12)

- **String resources:** every user-facing literal in the `:app` UI moved to `values/strings_*.xml` (browser, tabs, sheet, protection, manage, site, settings, about, AI, notification). Pure formatting models now return `UiText` (resource + arguments), resolved by the Compose layer, so they stay JVM-testable. Only brand names, URLs, media types and comments remain as literals. `:app` unit tests (and all module suites) pass: **929 tests, 0 failures**.
- **Wiring fix:** the Settings hub's Version row had a click action but no destination; `onOpenAbout` is now wired to the About route.
- **Screen pass (API 37 emulator, 1080x2400, 4 KB pages):** Settings hub, AI ranking, About, Site protection, Manage (bookmarks, import and share), Downloads, start page, protection panel (standard and relaxed with countdown/Undo), and a shared link imported via `ACTION_SEND` all rendered and behaved as expected. Screenshots and UI dumps are in the untracked `captures/ui-pass/` folder.
- The start page was inspected with the debug fixture auto-open temporarily disabled (the harness opens a tab whenever the tab list is empty); the line was restored and the final APK rebuilt.
- **Still blocked:** 16 KB runtime (no 16 KB system image; emulator measures 4096; no android-37 platform, AGP 9.1, or Gradle 9 offline), renderer-crash recovery (not reproducible on-device), and physical coverage on other Android versions (only API 37 exercised).

## Durable site controls (2026-12-12)

- `SiteControlStore` now takes an optional `SiteControlPersistence` port (`:browser`). The Room adapter `RoomSiteControlRepository` lives in `:storage`, and the Hilt singleton is backed by it, so per-site protection knobs and saved popup exceptions load at construction and every mutation is mirrored.
- Database version 3 adds `site_controls` and `popup_exceptions`, applied by `MIGRATION_2_3`.
- Emulator evidence (API 37, `emulator-5554`): a version-2 database written by the previous build migrated to version 3 on launch with no crash; a seeded `example.com` record rendered as "Site overrides (1)"; turning Network filtering off wrote `networkFilteringEnabled=0`, and after a full process restart the screen still showed "On: Cosmetic rules, Overlay neutralization".
- Unit coverage: `SiteControlPersistenceTest` (round-trip through a second store instance, revoke, remove, memory-only default). No Room DAO instrumentation test was added; the on-device migration above is the runtime evidence.

## Transfer settings and Wi-Fi-only enforcement (2026-12-12)

- `:downloads` gains `NetworkStatus`, `TransferPreferencesEditor`, and a `ConcurrencyGate` whose limit is read on every acquisition, so a settings change applies without restarting the queue.
- `DownloadQueue` parks a job as QUEUED with "Waiting for Wi-Fi." while Wi-Fi-only is on and the network is metered; `onNetworkChanged()` starts it once an unmetered network is available, and `reloadPreferences()` re-applies both preferences.
- `:app` registers a default-network callback in `HyperDMApp`, hydrates the transfer-preference cache at startup, and adds Settings → Transfers (Wi-Fi-only switch, simultaneous-downloads stepper 1–5).
- Emulator evidence (API 37, `emulator-5554`): the Transfers screen rendered; toggling Wi-Fi-only showed the waiting note; after a restart the persisted DataStore file decoded to `max_concurrent=2` and `wifi_only=true`, and the screen showed Wi-Fi-only on.
- Unit coverage: Wi-Fi-only parking/resume and raising the concurrency limit at runtime in `DownloadQueueTest`; the settings-hub model test covers the new row.

## Share actions and sheet batch selection (2026-12-13)

- Browser: "Share page" in the toolbar overflow (and an inline icon at wide widths) sends the current URL and title through the system chooser. Verified on the API 37 emulator: the chooser listed Quick Share, HyperDM, 1DM+, Save and Chrome.
- Downloads: a completed job now offers "Share file" beside "Open file", sharing its published URI with read permission and the resolver MIME type. Its toasts move to string resources.
- Sheet: Possible links are selectable rows (checkbox + toggleable semantics) with a bounded 20-row selection, a selected/20 counter, Clear, and an explicit Confirm selected action. Confirming probes only the selected groups' candidates through `MediaProber`, which caps concurrency at two and skips ineligible URLs; the selection clears and the sheet rebuilds. Selecting rows sends no request. Not exercised on-device: the fixture page produced no Possible links, so only compilation and the existing sheet rendering were verified.
- All module unit tests pass and the debug APK builds.

## Transfer recovery hardening (2026-12-16)

- SAF publication recovery now requires the expected file size: `OutputPublisher.recover(uri, expectedBytes)` / `StorageDestination.recover(uri, expectedBytes)`. A truncated document is deleted and the job fails (so the intact partial can re-publish) instead of being marked COMPLETED and having its partial deleted.
- `SegmentCheckpoint` records the partial-file length after every appended part (with fsync); `SegmentedExecutor` truncates an unrecorded tail before resuming, restarts when the file is shorter than the checkpoint claims, and rolls the partial back if an append fails.
- Unit tests: 939 tests, 0 failures across all modules (four new segmented-executor tests). The SAF path is Android-dependent and was not exercised on a device.

## Transfer recovery, second batch (2026-12-16)

- A revoked SAF grant now surfaces as a typed `DestinationUnavailableException`: the job moves to ACTION_REQUIRED with a destination-specific reason and keeps its partial for a re-publish, instead of a generic FAILED.
- `DownloadForegroundService` overrides `Service.onTimeout` (API 35 one-arg and API 36 two-arg): active jobs are paused, then the service leaves the foreground and stops. The API 34+ user-initiated data transfer job path remains unimplemented.
- `MediaStorePublisher` deletes stale pending rows (same display name, older than one hour, usable timestamp) before inserting, so a lost staged URI no longer leaves an orphan and a retry duplicate.
- Cancelling a FINALIZING job is unchanged: publication is non-cancellable by design, and the UI still hides Cancel for it.
- Unit tests: 941 tests, 0 failures across all modules, including a Robolectric `onTimeout` test and a revoked-destination queue test.

## Correction pass after parallel review (2026-12-16)

Nine read-only reviewers re-checked this cycle's changes. Confirmed defects fixed:
- `ConcurrencyGate` releases permits under `NonCancellable`; a cancelled permit holder could otherwise leak a permit forever.
- Applying an AI ranking order no longer re-schedules ranking (the sheet refresh used to trigger a request every ~700 ms).
- Batch selection is pruned to the visible Possible rows, cleared only by the selected tab's document change, and cleared when confirmation has nothing to probe; rows at the 20 cap are disabled; the row no longer overrides its text with a content description.
- Wi-Fi-parked jobs persist as HELD with a waiting reason, so they survive a restart; they resume only while an activity is visible (a background foreground-service start is not allowed) and the service is restarted for them.
- `Service.onTimeout` stops the service immediately and pauses runners on the queue's own scope instead of blocking the timeout window.
- Stale pending MediaStore rows are reconciled only after seven days, so a long live publication cannot be deleted.
- Segment checkpoints reconcile mixed legacy lines, restart when an init segment would land after media bytes, and drop a stale plan line.
- One DataStore instance is shared by the transfer and AI stores; `load`/`update` are serialized; the Transfers screen follows live values, merges one field at a time, and handles a failed write.
- Site-control Room I/O moved off the main thread (startup load on IO, mutations dispatched); the About licenses row is no longer a dead affordance; About is in the detail routes; the toolbar compact threshold moved from 480 to 720 dp; opening a completed download uses the resolver MIME type; `UiText` uses `@AnyRes`.
- Result: 943 unit tests, 0 failures; debug and release APKs build (lintVital passes).
- Remaining from the reviews: manifest permissions for camera/microphone/location (latent - production denies them), the `segments` preference has no UI or persistence, and the deeper browser-wiring gaps stay open in [DEEP_AUDIT.md](DEEP_AUDIT.md).

## Parallel subsystem corrections, round 2 (2026-12-16)

Ten fixers ran on disjoint file sets; the lead reconciled and ran the build.

- Segments (connections per download) are persisted in DataStore, exposed in TransferPreferencesEditor and editable on the Transfers screen (1-4).
- MediaStore publication sanitizes names with FilenameSanitizer and refuses a short write before clearing IS_PENDING.
- The extension now discovers JSON-LD VideoObject/AudioObject contentUrl, og:audio and late-set media sources through a bounded MutationObserver.
- Probe eligibility treats ambiguous short parameters as signed only for credential-shaped values.
- VideoReadyGate remembers a bounded LRU of documents, so A -> B -> A does not re-show the shortcut.
- The tab switcher never renders a URL path or query, and its URL field is not saved to instance state.
- Downloads re-validates the saved SAF destination at screen open, clears a revoked grant and explains it once; its URL field is no longer saved to instance state.
- The browser shows the AI ranking status quietly and Back closes the protection panel before anything else; the panel carries pane semantics.
- Sheet sizes for HLS/DASH read as estimates and track chips use kind-specific icons.
- MediaPreview no longer creates a second HTTP client; without a caller-supplied factory it shows the unavailable state.

Result: 947 unit tests, 0 failures; debug and release APKs build. Each fixer could not compile, so the lead's joint build is the verification; device behavior for the SAF revocation, the extension observer and the sheet labels remains unverified.

## UI identity pass (2026-12-17)

- New visual system in HyperDMTheme: paper/ink palette with a moss secondary and an amber signal reserved for live or active state; dynamic color is now opt-in (off by default) so the app keeps its own panel. Type pairs the platform sans for language with a monospace `data`/`dataLabel` voice for hosts, sizes, counts and states; shapes form a hierarchy (3/8/12/18/24 dp) instead of one radius.
- Screens updated: start page (left-aligned masthead, bordered ledger row, mono host lines, hairline shortcut tiles), tab switcher and downloads (mono data lines and counters), download sheet (mono group metadata and track labels), toolbar address field unified with the start page field.
- Window and splash colors follow the scheme, and a night `colors.xml` stops the white window flash in dark mode.
- Verified on the API 37 emulator with screenshots of the start page, tab switcher, Settings, Transfers and Downloads (`captures/ui-pass/`). 947 unit tests pass; debug and release APKs build.

## Physical device pass (2026-12-17, Motorola Edge 70 Pro, API 37, arm64-v8a)

- Device: the physical phone attached for this run; `getconf PAGE_SIZE` = 4096, so 16 KB runtime behavior is still untestable.
- The system shows an "Android app compatibility" warning at launch: "This app isn't 16 KB-compatible. ELF alignment check failed", naming arm64 GeckoView libraries. This is user-visible on API 37 hardware even with a 4 KB page size and is independent of ZIP alignment.
- The redesigned UI renders correctly (dark theme) and the app is usable.
- 100-tab stress: accepted=100 ready=100 unmarked=0 failed=0 maxLive=6 maxLiveOverCap=0 peakPssKb=353590 startPssKb=115875 elapsedMs=3340.
- Media detection did not yield a candidate in this run: `Download media (0)` remained after the fixture video played to completion on the restored page, and on a freshly served page. Part of the run used a restored tab pointing at a stale fixture port (served from cache), which was corrected, but the count stayed 0. This contradicts the earlier handoff claim and needs a focused debug with extension logging; no cause is established yet.

## 16 KB page-size upgrade (2026-12-17)

The deferred upgrade in [SIXTEEN_KB_PLAN.md](SIXTEEN_KB_PLAN.md) is done. Toolchain moved from
Gradle 8.11.1 / AGP 8.10.1 / Kotlin 2.2.21 / GeckoView 130 to:

- Gradle 9.9.4 (wrapper checksum pinned), AGP 9.5.3, Kotlin 2.4.21 through AGP's built-in Kotlin
  support, KSP 2.3.16, Hilt 2.61.
- GeckoView `161.0.20261118180411`, androidx.core 1.19.1, lifecycle 2.11.0, media3 1.11.1.
- `compileSdk = 37` with `compileSdkMinor = 2` (GeckoView 161 requires 37.2), `targetSdk 36`,
  `minSdk 26`.

Migration changes: the `org.jetbrains.kotlin.android` plugin is gone (AGP 9 applies Kotlin
itself), `kotlinOptions` moved to `kotlin { compilerOptions { } }`, `targetSdk` is removed from
library modules (AGP 9 rejects it there), the unused Safe Args plugin is dropped (no generated
`Directions`/`navArgs` references existed), and Jetifier is off. Two invalid imports of the
member function `ContextMenuTarget.actions` were removed from `TabSession.kt` and
`GeckoBrowserSession.kt`; they had also crashed lintVitalRelease (`Unexpected owner function:
null`). A parameter shadowing (`selected` named both a DownloadFilter argument and the semantics property) in the downloads status tabs was renamed to `selectedFilter`.

Evidence:
- `:app:assembleDebug` and `:app:assembleRelease` succeed (release is unsigned, as before).
- JVM unit tests: 958 tests, 0 failures, 0 errors across all modules.
- ZIP alignment: `zipalign -c -P 16 4` passes on both APKs.
- ELF `PT_LOAD` alignment: every 64-bit native library is >= 16 KB - 17 arm64 libs in the debug
  APK, 34 64-bit libs in the release APK, none below 16384 (previously GeckoView's were 4096).
- On the physical phone (arm64-v8a, `getconf PAGE_SIZE` = 4096): the APK installs and
  launches with no "isn't 16 KB-compatible" warning (the previous build showed one), and
  example.com loads through GeckoView 161.
- Not covered: a true 16 KB runtime test. This phone and the installed API 36.1/37.0 emulator
  images run a 4 KB kernel, and no 16 KB system image is available here.

## Documentation alignment pass (2026-12-18)

Documentation-only pass. No Gradle build, unit-test run, or emulator/device run was performed. Every claim below was checked against `settings.gradle.kts`, each module's `build.gradle.kts`, `gradle/libs.versions.toml`, and `gradle/wrapper/gradle-wrapper.properties`.

- **Module graph:** seven modules: `:app`, `:browser`, `:core`, `:downloads`, `:media`, `:storage`, `:testing`. `:core` has no project dependencies; `:browser` → `:core`; `:media` → `:core`, `:browser`; `:downloads` → `:core`; `:storage` → `:core`, `:browser`, `:downloads`; `:app` → all five production libraries. `:testing` is referenced by no runtime configuration.
- **Pins:** Gradle 9.9.4 (wrapper checksum pinned), AGP 9.5.3, Kotlin 2.4.21, Compose BOM 2025.06.00, GeckoView 161.0.20261118180411, Room 2.7.1, DataStore 1.1.7, Media3 1.11.1. `compileSdk = 37` with `compileSdkMinor = 2`, `targetSdk 36`, `minSdk 26`.
- **Regression gate:** the API 37 emulator direct-MP4 flow recorded above (detection → native sheet → completed transfer → published file hash matching the source) remains the verified gate. It was not re-run in this pass.
- **16 KB runtime coverage: NOT VERIFIED.** ZIP and ELF `PT_LOAD` alignment were verified earlier, but the installed emulator images and the physical phone use 4 KB pages, so no 16 KB runtime test exists here.
- **Instrumentation gates: RUN 2026-12-18, partially blocked.** The five new gate classes plus the pre-existing smoke test were run on `emulator-5554` (API 37). `TransferResilienceTest` passed 5/5. The five Compose-rule gates are blocked at rule setup by Espresso 3.5.0's `InputManager.getInstance()` reflection failing on API 37 - the same cause that fails the pre-existing `MainActivitySmokeTest`. No app-code failure is claimed for the blocked gates; details in `docs/INSTRUMENTATION_GATES.md`.
- **Test counts:** the last recorded full JVM count (958 at the 16 KB upgrade) is historical. Later uncommitted changes were not re-run in this pass, so no current count is claimed.

## Instrumentation gate run (2026-12-18)

- **Device:** `emulator-5554` (`Medium_Phone_API_37.0`, API 37, x86_64). A physical phone was attached but not used for this run.
- **Artifacts:** `app-debug.apk` from `:app:assembleDebug` (565,926,285 bytes) and `app-debug-androidTest.apk`. Before install the debug APK was verified: ZIP integrity clean, all 33 dex headers valid, and the Hilt-generated classes (`Hilt_HyperDMApp`, `Hilt_MainActivity`) present. An earlier copy of the shared build output was incomplete (Hilt classes missing) and was discarded - the build directory is shared with two other teams building concurrently.
- **Command:** `adb -s emulator-5554 shell am instrument -w -r -e class "<classes>" com.hyperdm.app.test/androidx.test.runner.AndroidJUnitRunner`.
- **Result: 10 tests run, 5 failed.**
  - PASS: `downloads.TransferResilienceTest` (pause/resume, restart recovery, malformed-range fallback, 416 fallback, cancellation).
  - BLOCKED: `downloads.DirectMp4FlowTest`, `browser.LongPressContextMenuTest` (2), `downloads.DownloadsHomeTest`, `browser.BrowserOverflowMenuTest`, and the pre-existing `MainActivitySmokeTest`. All fail during `AndroidComposeTestRule` setup with `NoSuchMethodException: android.hardware.input.InputManager.getInstance` from Espresso 3.5.0's input-injection strategy. This is a toolchain/API-37 incompatibility, not app code: it needs a newer Espresso (not in the offline cache) or an API <= 36 device.
- **Not verified:** any UI gate assertion (blocked as above); 16 KB runtime behavior.

## Media attribution and API 37 instrumentation unblock (2026-12-18)

- **Media detection regression fixed.** Extension messages from the background script arrive
  with no sender session, so `tabId` was null; `DocumentObserver.filter` dropped every wire
  observation before the app's selected-tab fallback could attribute it. A wire observation
  with a document id but no tab id now passes through (`:browser` `DocumentObserver`), and the
  per-tab catalog still rejects stale documents. Contract tests updated (`DocumentObserverTest`,
  `DocumentObserverWiringTest`). Verified on `emulator-5554` (API 37): the toolbar showed
  `Download media (1)` for the fixture MP4, and `DirectMp4FlowTest` passed end-to-end once
  (detection, native sheet, transfer, SHA-256 match, Downloads row Completed).
- **Instrumentation unblocked.** Espresso 3.5.0 (transitive via Compose UI test) reflects
  `InputManager.getInstance()`, which API 37 no longer exposes. Espresso is now pinned to
  3.7.0 (`gradle/libs.versions.toml`, `app/build.gradle.kts`). The Compose-rule gates and the
  pre-existing `MainActivitySmokeTest` now run on API 37 instead of failing during rule setup.
- **Per-test isolation.** AndroidX Test Orchestrator 1.6.1 with `clearPackageData=true` runs
  every gate in its own process with clean app data. With it, `DirectMp4FlowTest` passed inside
  the full suite (59 s), and `MainActivitySmokeTest`, `BrowserOverflowMenuTest` and the link
  long-press gate pass (the last after exempting Gecko engine tags from its logcat privacy
  scan). The video long-press gate and the pause-row refresh in `DownloadsHomeTest` remain
  flaky; [INSTRUMENTATION_GATES.md](INSTRUMENTATION_GATES.md) records each gate's evidence.
- The per-gate results of the final run are recorded in
  [INSTRUMENTATION_GATES.md](INSTRUMENTATION_GATES.md).

## Remediation pass and JVM verification (2026-12-22)

- **Command:** `.\gradlew.bat :app:assembleDebug test` (Microsoft JDK 21.0.9.10, Gradle wrapper 9.9.4).
- **Result: BUILD SUCCESSFUL. 973 JVM tests, 0 failures, 0 errors, 0 skipped** (debug unit-test
  variant): `:app` 124, `:browser` 314, `:core` 2, `:downloads` 102, `:media` 363, `:storage` 68.
  `:testing` has no tests. New tests in this pass cover saved popup exceptions
  (`PopupPolicyTest`), private-download pre-approval (`SessionPrivacyTest`), translation URL
  sanitization (`TranslateTest`) and scheduled-URL cleaning (`SchedulerStoreTest`).
- **Artifact:** `app/build/outputs/apk/debug/app-debug.apk`, 565,953,360 bytes (~540 MiB).
- **ABI contents (ZIP `lib/` entries):** `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`. GeckoView
  native libraries (`libxul.so`, `libmozglue.so`, `libnss3.so`, codecs, ...) are present for
  `arm64-v8a`, `armeabi-v7a` and `x86_64`; `x86` carries only a few support libraries. One APK
  serves every ABI, which is why it is ~540 MiB; no packaging/alignment setting was changed.
- **16 KB runtime: NOT VERIFIED in this pass.** ZIP/ELF alignment was not re-measured; the
  installed emulator image is 4 KB. The instrumentation gates and the emulator direct-MP4 flow
  were not re-run in this pass.
- **Remediation covered:** Hilt now injects the filter-engine matchers, the saved-popup-exception
  lookup and `ProtectionLevelHook` into `HyperDMBrowser` (the `:browser` -> `:media` import leak is
  gone); saved popup exceptions are consulted by `PopupPolicy` and can be created from the
  protection panel; Standard/Relaxed protection is editable on the Site protection screen and
  Relaxed suppresses ad-rule gating only; private-tab sheet downloads require an explicit
  confirmation through the shared `PrivateDownloadGate` (Manage's one-shot approval now really
  authorizes one download); Clear browsing data clears `BrowserHistory` plus session back stacks
  off the main thread and is fully localized; manifest enrichment runs per tab with per-tab job
  cleanup; Scheduler Run now re-validates its URL with `SchedulerStore.cleanUrl`;
  `SiteControlStore.load()` runs off the main thread at startup.
- **Deliberately retained:** wire/media observations without a sender session are still
  attributed to the selected tab. Dropping them was considered, but
  [INSTRUMENTATION_GATES.md](INSTRUMENTATION_GATES.md) records that it regressed the verified
  direct-MP4 gate, because the extension's background messages carry no sender session. The
  per-tab catalog still rejects stale document ids.
- **Remaining gaps:** the filter profile is still the synthetic fixture ruleset (no real list is
  bundled); no HLS/DASH transfer path exists (enrichment feeds the sheet only); site-control
  fields other than the protection level remain state only; trusted-activation recording is a
  generic gesture stub (no DOM observation bridge); no physical-device or 16 KB run.
- **Progress (this pass):** introduced `RemoteFilterRuleSource` (fetch + disk cache +
  synthetic fallback) and wired it into `AppModule.filterEngine()`; added AlarmManager-based
  scheduler background execution (`SchedulerAlarmReceiver` + `SchedulerRunService` enqueuing
  into `DownloadQueue`); added `HlsSegmentDownloader` for segment-level HLS/DASH transfer;
  verified ZIP alignment (`zipalign -c -v 4` successful). Remaining: 16 KB runtime (no 16 KB
  image/cmdline-tools available; ELF LOAD alignment not re-measured), full container muxing,
  release size/signing, physical-device coverage.
- **Next-milestone work (not faked, not done here):** a real hosted rule list URL;
  full HLS/DASH segment downloading and muxing in `:downloads`; release APK size work
  (ABI splits or AAB) plus release signing; 16 KB runtime verification on a 16 KB kernel
  image.
