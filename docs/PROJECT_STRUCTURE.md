# HyperDM project structure

This is the proposed Android source layout. The top-level README and the three documentation files exist today. The Gradle modules below are created as their milestones begin.

```text
HyperDM/
├── README.md
├── docs/
│   ├── PROJECT_PLAN.md
│   ├── ARCHITECTURE.md
│   └── PROJECT_STRUCTURE.md
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── kotlin/com/hyperdm/app/
│       │   │   ├── browser/
│       │   │   ├── downloads/
│       │   │   ├── navigation/
│       │   │   └── settings/
│       │   └── res/
│       └── androidTest/
├── core/
│   └── src/
│       ├── main/kotlin/com/hyperdm/core/
│       │   ├── network/
│       │   └── preferences/
│       └── test/
├── browser/
│   └── src/
│       ├── main/
│       │   ├── kotlin/com/hyperdm/browser/
│       │   │   ├── session/
│       │   │   ├── navigation/
│       │   │   ├── protection/
│       │   │   ├── observation/
│       │   │   └── history/
│       │   └── assets/extensions/hyperdm/
│       │       └── manifest.json
│       ├── test/
│       └── androidTest/
├── media/
│   └── src/
│       ├── main/kotlin/com/hyperdm/media/
│       │   ├── catalog/
│       │   ├── ranking/
│       │   └── manifest/
│       └── test/
├── downloads/
│   └── src/
│       ├── main/kotlin/com/hyperdm/downloads/
│       │   ├── queue/
│       │   ├── transfer/
│       │   ├── processing/
│       │   └── background/
│       ├── test/
│       └── androidTest/
└── storage/
    └── src/
        ├── main/kotlin/com/hyperdm/storage/
        │   ├── database/
        │   ├── preferences/
        │   └── files/
        ├── test/
        └── androidTest/
```

Each module will own its `build.gradle.kts`. Use a shared version catalog and Gradle wrapper. Android UI resources, entry points, and app-wide dependency wiring live in `:app`. The planned GeckoView extension lives under `browser/src/main/assets/extensions/hyperdm/`, alongside any extension-specific filtering resources.

## Module responsibilities and dependencies

| Module | Owns | Project dependencies |
|---|---|---|
| `:app` | Compose screens, Android share intent, browser toolbar and picker, download UI, app navigation, and runtime wiring | `:core`, `:browser`, `:media`, `:downloads`, `:storage` |
| `:core` | Shared HTTP client, scoped request-context contract, and global app preference contracts | None |
| `:browser` | Engine sessions, tabs, bookmarks, history, navigation decisions, site overrides, and source observations | `:core` |
| `:media` | Authorized manifest fetches, parsing, candidate grouping and ordering, track and variant metadata | `:core` |
| `:downloads` | Transfer preferences, queue, transfer state, retries and recovery, background execution, file assembly, and publication contract | `:core` |
| `:storage` | Room and DataStore adapters, checkpoint persistence, staging, and destination adapters | `:core`, `:browser`, `:downloads` for persistence and destination interfaces |

Browser code exposes observations without depending on the media catalog. App wiring adapts observations to catalog inputs and selected variants to download requests. Core, browser, and downloads own their persistence contracts, which storage implements. Keep Android browser and transfer code out of core. Optional engines start as adapters inside the owning modules.

## Build sequence

1. Create the Gradle wrapper and version catalog, then wire the app, core, browser, downloads, and storage for one direct download.
2. Add the media module and integrate observations, the toolbar picker, and HLS manifests with the browser guard.
3. Extend downloads with DASH, processing, and restart recovery. Add tests for checkpoint validity and final file publication.
4. Complete browser settings, private browsing, history, and advanced transfers. Package optional engines only after their implementation decisions are verified.

## Verification locations

| Location | Coverage |
|---|---|
| `core/src/test/` | Request-context scope, redirect credential handling, and app preference defaults. |
| `browser/src/androidTest/` | GeckoView extension and delegate hooks, frame and document attribution, private-session behavior, and playback with navigation blocking enabled. |
| `browser/src/test/` | Policy decisions for tabs, redirects, external-app requests, and intentional navigation. |
| `media/src/test/` | Manifest parsing, multiple variants, subtitle tracks, duplicate segments, candidate ordering, and fallback when optional model ranking is unavailable. |
| `downloads/src/test/` | Queue transitions, range validation, request retries, cancellation, and restart scenarios. |
| `downloads/src/androidTest/` | Android background execution, stop and restart recovery, and on-device media assembly if a native processor is selected. |
| `storage/src/test/` | Filename normalization and path or destination naming logic. |
| `storage/src/androidTest/` | Room migrations, MediaStore publication, document-provider permission handling, and temporary-file recovery. |
| `app/src/androidTest/` | Full browser-to-download flow, including a synthetic page with an embedded player, popup attempts, and a same-tab redirect. |

Keep controlled HTML and media fixtures with the tests that use them. Reproduce the behavior seen in the recording using a synthetic page and media we can redistribute. Keep personal recordings, live URLs, credentials, and signed stream links out of repository fixtures.
