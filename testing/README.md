# :testing — shared instrumentation fixtures

Test-only Android library. It contains the shared synthetic fixture pages, the
loopback fixture server, and helpers for instrumentation tests.

**This module is never part of production builds.** Consuming modules attach it only
from their instrumentation-test configuration:

```kotlin
dependencies {
    androidTestImplementation(project(":testing"))
}
```

Because fixtures live in `src/main/assets/` of this library, they are packaged into
the instrumentation APK only; the release APK and the production runtime dependency
graph never include them.

## Contents

| Area | Location | Purpose |
|---|---|---|
| Fixture pages | `src/main/assets/hyperdm-fixtures/*.html` | Synthetic pages: player with independent media, player with ad dependency, legitimate sign-in, CDN embed, redirect targets, delivery landing, synthetic sign-in destination |
| Controlled dependency script | `src/main/assets/hyperdm-fixtures/ads-fill.js` | Ad-dependency resource the ad-dependency player waits on |
| Loopback server | `com.hyperdm.testing.FixtureServer` | Minimal HTTP/1.1 server routed by `Host` header; serves assets with live-port template rendering |
| Hosts | `com.hyperdm.testing.FixtureHosts` | `player.media.test`, `cdn.media.test`, `jump.redirect.test`, `files.delivery.test` |
| Synthetic media | `com.hyperdm.testing.media.SyntheticMedia` | WAV sine tone, animated GIF89a, and HLS playlists + segments generated entirely in code |
| Asset helpers | `com.hyperdm.testing.FixtureAssets` | Open fixture assets from an instrumentation context |
| GeckoView DNS config | `com.hyperdm.testing.GeckoDebugConfig` | Builds the `network.dns.localDomains` YAML for `/data/local/tmp/$PACKAGE-geckoview-config.yaml` |

## Starting the fixture server

```kotlin
val server = FixtureServer.start(InstrumentationRegistry.getInstrumentation().context)
// server.port is the loopback port; all four hosts share it.
val url = server.baseUrl(FixtureHosts.PLAYER_HOST) // http://player.media.test:<port>
try {
    // ... drive the browser against url + "/player-independent.html" ...
} finally {
    server.stop()
}
```

Routing is by `Host` header, so the same port serves every fixture authority. To
make the host names resolve locally, write the GeckoView debug config before
`GeckoRuntime` starts:

```kotlin
GeckoDebugConfig.writeForPackage("com.hyperdm.app") // or any instrumentation package
```

Release builds keep `GeckoRuntimeSettings.Builder.configFilePath("")`.

## Loading assets via instrumentation context

```kotlin
val ctx = InstrumentationRegistry.getInstrumentation().context
val html = FixtureAssets.text(ctx, "player-independent.html")
val clip = FixtureAssets.bytes(ctx, "media.mp4")
```

The server uses the same helpers, so pages inspected directly and pages served over
HTTP are identical.

## Fixture behavior switches

`FixtureServer.Config` exposes two switches used by the navigation-protection tests:

- `mediaAvailable = false` → `/media/*` answers 403 (blocked media).
- `segmentsEnabled = false` → `/hls/*` playlists and `/hls/seg-N.ts` answer 403
  (manifest/segment starvation — the player stays waiting).

The ad-dependency player page also accepts `?variant=ok|blocked|trap|burst`
(see `player-ad-dependency.html`).

## Synthetic media formats and limits

`SyntheticMedia` generates bytes in code (no binaries, no real URLs, no
credentials):

- `wav()` — structurally valid RIFF/WAVE PCM sine tone (audio).
- `gif()` — structurally valid animated GIF89a with LZW-compressed frames.
- `hlsMasterPlaylist()` / `hlsMediaPlaylist()` / `segment(index)` — finite HLS
  manifest and opaque 48 KiB segments with an `HDMFSEG` marker for test matching.

`SyntheticMedia.verify()` runs structural self-checks (magic bytes, trailer, HLS
markers) and is useful as a JVM unit test.

**Limitation:** a playable H.264/VP9 encoder is out of scope for code-generated
media. The playable clip endpoint `/media/clip.mp4` serves the tiny pre-existing 3s
MP4 asset (`media.mp4`, 320×240, H.264/AAC) from `src/main/assets/hyperdm-fixtures/`.
On-device playback verification of that clip belongs to the device milestone.

## Not verified in this authoring batch

No Gradle build, no compilation, and no device run were performed while authoring
these files (Assignment 1 owns Gradle; the emulator is owned by another worker).
The natural next step is to compile `:testing` and run a smoke test that opens one
HTML asset and one media asset via the instrumentation context, then drive the
fixtures from `:browser`/`:app` instrumentation tests.
