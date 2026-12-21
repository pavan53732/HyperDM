# Build and release readiness notes

Status: **PENDING** - the release build has not been run against the current
working tree. Nothing in this document certifies that `assembleRelease` passes.
It records the facts gathered in a read-only audit (no Gradle, no adb) and the
checks that still need a real build.

Audited tree: `main` at HEAD `0447eb1`, ~152 uncommitted changes (all preserved).

## 1. Baseline facts

From `app/build.gradle.kts` and `gradle/libs.versions.toml`:

| Item | Value |
|---|---|
| applicationId | `com.hyperdm.app` |
| namespace | `com.hyperdm.app` |
| versionCode | `1` |
| versionName | `1.0.0` |
| minSdk / targetSdk | `26` / `36` |
| compileSdk | `37` (`compileSdkMinor = 2`) |
| Java/Kotlin target | JVM 17 |
| Android Gradle Plugin | `9.5.3` |
| Kotlin | `2.4.21` |
| Gradle wrapper | `9.9.4` (`distributionSha256Sum` pinned in `gradle/wrapper/gradle-wrapper.properties`) |
| KSP | `2.3.16` |
| Hilt | `2.61` |
| Room | `2.7.1` |
| Media3 | `1.11.1` |
| Compose BOM | `2025.06.00` |
| GeckoView | `161.0.20261118180411` |
| OkHttp | `4.12.0` |
| kotlinx.coroutines | `1.10.2` |

Notes:

- The baseline table in `AGENTS.md` (AGP 8.10.1, Kotlin 2.2.21, Gradle 8.11.1,
  compileSdk 36) predates the current pins; the values above are what the build
  files in this tree actually declare.
- GeckoView 161's AAR manifest declares `minSdkVersion 26`, exactly matching
  the app's `minSdk 26`. No API-floor conflict.

## 2. Release build configuration

`app/build.gradle.kts` release block:

- `isMinifyEnabled = true` (R8 code shrinking and obfuscation)
- `isShrinkResources = true` (resource shrinking)
- `proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")`
- **No `signingConfig`** - deliberate; the comment at lines 34-36 says signing
  material is not available in the repository and the APK must be signed out of
  band with a keystore kept outside the repo. No signing config was added.
- Debug build type is left at defaults (unminified).

`packaging.jniLibs.useLegacyPackaging = false`, so native libraries are stored
uncompressed and 16 KB aligned by AGP.

## 3. Existing release APK inspection (reference artifact only)

Path: `app/build/outputs/apk/release/app-release-unsigned.apk` (git-ignored).

| Metric | Value |
|---|---|
| Size | 542,954,455 bytes (~517.8 MiB / ~543 MB) |
| Last modified | 2026-12-17 06:18:58 |
| Zip entries | 265 |
| Uncompressed total | 546,459,305 bytes |
| ABIs (`lib/<abi>/`) | `arm64-v8a` 17 libs, `armeabi-v7a` 17, `x86_64` 17, `x86` 2 |

Largest entries:

| Size | Entry |
|---|---|
| 167,686,960 | `lib/x86_64/libxul.so` |
| 154,844,552 | `lib/arm64-v8a/libxul.so` |
| 118,271,144 | `lib/armeabi-v7a/libxul.so` |
| 15,565,118 | `assets/omni.ja` |
| 8,255,816 | `lib/x86_64/libgkcodecs.so` |
| 6,315,232 | `classes.dex` |

`aapt2 dump badging` on the artifact confirms `package com.hyperdm.app`,
versionCode 1, versionName 1.0.0, minSdk 26, targetSdk 36, compileSdk 37.

### ABI caveat

`x86` contains only `libandroidx.graphics.path.so` and
`libdatastore_shared_counter.so` - no `libxul.so` or `libgkcodecs.so`.
GeckoView does not provide 32-bit x86 natives, so the app will fail when
GeckoView loads on an x86 device/emulator. `arm64-v8a`, `armeabi-v7a` and
`x86_64` have complete GeckoView native sets.

### 16 KB page-size check

All 53 `.so` entries are stored uncompressed (`compress_type = 0`) and their
data offsets are 0 modulo 16384 (checked against the local file header extra
fields). This is a good sign that the packaging config works, but it was
measured on the stale artifact and must be repeated on the rebuilt APK (the
repo has an untracked `tools/verify/sixteen_kb_check.py` for this).

### Staleness

Zip entry timestamps are all `1981-01-01` (reproducible layout), so staleness
was judged by file mtime:

- APK built: 2026-12-17 06:18:58
- newest tracked source: 2026-12-18 04:45 (`app/.../manage/ManageViewModel.kt`)
- `app/build.gradle.kts` edited: 2026-12-18 04:53

The artifact is **stale** relative to the current sources and build config.
`app-metadata.properties` inside it records AGP 9.5.3, matching the current
catalog, but it is still not a release candidate.

## 4. R8 / ProGuard findings

Settings are correct for a minified release (`minify` + `shrinkResources`).
Rule-by-rule audit against the actual dependencies:

### GeckoView (pinned 161.0.20261118180411)

| Local rule | Verdict |
|---|---|
| `-keep class org.mozilla.geckoview.** { *; }` | Valid; already shipped in GeckoView's own `proguard.txt` |
| `-keep class org.mozilla.gecko.mozglue.JNIObject` + subclasses | Valid; the class exists in the 161 AAR; already shipped upstream |
| `JNITarget` / `WrapForJNI` / `ReflectionTarget` keeps | Valid; all three annotations exist in the 161 AAR; already shipped upstream |
| `-keepclassmembers ... WebExtension$MessageDelegate { onMessage }` | The one genuinely additive GeckoView rule; `MessageDelegate.onMessage` is implemented at `browser/src/main/kotlin/com/hyperdm/browser/HyperDMBrowser.kt:71-72` |

- **Stale comment:** `app/proguard-rules.pro:18-20` says the "pinned 130 AAR"
  is the reference. The catalog pins GeckoView 161.
- The 161 AAR's own `proguard.txt` still contains
  `-keep class org.mozilla.gecko.SysInfo { *; }`, and `SysInfo` is **not**
  present in the 161 AAR (verified by inspecting `classes.jar`). The local file
  correctly does not restate it, but the upstream rule targets a missing class.
  Watch the R8 output for missing-class notes on the next build.
- The local GeckoView rules are duplicative of the AAR consumer rules. They are
  harmless but limit shrinking of ~1299 GeckoView classes either way.

### Hilt 2.61

| Local rule | Verdict |
|---|---|
| `-keep @dagger.hilt.EntryPoint class * { *; }` | Broader than upstream. Hilt ships `-keep,allowobfuscation,allowshrinking @dagger.hilt.EntryPoint class *`. `EntryPoint` is used only in `app/src/debug/.../stress/TabStressRunner.kt`, which is absent from release |
| `-keep class dagger.hilt.** { *; }` | Works, but very broad; Hilt's generated components are directly referenced |
| `-keep class javax.inject.** { *; }` | Broad keep of small annotation types; not required for correctness in the usual case |
| `-keep class * extends dagger.hilt.internal.GeneratedComponent { *; }` | Conservative; generated components are referenced from generated code |

`@HiltAndroidApp` (`HyperDMApp.kt`), `@AndroidEntryPoint`
(`MainActivity.kt`, `DownloadForegroundService.kt`) and `@HiltViewModel`
classes exist in main source and are kept through manifest/generated code.

### Room (:storage)

- Entities and DAOs are in `storage/src/main/kotlin/com/hyperdm/storage/database/`
  (Bookmark, DownloadJob, History, SiteControl entities and DAOs;
  `HyperDatabase` extends `RoomDatabase`), so the local keeps match real usage.
- `room-ktx 2.7.1` ships an intentionally empty `proguard.txt`. The
  `room-runtime 2.7.1` AAR is not present in the local Gradle cache (only
  2.5.0/2.6.1), so its consumer rules could not be inspected here.

### Others

- **coroutines:** `kotlinx-coroutines-android 1.10.2` already ships
  `META-INF/proguard/coroutines.pro`, which keeps `AndroidDispatcherFactory`
  and `AndroidExceptionPreHandler`. The local rule at line 80 duplicates it;
  the comment claiming R8 full mode could still remove it is not supported by
  the shipped rules.
- **OkHttp:** OkHttp is a real dependency (`:core` exposes it via `api`, and it
  is used in `:media`, `:downloads` and `:app`). The restated OkHttp/SnakeYAML
  `-dontwarn` rules are valid.
- **Debug stress harness:** `-dontwarn com.hyperdm.app.stress.TabStressRunner`
  matches `Class.forName(...)` in `MainActivity.kt:133`, guarded by
  `BuildConfig.DEBUG`. Correct.
- **Compose:** no local keeps; runtime consumer rules suffice for `setContent`
  usage (no XML `ComposeView` inflation found).
- Media3, DataStore, WorkManager and Navigation have no local rules. Media3 and
  WorkManager ship consumer rules upstream; verify missing-class warnings in
  the build log for the rest.

Summary: no definitely missing keep rule was found, but the rule set is
conservative/duplicative rather than minimal, and R8 correctness on the current
tree is unproven until the release build runs.

## 5. Signing status

- `signingConfig` appears nowhere in the repo except the explanatory comment
  in `app/build.gradle.kts:34-36`. No signing config was added.
- No `*.jks` / `*.keystore` file exists anywhere in the tree at audit time.
- The existing APK is **unsigned**: no `META-INF/*.RSA/.SF/.DSA` entries, and
  `apksigner verify` reports `DOES NOT VERIFY` / `Missing META-INF/MANIFEST.MF`
  (no v1, v2 or v3 signature block).
- Distribution therefore requires signing out of band with a keystore kept
  outside the repository.

## 6. Leak risks and git hygiene

`.gitignore` currently covers: `.gradle/`, `build/`, `local.properties`,
`.idea/`, `*.iml`, `.cxx/`, `.codex/`, OS junk, `/.aichain.json`,
`/docs/HERMES-HANDOFF.md`, the Gemini conversation file, and the 1DM reference
APK. `local.properties` is machine-local (`sdk.dir=<local Android SDK>`) and is
ignored; never commit it.

Closed: `.gitignore` now covers `*.jks`, `*.keystore`, `.env`, `.env.*`,
`captures/`, `tools/verify/logs/`, `tools/workers/logs/`,
`tools/workers/logs-wave.txt`, `/.workbuddy-ai/`, root `*.log` files and
`.kotlin/`. Remaining gaps:

- `.claude/settings.local.json` and `.codex/hooks.json` are ignored only through
  `.git/info/exclude`, which is not shared with other clones.
- Generic `*.apk` is not ignored; only the specific 1DM study APK is. Release
  outputs are covered by `build/`, but copied APKs elsewhere are not.

Older commits still contain absolute paths in tracked evidence files
(`docs/PRIVACY_AUDIT.md` and some `captures/` notes). Those are historical
evidence, not configuration to copy; new files must use relative or
environment-based paths.

A pattern scan of tracked text files for `X-Amz-Signature`, `X-Goog-Signature`,
`Bearer `, `apiKey = "` and `signed_url` found no matches. This is a heuristic,
not proof that no secret exists. No keystore or signed media URL was found.

## 7. Release blockers

1. **Release build not verified on the current tree - PENDING.** The last APK
   predates current sources and `app/build.gradle.kts`; a fresh
   `assembleRelease` must run and its R8 output inspected.
2. **Unsigned release output.** There is no signing config and no keystore;
   the APK cannot be distributed until signed out of band with material kept
   outside the repo.
3. **Stale reference APK.** Do not treat the 17 Dec artifact as a release
   candidate; rebuild before measuring size, alignment or ABI content.
4. **ABI coverage.** 32-bit `x86` has no GeckoView native libraries. Either drop
   x86 from the supported set (and document it) or accept that it cannot run.
   Also decide whether a 543 MB universal APK is acceptable or whether ABI
   splits / an App Bundle are needed.
5. **Version identity.** `versionCode 1` / `versionName 1.0.0` must be confirmed
   or bumped before publishing; `applicationId` is `com.hyperdm.app`.
6. **`.gitignore` gaps** - closed on 2026-12-18 for signing material,
   `captures/`, logs and `.kotlin/`; `.workbuddy-ai/` is still not ignored.
7. **Machine-local paths in tracked docs** (`captures/1dm/SCREEN_MAP.md`,
   `captures/hyperdm/CURRENT_UI_INVENTORY.md`, `docs/PRIVACY_AUDIT.md`,
   `docs/SIXTEEN_KB_PLAN.md`); sanitize before publishing.
8. **ProGuard rule cleanup (non-blocking but do before release):** fix the
   stale "pinned 130" GeckoView comment, review the duplicative GeckoView,
   Hilt and coroutines keeps after the first successful R8 build, and check the
   build log for the upstream `SysInfo` missing-class note.
9. **16 KB alignment** was verified only on the stale APK; re-verify on the
   rebuilt one.

## 8. Checks that still require an actual build (lead runs later)

- `.\gradlew.bat :app:assembleRelease` on JDK 21 with the Gradle 9.9.4 wrapper;
  capture R8 and resource-shrinker warnings/notes (missing classes, unused
  rules, `SysInfo`).
- Confirm the output at `app/build/outputs/apk/release/app-release-unsigned.apk`
  is produced and remains unsigned.
- Re-measure the rebuilt APK: size, entry count, ABI list, and 16 KB `.so`
  alignment (`tools/verify/sixteen_kb_check.py`).
- `apksigner verify` on the rebuilt APK (expected: unsigned).
- Install and launch on the emulator, then run the verified direct MP4 flow as
  the regression gate.
- Unit tests and instrumentation tests on the current tree.
- Physical arm64 device run (still open per the project baseline).
- After out-of-band signing: `apksigner verify --print-certs` on the signed
  artifact.

## 16 KB page-size proposal (2026-12-18)

Pinned: `org.mozilla.geckoview:geckoview:161.0.20261118180411`. Every 64-bit `.so` (arm64-v8a, x86_64) in the AAR has `PT_LOAD p_align = 16384`; armeabi-v7a stays 4096 (32-bit, expected). Both APKs package all 53 `.so` entries at 16 KB-aligned ZIP offsets; `minSdkVersion` 26. The AAR metadata requires `compileSdk 37` (minor 2), which the project's `compileSdk 37.2` satisfies.

Evidence: `tools/verify/sixteen_kb_check.py`; full results in `docs/SIXTEEN_KB_PLAN.md` section 7. The checker fails the old GeckoView 130 AAR (4096 alignment on 64-bit libs), so it detects regressions.

Justify a further bump only if: a newer artifact keeps 64-bit `p_align >= 16384`, satisfies the installed `compileSdk` metadata, adds a documented benefit, and the checker is re-run on the APK and the new AAR.

16 KB runtime coverage: NOT VERIFIED. This machine's emulator image and phone use 4 KB pages. Do not claim 16 KB support until a 16384-page image passes.
