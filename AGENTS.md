# HyperDM agent instructions

These instructions apply throughout the repository. Read [CLAUDE.md](CLAUDE.md) and [docs/WAVE_6_INTEGRATION.md](docs/WAVE_6_INTEGRATION.md) for the current handoff and open integration checks before changing the implementation.

## Start here

- Inspect `git status --short --branch` and the relevant diff before editing. Preserve staged and unstaged user work. If another agent is editing the same files, coordinate the handoff before touching them.
- Work on the requested milestone. Use the connected physical phone (not an emulator) for all runtime and regression testing. See [CLAUDE.md](CLAUDE.md) for the latest handoff and open integration checks.
- Keep machine-local paths, `local.properties`, private chat transcripts, secrets, signed media URLs, generated build files, and machine-specific IDE metadata out of commits. Commit or push only when the user asks.

## Workstation inventory

Verified on 2026-12-02. Check the current machine when an environment differs.

| Component | Observed on the HyperDM Windows machine |
|---|---|
| Android Studio | 2026.2.2 installation, product build `AI-262.10968.63.2622.17032966` |
| Android Studio runtime | Bundled JetBrains Runtime 25.0.4.1 |
| Separate Gradle JDK | Microsoft OpenJDK 21.0.9 |
| Android SDK | `%LOCALAPPDATA%\Android\Sdk`. SDK Platforms 34, 35, 36, 37.0 and 37.2 are installed. |
| SDK tools | Build-Tools 34.0.0, 35.0.0, 36.0.0 and 36.1.0, Platform-Tools 37.0.3, Emulator 37.3.10. The local SDK has no `cmdline-tools` directory. |
| Gradle | The wrapper is pinned to Gradle 9.9.4. Command-line builds use JDK 21. Verify the Android Studio Gradle JDK locally. |

On another machine, install the SDK Platform matching `compileSdk` separately from Build-Tools. Let AGP choose its default Build-Tools and install that package if requested.

## Build baseline

The debug build and unsigned release build compile cleanly, and ABI-split APKs are configured (`arm64-v8a`, `armeabi-v7a`). All device testing must run directly on the connected physical phone (`ZA223MZ5LX`, `arm64-v8a`), not on an emulator. Release signing and 16 KB runtime coverage remain open.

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

Record the Gradle version and JVM reported by the wrapper, whether Android Studio sync succeeded, and the build exit status. For a successful default debug build, check `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` (and `app-armeabi-v7a-debug.apk`).

**Device testing policy (physical phone only, clean reinstall):**
- Always perform device/runtime tests directly on the connected physical phone (`adb devices -l`, e.g., `ZA223MZ5LX`). Do **not** launch or test on an emulator unless the user explicitly asks for one.
- Before installing a build for testing, uninstall any existing HyperDM package on the phone first, then install the latest ABI-matching APK and launch it:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s <SERIAL> uninstall com.hyperdm.app
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s <SERIAL> install -g app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" -s <SERIAL> shell am start -n com.hyperdm.app/.MainActivity
```

Do not report device verification when only compilation passed. For a failed check, report the first actionable error.

## Official references

- [Android Gradle Plugin release notes](https://developer.android.com/build/releases/gradle-plugin)
- [Gradle Java compatibility](https://docs.gradle.org/current/userguide/compatibility.html)
- [Kotlin Gradle plugin compatibility](https://kotlinlang.org/docs/gradle-configure-project.html)
- [Compose compiler migration](https://kotlinlang.org/docs/compose-compiler-migration-guide.html)
- [GeckoView setup](https://firefox-source-docs.mozilla.org/mobile/android/geckoview/consumer/geckoview-quick-start.html)
