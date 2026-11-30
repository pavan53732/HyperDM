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
├── browser/
│   └── src/
│       ├── main/
│       │   ├── kotlin/com/hyperdm/browser/
│       │   │   ├── session/
│       │   │   ├── navigation/
│       │   │   ├── protection/
│       │   │   └── observation/
│       │   └── assets/
│       └── test/
├── media/
│   └── src/
│       ├── main/kotlin/com/hyperdm/media/
│       │   ├── catalog/
│       │   └── manifest/
│       └── test/
├── downloads/
│   └── src/
│       ├── main/kotlin/com/hyperdm/downloads/
│       │   ├── queue/
│       │   ├── transfer/
│       │   ├── processing/
│       │   └── background/
│       └── test/
└── storage/
    └── src/
        ├── main/kotlin/com/hyperdm/storage/
        │   ├── database/
        │   ├── preferences/
        │   └── files/
        └── androidTest/
```

Each module will own its `build.gradle.kts`. Use a shared version catalog and Gradle wrapper. Android UI resources, entry points, and app-wide dependency wiring live in `:app`. Browser assets may include filtering rule data and integration resources if the chosen browser engine requires them.

## Module responsibilities and dependencies

| Module | Owns | Project dependencies |
|---|---|---|
| `:app` | Compose screens, Android share intent, browser toolbar and picker, download UI, app navigation, and runtime wiring | `:browser`, `:media`, `:downloads`, `:storage` |
| `:browser` | Engine sessions, tabs, navigation decisions, filtering, site controls, and observations from the current browser document | None |
| `:media` | Manifest parsing, candidate grouping and ordering, track and variant metadata | None |
| `:downloads` | Queue, transfer state, retries and recovery, background execution, and file assembly | None |
| `:storage` | Room and DataStore adapters, checkpoints, and staged output and publication | `:browser`, `:downloads` for persistence interfaces and their records |

Browser code exposes observations without depending on the media catalog. App wiring adapts observations to catalog inputs and selected variants to download requests. Browser and downloads own their persistence contracts, which storage implements. Optional engines start as adapters inside the owning modules.

## Build sequence

1. Create the Gradle wrapper and version catalog, then wire the app, browser, downloads, and storage for one direct download.
2. Add the media module and integrate observations, the toolbar picker, and HLS manifests with the browser guard.
3. Extend downloads with DASH, processing, and restart recovery. Add tests for checkpoint validity and final file publication.
4. Complete browser settings, private browsing, history, and advanced transfers. Package optional engines only after their implementation decisions are verified.

## Verification locations

| Location | Coverage |
|---|---|
| `browser/src/test/` | Policy decisions for tabs, redirects, external-app requests, and intentional navigation. |
| `media/src/test/` | Manifest parsing, multiple variants, subtitle tracks, duplicate segments, and ordering of candidates. |
| `downloads/src/test/` | Queue transitions, range validation, request retries, cancellation, and restart scenarios. |
| `storage/src/androidTest/` | Room migrations, persistence after restart, and temporary-file recovery. |
| `app/src/androidTest/` | Full browser-to-download flow, including a synthetic page with an embedded player, popup attempts, and a same-tab redirect. |

Keep controlled HTML and media fixtures with the tests that use them. Reproduce the behavior seen in the recording using a synthetic page and media we can redistribute. Keep personal recordings, live URLs, credentials, and signed stream links out of repository fixtures.
