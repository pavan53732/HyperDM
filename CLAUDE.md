# HyperDM instructions for Claude Code

Read [AGENTS.md](AGENTS.md), [docs/1DM_COMPLETE_FEATURE_CAPTURE.md](docs/1DM_COMPLETE_FEATURE_CAPTURE.md), and the relevant current build files before editing. System and dependency pins in the current build files take precedence over early setup snapshots. Preserve existing changes and use browser/media/download/storage module boundaries. Do not use an emulator: this PC has none for verification and none may be launched or invoked. After implementation is complete, run all runtime and regression verification — including instrumentation — directly on the connected physical phone while preserving its app and user data.

## Starting point

Hermes ran 23 subagents across the original 20 assignments. Treat new module code and tests as a working handoff and independently check which features are connected to production screens. Its handoff reported JVM suites passing and an earlier API 37 emulator run that detected an MP4, downloaded it via the native sheet, matched the source hash, and opened playback. That emulator path is historical and is retired under the current phone-only policy; rerun the equivalent regression on `ZA223MZ5LX`. Earlier testing also verified pause, resume after restart, malformed-range fallback, and cancellation. Rerun these regressions against the integrated build. The prior APK is a debug build.

## Delegate and integrate

Use Claude Code subagents in small batches with explicit ownership and acceptance checks. These streams are suitable for independent implementation or review. One lead owns shared integration files and schedules all device and Gradle runs. Pass each subagent the relevant architecture section, scope, expected evidence, and current commit. Record real results and reconcile changes before advancing.

1. **GeckoView and navigation.** Wire the existing popup, same-tab redirect, external launch, and protection state logic into the real session and Compose UI. Verify legitimate sign-in and approved navigation, unsolicited popup handling, same-tab fallback, brief approval, site relaxation, undo, and accessibility using paired cross-site controlled fixtures.
2. **Browser UI and media attribution.** Fix stale media after document/tab navigation, address updates, and bottom navigation. Wire approved share/paste entry. Keep raw source URLs, credentials, and signed parameters out of diagnostics.
3. **HLS and DASH.** Wire supported authorized VOD discovery, quality and track selection, transfer, progress, and media output. Test playable outputs on-device and expose accurate handling for live, unsupported encryption, unavailable streams, and host waits. Preserve the host's authentication and access controls.
4. **Storage and execution.** After implementation is complete, verify MediaStore, SAF permissions and revocation, interrupted publication, foreground notification and controls, restart recovery, and relevant Android API-level behavior directly on the connected physical phone. Never use an emulator, including for instrumentation: do not invoke the `emulator` binary or start an AVD, and run `am instrument` against `ZA223MZ5LX` only. Preserve app and user data; do not uninstall, clear package data, or delete files without separate explicit approval.
5. **AI settings and privacy.** Verify production wiring for optional ranking, secure local API key storage, editable Base URL and Model ID, connection-test staleness, strict candidate ranking responses, and local fallback without an AI account.
6. **Release and independent QA.** Check pinned dependencies, signed APK verification, an unsigned release artifact when signing is unavailable, ProGuard config, ABI and archive size, and both native ELF LOAD and ZIP alignment. The prior debug ZIP alignment passed; Hermes reported GeckoView native binaries with 4 KB LOAD alignment and no 16 KB-device verification. Investigate a compatible GeckoView upgrade and test it on a 16 KB image or device before claiming support. Keep signing keys outside the repository and request authorization separately for publication.

## Windows build and device testing

- Repo uses the Gradle wrapper, AGP and Kotlin pins in `gradle/libs.versions.toml`. Active stack: Gradle 9.9.4 (wrapper), AGP 9.5.3, Kotlin 2.4.21 (applied by AGP's built-in Kotlin support), KSP 2.3.16, GeckoView `161.0.20261118180411`, Espresso 3.7.0, JDK 21. The Android baseline is min SDK 26, compileSdk 37 with compileSdkMinor 2, targetSdk 36. Use the installed Microsoft JDK 21 and Android SDK under the Windows user profile. Set `JAVA_HOME` and `ANDROID_HOME` for the process.
- Run `gradlew.bat --version`, `gradlew.bat :app:assembleDebug`, and the applicable `testDebugUnitTest` and instrumentation tasks. Use offline mode if dependencies are cached. Record actionable missing dependencies, rather than equating a packaged APK with passed tests. Build release and verify whichever artifact was actually produced.
- **Physical phone only (no emulator):** After implementation is complete, run all on-device, runtime, instrumentation and regression tests directly on the connected physical phone (`ZA223MZ5LX`, `motorola_edge_70_pro`, `arm64-v8a`). Target that serial explicitly with every ADB command. Do not invoke the `emulator` binary or start an AVD, and do not substitute another device; if the phone is unavailable, report the blocker instead.
- **Preserve app and user data:** Do not uninstall the app, run `pm clear`, enable `clearPackageData`, or delete user files without separate explicit approval. Install the latest ABI-matching APK without wiping data, then launch it:
  - `adb -s ZA223MZ5LX install -r -g app\build\outputs\apk\debug\app-arm64-v8a-debug.apk`
  - `adb -s ZA223MZ5LX shell am start -n com.hyperdm.app/.MainActivity`
  A clean reinstall (uninstall before install) requires separate explicit approval only when the user confirms the app data loss is acceptable; the default is `install -r` with data retained.
- **Instrumentation on the phone:** Install the test APK and run the class with the phone serial; never the emulator:
  - `adb -s ZA223MZ5LX install -r -g app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk`
  - `adb -s ZA223MZ5LX shell am instrument -w -r -e class com.hyperdm.app.downloads.DirectMp4FlowTest com.hyperdm.app/androidx.test.runner.AndroidJUnitRunner`
  Remove or explicitly override the `clearPackageData` instrumentation-runner argument in `app/build.gradle.kts` first if app data must be preserved.
- Use synthetic or authorized controlled media. Record expected behavior, commands, serial/API level, test counts, and pass/fail evidence. Check APK signature, ZIP alignment, and ELF alignment separately.

Track work to the documented acceptance gates. Continue through recoverable errors, and report remaining gaps, verified results, and artifact paths. Keep Git history and user files intact. Commit or push only on a separate user request authorizing that action.
