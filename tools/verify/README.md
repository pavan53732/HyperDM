# Verification runner

`run_all_checks.sh` is the reproducible end-to-end check for the HyperDM
working tree. It builds the app, runs the JVM unit-test suites, inspects the
produced APKs, and (optionally) drives the tab-stress gate on an emulator, then
prints one PASS/FAIL line per check.

It replaces the ad-hoc command list in
[`docs/WINDOWS_VERIFICATION_HANDOFF.md`](../../docs/WINDOWS_VERIFICATION_HANDOFF.md)
with a single script whose exit code is the gate.

## Requirements

- Windows with Git Bash (the script is POSIX `bash` and calls `gradlew.bat`).
- `JAVA_HOME` pointing at a JDK 21 installation. The script prepends
  `$JAVA_HOME/bin` to `PATH`, so a different `java` on `PATH` (for example the
  JRE 8 that Windows may resolve first) does not affect Gradle.
- `ANDROID_HOME` set, or the default SDK at
  `%LOCALAPPDATA%\Android\Sdk`. Build-tools must include `apksigner` and
  `zipalign`; platform-tools must include `adb` for emulator checks.
- Gradle dependencies already cached if you run offline (the script always
  passes `--offline`), or a warmed wrapper distribution.

Nothing else is required; no secrets or signing keys are read.

## Usage

```bash
# Full gate: unit tests, both APK builds, APK checks, 1,000-tab stress
tools/verify/run_all_checks.sh

# Fast stress (100 tabs) instead of 1,000
tools/verify/run_all_checks.sh --quick

# No emulator: build, tests, and APK checks only
tools/verify/run_all_checks.sh --skip-emulator
```

`--quick` only changes the emulator stress size (100 fast tabs); builds and
unit tests are identical. `--skip-emulator` skips the device install and the
stress run entirely.

## Exit codes

| Code | Meaning |
|---|---|
| `0` | Every check passed (`RESULT: PASS`). |
| `1` | At least one check failed (`RESULT: FAIL (n check(s) failed)`). The summary table names each one. |
| `2` | Usage error (unknown argument) or environment error (`JAVA_HOME`/`ANDROID_HOME` missing). Nothing was run. |

Failed checks do not stop the run: independent checks still execute so the
table shows the full picture.

## Checks and what each proves

| Check | Proves |
|---|---|
| `JAVA_HOME is JDK 21` | Gradle 9.9.4 runs on the supported JDK, not the JRE on `PATH`. |
| `ANDROID_HOME exists` | The SDK (build-tools, platform-tools) is locatable. |
| `gradlew.bat --version` | The wrapper resolves the pinned Gradle 9.9.4 distribution. |
| `unit tests (testDebugUnitTest)` | Every JVM test suite in all modules compiles and passes. |
| `assembleDebug + assembleRelease` | Both APK variants build (release is unsigned by design; no signing config exists in the repo). |
| `unit test counts` | Aggregates `*/build/test-results/testDebugUnitTest/*.xml` per module plus a `TOTAL`; fails if `failures + errors > 0`. Cross-checks the Gradle exit status with the actual test XML. |
| `apksigner verify debug` | The debug APK has a valid signature and prints its certificate DN. |
| `zipalign -c -P 16 <apk>` | Both APKs are 4-byte ZIP-aligned with uncompressed native libraries aligned for 16 KB pages. This is ZIP alignment only, not ELF `PT_LOAD` alignment. |
| `sha256 + size <apk>` | Reproducible artifact identity: hash and byte size of each APK. |
| `adb device` | A booted emulator/device is attached (honours `SERIAL`, else the first one in `device` state). |
| `install debug APK` | The freshly built debug APK installs with `-r -g`. |
| `tab stress (N fast)` | Runs `tools/stress/run_tab_stress.sh N fast` and requires `distinctMarkers == N`: every tab reached a distinct page-ready marker, not just a request. The harness summary line is printed. |

## Output and logs

Full Gradle, install, and stress output is teed to `build/verify/`:

- `gradle-version.log`, `unit-tests.log`, `assemble.log`
- `apksigner-debug.log`, `install.log`, `stress-<count>.log`

`build/` is git-ignored, so logs never enter the repository.

## Limits

- The emulator gate is only as good as the attached AVD. On the current API 37
  AVD the page size is 4 KB, so a pass says nothing about 16 KB-page devices.
- The stress harness needs the debug fixture server and the `stress_*` intent
  extras already wired in the debug build; it is a debug-only gate.
- `zipalign -P 16` passing does not prove ELF LOAD alignment. Check that
  separately (see the verification report) before claiming 16 KB support.
- The release APK is unsigned; `apksigner` is intentionally run on the debug APK
  only.

## Android gate runner: `run_android_gates.ps1`

`run_android_gates.ps1` is the Windows PowerShell companion to
`run_all_checks.sh`: it runs the Android gates for one device in strict
sequence and ends with a PASS/FAIL/SKIP summary table.

### Requirements

- Windows PowerShell 5.1 or later.
- JDK 21 exported as `JAVA_HOME`. The script prepends `JAVA_HOME\bin` to `PATH`
  and refuses to run when `JAVA_HOME` is unset or invalid.
- Android SDK with platform-tools (`adb`), found through `ANDROID_HOME` or the
  platform default under `%LOCALAPPDATA%\Android\Sdk`.
- A device whose serial is in the local allowlist. Set
  `HYPERDM_ALLOWED_SERIALS` (comma-separated) and optionally
  `HYPERDM_DEVICE_SERIAL`, or pass `-AllowedSerials`. Emulator serials are the
  default; a physical phone must be configured locally and must never be
  committed to this repo. Any other serial is refused before anything runs.
- Gradle dependencies already cached (see offline below).

### Offline requirement

Every Gradle invocation is
`.\gradlew.bat <tasks> --offline --console=plain`. The runner never downloads
dependencies, so the Gradle cache must be warm (do one online build first) and
the Gradle 9.9.4 wrapper distribution must already be installed.

### Concurrency constraint

Commands run strictly sequentially: one Gradle or adb operation at a time,
each one awaited before the next starts; the script starts no parallel jobs.
This respects the machine-wide cap of 6 concurrent Gradle/ADB operations
shared with other teams. Do not launch several gate runs at the same time.

### Usage

```powershell
# Local, uncommitted setup - one time per machine:
$env:JAVA_HOME = '<path to JDK 21>'
$env:HYPERDM_ALLOWED_SERIALS = '<your phone serial>,emulator-5554'
$env:HYPERDM_DEVICE_SERIAL = '<your phone serial>'

# Full gate on the configured device
.\tools\verify\run_android_gates.ps1

# Emulator, skip connected tests
.\tools\verify\run_android_gates.ps1 -DeviceSerial emulator-5554 -SkipConnected

# Compare the working tree with a saved baseline and fail on drift
git status --porcelain > baseline.txt
.\tools\verify\run_android_gates.ps1 -BaselinePath baseline.txt -StrictTree

# Capture captures/hyperdm/80_my-shot.png (numbering starts at 80)
.\tools\verify\run_android_gates.ps1 -SkipConnected -CaptureScreenshot my-shot
```

### Parameters

| Parameter | Default | Meaning |
|---|---|---|
| `-DeviceSerial` | `$env:HYPERDM_DEVICE_SERIAL`, else `emulator-5554` | Target serial; must be in the allowlist. |
| `-AllowedSerials` | `$env:HYPERDM_ALLOWED_SERIALS`, else `emulator-5554` | Comma-separated serials this script may touch. |
| `-SkipConnected` | off | Skip `:app:connectedAndroidTest`. |
| `-BaselinePath` | none | File of previous `git status --porcelain` lines to compare against. |
| `-CaptureScreenshot` | none | Save an adb screenshot as `captures/hyperdm/<n>_<name>.png`; `<n>` starts at 80 and follows the highest existing number. |
| `-StrictPlaceholders` | off | Turn placeholder hits in added lines into a failure. |
| `-StrictTree` | off | Turn working-tree drift from `-BaselinePath` into a failure. Requires `-BaselinePath`. |

### Steps

| # | Step | Notes |
|---|---|---|
| 1 | `:app:compileDebugKotlin` | |
| 2 | `:browser:testDebugUnitTest :app:testDebugUnitTest` | One Gradle invocation. |
| 3 | `:app:assembleDebug` | |
| 4 | `:app:connectedAndroidTest` | Runs with `ANDROID_SERIAL` and `-Pandroid.injected.device.serial=<serial>`. Skipped with `-SkipConnected`, or when `docs/1DM_FEATURE_PARITY.md` or `docs/1DM_DEPTH_PARITY.md` is missing or has no `COMPLETE` marker (the gate-E precondition). |
| 5 | screenshot capture | Only with `-CaptureScreenshot`; verifies the PNG signature. |
| 6 | placeholder audit | Scans added `git diff -U0` lines for `unsplash`, `picsum`, `placeholder`, `placehold`, `lorem`, `TODO`, `coming soon`. Reported by default, fails only with `-StrictPlaceholders`. Untracked files are not in the diff. |
| 7 | working tree | `git status --porcelain`, compared with `-BaselinePath` when given; added/removed lines are printed. Fails only with `-StrictTree`. |

A failed Gradle or adb command stops the run immediately. Steps 6 and 7 are
audits: they record their result instead of stopping the run.

### Logs

Every command is teed to `tools/verify/logs/<yyyyMMdd-HHmmss>/<n>-<task>.log`
(Gradle logs, device state, screenshot metadata, placeholder hits, git
status). The directory is git-ignored via `/tools/verify/logs/`, so its logs
never enter the repository and a strict-tree comparison against a pre-run
baseline will not list it as an added entry.

### Exit codes

| Code | Meaning |
|---|---|
| `0` | Every step passed or was skipped (`RESULT: PASS`). |
| `1` | At least one step failed (`RESULT: FAIL (n check(s) failed)`). |
| `2` | Usage/environment error: refused device serial, missing `gradlew.bat`, missing baseline file, `-StrictTree` without `-BaselinePath`, or no usable JDK 21. Nothing was run. |

### Safety

The script only reads git state (`git diff`, `git status`); it never runs
`git add`, `commit`, `push`, `reset`, `checkout`, `clean` or `stash`.
