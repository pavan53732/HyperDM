# HyperDM instructions for Claude Code

Last updated: 2026-12-27. AGENTS.md is the canonical policy; this file adds Claude Code workflow and build commands.

Read [AGENTS.md](AGENTS.md), [docs/1DM_COMPLETE_FEATURE_CAPTURE.md](docs/1DM_COMPLETE_FEATURE_CAPTURE.md), and the relevant current build files before editing. System and dependency pins in the current build files take precedence over early setup snapshots. Preserve existing changes and use browser/media/download/storage module boundaries. Read [docs/1DM_BROWSER_MENU_51_FEATURES.md](docs/1DM_BROWSER_MENU_51_FEATURES.md) when working on browser menu or navigation behavior.

## Non-negotiables

- **Physical phone only.** Use `ZA223MZ5LX` for all runtime, instrumentation and regression testing. Never launch or use an emulator, including for smoke tests, `adb install` targets or `am instrument`; do not invoke the `emulator` binary or start an AVD on this PC.
- **Clean reinstall per build.** After any build that produces an installable APK, uninstall the old app, install the latest ABI-matched APK, launch it, and verify on that new install before reporting. See AGENTS.md for the full policy, failure handling, serialization, and commands.
- **Commit only when the user asks.** Stage only intended files; never `git add -A`; keep `.spannercg/`, `.verify/`, `reports/`, `spannercg.json`, `local.properties`, build outputs, and IDE metadata out of commits. LF→CRLF warnings from `core.autocrlf` are normal.
- **Privacy in logs.** No raw media URLs, signed parameters, credentials, cookies, or page contents in logs, reports, or diagnostics. Redact logcat before sharing.

## Reference app: 1DM Plus

The reference is the installed **1DM Plus** app (`idm.internet.download.manager.plus`, 20.0 / 30257), not the free 1DM package. Use `captures/1dm-plus/` and the specs in the master capture doc §8 and the browser-menu doc; commit notes/specs, not screenshots. The Plus build is 20.0 while the changelog targets 21.0 — mark 21.0-only items as not observable unless a 21.0 Plus build is installed. No asset extraction or decompiling; mirror behavior, structure, and style with original or licensed assets. Serialize phone use and do not clear or uninstall 1DM Plus data without approval. See AGENTS.md for the full protocol.

## Starting point

This repository is a working handoff from earlier implementation streams. Independently check which features are connected to production screens. Earlier testing verified JVM suites, pause/resume after restart, malformed-range fallback, cancellation, and an MP4 download with a hash match. That earlier MP4 check used an API 37 emulator; that path is retired, so rerun the equivalent regression on `ZA223MZ5LX`. The prior APK is a debug build.

## Delegate and integrate

Use Claude Code subagents in small batches with explicit ownership and acceptance checks. One lead owns shared integration files and schedules all device and Gradle runs, serializing access to the single phone. Each agent must perform the per-build clean reinstall on `ZA223MZ5LX` and verify its work on that new install before reporting; an agent may not report device verification from an older install or an emulator. Pass each subagent the relevant architecture section, scope, expected evidence, and current commit. Record real results and reconcile changes before advancing.

### Historical workstreams (only if a milestone reactivates them)

These describe earlier implementation streams, not current scope. The current checklist is `docs/1DM_COMPLETE_FEATURE_CAPTURE.md`; use its acceptance gates rather than treating these tasks as new work.

1. **GeckoView and navigation.** Wire the existing popup, same-tab redirect, external launch, and protection state logic into the real session and Compose UI. Verify legitimate sign-in and approved navigation, unsolicited popup handling, same-tab fallback, brief approval, site relaxation, undo, and accessibility using paired cross-site controlled fixtures.
2. **Browser UI and media attribution.** Fix stale media after document/tab navigation, address updates, and bottom navigation. Wire approved share/paste entry. Keep raw source URLs, credentials, and signed parameters out of diagnostics.
3. **HLS and DASH.** Wire supported authorized VOD discovery, quality and track selection, transfer, progress, and media output. Test playable outputs on-device and expose accurate handling for live, unsupported encryption, unavailable streams, and host waits. Preserve the host's authentication and access controls.
4. **Storage and execution.** Verify MediaStore, SAF permissions and revocation, interrupted publication, foreground notification and controls, restart recovery, and relevant Android API-level behavior directly on the connected physical phone. Follow AGENTS.md for the clean reinstall, serialization, and failure-handling rules; never use an emulator or `pm clear`.
5. **AI settings and privacy.** Verify production wiring for optional ranking, secure local API key storage, editable Base URL and Model ID, connection-test staleness, strict candidate ranking responses, and local fallback without an AI account.
6. **Release and independent QA.** Check pinned dependencies, signed APK verification, an unsigned release artifact when signing is unavailable, ProGuard config, ABI and archive size, and both native ELF LOAD and ZIP alignment. The prior debug ZIP alignment passed; Hermes reported GeckoView native binaries with 4 KB LOAD alignment and no 16 KB-device verification. Investigate a compatible GeckoView upgrade and test it on a 16 KB image or device before claiming support. Keep signing keys outside the repository and request authorization separately for publication.

## Windows build and device testing

- Repo uses the Gradle wrapper, AGP and Kotlin pins in `gradle/libs.versions.toml`. Active stack: Gradle 9.9.4 (wrapper), AGP 9.5.3, Kotlin 2.4.21 (applied by AGP's built-in Kotlin support), KSP 2.3.16, GeckoView `161.0.20261118180411`, Espresso 3.7.0, JDK 21. The Android baseline is min SDK 26, compileSdk 37 with compileSdkMinor 2, targetSdk 36. Use the installed Microsoft JDK 21 and Android SDK under the Windows user profile. Set the environment:
  ```powershell
  $env:JAVA_HOME="C:\Program Files\Microsoft\jdk-21.0.9.10-hotspot"
  $env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
  ```
- Run `gradlew.bat --version`, `gradlew.bat :app:assembleDebug`, and the applicable unit tests. Use offline mode if dependencies are cached. Record actionable missing dependencies, rather than equating a packaged APK with passed tests. Build release and verify whichever artifact was actually produced.
- Unit tests (all six modules; all must exit 0):
  ```powershell
  .\gradlew.bat :app:testDebugUnitTest :browser:testDebugUnitTest :media:testDebugUnitTest :downloads:testDebugUnitTest :storage:testDebugUnitTest :core:testDebugUnitTest --offline --max-workers=1
  ```
  JVM-only runs do not need a phone reinstall. Only builds that produce an installable APK trigger the clean phone reinstall.
- Phone verification: see AGENTS.md for the canonical clean-reinstall, instrumentation, serialization, failure-handling, and evidence rules. In short: phone only, clean reinstall every build, one agent at a time, no `pm clear` or device wipe, and report the first actionable error.
- Use synthetic or authorized controlled media. Record expected behavior, commands, serial/API level, test counts, and pass/fail evidence. Check APK signature, ZIP alignment, and ELF alignment separately.
- **Definition of done.** Build exits 0; all unit suites exit 0; the clean install on `ZA223MZ5LX` succeeds; the app launches; targeted instrumentation/UI tests pass; evidence is recorded; no emulator was used; no stale install was verified; no user files were deleted.

Track work to the documented acceptance gates. Continue through recoverable errors, and report remaining gaps, verified results, and artifact paths. Keep Git history and user files intact. Commit or push only on a separate user request authorizing that action.