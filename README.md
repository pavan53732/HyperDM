# HyperDM

Android download manager and privacy-focused browser built with Jetpack Compose, Material 3, GeckoView, Hilt, Room, Media3, and jlibtorrent.

## Module Architecture

- **`:core`** — Pure Kotlin domain models, preferences contracts, security/crypto abstractions, and network ports (no Android UI dependencies).
- **`:browser`** — GeckoView session lifecycle, tab management, search/suggest, adblock/filter matching, site controls, reader/translate/userscript ports.
- **`:media`** — Media catalog discovery, HLS/DASH/MP4 probing, segment planning, and muxing/output assembly.
- **`:downloads`** — Transfer engine, download queue, pause/resume/retry scheduling, torrent engine adapter (jlibtorrent), and **experimental** cloud resolver contracts (no bundled `yt-dlp`, `aria2`, or `ffmpeg` binaries).
- **`:storage`** — Room database (`HyperDatabase`), DataStore preference adapters, encrypted backup/vault crypto, and SAF/MediaStore output publishing.
- **`:app`** — Jetpack Compose UI, Hilt DI modules (`NetworkModule`, `DatabaseModule`, `BrowserModule`, `DownloadsModule`, `VaultModule`, `CloudModule`, `UserscriptModule`), foreground services, and navigation.
- **`:testing`** — Instrumentation test fixtures (excluded from production APKs).

## Build & Verification

- **JDK**: Microsoft OpenJDK 21 (Gradle Wrapper 9.9.4, AGP 9.5.3, Kotlin 2.4.21)
- **Android SDK**: `minSdk = 26`, `targetSdk = 36`, `compileSdk = 37` (`compileSdkMinor = 2`)

```powershell
# Run all JVM unit tests
.\gradlew.bat :app:testDebugUnitTest :browser:testDebugUnitTest :media:testDebugUnitTest :downloads:testDebugUnitTest :storage:testDebugUnitTest :core:testDebugUnitTest --offline --max-workers=1

# Build ABI-split debug APKs
.\gradlew.bat :app:assembleDebug
```

See [docs/WINDOWS_VERIFICATION_HANDOFF.md](docs/WINDOWS_VERIFICATION_HANDOFF.md) for physical device (`ZA223MZ5LX`) clean-reinstall and manual/instrumentation verification steps.
