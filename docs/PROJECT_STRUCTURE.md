# HyperDM project structure

This page maps the implemented Android source layout. All seven Gradle modules are included in `settings.gradle.kts` and contain code today.

```text
HyperDM/
├── README.md
├── AGENTS.md
├── CLAUDE.md
├── docs/                                  # plan, architecture, structure, verification, audit, supporting plans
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
│       │   │   ├── di/
│       │   │   ├── downloads/
│       │   │   ├── manage/
│       │   │   ├── protection/
│       │   │   ├── settings/
│       │   │   │   ├── ai/
│       │   │   │   ├── site/
│       │   │   │   └── transfers/
│       │   │   ├── tabs/
│       │   │   └── ui/
│       │   │       ├── components/
│       │   │       └── theme/
│       │   └── res/
│       ├── debug/
│       │   ├── kotlin/com/hyperdm/app/stress/
│       │   └── assets/hyperdm-fixtures/    # direct MP4, HLS and DASH fixtures
│       ├── test/
│       │   ├── kotlin/com/hyperdm/app/
│       │   └── resources/
│       └── androidTest/kotlin/com/hyperdm/app/
├── core/
│   └── src/
│       ├── main/kotlin/com/hyperdm/core/
│       │   ├── media/
│       │   ├── network/
│       │   ├── preferences/
│       │   └── security/
│       └── test/
├── browser/
│   └── src/
│       ├── main/
│       │   ├── kotlin/com/hyperdm/browser/
│       │   │   ├── context/
│       │   │   ├── geckoview/
│       │   │   ├── manage/
│       │   │   ├── navigation/
│       │   │   │   ├── popup/
│       │   │   │   └── redirect/
│       │   │   ├── observation/
│       │   │   ├── permissions/
│       │   │   ├── protection/
│       │   │   ├── session/
│       │   │   └── tabs/
│       │   └── assets/extensions/hyperdm/
│       │       ├── manifest.json
│       │       ├── background.js
│       │       └── content.js
│       └── test/
├── media/
│   └── src/
│       ├── main/kotlin/com/hyperdm/media/
│       │   ├── dash/
│       │   ├── discovery/
│       │   ├── filter/
│       │   ├── hls/
│       │   ├── manifest/
│       │   ├── output/
│       │   └── ranking/
│       └── test/
├── downloads/
│   └── src/
│       ├── main/kotlin/com/hyperdm/downloads/
│       │   ├── sheet/
│       │   └── transfer/
│       └── test/
├── storage/
│   └── src/
│       ├── main/kotlin/com/hyperdm/storage/
│       │   ├── background/
│       │   ├── database/
│       │   ├── files/
│       │   ├── media/
│       │   ├── preferences/
│       │   ├── security/
│       │   └── tabs/
│       └── test/
└── testing/
    ├── README.md
    └── src/main/
        ├── kotlin/com/hyperdm/testing/
        │   └── media/
        └── assets/hyperdm-fixtures/
```

Local `captures/` and `tools/` folders hold device screenshots and helper scripts; they are not Android source sets. Each module owns its `build.gradle.kts`, and the build uses a shared version catalog and Gradle wrapper. Android UI resources, entry points, and app-wide dependency wiring live in `:app`. The HyperDM WebExtension lives under `browser/src/main/assets/extensions/hyperdm/`. The filter-engine comparison evaluates Ghostery inside that extension, uBlock Origin as a separate extension package, and adblock-rust as a packaged WASM candidate in that extension, subject to a pinned-build CSP check. See [filter engine and list selection](ARCHITECTURE.md#filter-engine-and-list-selection).

## Module responsibilities and dependencies

| Module | Owns | Project dependencies |
|---|---|---|
| `:app` | Compose screens, Android share intent, browser toolbar, native download sheet and its Links section, native preview, download UI, app navigation, and runtime and Hilt wiring | `:core`, `:browser`, `:media`, `:downloads`, `:storage` |
| `:core` | Shared HTTP client, scoped request-context contract, URL redaction, bounded reads, media-observation types, global app and AI-ranking preference contracts, and the secret-cipher contract | None |
| `:browser` | Engine sessions, tabs, bookmarks and history contracts, navigation decisions, popup and redirect policy, permission handling, protection state, site controls, source observations, and the built-in WebExtension | `:core` |
| `:media` | Authorized manifest fetches and bounded link probes through `:core`, HLS and DASH parsing, discovery, probe eligibility, media format validation, provenance, candidate grouping and ordering, ranking, filter-engine adapter, and output planning | `:core`, `:browser` for matcher and contract types only |
| `:downloads` | Sheet models, transfer preferences, queue and scheduler, concurrency gate, direct and segmented transfer, retries and recovery, file assembly, and publication contract | `:core` |
| `:storage` | Room and DataStore adapters, MediaStore and SAF destination adapters, tab metadata store, Keystore-backed cipher, and background-execution contracts | `:core`, `:browser`, `:downloads` for persistence and destination interfaces |
| `:testing` | Shared instrumentation fixtures, fixture server and hosts, Gecko debug configuration, and synthetic media helpers | None in production. Consumed only from instrumentation-test configurations. |

The dependency direction is `:core` ← feature libraries ← `:app`: `:core` is independent of every Android feature module; `:browser` and `:downloads` depend only on `:core`; `:storage` implements the persistence and destination contracts owned by `:browser` and `:downloads`; `:media` uses `:browser` contract types, which stays acyclic because `:browser` does not depend on `:media`. Browser code exposes observations without depending on the media catalog. App wiring adapts observations to catalog inputs and selected variants to download requests. Keep Android browser and transfer code out of core. Optional engines start as adapters inside the owning modules. `:testing` must never appear in a production runtime configuration; the instrumentation gates that consume it are PENDING (see [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md)).

## Build sequence

1. Create the Gradle wrapper and version catalog, then wire the app, core, browser, downloads, and storage for one direct download through the minimal native sheet using browser-confirmed responses. Add paired synthetic fixtures and record the unguarded baseline.
2. Deliver Milestone 2 in two parts.
   - **2A:** Compare viable filter engines on the same device. Deliver the browser guard, accessible popup approval, and temporary per-site recovery. Defer the WASM adapter if its packaging or extension policy blocks the comparison.
   - **2B:** Add browser declarations from HTML and structured metadata, then integrate inferred-link confirmation, HLS variants, and Video ready into the existing native download sheet. Add pasted-link and share-intent choices in `:app`.
3. Extend downloads with DASH, processing, and restart recovery. Add native preview in the app and tests for expired-link recovery, checkpoint validity, and final file publication.
4. Complete browser settings, private browsing, history, durable site settings, and advanced transfers. Package optional engines only after their implementation decisions are verified.

## Verification locations

| Location | Coverage |
|---|---|
| `core/src/test/` | Request-context scope, redirect credential handling, URL redaction, and app preference defaults. |
| `browser/src/test/` | Policy decisions for tabs, redirects, popups, external-app requests, intentional navigation, permissions, protection state, site controls, and document attribution. |
| `media/src/test/` | Link confirmation, including failed probes preserving browser-confirmed results, HLS/DASH manifest parsing, multiple variants, subtitle tracks, duplicate segments, candidate ordering, and the shared ranking parser used by connection tests and live ranking. Cover missing, duplicate, and unknown IDs, malformed payloads, and live fallback to local ranking. |
| `downloads/src/test/` | Queue transitions, range validation, request retries, cancellation, manual-start queue eligibility, segmented-transfer checkpoints, and restart scenarios. |
| `storage/src/test/` | Filename normalization, destination naming logic, DataStore adapters, tab metadata, background policy, and database adapters. |
| `app/src/test/` | View-model and pure UI models for the browser, downloads, protection, tabs, manage, settings, AI ranking, site controls, and transfers. |
| `app/src/androidTest/` | Instrumentation entry point. It currently holds `MainActivitySmokeTest` and a temporary semantics dump test. |

There is no `androidTest` source set yet in `:browser`, `:media`, `:downloads`, `:storage` or `:testing`. The Room-migration, MediaStore, SAF, GeckoView-hook and fixture-server checks described elsewhere in this table are device-level gates that the new instrumentation work is PENDING on; the lead runs them later and records results in [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md).

Keep module-specific fixtures with their tests and shared instrumentation fixtures in the test-only library described below. Reproduce the behavior seen in the recording using a synthetic page and media we can redistribute. Keep personal recordings, live URLs, credentials, and signed stream links out of repository fixtures.

## Fixture inventory

| Fixture | Purpose and variants | Used by |
|---|---|---|
| Player with independent media | A playable embedded source that does not depend on blocked ad resources. Include a fake Download button, a single unsolicited tab from Play, a burst, same-tab redirect, a script redirect to the same destination when its popup is denied, trusted same-site and cross-site controls, a cross-site redirector with an allowed hop and blocked variants, a JS button that requests a same-tab hand-off to a media-looking destination, and an external-app attempt. | `:app`, `:browser` |
| Player with ad dependency | A synthetic player that waits on a controlled dependency. Exercise both untouched playback and the blocked-resource case to detect manifest or segment starvation. Include transparent-trap and burst variants. | `:app`, `:browser` |
| Legitimate sign-in | A visible, user-activated sign-in control and cross-origin player. Use a synthetic sign-in destination. | `:app`, `:browser` |
| Discovery and variants | Direct video before Play with a cosmetic timer, HTML-source-only and Open Graph or JSON-LD metadata-only pages, an embed-page URL, confirmation after a browser response, stale-document observations, multiple videos, grouped variants and tracks, and a short unrelated clip. | `:app`, `:media` |
| Session and link evidence | Ordinary browser requests with and without a required referrer, an authentication challenge followed by media delivery, an expiring URL, and single-use or uncertain signed sources. Cover redacted labels and preview request counts. | `:app`, `:media`, `:downloads` |
| Host responses | Explicit host wait and sign-in signals, transient 429/503 responses, and a generic refusal without a known cause. | `:app`, `:media`, `:downloads` |
| Stream eligibility | Clear and standard AES-128 HLS, unsupported encryption and DRM indicators, ongoing HLS, and static and dynamic DASH. | `:app`, `:media`, `:downloads` |
| Direct-media listing | More than 20 inferred links, multiple files on one host, missing names, and failed confirmation. Assert the 20-row cap and counter, preserved selection, two concurrent probes at most, naming, count, and shortcut behavior. | `:app`, `:media` |
| Transfer and storage | Direct file with restart and cancellation scenarios, network or slot constraints, lost session context, and test MediaStore or document-provider destinations. Include pasted and shared page links and direct-file links for the app's URL-entry choices. | `:app`, `:downloads`, `:storage` |
| AI settings and ranking | Synthetic endpoint responses and saved-setting changes, including stale results, malformed rankings, unreachable models, and local fallback. | `:app`, `:media`, `:storage` |
| New-tab controls | Matching visible target=_blank links, keyboard activation, script-driven Share or pop-out, chip approval and expiry, repeat trusted activations, ad-rule silence, popup/document/approved-domain rule cases, a subresource-only negative case, the explicit ad-listed link notice and Proceed, API-specific accessibility timeouts, durable exception creation and revocation, and a request without trusted input. | `:app`, `:browser` |

In the independent-player fixture, exercise the fallback `window.open(u) || (location = u)` with both an ad-listed destination and an unmatched destination. Verify that the fallback cannot replace the current tab.

Run both player fixtures and legitimate sign-in with Standard, Relaxed, and Undo. Verify two tabs on the same site have independent relaxation state.

`:testing` is the small Android library for shared device fixtures and helpers (`FixtureServer`, `FixtureAssets`, `FixtureHosts`, `GeckoDebugConfig`, and synthetic media). Consuming modules add `androidTestImplementation(project(":testing"))` only. Keep shared HTML and media under `testing/src/main/assets/hyperdm-fixtures/` so they can be packaged with the instrumentation APK. In Milestone 1, add a device smoke test that opens one HTML asset and one media asset using the instrumentation context. Check that the release APK and production runtime dependency graph exclude the fixture assets and library. Keep pure parser and state-machine data in the corresponding module's JVM test sources. As of this documentation pass, no module references `:testing` from a production configuration; the instrumentation gates that consume it are PENDING.

### Cross-site device fixtures

Serve fixture responses on a loopback HTTP server and route by Host header. Use at least three authorities from different registrable domains, such as `player.media.test`, `jump.redirect.test`, and `files.delivery.test`. Add `cdn.media.test` for a same-site, different-host check. Use the same port so the fixtures exercise site classification independently of the listener.

For the debuggable test build, provide `/data/local/tmp/$PACKAGE-geckoview-config.yaml` before GeckoRuntime starts. Set the loopback names through GeckoView's [debug configuration](https://firefox-source-docs.mozilla.org/mobile/android/geckoview/consumer/automation.html#reading-configuration-from-a-file):

```yaml
prefs:
  network.dns.localDomains: "player.media.test,cdn.media.test,jump.redirect.test,files.delivery.test"
```

On the pinned GeckoView build, run a preflight proving that each name reaches the local server with its original Host header and that the expected same-site and cross-site cases classify correctly. Tear down the test configuration after the run. Release builds use `GeckoRuntimeSettings.Builder.configFilePath("")` to disable loading GeckoView debug config.
