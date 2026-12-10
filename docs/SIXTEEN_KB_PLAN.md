# 16 KB page-size plan: GeckoView 161 upgrade

Status: investigation only (2026-12-10). This document is the only file written; no
production, build or wrapper file was changed.

Decision: **defer**. The upgrade is blocked by the offline toolchain and by the absence of
any 16 KB runtime image, and a constrained-resolution workaround would be an unsupported
hack that cannot be verified. Details and the full plan are below.

Related evidence: `docs/VERIFICATION_REPORT.md` ("16 KB page compatibility: blocked").

---

## 1. Measured evidence

### 1.1 Native ELF `PT_LOAD` alignment

The cached AARs were scanned directly (ELF program headers, minimum `p_align` over every
`PT_LOAD` segment, per ABI):

| GeckoView | ABIs in AAR | 64-bit libs (arm64-v8a / x86_64) | 32-bit libs |
|---|---|---|---|
| `130.0.20240913135723` | arm64-v8a, armeabi-v7a, x86, x86_64 | 4096 / 4096 (12 libs each) | 4096 (12 each) |
| `161.0.20261118180411` | arm64-v8a, armeabi-v7a, x86_64 | **16384 / 16384** (15 libs each) | armeabi-v7a 4096 (15) |

Notes:

- This refines the verification report's "minimum `p_align = 16384` for 161". That is true
  for the 64-bit ABIs, which is what a 16 KB device loads. The 32-bit `armeabi-v7a`
  libraries remain 4 KB aligned; 16 KB-page Android devices are 64-bit and never load them.
- GeckoView 161 drops the 32-bit `x86` ABI. The current APK ships four ABIs; 161 ships three.
- ZIP alignment is already correct (`zipalign -c -P 16`) and `packaging.jniLibs
  .useLegacyPackaging = false` is already set in `app/build.gradle.kts`. ELF alignment, not
  ZIP alignment, is the failure.

### 1.2 Offline toolchain inventory

Checked in `%USERPROFILE%\.gradle\caches\modules-2\files-2.1`,
`%USERPROFILE%\.gradle\wrapper\dists` and `%LOCALAPPDATA%\Android\Sdk`:

| Component | Cached / installed | Required by GeckoView 161 path | Available offline |
|---|---|---|---|
| AGP `com.android.tools.build:gradle` | 8.10.1, 8.2.0 | 9.1.0+ (androidx.core 1.19.1) | **No** |
| Kotlin Gradle plugin | 1.9.22, 1.9.23, 2.2.21 | 2.4.x (stdlib 2.4.21) | **No** |
| Gradle distribution | 8.11.1, 8.2 | 9.x for AGP 9.1 | **No** |
| Android SDK platform | android-34, 35, 36 | android-37 (GeckoView 161: compileSdk 37.2) | **No** |
| Build-Tools | 34.0.0, 35.0.0, 36.1.0 | 37.x preferred | No (36.1.0 usable for zip checks) |
| GeckoView | 130.0.20240913135723, 161.0.20261118180411 | 161 (16 KB, 64-bit) | Yes |
| androidx.core / core-ktx | 1.12.0, 1.16.0, 1.19.1 | 1.19.1 | Yes (AAR cached) |
| androidx.lifecycle runtime-ktx | 2.7.0, 2.9.0, 2.11.0 | 2.11.0 | Partly: 2.11.0 has only POM/module, no AAR |
| androidx.media3 exoplayer | 1.7.1, 1.11.1 | 1.11.1 | Partly (some 1.11.1 AARs cached) |
| kotlin-stdlib | through 2.2.21, plus 2.4.21 | 2.4.21 | Partly: 2.4.21 has no JAR cached |
| play-services-fido | 21.3.1 | 21.3.1 | Yes |
| snakeyaml | 2.2 | 2.2 | Yes |
| android-37 platform SDK | not found anywhere under Android SDK or Gradle caches | required | **No** |

### 1.3 16 KB system images and AVDs

Exact answer: **no 16 KB system image is installed.**

`%LOCALAPPDATA%\Android\Sdk\system-images` contains only:

- `android-36.1\google_apis_playstore\x86_64`
- `android-37.0\google_apis_playstore\x86_64`

Both are standard Google Play x86_64 images. The only AVD is `Medium_Phone_API_37.0`
(`C:\Users\pavan\.android\avd\Medium_Phone.avd`, `hw.cpu.arch=x86_64`,
`image.sysdir.1=system-images\android-37.0\google_apis_playstore\x86_64\`). The verification
report measured its page size as **4096**. The emulator exposes no page-size flag, and page
size is a property of the system image, so the installed AVD cannot exercise 16 KB pages.

---

## 2. Why this is not a version bump

Hard AAR metadata (read from each AAR's
`META-INF/com/android/build/gradle/aar-metadata.properties`):

| Artifact | `minCompileSdk` | `minCompileMinorSdk` | `minAndroidGradlePluginVersion` |
|---|---:|---:|---|
| GeckoView 161 | **37** | **2** | 1.0.0 |
| androidx.core 1.19.1 | **37** | 0 | **9.1.0** |
| media3-common 1.11.1 | 36 | 0 | 1.0.0 |

GeckoView 161's POM/module declares `requires` on: `kotlin-stdlib 2.4.21`,
`androidx.annotation 1.11.0`, `annotation-experimental 1.6.0`, `androidx.collection 1.7.0`,
`androidx.core 1.19.1`, `lifecycle-common 2.11.0`, `lifecycle-process 2.11.0`,
`play-services-fido 21.3.1`, `snakeyaml 2.2`, and `media3-common/datasource/decoder/
exoplayer/exoplayer-hls 1.11.1`.

Additional findings:

- AGP 8.10.1 does not even read `minCompileMinorSdk` (the string is absent from its JAR), so
  it cannot correctly honor GeckoView's `compileSdk 37.2` requirement.
- GeckoView 161's `classes.jar` has no Kotlin module metadata; GeckoView is Java. The Kotlin
  metadata risk is therefore in the `kotlin-stdlib 2.4.21` graph, not in GeckoView classes.
  The Kotlin 2.2.21 compiler cannot be assumed to read 2.4 metadata, and the 2.4.21 JAR is
  not cached in any case.
- AGP 9.1 also needs Gradle 9.x and JDK 17+; the wrapper is 8.11.1 (JDK 21 is fine).

---

## 3. Constrained resolution assessment

Forcing the older androidx/kotlin versions while keeping GeckoView 161
(`androidx.core 1.16.0`, `lifecycle 2.9.0`, `media3 1.7.1`, `kotlin-stdlib 2.2.21`) was
evaluated from the cached metadata.

Mechanically it is possible: GeckoView's POM uses soft `requires`, not `strictly`, so a
Gradle constraint or `resolutionStrategy.force` would downgrade them.

It is **not plausible as a supported path**, for these exact reasons:

1. **GeckoView 161 itself declares `minCompileSdk=37` (minor 2).** Constraining androidx does
   not change this. With compileSdk 36 the build fails in `checkDebugAarMetadata`.
2. **The only bypass is unsupported.** AGP 8.10.1 does expose
   `android.experimental.disableCompileSdkChecks` (BooleanOption), which would skip the
   metadata check. GeckoView is precompiled, so it may link, but it was built against API 37
   and newer androidx; running it on a 36-targeted app risks `NoSuchMethodError` /
   `NoClassDefFoundError` at runtime, which compilation would not catch.
3. **Missing artifacts.** Even a spike needs `lifecycle-runtime 2.11.0` (no AAR),
   `kotlin-stdlib 2.4.21` (no JAR), and many transitive AARs. Forcing every one to a cached
   version makes the graph diverge further from what GeckoView was built against.
4. **No way to verify.** There is no 16 KB image and no android-37 platform, so either the
   bypass build is unverifiable or it cannot be built at all.

Conclusion: only an explicitly unsupported spike is possible, and it cannot produce a
passing, evidence-backed result. It should not be attempted on the main tree.

---

## 4. Upgrade plan (execute when the prerequisites are available)

### Phase 0 - prerequisites (network / hardware)

1. SDK Platform 37 (and matching Build-Tools) installed.
2. AGP 9.1.x, Gradle 9.x, Kotlin 2.4.x, and the matching KSP.
3. A 16 KB page-size system image (create an AVD from it) or a 16 KB physical device.
4. A clean baseline: `git status` clean apart from this document, current build/tests green.

### Phase 1 - exact file changes

| File | Change |
|---|---|
| `gradle/wrapper/gradle-wrapper.properties` | `distributionUrl` to the Gradle 9.x binary distribution; update `distributionSha256Sum`; keep `validateDistributionUrl=true`. |
| `gradle/libs.versions.toml` | `agp = "9.1.x"`; `kotlin = "2.4.x"`; `ksp = "<kotlin>-<ksp>"`; `geckoview = "161.0.20261118180411"` (or a newer 16 KB-aligned release). Raise `androidxCore = "1.19.1"`, `androidxLifecycle = "2.11.0"`, `media3 = "1.11.1"` if the resolved graph requires them; otherwise keep the current pins and record why. Re-check `composeBom`, `hilt`, `navigation`, `room`, `datastore`, `work` for AGP 9 / Kotlin 2.4 compatibility. |
| `app/build.gradle.kts` | `compileSdk = 37`; decide `targetSdk` (keep 36 unless there is a reason to move); migrate any AGP 9 DSL removals (for example `kotlinOptions` to the `kotlin { compilerOptions { } }` block). Keep `packaging.jniLibs.useLegacyPackaging = false`. |
| `browser/build.gradle.kts`, `core/...`, `downloads/...`, `media/...`, `storage/...`, `testing/...` | `compileSdk = 37` in each module (all seven currently pin 36). Apply the same Kotlin DSL migration. |
| `gradle.properties` | Do **not** add `android.experimental.disableCompileSdkChecks` to the main tree; it is spike-only. |
| `settings.gradle.kts` | No change expected; Mozilla Maven stays for GeckoView. |
| `app/proguard-rules.pro` | Re-check after the GeckoView major version jump. |

### Phase 2 - expected integration work

GeckoView 130 to 161 spans many releases. Budget for API removals/renames in the browser
module, not just dependency resolution. Recompile and fix each call site against the new
artifact; do not silence errors with reflection.

### Phase 3 - verification sequence

Run from the repository root with JDK 21 and the SDK environment set.

1. `.\gradlew.bat --version` - confirm Gradle 9.x and JDK 21.
2. `.\gradlew.bat :app:dependencies --configuration debugRuntimeClasspath` - confirm
   GeckoView 161 and the resolved androidx/kotlin versions.
3. `.\gradlew.bat :app:testDebugUnitTest` - baseline is **798 tests, 0 failures**; every
   module must stay green.
4. `.\gradlew.bat :app:assembleDebug` - must pass `checkDebugAarMetadata` without bypass.
5. `.\gradlew.bat :app:assembleRelease` - unsigned release must still build.
6. APK checks:
   - `apksigner verify --print-certs app\build\outputs\apk\debug\app-debug.apk`
   - `zipalign -c -P 16 -v 4 app\build\outputs\apk\debug\app-debug.apk`
   - Re-run the ELF `PT_LOAD` scan: every 64-bit ABI library must report `p_align >= 16384`.
7. 16 KB runtime (only with a 16 KB image/device):
   - `adb -s SERIAL shell getconf PAGE_SIZE` must print `16384`.
   - `adb -s SERIAL install -r -g app\build\outputs\apk\debug\app-debug.apk`
   - Launch `com.hyperdm.app/.MainActivity`, then rerun the controlled MP4 fixture
     (detect, download, publish, hash-match, play) and a short tab stress smoke.
8. Record commands, serial, API level, page size, test counts and pass/fail in
   `docs/VERIFICATION_REPORT.md`.

### Phase 4 - rollback

- Work on a branch (for example `chore/geckoview-161-16kb`) and do not commit a partial
  migration.
- Rollback is a file revert: `git checkout -- gradle/libs.versions.toml
  gradle/wrapper/gradle-wrapper.properties app/build.gradle.kts browser/build.gradle.kts
  core/build.gradle.kts downloads/build.gradle.kts media/build.gradle.kts
  storage/build.gradle.kts testing/build.gradle.kts`.
- The known-good pin is GeckoView `130.0.20240913135723` with AGP 8.10.1, Gradle 8.11.1,
  Kotlin 2.2.21, compileSdk 36.
- If the Gradle daemon or project cache is inconsistent: `.\gradlew.bat --stop`, then delete
  only the project `build/` and `.gradle/` directories (never the shared user caches).

---

## 5. Blocked versus attemptable now

| Item | Status |
|---|---|
| AGP 9.1, Gradle 9.x, Kotlin 2.4.x | Blocked - not cached; needs network |
| SDK Platform 37 | Blocked - not installed; needs network |
| 16 KB runtime verification | Blocked - no 16 KB system image or device |
| GeckoView 161 64-bit ELF alignment | Verified by static inspection (16384) |
| Full build/test/emulator evidence | Blocked |
| Unsupported spike with forced old androidx and disabled AAR checks | Technically possible, not recommended: unverifiable and risks runtime linkage failures |

---

## 6. First command

Baseline check before any upgrade work:

```powershell
.\gradlew.bat --version
```

Expected today: Gradle 8.11.1 on JDK 21. To re-check whether the toolchain has appeared
before starting, inspect
`%USERPROFILE%\.gradle\caches\modules-2\files-2.1\com.android.tools.build\gradle` and
`%LOCALAPPDATA%\Android\Sdk\platforms`.
