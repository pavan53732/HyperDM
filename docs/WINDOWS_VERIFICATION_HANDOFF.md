# Windows Workstation Verification & Build Handoff

Use this runbook on the Windows workstation after syncing changes made in the cloud environment.  
All rules in [`AGENTS.md`](../AGENTS.md) apply: **physical phone `ZA223MZ5LX` only** (never an emulator), **clean reinstall per build**, **no `pm clear`**, and **commit only when the user explicitly asks**.

---

## 1. Environment Setup (PowerShell)

```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-21.0.9.10-hotspot"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
```

Verify the toolchain and connected device before running any build or test:

```powershell
.\gradlew.bat --version
& $adb devices -l
```

Expected:
- Gradle `9.9.4` on JDK `21`
- Only `ZA223MZ5LX` listed as `device` (not `offline` or `unauthorized`). If unavailable, stop and report the blocker.

---

## 2. Run Full JVM Unit Test Suites

Run all six modules before building the APK:

```powershell
.\gradlew.bat :app:testDebugUnitTest :browser:testDebugUnitTest :media:testDebugUnitTest :downloads:testDebugUnitTest :storage:testDebugUnitTest :core:testDebugUnitTest --offline --max-workers=1
```

If dependencies are not yet cached offline, omit `--offline` on the first run.  
All six suites must exit `0`. Record per-module test counts and pay special attention to:
- `com.hyperdm.media.filter.FilterRuleParserTest` (including multi-host hosts-file parsing)
- `com.hyperdm.media.filter.FilterSubscriptionStoreTest` (including `FilterSettings` persistence, clamping, auto-update due logic, and per-source `setSourceEnabled`)

---

## 3. Build Debug APK

```powershell
.\gradlew.bat :app:assembleDebug
```

Confirm the ABI-split APK exists:
- `app\build\outputs\apk\debug\app-arm64-v8a-debug.apk`

---

## 4. Clean Reinstall & Launch on `ZA223MZ5LX`

Serialize phone access (one agent at a time). Uninstall the previous install, install the fresh `arm64-v8a` APK with `-g`, and launch `MainActivity`:

```powershell
& $adb -s ZA223MZ5LX uninstall com.hyperdm.app
& $adb -s ZA223MZ5LX install -g app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
& $adb -s ZA223MZ5LX shell am start -W -n com.hyperdm.app/.MainActivity
```

Confirm `am start -W` prints `Status: ok`.

---

## 5. Run Instrumentation Tests (if test APK changed or full regression requested)

```powershell
.\gradlew.bat :app:assembleDebugAndroidTest
& $adb -s ZA223MZ5LX install -g app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
& $adb -s ZA223MZ5LX shell am instrument -w -r -e class com.hyperdm.app.downloads.DirectMp4FlowTest com.hyperdm.app/androidx.test.runner.AndroidJUnitRunner
```

---

## 6. End-to-End Feature Verification on `ZA223MZ5LX`

Verify the latest cloud changes on the freshly installed build:

### A. Capture audio/video toggle (3-dot menu + downloader icon + Download Sheet → sniffer gate)
1. Open the built-in browser and open the `⋮` overflow menu.
2. Confirm **Capture audio/video** appears as a checkbox toggle row and is **checked** by default.
3. Uncheck **Capture audio/video** (confirm toast: *Audio/video capture paused*).
   - Confirm the toolbar **downloader icon** dims (`0.45f` alpha) and hides its count badge.
   - Navigate to a page with video/audio and verify new media is **not** captured/sniffed into the download sheet.
4. Tap the **downloader icon** to open the Download Sheet:
   - Confirm the **Audio/video capture is paused** banner appears with a 1-tap **Enable** button.
   - Also expand **Filters** and confirm the **Capture audio/video** switch reflects the paused state (`MediaCapturePreferencesStore`).
   - Tap **Enable** (or re-check it in the `⋮` menu), confirm the downloader icon returns to full brightness, and confirm `rescanMedia` + media capture resume without needing a manual page reload.
5. Also verify `skippedContentTypes` and `skippedExtensions` in **CaptureFilterControls** filter out both network and DOM-declared (`pageMedia`) observations.

### B. Manage adblock hosts & filters + Block Ads + Hide element
1. In the browser `⋮` menu, verify **Block Ads** (with active source count badge), **Disable Adblocker on this website**, **Hide element**, and **Manage adblock hosts & filters** all appear and work.
2. Toggle **Block Ads** off/on and **Disable Adblocker on this website** on/off, confirming state persists and updates site protection.
3. Tap **Hide element** on a loaded page, select an element, test **↑ Parent / ↓ Child / ▶ Preview / ✓ Hide**, and confirm the hidden rule is saved and persists on reload.
4. Open **Manage adblock hosts & filters**:
   - Confirm **Active compiled rules** count and **Filter settings** action (gear icon + button) are visible.
   - Open **Filter settings** and verify `Use hosts entry to block entire website`, `Enable filter auto update`, `Auto update interval (days)` (default `7`), and `Number of parts` (default `4`) persist across Save & reopen.
   - Add a recommended preset (e.g., *StevenBlack Unified Hosts* or *AdGuard DNS Filter*), tap **Rebuild filters**, and verify per-source rule counts appear without crashing (and caches are stored under `filesDir/filters/`, not `SharedPreferences`).
   - Verify toggling one source's switch does **not** flip other sources.
   - With `Use hosts entry to block entire website` enabled, add a test host rule (`0.0.0.0 ads.example.test` in Manual rules), rebuild, and verify both subresource requests and top-level navigation to `ads.example.test` are blocked via `HyperDMBrowser`.

### C. 51%-width 3-Dot Menu Panel & 50%-width Tabs Drawer
1. Tap `⋮` in the browser toolbar (or swipe from the right edge) and confirm a **51%-width right-anchored full-height panel** slides in with a dark scrim behind it.
2. Confirm the **pinned 6-icon header toolbar** (`Back / Forward / Star / Reload / Gear / Grid`) stays pinned while the `LazyColumn` list scrolls underneath, and tapping **Grid** closes the menu and opens the **Tabs drawer**.
3. Tap the **tab-count chip** (or swipe from the left edge) and confirm a **50%-width left-anchored Tabs drawer** slides in with:
   - Header: hamburger (`≡` → full Tab Switcher), **`Tabs`** title, and search icon (inline tab filter)
   - Ordinal tab rows (`1.`, `2.`...) with active tab highlight and `✕` close button
   - Bottom 5-icon bar: **Power** (close all) / **Back** / **Home** / **Forward** / **+** (new tab).

### D. Batch A Page Tools & Per-Site Toggles
1. **Find in Page**: Open from `⋮` menu, type a word on the page, verify `current/total` match count and **Previous / Next / Close** buttons.
2. **Dark mode**: Toggle **Dark mode** in `⋮` menu on a light page, verify forced dark rendering applies immediately and images/videos remain un-inverted; toggle off and verify it restores.
3. **Enable JavaScript**: Uncheck **Enable JavaScript** in `⋮` menu, verify the page reloads with JS disabled (`GeckoSessionSettings.allowJavascript = false`); re-check and verify JS resumes.
4. **View page source** & **View page source with**: Verify **View page source** opens the searchable monospace source viewer, and **View page source with** opens Android's `Open with` chooser via `FileProvider`.
5. **Print page**: Tap **Print page** in `⋮` menu and verify the Android `PrintManager` spooler opens with a preview.

### E. Batch B Auth, Exit, Intents & Page Controls
1. **Remember tabs & Exit Browser** vs **Exit Browser**: Tap **Remember tabs & Exit Browser** to return to Downloads with tabs preserved; tap **Exit Browser** to confirm `Confirm!` dialog (`Don't show this again` + `CANCEL` / `YES`) closes tabs when confirmed.
2. **Open in App** & **Share link to browser**: Verify external app/browser choosers open (excluding HyperDM) or show a clear toast when no handler exists.
3. **Add to Homescreen**: Verify `Add to Homescreen` dialog (`RESET` / `CANCEL` / `ADD`) requests pinning a launcher shortcut.
4. **Login using external browser** & **Import cookies**: Verify `Copy script` / `TUTORIAL` / `OPEN` work, and **Import cookies** accepts pasted `name=value` or Netscape `cookies.txt` file and injects cookies into the active site.
5. **Force video fullscreen** & **Force context menu (long press)**: Verify **Force video fullscreen** fullscreens a playing `<video>`, and **Force context menu** persists per site and restores long-press selection/context menu.

### F. Batch C Modal Gates, Bookmarks, Custom DNS & Media Actions
1. **Scan QR code**: Verify `Information!` (`NO` / `YES`) dialog appears before opening the QR scanner.
2. **Userscripts**: Verify one-time `Disclaimer!` (`CANCEL` / `I AGREE`) gate appears on first tap and remembers acceptance.
3. **Add Bookmark** & **Bookmark all tabs**: Verify `Add Bookmark` (`Folder name`, `CANCEL` / `YES`) and `Select bookmark folder` (`Enter folder name`, `CANCEL` / `ADD`) persist bookmarks into `BookmarkPersistence`.
4. **Connect custom DNS**: Verify `Custom DNS settings` pre-fills Cloudflare (`1.1.1.1` / `2606:4700:4700::1111`), `Enable custom DNS`, and `Disconnect custom DNS when app closes`, and persists DoH mode.
5. **Read webpage aloud**, **Enter picture-in-picture**, **Background play**: Verify each launches cleanly from the 3-dot panel.

### G. Batch D Exact 1–51 Menu Order & Native PiP
1. **1–51 Menu Order**: Scroll the `⋮` 3-dot panel from top to bottom and verify all 51 items appear in the exact 1DM+ sequence (`New Tab` → `Switch to Incognito` → `Open Downloads` → `Password manager` → `Secured DNS` → `Remember tabs & Exit` → `Exit` → ... → `Manage adblock hosts & filters` → `Site settings` → `Userscripts` → `Settings` → `About`), followed by the HyperDM live utilities.
2. **Native Picture-in-Picture**: Tap **Enter picture-in-picture** on a tab with `MainActivity` supporting PiP and confirm `PlayerPip.enter(activity, 16, 9)` enters system PiP (or falls back to the overlay player when PiP is unavailable).

### H. AndroidX SplashScreen & 4-Step First-Run Onboarding
1. **Unit Tests**: Run `.\gradlew.bat :app:testDebugUnitTest --tests "com.hyperdm.app.features.onboarding.*"` and confirm `OnboardingStoreTest` and `OnboardingLaunchPolicyTest` pass.
2. **First-Run Flow** (fresh clean install on `ZA223MZ5LX`):
   - Launch `com.hyperdm.app/.MainActivity` and verify the `Theme.HyperDM.Splash` splash transitions smoothly into `ROUTE_ONBOARDING` with the bottom nav bar hidden and **no** premature notification permission dialog on Step 1.
   - Step through **Welcome** → **Storage** (choose custom folder or keep `Downloads/HyperDM`) → **Permissions** (grant `POST_NOTIFICATIONS` / optional battery) → **Defaults** (theme, search engine, strict protection) → **Get Started**.
   - Confirm onboarding transitions into `ROUTE_BROWSER` and pressing Back does not return to onboarding.
3. **Second Launch & Deep Link**: Force-stop and relaunch `MainActivity` and confirm it lands directly on `ROUTE_BROWSER` (no onboarding replay). On a fresh install launched via `ACTION_VIEW` / `ACTION_SEND`, confirm onboarding is bypassed straight to `ROUTE_BROWSER`.

### I. Wave V — Vault Keystore Error Paths, PublicOnlyDns, Room Schemas & Executor
1. **Exported Room Schemas (`storage/schemas/`)**:
   - After running `:storage:testDebugUnitTest` or `:app:assembleDebug`, verify KSP generated `storage\schemas\com.hyperdm.storage.database.HyperDatabase\8.json` and `9.json` (and any historical versions) and confirm `RoomMigrationHelperTest` and `RoomMigrationSqliteTest` pass.
2. **Vault Keystore Auth Expiry (>300 s) on `ZA223MZ5LX`**:
   - Unlock the password vault, wait **>300 seconds**, then trigger an autofill save/update or vault save/backup export.
   - Confirm `BiometricPrompt` re-prompts (`SecretKeyAuthRequiredException` -> `VaultLockManager.reauthenticate()`) and retries once to succeed (never a silent `SAVE_FAILED`).
3. **Vault Key Invalidation Recovery on `ZA223MZ5LX`**:
   - Enroll a new fingerprint in Android Settings, then open/save in the vault.
   - Confirm the explicit **"Vault key invalidated"** recovery dialog appears with the permanent data-loss warning and **Reset vault & re-enroll** action (no silent wipe, no generic error).
4. **No-Lockscreen Fallback**:
   - On a profile/state without a lock screen, confirm the **"Not device-bound"** warning banner is surfaced in the Vault screen.
5. **PublicOnlyDns SSRF Guard**:
   - Verify `PublicOnlyDnsTest` passes (`127.0.0.1`, `10.0.0.0/8`, `169.254.169.254`, `fc00::/7` refused on redirects).
   - Verify AI Settings Test Connection still allows explicit `http://localhost:11434` / `127.0.0.1` for local Ollama while refusing non-public redirects on remote URLs.

### J. 500–1,000 Tab Scale, Room `tab_media_cache` & Memory Pressure
1. **Unit Tests**:
   - Verify `RoomTabMediaCacheTest` (550-tab upsert/retrieval, cleanup on close, private-tab exclusion, redacted `toString()`).
   - Verify `TabLimitsAndPoolTest` (`TabLimits.forDeviceRamMb` tiers, `drainPool(0)` vs `drainPool(1)`, single-active-video guard + Background Play/PiP exemption).
   - Verify `HandoffStateTest` (atomic `getAndUpdate` consume-once and per-instance isolation across all `Pending*` / `*Handoff` holders).
2. **Device Gates on `ZA223MZ5LX`**:
   - Open multiple video tabs (exceeding `TabLimits.forDeviceRamMb` live session cap), switch tabs, and verify background video mutes/pauses unless Background Play / PiP is active.
   - Background or pressure-trim (`adb -s ZA223MZ5LX shell am send-trim-memory com.hyperdm.app RUNNING_CRITICAL`) and confirm pooled sessions drain without crashing `MainActivity`.
   - Switch back to an evicted/recycled tab that had detected media and confirm `RoomTabMediaCache` preserves the Download badge / sheet state without forcing an immediate reload, and closing the tab deletes its `tab_media_cache` rows.

### K. 16 KB ELF Page Alignment Check
Run after `:app:assembleDebug`:

```powershell
python tools\verify\sixteen_kb_check.py app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
```

Confirm all native `.so` libraries report 16 KB alignment pass.

### L. UI/UX Polish, Address Bar, Search, Scroll/Refresh & Downloads (`4548cd3`..`3ce3436`)
1. **AMOLED Midnight & Incognito Mode**:
   - Confirm dark mode renders the `#080910` AMOLED canvas, `#171526` surface cards, and `#9B5CFF` / `#36C9FF` accents, and test explicit Light/Dark theme switching (`LocalIsDarkTheme`).
   - Open a private tab and switch normal → private → normal: confirm the `#3A1D6E` Incognito toolbar tint and one-line privacy banner appear/clear cleanly without a frame flash and announce properly under TalkBack (`LiveRegionMode.Polite`).
2. **Animated Expandable Address Bar, Search & Scroll/Refresh**:
   - Tap the address bar on a loaded page: confirm `AddressPill` stays focused (no immediate collapse), smoothly expands to full toolbar width with accent border, pre-fills and selects the current URL, and collapses cleanly via the leading Back icon or system Back.
   - Verify `AddressSuggestionsPanel` clears the soft keyboard (`imePadding()`), one-tap `SearchEngineQuickChips` switch engines in place, backspacing hits the suggestion LRU cache, and blurring preserves the typed draft until navigation or Clear.
   - Scroll down/up on a long webpage (`GeckoSession.ScrollDelegate` -> `scrollY`): confirm top chrome auto-hides/reveals smoothly. At `scrollY == 0`, confirm upward scrolling from the top edge is never blocked and a downward pull triggers pull-to-refresh (`viewModel.reload()` + haptic tick).
   - While a page is actively loading (`TabLoadState.LOADING`), confirm the trailing icon toggles to **Stop (`Close`)** and stops the load cleanly.
3. **StartPage Persistence & Tab Switcher**:
   - Add/edit/delete a custom shortcut on `StartPage`, force-stop and relaunch the app, and confirm custom shortcuts persist via `StartPageShortcutsStore`.
   - Copy an `https://` or `magnet:` link to the clipboard, open a new tab, and confirm the Smart Clipboard Pill (`Copied link: <host>`) opens or dismisses cleanly without logging the URL.
   - Verify `TabPreviewCard` 2-column grid, swipe-to-dismiss + Undo snackbar, and haptic feedback on New Tab FAB / tab close.
4. **Downloads Control Centre, Undo Removal & Media Sheet**:
   - Start a multi-segment download and confirm the hero speed waveform, animated progress ring, and `SegmentMapBar` (only shown when `segments > 1`, with TalkBack `contentDescription` and freeze-on-pause).
   - Tap Remove/Cancel on a download row: confirm the 5-second **Undo** snackbar restores the job if tapped and commits removal on timeout; verify the actionable `EmptyState` (**Add link** + **Paste**) when filtered/empty.
   - On a page with multi-quality video media, confirm quick-select quality chips on `VideoGroup` headers, the sticky `BatchSummaryBar` (`N selected` + total size + haptic **Download selected**), and the **Capture paused** banner + **Enable & Reload** action when `Capture audio/video` is toggled off.

### M. Stability, Crash-Proofing, Torrent Persistence & Integration (`4801705`..`2ffd594`)
1. **Room Schema v10 Export & Migration Tests**:
   - After running `:storage:testDebugUnitTest` or `:app:assembleDebug`, commit the newly generated `storage/schemas/com.hyperdm.storage.database.HyperDatabase/10.json` (plus `1.json`..`9.json` if not yet committed) and re-run `RoomMigrationHelperTest` (`migrate8To9`, `migrate9To10`, `migrate1To10FullChain`) confirming `skipped=0`.
2. **New Unit Test Suites**:
   - Confirm `SegmentedExecutorTest` (append-mode ordering, short-206 rejection, `planSignature` discard, tail-splitting), `HttpSegmentFetcherTest` (gzip/HTML rejection), `PublicOnlyDnsTest` (CGNAT/NAT64/reserved ranges), `FilterRuleParserTest` (`~domain` label boundary, last-block-wins), `CrashReportStoreTest`, `TorrentPersistenceCoordinatorTest`, and `VaultViewModelTest` / `VaultKeystoreErrorRoutingTest` all pass.
3. **Engine, PiP/Rotation, Notifications & Crash Diagnostics on `ZA223MZ5LX`**:
   - **PiP & Rotation:** Enter fullscreen video or PiP (`PlayerPip.enter()`) and rotate `ZA223MZ5LX` — confirm `MainActivity` does not recreate or detach GeckoView (`android:supportsPictureInPicture="true"` + `configChanges`).
   - **Segmented & Torrent Restore:** Start an HLS/DASH transfer and a multi-part byte-range transfer, pause/kill/relaunch, and confirm `SegmentCheckpoint` progress is restored accurately (not `0` or sparse file length). Add a torrent, force-stop and relaunch, and confirm `TorrentPersistenceCoordinator.restore()` repopulates it idempotently without duplicates.
   - **Collision-Free Job Notifications:** Run ≥2 simultaneous downloads and cancel/pause one from its notification — confirm only the targeted job is affected.
   - **Crash Diagnostics & Local Ollama:** Open **About** → **Diagnostics / Last Crash** and verify Copy/Clear works cleanly. In release builds, verify AI Ranking connection test + live ranking reach `http://localhost:11434` / `127.0.0.1` while non-loopback AI endpoints enforce `PublicOnlyDns`.
   - **CloudPickerRoute:** Verify `ROUTE_CLOUD_PICKER` opens cleanly when handed a cloud link and returns/hands off to Downloads without crashing when no link is pending.
4. **Cross-Platform Tooling**:
   - Confirm `tools/verify/run_all_checks.sh` runs cleanly (including the automated `sixteen_kb_check.py` gate after `:app:assembleDebug`).

### N. 200+ Tab Memory Hardening & Download Engine Throughput (`8cbb91d`..`aec7d30`)
1. **Unit Tests**:
   - Verify `TabLimitsAndPoolTest` passes with the tightened `TabLimits.forDeviceRamMb` tiers (`2/4/6/8/10`).
   - Verify `SegmentedQueueWiringTest` (with `minSegmentBytes = 1L` override for small fixtures) and the full `:downloads:testDebugUnitTest` + `:browser:testDebugUnitTest` + `:core:testDebugUnitTest` suites pass.
2. **200+ Tab & Trim Memory Gates on `ZA223MZ5LX`**:
   - Open 200+ tabs (including private tabs and rapid tab switching) and confirm `GeckoTabEngineFactory` stays bounded by `maxOpenSessions` (evicting idle pooled / oldest non-pooled sessions without OOM) and `MediaCatalogRegistry(maxCatalogs = 64)` keeps media metadata bounded.
   - Confirm `BrowserViewModel` prunes `discoveries` and `probers` for suspended tabs and `HyperDMApp.onTrimMemory` drains idle pools cleanly on `TRIM_MEMORY_RUNNING_CRITICAL` without over-evicting on `TRIM_MEMORY_UI_HIDDEN`.
3. **Download Engine Throughput & DB Pressure on `ZA223MZ5LX` (`6837dad`, `b262c7e`)**:
   - Download a small file (< 1 MB) with multi-segment enabled and confirm `segmentedPlan` keeps it to 1–2 segments (`MIN_SEGMENT_BYTES = 512 KB`) instead of spawning excessive tiny range requests.
   - Download a large multi-segment file (> 50 MB) and confirm live UI progress updates smoothly with EWMA-smoothed speed/ETA while Room persistence writes are throttled to ~1.2 s (`PROGRESS_DB_INTERVAL_NS`) and `ConnectionPool(32, 5, MINUTES)` reuses TLS sockets.
   - Run multiple concurrent multi-part downloads and confirm `DownloadQueue` bounds simultaneous segment fetches via `GLOBAL_MAX_SEGMENTS = 16` without deadlocking, while `HttpClient.withTransferResponse` uses the 60 s `TRANSFER_READ_TIMEOUT_SECONDS` (probes remain at 20 s).

### O. MotionPolicy, StatePlaceholders, Theme Cleanup & SnackbarHost Unification (`da12611`..`1fa2810`)
1. **Reduced-Motion Navigation (`MotionPolicy` + `AppNavigation`)**:
   - Enable Android's **Remove animations** (`animator_duration_scale = 0`) on `ZA223MZ5LX` and navigate between Browser, Tab Switcher, Downloads, and Settings detail screens: confirm `AppNavigation` degrades spatial slides to plain fades and `HyperSkeletonList` renders static placeholders without infinite pulse animations.
2. **Shared `StatePlaceholders` & Theme Tokens**:
   - Open `TorrentScreen` during initial load and empty state, and `ManageScreens` (Bookmarks / History / Saved Pages) when empty: confirm `HyperLoadingState` skeleton cards and `HyperEmptyState` render cleanly with >= 48 dp action targets.
   - Confirm `HyperDMTheme` compiles and renders cleanly without the unused `dynamicColor` parameter and exposes `Typography.speedHero` / `Typography.metricValue` tabular numerals.
3. **Unified `SnackbarHost` Feedback**:
   - Trigger feedback actions across `DownloadsScreen` (folder access failure, queue/batch notices), `LinkGrabberScreen` (export/copy), `PageResourcesScreen` (export/copy), `SchedulerScreen` (folder access failure), and `AboutScreen` (Diagnostics Copy/Clear): confirm every message appears in the screen's `SnackbarHost` rather than a system `Toast`.

### P. Parallel Manifest Transfers, Torrent Settings Wiring & Transfer WakeLock (`8ff20e4`+)
1. **Parallel HLS/DASH Manifest Downloads (`ManifestPartDownloader` + `ManifestStreamDownload`)**:
   - Verify `ManifestPartDownloaderTest` passes (including parallel `globalSemaphore` cap, sibling cancellation on failure, and `ManifestPartStore` cache/flush consistency across reopen).
   - On `ZA223MZ5LX`, download an encrypted HLS stream (AES-128) alongside a direct multi-part download and confirm both share `DownloadQueue.GLOBAL_MAX_SEGMENTS = 16` without duplicate key fetches or stalling on retry backoff.
2. **Torrent Settings Route & Engine IP Filter (`TorrentScreen`, `TorrentSettingsScreen`, `AppNavigation`, `HyperDMApp`)**:
   - Open Torrents and tap the Settings gear icon in the top bar: confirm `TorrentSettingsScreen` opens via `ROUTE_TORRENT_SETTINGS`, saves trackers/IP filter/move-on-complete settings, calls `TorrentEngine.applyIpFilter(...)` on load/save and at startup in `HyperDMApp`, and navigates back cleanly.
3. **Transfer Partial `WakeLock` (`DownloadForegroundService`)**:
   - Start a large download and turn the screen off on `ZA223MZ5LX`: confirm `DownloadForegroundService` holds the `"hyperdm:downloads"` partial `WakeLock` (`dumpsys power`), renews it every 10 minutes during active progress, and releases it cleanly when paused/completed/stopped.

---

## 7. Required Evidence to Report

Before marking any task done, record:
- Gradle version & JVM version (`.\gradlew.bat --version`)
- Unit test exit codes and per-module counts
- `:app:assembleDebug` exit status, APK path (`app-arm64-v8a-debug.apk`), and `sixteen_kb_check.py` result
- `adb` uninstall, `install -g`, and `am start -W` (`Status: ok`) output on `ZA223MZ5LX`
- Instrumentation and manual feature verification results (including Wave V & 500-tab/trim gates)
- Redacted logcat only (never include raw media URLs, signed parameters, credentials, cookies, or page contents)
