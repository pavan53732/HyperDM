# Verification runner

`run_all_checks.sh` is the reproducible end-to-end check for the HyperDM
working tree. It builds the app, runs the JVM unit-test suites, inspects the
produced APKs, and (optionally) drives the tab-stress gate on an emulator, then
prints one PASS/FAIL line per check.

It replaces the ad-hoc command list in
[`docs/VERIFICATION_REPORT.md`](../../docs/VERIFICATION_REPORT.md) with a single
script whose exit code is the gate.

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
| `JAVA_HOME is JDK 21` | Gradle 8.11.1 runs on the supported JDK, not the JRE on `PATH`. |
| `ANDROID_HOME exists` | The SDK (build-tools, platform-tools) is locatable. |
| `gradlew.bat --version` | The wrapper resolves the pinned Gradle 8.11.1 distribution. |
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
