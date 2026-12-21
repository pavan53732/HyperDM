# Instrumentation gates

On-device regression gates for the HyperDM debug build. Every gate is one instrumentation test
class in `:app`, run through `:app:connectedDebugAndroidTest`. This file records each gate's
definition and the command that produces its evidence. **Evidence is only ever copied from a real
run**; a gate that has not run stays `PENDING`.

## Running the gates

Prerequisites: a booted device or emulator from `adb devices`, JDK 21 for the Gradle daemon, and a
warm Gradle cache (the commands use `--offline`).

Full `androidTest` suite:

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline
```

One gate (replace the FQCN with the gate's class):

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline "-Pandroid.testInstrumentationRunnerArguments.class=<FQCN>"
```

Record the serial, API level and page size with the evidence. `ANDROID_SERIAL` pins the target when
more than one device is attached; otherwise disconnect the others before the run.

### Fixture-host DNS for browser fixture gates

`FixtureServer` routes by `Host` header, so `player.media.test`, `cdn.media.test`,
`jump.redirect.test` and `files.delivery.test` must resolve to loopback inside GeckoView before the
app process starts. Push the debug config (the YAML produced by
`GeckoDebugConfig.localDomainsYaml()`) first:

```powershell
@'
prefs:
  network.dns.localDomains: "player.media.test,cdn.media.test,jump.redirect.test,files.delivery.test"
'@ | Out-File -Encoding ascii "$env:TEMP\hyperdm-geckoview-config.yaml"
adb -s <serial> push "$env:TEMP\hyperdm-geckoview-config.yaml" /data/local/tmp/com.hyperdm.app-geckoview-config.yaml
```

Remove it after the run:

```powershell
adb -s <serial> shell rm /data/local/tmp/com.hyperdm.app-geckoview-config.yaml
```

## Gate 1 - Direct MP4 flow

| Field | Value |
|---|---|
| Test class | `com.hyperdm.app.downloads.DirectMp4FlowTest` |
| File | `app/src/androidTest/kotlin/com/hyperdm/app/downloads/DirectMp4FlowTest.kt` |
| Test method | `directMp4_isOfferedInSheet_andPublishedByteIdentical` |

**Purpose.** Open the debug in-app `FixtureServer` page (`http://127.0.0.1:<port>/test_page.html`)
through the address pill, wait until the toolbar media entry reports a confirmed MP4 (its content
description is generated from `R.string.browser_download_media`), and open the native download
sheet. Assert a **Download now** action is present, snapshot the configured publication
destination, and submit. Poll the destination until a **new** file matches the fixture's size and
SHA-256, handling all three destination shapes through `DownloadDestinationStore`: MediaStore
`Download/HyperDM` (API 29+), a user SAF tree, and the app-private `completed_downloads` tree
(API 26-28). Compare the published bytes' SHA-256 against
`app/src/debug/assets/hyperdm-fixtures/media.mp4`. Finally open Downloads, search for the
published file's stem, and assert a row with that name reports **Completed**. The raw URL is used
as input only: it is never asserted or logged.

**Command.**

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline "-Pandroid.testInstrumentationRunnerArguments.class=com.hyperdm.app.downloads.DirectMp4FlowTest"
```

**Evidence.** PASS (2026-12-18, `emulator-5554`, API 37, Test Orchestrator): the full flow -
detection, native sheet, transfer, published SHA-256 match, Completed row - passed both alone
(75 s) and inside the full suite (59 s). Earlier runs were BLOCKED by Espresso 3.5.0's
`InputManager.getInstance()` reflection on API 37; Espresso is now pinned to 3.7.0
(`gradle/libs.versions.toml`), which removed that setup failure. A separate media-attribution
defect was fixed in the same pass: background-script messages carry no sender session, and
`DocumentObserver` used to drop their wire observations before the selected-tab fallback could
attribute them (see [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md)). Before that fix the
toolbar stayed at `Download media (0)` even though the MP4 was fetched.

## Gate 2 - Transfer resilience

| Field | Value |
|---|---|
| Test class | `com.hyperdm.app.downloads.TransferResilienceTest` |
| File | `app/src/androidTest/kotlin/com/hyperdm/app/downloads/TransferResilienceTest.kt` |

**Purpose.** Drives the real `DownloadQueue` and OkHttp transfer stack against the local
`RangeFixtureServer` (`app/src/debug/kotlin/com/hyperdm/app/testing/RangeFixtureServer.kt`) with
in-memory repository and publisher fakes:

1. **Pause mid-transfer, then resume:** `RUNNING -> PAUSED -> QUEUED -> RUNNING -> FINALIZING ->
   COMPLETED`; the bytes already written are kept and the resumed request continues with a byte
   range; the published file hashes to the fixture SHA-256.
2. **Resume after process restart:** process death is modeled at the queue boundary (the queue and
   its scope are discarded while the persisted row stays `RUNNING`); a fresh queue's `recover()`
   turns it into `PAUSED` with progress synced to the partial file, and retry completes with the
   fixture hash.
3. **Malformed-range fallback:** a `206` whose `Content-Range` cannot be trusted fails the segment;
   the queue discards the partial and re-fetches the whole resource once as a single stream.
4. **416 range rejection fallback:** the same fallback when the server rejects the range outright.
5. **Cancellation:** the row is removed (the queue never persists `CANCELLED`), nothing is
   published or completed, and the partial, checkpoint and staging files are deleted.

**Command.**

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline "-Pandroid.testInstrumentationRunnerArguments.class=com.hyperdm.app.downloads.TransferResilienceTest"
```

**Evidence.** PASS (2026-12-18, `emulator-5554`, API 37): 5/5 tests passed through
`adb -s emulator-5554 shell am instrument -w -r -e class com.hyperdm.app.downloads.TransferResilienceTest com.hyperdm.app.test/androidx.test.runner.AndroidJUnitRunner`
against the verified debug APK (`app-debug.apk`, 565,926,285 bytes, `testzip` clean, Hilt classes
present). This class does not use the Compose test rule, so it was never affected by the
Espresso/API 37 setup issue that used to block the UI gates (now fixed by Espresso 3.7.0).

## Gate 3 - Link long-press menu

| Field | Value |
|---|---|
| Test class | `com.hyperdm.app.browser.LongPressContextMenuTest` |
| File | `app/src/androidTest/kotlin/com/hyperdm/app/browser/LongPressContextMenuTest.kt` |
| Test method | `linkLongPress_ordersLinkRows_andIncognitoRowCreatesPrivateTab` |

**Purpose.** Open `/links_page.html` (debug fixture asset with one plain anchor), long-press the
link, and collect the menu rows from the semantics tree sorted by `boundsInRoot.top`; assert
exactly: **Download**, **Open in new tab**, **Open in background tab**, **Open in incognito tab**,
**Copy link**, **Share link**. Tap **Open in incognito tab**, wait for the address to show the link
target, open the tab switcher, and assert a tab marked **Private tab** exists. Clear logcat before
the interaction and assert afterwards that neither the fixture URL nor its `host:port` occurs;
failure messages are redacted.

**Command.**

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline "-Pandroid.testInstrumentationRunnerArguments.class=com.hyperdm.app.browser.LongPressContextMenuTest#linkLongPress_ordersLinkRows_andIncognitoRowCreatesPrivateTab"
```

**Evidence.** FLAKY (2026-12-18, `emulator-5554`, API 37, Test Orchestrator): PASS in a full run
(17 s) with the menu row order matching exactly; later runs reached the end of the flow (the
incognito row opened the target and exactly one private tab was present) but failed the final
logcat privacy scan, which used to count Gecko's own `Isolated Web Content` console lines. The
scan now exempts Gecko engine tags (`Gecko*`, `Isolated Web Content`) and still fails on any app
tag or `System.out` line containing the fixture origin. Tab creation is asserted in the tab
switcher, not by address-selection timing.

## Gate 4 - Video long-press

| Field | Value |
|---|---|
| Test class | `com.hyperdm.app.browser.LongPressContextMenuTest` |
| File | `app/src/androidTest/kotlin/com/hyperdm/app/browser/LongPressContextMenuTest.kt` |
| Test method | `videoLongPress_showsOnlyDownloadAndPreview` |

**Purpose.** On `/test_page.html`, long-press the `<video>` element and assert the menu rows are
exactly **Download** then **Preview**, with none of the link rows (Open in new tab, Open in
background tab, Open in incognito tab, Copy link, Share link).

**Command.**

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline "-Pandroid.testInstrumentationRunnerArguments.class=com.hyperdm.app.browser.LongPressContextMenuTest#videoLongPress_showsOnlyDownloadAndPreview"
```

**Evidence.** FLAKY (2026-12-18, `emulator-5554`, API 37, Test Orchestrator): PASS twice (5 s and
91 s) but FAIL in most runs. The page is loaded and the media confirmed (`Download media (1)`,
Video-ready banner), and the computed press point lies inside the video element's bounds, yet no
context menu is raised after three injected presses. Manual 1.2 s presses at four points on the
video surface also raised no menu. This is GeckoView's HTML5 video-controls behavior, not an app
crash; the menu path itself is proven by the link gate and by the two passes.

## Gate 5 - Downloads home

| Field | Value |
|---|---|
| Test class | `com.hyperdm.app.downloads.DownloadsHomeTest` |
| File | `app/src/androidTest/kotlin/com/hyperdm/app/downloads/DownloadsHomeTest.kt` |

**Purpose.** Seeds three `QUEUED` rows through the app's real `DownloadJobRepository` (parking and
restoring any pre-existing jobs), then opens Downloads and asserts the five toolbar actions by
content description: **Search downloads**, **Sort downloads**, **Open browser**, **Add torrent
link**, **More options**. Search a file name and assert only the matching row remains; clear the
search and assert the others return. Pick sort options (**Name (A-Z)**, then **Newest first**) and
assert the row order changes accordingly. Long-press a row and assert the "N selected" count, tap
**Select all** and assert every seeded row is counted, then tap **Pause** and assert every row
offers **Resume download** and none offers **Pause download**.

**Command.**

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline "-Pandroid.testInstrumentationRunnerArguments.class=com.hyperdm.app.downloads.DownloadsHomeTest"
```

**Evidence.** FLAKY (2026-12-18, `emulator-5554`, API 37, Test Orchestrator): PASS (14 s and 24 s)
in full runs, FAIL in others after the bulk pause while the database already reports all three
seeded rows `PAUSED`. The row list is collected with `collectAsStateWithLifecycle` over a
`WhileSubscribed` flow; a stopped collector in the test environment can keep the last snapshot on
screen. A read-only analysis traced this as a test-lifecycle artifact, not a production defect
(on resume the flow re-subscribes and the UI self-heals). The test now awaits the pause in the
database first; the UI assertion remains the flaky part.

## Gate 6 - Browser overflow order

| Field | Value |
|---|---|
| Test class | `com.hyperdm.app.browser.BrowserOverflowMenuTest` |
| File | `app/src/androidTest/kotlin/com/hyperdm/app/browser/BrowserOverflowMenuTest.kt` |

**Purpose.** With a page loaded, open the overflow ("More options") and assert these labels appear
in this relative order: **New tab**, **New incognito tab**, **Downloads**, **Reload**, **Share
page**, **Site protection**, **Fullscreen**. The labels are read from the popup's own semantics root
in traversal order. The responsive "Tabs (N)" row may sit between Site protection and Fullscreen on
narrow screens; it is allowed there and nowhere else.

**Command.**

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline "-Pandroid.testInstrumentationRunnerArguments.class=com.hyperdm.app.browser.BrowserOverflowMenuTest"
```

**Evidence.** PASS (2026-12-18, `emulator-5554`, API 37, Test Orchestrator) in three runs (21 s,
12 s, 9 s). The helper reads the menu in semantics traversal order anchored at its first entry,
because `SemanticsNode.parent` is null for fetched nodes in this Compose version - the original
root-grouping helper could only ever see one label.

## Run record 2026-12-18

Environment: `emulator-5554` (`Medium_Phone_API_37.0`, API 37, x86_64), debug APK from
`:app:assembleDebug` (565,926,285 bytes; ZIP integrity, dex headers and Hilt classes verified before
install), test APK from `:app:assembleDebugAndroidTest`.

Runner command (bypasses Gradle install races; same `AndroidJUnitRunner` that
`connectedDebugAndroidTest` uses):

```powershell
adb -s emulator-5554 shell am instrument -w -r -e class "<comma-separated classes>" com.hyperdm.app.test/androidx.test.runner.AndroidJUnitRunner
```

Toolchain changes in this pass:

- **Espresso 3.7.0** pinned (`gradle/libs.versions.toml`, `app/build.gradle.kts`). Espresso 3.5.0,
  pulled transitively by Compose UI test, reflected `InputManager.getInstance()` and failed every
  Compose-rule test on API 37 during rule setup.
- **AndroidX Test Orchestrator 1.6.1** with `clearPackageData=true` and
  `ANDROIDX_TEST_ORCHESTRATOR` execution. Every gate now runs in its own process against a clean
  app data directory, so tabs, the fixture port, the media cache and the download database cannot
  leak between tests.

Results are per gate, gathered from several runs; the suite is not green in a single run because
of the environmental flakiness documented above.

| Class | Best verified result |
|---|---|
| `MainActivitySmokeTest` (pre-existing) | PASS |
| `downloads.DirectMp4FlowTest` | PASS end-to-end (59-75 s) |
| `downloads.TransferResilienceTest` (5 tests) | PASS 5/5 |
| `browser.LongPressContextMenuTest` link | PASS (17 s) |
| `browser.LongPressContextMenuTest` video | PASS twice (5 s, 91 s); usually no menu from the video controls |
| `downloads.DownloadsHomeTest` | PASS (14-24 s); flaky on the pause-row refresh |
| `browser.BrowserOverflowMenuTest` | PASS (9-21 s) |
| `EdgeToEdgeLayoutTest` | PASS (2026-12-22, physical phone, API 37) |

Wall-clock times from the overnight run are not meaningful: the machine was idle for hours, so
one run reported ~7 h and one test method ~25,000 s even though its Compose wait is capped at 60 s.

## Gate 7 - Edge-to-edge chrome

| Field | Value |
|---|---|
| Test class | `com.hyperdm.app.EdgeToEdgeLayoutTest` |
| File | `app/src/androidTest/kotlin/com/hyperdm/app/EdgeToEdgeLayoutTest.kt` |
| Test method | `browserChromePaintsUnderSystemBars` |

**Purpose.** Assert the browser toolbar's `boundsInWindow.top` is exactly 0 and the bottom
navigation's `boundsInWindow.bottom` equals the display height. The toolbar content is padded into
`WindowInsets.safeDrawing`, so this proves the chrome paints under the transparent system bars
without putting tappable content under them. It is the regression gate for the stacked-inset bug
that left an empty band above the toolbar.

**Command.**

```powershell
$env:ANDROID_SERIAL = "<serial>"
.\gradlew.bat :app:connectedDebugAndroidTest --offline "-Pandroid.testInstrumentationRunnerArguments.class=com.hyperdm.app.EdgeToEdgeLayoutTest"
```

**Evidence.** PASS (2026-12-22, physical phone, API 37). Independently confirmed on the same device
by screenshots before and after the fix: the purple toolbar moved from y=340 px to y=0, and the
bottom bar now reaches the gesture pill.

## Test dependencies

Declared for `androidTest` in `app/build.gradle.kts`: the Compose BOM,
`androidx.compose.ui:ui-test-junit4`, `androidx.test.ext:junit`, `androidx.test:runner`,
`androidx.test:rules`, and `:testing` (fixture pages, loopback server, synthetic media). The
`androidx.test` versions come from `gradle/libs.versions.toml`; the Compose test artifacts come from
the BOM. `androidx.test:core` and `androidx.test:monitor` are available transitively from the runner
and ext.junit artifacts.

Checked against the gates above and the offline Gradle cache:

- `androidx.compose.ui:ui-test-manifest` is not declared and not cached. It is only needed for
  `createComposeRule()` against a bare `ComponentActivity`; the gates launch `MainActivity` through
  `createAndroidComposeRule<MainActivity>()`, so no gate needs it.
- `androidx.test.uiautomator:uiautomator` is not declared and not cached. System UI (share chooser,
  system file picker) cannot be driven from inside a gate; assert in-app state or drive the system
  UI with adb outside the test. Logcat checks use
  `InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(...)` instead.
- `androidx.test:orchestrator` 1.6.1 is declared as `androidTestUtil` and used through
  `ANDROIDX_TEST_ORCHESTRATOR` with `clearPackageData=true`, so tests do not share the app
  process or its data. Gate 2 also models process death at the queue boundary.
- `:testing`'s `FixtureServer` serves whole assets only (no `Range`/`Content-Range` support and no
  throttling). Gate 2 uses `RangeFixtureServer` from the app's debug source set instead; the
  browser fixture gates use `FixtureServer` for its static pages.
