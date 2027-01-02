# HyperDM agent instructions

Last updated: 2026-12-27. This file is the canonical policy; [CLAUDE.md](CLAUDE.md) summarizes it for Claude Code workflows.

These instructions apply throughout the repository. Read [CLAUDE.md](CLAUDE.md), [docs/1DM_COMPLETE_FEATURE_CAPTURE.md](docs/1DM_COMPLETE_FEATURE_CAPTURE.md), and the current build files before changing the implementation. Read [docs/1DM_BROWSER_MENU_51_FEATURES.md](docs/1DM_BROWSER_MENU_51_FEATURES.md) when working on browser menu or navigation behavior. The capture doc is large; read the relevant sections rather than the whole file.

## Non-negotiables

- **Physical phone only.** Use `ZA223MZ5LX` for all runtime, instrumentation and regression testing. Never launch or use an emulator, including for smoke tests, `adb install` targets or `am instrument`; do not invoke the `emulator` binary or start an AVD on this PC. If a written plan or task mentions an emulator, stop and treat `ZA223MZ5LX` as the only target.
- **Clean reinstall per build.** After any build that produces an installable APK, every agent must uninstall the old app, install the latest ABI-matched APK, launch it, and verify its work on that new install. An agent may not report device verification from an older install, a stale install, or an emulator.
- **No `pm clear`, no device wipe, no deleting user files.** The per-build uninstall resets app-private data only. Public files such as `/sdcard/Download` are not app-private and are not removed by uninstalling the app.
- **Commit only when the user asks.** Never commit or push on your own. Keep machine-local paths, `local.properties`, private chat transcripts, secrets, signed media URLs, generated build files, machine-specific IDE metadata, `.spannercg/`, `.verify/`, `reports/`, and `spannercg.json` out of commits. Avoid `git add -A`; stage only the intended files.
- **Privacy in logs.** Never log or report raw media URLs, signed parameters, credentials, cookies, or page contents. Redact logcat before sharing it.
- **No GitHub Actions workflows.** Do not create or re-add `.github/workflows/*.yml` files; the repository's GitHub account has a billing restriction that fails Actions runs on push/PR. Run builds and tests locally (e.g., on the Windows workstation + `ZA223MZ5LX`) instead.

## Start here

- Inspect `git status --short --branch` and the relevant diff before editing. Preserve staged and unstaged user work. If another agent is editing the same files, coordinate the handoff before touching them.
- Work on the requested milestone. Keep user files intact; app-private data is reset only by the per-build clean install described below. See [CLAUDE.md](CLAUDE.md) for the current workflow and open integration checks.
- Check the current machine when an environment differs from the inventory below.

## Workstation inventory

Last verified: 2026-12-27. Check the current machine when an environment differs.

| Component | Observed on the HyperDM Windows machine |
|---|---|
| Physical phone | `ZA223MZ5LX`, motorola edge 70 pro, Android 17 / SDK 37, `arm64-v8a`; the only device for verification |
| Android Studio | 2026.2.2 installation, product build `AI-262.10968.63.2622.17032966` |
| Android Studio runtime | Bundled JetBrains Runtime 25.0.4.1 |
| Separate Gradle JDK | Microsoft OpenJDK 21.0.9 |
| Android SDK | `%LOCALAPPDATA%\Android\Sdk`. SDK Platforms 34, 35, 36, 37.0 and 37.2 are installed. |
| SDK tools | Build-Tools 34.0.0, 35.0.0, 36.0.0 and 36.1.0, Platform-Tools 37.0.3. The emulator package is not used for verification. The local SDK has no `cmdline-tools` directory. |
| Gradle | The wrapper is pinned to Gradle 9.9.4. Command-line builds use JDK 21. Verify the Android Studio Gradle JDK locally. |

On another machine, install the SDK Platform matching `compileSdk` separately from Build-Tools. Let AGP choose its default Build-Tools and install that package if requested.

## Build baseline

The debug build and unsigned release build compile cleanly, and ABI-split APKs are configured (`arm64-v8a`, `armeabi-v7a`). After each build, clean-reinstall the latest APK on the connected physical phone (`ZA223MZ5LX`, `arm64-v8a`) and run all device, runtime and regression testing there. Never launch or use an emulator, including for instrumentation tests. Release signing and 16 KB runtime coverage remain open.

| Component | Current baseline |
|---|---|
| Android SDK | `minSdk = 26`, `compileSdk = 37` with `compileSdkMinor = 2`, `targetSdk = 36`, as defined in `app/build.gradle.kts` |
| Gradle daemon JDK | Installed Microsoft JDK 21. Set **Gradle JDK** in Android Studio and match it in the shell. JDK 25 is suitable for the IDE itself. |
| Gradle Wrapper | 9.9.4. Check in the wrapper scripts, JAR, properties, and the official distribution SHA-256. |
| Android Gradle Plugin | 9.5.3 |
| Kotlin and Compose compiler | Kotlin 2.4.21, applied by AGP 9's built-in Kotlin support, with `org.jetbrains.kotlin.plugin.compose` 2.4.21. KSP is 2.3.16. Manage Compose UI libraries separately with the BOM. |
| Java and Kotlin compilation targets | Keep them aligned per module. The Gradle daemon's JDK does not set the bytecode target or the minimum Android SDK. |

Keep exact dependency and plugin versions in `gradle/libs.versions.toml`, and use the generated `libs` aliases. Keep the Gradle distribution version in `gradle/wrapper/gradle-wrapper.properties`. Keep repository declarations in `settings.gradle.kts` and retain `FAIL_ON_PROJECT_REPOS`. Check the official compatibility tables together when changing a pin. Use Gradle sync and a wrapper build to verify the result.

For GeckoView, use the exact published artifact version from Mozilla Maven and the `org.mozilla.geckoview` group. Verify the supported Android API range and device ABI when selecting the release. Introduce or update other libraries when the milestone uses them, and verify each exact pin against the build.

## Verify build changes

After the wrapper and SDK are in place, use the project root and run:

```powershell
.\gradlew.bat --version
.\gradlew.bat :app:assembleDebug
```

Record the Gradle version and JVM reported by the wrapper, whether Android Studio sync succeeded, and the build exit status. For a successful default debug build, check `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` (and `app-armeabi-v7a-debug.apk`).

## Run unit tests

Run the full JVM suite before claiming a build is verified:

```powershell
.\gradlew.bat :app:testDebugUnitTest :browser:testDebugUnitTest :media:testDebugUnitTest :downloads:testDebugUnitTest :storage:testDebugUnitTest :core:testDebugUnitTest --offline --max-workers=1
```

All suites must exit 0. Record the per-module test counts and any failures. JVM-only runs do not need a phone reinstall; only builds that produce an installable APK trigger the clean phone reinstall.

## Phone verification (canonical policy)

- **Every build gets a clean install.** After any build that produces an installable APK, every agent must: (1) confirm `ZA223MZ5LX` is present and is the only device; (2) uninstall the old app (`adb -s ZA223MZ5LX uninstall com.hyperdm.app`; treat "not installed" as success); (3) install the latest ABI-matching APK (`app-arm64-v8a-debug.apk`, or `app-debug.apk` if the build is not split) with `install -g`; (4) launch `com.hyperdm.app/.MainActivity`; (5) run that agent's tests and verify its work against the newly installed build. An agent may not report device verification from an older install, a stale install, or an emulator.
- **Fresh state.** The uninstall intentionally resets app-private data (settings, download database, history). Re-establish fixtures, tabs and settings before state-dependent tests; tests must be self-contained or set up their own preconditions. If a task depends on app-private state, back it up or report that dependency before uninstalling.
- **Data scope.** This is not `pm clear`, does not wipe the device, and does not delete user files. Public files such as `/sdcard/Download` are outside the app's private data and are not removed by uninstalling the app.
- **Serialize phone access.** Only one agent may uninstall, install or run on `ZA223MZ5LX` at a time. Announce the build/cycle before starting, and do not interrupt another agent's verification. If the phone is busy, wait or report the blocker; never substitute an emulator.
- **Device state and failures.** Run `adb devices -l`; the phone must show as `device`, not `offline` or `unauthorized`. If it is unavailable, stop runtime verification and report the blocker; do not substitute an emulator or another device. If uninstall or install fails for any reason other than "not installed", stop and report; never install an older APK, a wrong ABI, or fall back to an emulator.
- **Clean reinstall and launch:**

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices -l
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s ZA223MZ5LX uninstall com.hyperdm.app
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s ZA223MZ5LX install -g app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s ZA223MZ5LX shell am start -W -n com.hyperdm.app/.MainActivity
```

  Use `am start -W` and check that it reports `Status: ok`; if the app does not reach a resumed state, wait or report the blocker before running UI tests.
- **Instrumentation on the phone.** Reinstall the test APK when its code changed, then run the class with the phone serial; never the emulator:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s ZA223MZ5LX install -g app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s ZA223MZ5LX shell am instrument -w -r -e class com.hyperdm.app.downloads.DirectMp4FlowTest com.hyperdm.app/androidx.test.runner.AndroidJUnitRunner
```

  For another test class, replace `-e class ...` with that class's fully qualified name. The `app/build.gradle.kts` `clearPackageData` runner argument is consistent with the per-build reset, but confirm which package it clears before relying on it; never run `pm clear` or wipe the device to achieve the same result.
- **Evidence.** Record: build exit status, Gradle/JVM versions, APK path and ABI, install result, launch result, test counts, pass/fail, and redacted logcat evidence. Use `am start -W` for launch confirmation; optionally confirm the install time with `dumpsys package com.hyperdm.app`.
- **Definition of done.** Build exits 0; all unit suites exit 0; the clean install on `ZA223MZ5LX` succeeds; the app launches; targeted instrumentation/UI tests pass; evidence is recorded; no emulator was used; no stale install was verified; no user files were deleted.

## Reference app: 1DM Plus

- The reference is the installed **1DM Plus** app, package `idm.internet.download.manager.plus`, **version 20.0 (code 30257)**, minSdk 24 / targetSdk 35. The free 1DM package `idm.internet.download.manager` (21.0 / 30271) is not the reference; do not use it for capture or acceptance. Do not uninstall or clear either app without separate approval.
- The installed Plus build is older than the 21.0 changelog. Use the changelog for 21.0 feature scope and Plus 20.0 for observable UI/behavior. Mark any 21.0-only item as "not observable on installed reference" unless a 21.0 Plus build is installed; then re-capture and diff.
- Use the local capture corpus under `captures/1dm-plus/` (gitignored) and the specs in `docs/1DM_COMPLETE_FEATURE_CAPTURE.md` §8 and `docs/1DM_BROWSER_MENU_51_FEATURES.md`. Commit structured notes/specs, not screenshots; keep the reference APK study-only and uncommitted.
- Capture manifest: package/name, edition (Plus), versionName/code, device/model, OS/API, display px/dpi/dp, orientation, theme, language, account/login state, network, test data/URL, date, method, capture root.
- No asset extraction or decompiling. Mirror behavior, structure/layout, and visual specs; use original or licensed icons/fonts/images. Copying proprietary assets/code is a rights issue, not a coding task.
- Serialize phone use with HyperDM testing; do not clear or uninstall 1DM Plus data without separate approval.

## Keep module boundaries intact

- Keep `:core` independent of Android-facing feature modules. `:app` wires browser, media, downloads, and storage together.
- `:downloads` owns transfer contracts. `:storage` implements persistence adapters. Keep the graph acyclic and wire storage through transfer interfaces.
- Consume `:testing` only through instrumentation-test configurations. Keep fixture code and assets out of the production APK.
- Keep media detection and ranking functional without external AI. Optional model ranking uses the existing strict response contract. Never include raw media URLs, credentials, or page contents in diagnostics or ranking requests.

## Official references

- [Android Gradle Plugin release notes](https://developer.android.com/build/releases/gradle-plugin)
- [Gradle Java compatibility](https://docs.gradle.org/current/userguide/compatibility.html)
- [Kotlin Gradle plugin compatibility](https://kotlinlang.org/docs/gradle-configure-project.html)
- [Compose compiler migration](https://kotlinlang.org/docs/compose-compiler-migration-guide.html)
- [GeckoView setup](https://firefox-source-docs.mozilla.org/mobile/android/geckoview/consumer/geckoview-quick-start.html)