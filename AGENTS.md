# HyperDM agent instructions

These instructions apply throughout the repository. Read [the project plan](docs/PROJECT_PLAN.md), [the architecture](docs/ARCHITECTURE.md), and [the project structure](docs/PROJECT_STRUCTURE.md) before changing their implementation.

## Start here

- Inspect `git status --short --branch` and the relevant diff before editing. Preserve staged and unstaged user work. If another agent is editing the same files, coordinate the handoff before touching them.
- Work on the requested milestone. Use the verified direct MP4 emulator workflow as a regression gate. See [CLAUDE.md](CLAUDE.md) for the latest handoff and open integration checks.
- Keep machine-local paths, `local.properties`, private chat transcripts, secrets, signed media URLs, generated build files, and machine-specific IDE metadata out of commits. Commit or push only when the user asks.

## Workstation inventory

Verified on 2026-12-02. Check the current machine when an environment differs.

| Component | Observed on the HyperDM Windows machine |
|---|---|
| Android Studio | 2026.2.2 installation, product build `AI-262.10968.63.2622.17032966` |
| Android Studio runtime | Bundled JetBrains Runtime 25.0.4.1 |
| Separate Gradle JDK | Microsoft OpenJDK 21.0.9 |
| Android SDK | `%LOCALAPPDATA%\Android\Sdk`. SDK Platforms 34, 35, and 36 are installed. |
| SDK tools | Build-Tools 34.0.0 and 36.1.0, Platform-Tools 37.0.3, Emulator 37.3.10. The local SDK has no `cmdline-tools` directory. |
| Gradle | The wrapper is pinned to Gradle 8.11.1. Command-line builds used JDK 21. Verify the Android Studio Gradle JDK locally. |

On another machine, install SDK Platform 36 separately from Build-Tools. Let AGP choose its default Build-Tools and install that package if requested.

## Build baseline

The debug build and direct MP4 flow have been verified on the API 37 emulator. Re-run the build, unit tests, and emulator regressions after integration changes. Release, physical-device, and 16 KB runtime coverage remain open.

| Component | Current baseline |
|---|---|
| Android SDK | `minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`, as defined in the project plan |
| Gradle daemon JDK | Installed Microsoft JDK 21. Set **Gradle JDK** in Android Studio and match it in the shell. JDK 25 is suitable for the IDE itself. Gradle 8.11.1 cannot run on it. |
| Gradle Wrapper | 8.11.1. Check in the wrapper scripts, JAR, properties, and the official distribution SHA-256. |
| Android Gradle Plugin | 8.10.1 |
| Kotlin and Compose compiler | Kotlin 2.2.21 and `org.jetbrains.kotlin.plugin.compose` 2.2.21. Use the matching plugin in each Compose module and remove the legacy compiler-extension pin when migrating. Manage Compose UI libraries separately with the BOM. |
| Java and Kotlin compilation targets | Keep them aligned per module. The Gradle daemon's JDK does not set the bytecode target or the minimum Android SDK. |

Keep exact dependency and plugin versions in `gradle/libs.versions.toml`, and use the generated `libs` aliases. Keep the Gradle distribution version in `gradle/wrapper/gradle-wrapper.properties`. Keep repository declarations in `settings.gradle.kts` and retain `FAIL_ON_PROJECT_REPOS`. Check the official compatibility tables together when changing a pin. Use Gradle sync and a wrapper build to verify the result.

For GeckoView, use the exact published artifact version from Mozilla Maven and the `org.mozilla.geckoview` group. Verify the supported Android API range and device ABI when selecting the release. Introduce or update other libraries when the milestone uses them, and verify each exact pin against the build.

## Keep module boundaries intact

- Keep `:core` independent of Android-facing feature modules. `:app` wires browser, media, downloads, and storage together.
- `:downloads` owns transfer contracts. `:storage` implements persistence adapters. Keep the graph acyclic and wire storage through transfer interfaces.
- Consume `:testing` only through instrumentation-test configurations. Keep fixture code and assets out of the production APK.
- Keep media detection and ranking functional without external AI. Optional model ranking uses the existing strict response contract. Never include raw media URLs, credentials, or page contents in diagnostics or ranking requests.

## Verify build changes

After the wrapper and SDK are in place, use the project root and run:

```powershell
.\gradlew.bat --version
.\gradlew.bat :app:assembleDebug
```

Record the Gradle version and JVM reported by the wrapper, whether Android Studio sync succeeded, and the build exit status. For a successful default debug build, check `app/build/outputs/apk/debug/app-debug.apk`. When a device or emulator is available, install and launch it to verify the launcher separately. Do not report device verification when only compilation passed. For a failed check, report the first actionable error.

## Official references

- [Android Gradle Plugin 8.10 compatibility](https://developer.android.com/build/releases/agp-8-10-0-release-notes)
- [Gradle Java compatibility](https://docs.gradle.org/current/userguide/compatibility.html)
- [Kotlin Gradle plugin compatibility](https://kotlinlang.org/docs/gradle-configure-project.html)
- [Compose compiler migration](https://kotlinlang.org/docs/compose-compiler-migration-guide.html)
- [GeckoView setup](https://firefox-source-docs.mozilla.org/mobile/android/geckoview/consumer/geckoview-quick-start.html)
