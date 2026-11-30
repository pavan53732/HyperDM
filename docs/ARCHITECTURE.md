# HyperDM architecture

The design supports the user journey in the [project plan](PROJECT_PLAN.md). The [project structure](PROJECT_STRUCTURE.md) maps each responsibility to a planned Gradle module. Kotlin, Jetpack Compose, Room, DataStore, and GeckoView are proposed choices. Confirm browser integration, Android background execution requirements, and candidate engines on a device before locking versions.

## Runtime flow

```mermaid
flowchart TD
    Browser["Browser session"]
    Policy["Navigation policy and ad filtering"]
    Media["Media catalog and picker"]
    Queue["Persistent download queue"]
    Transfer["Transfer and media processing"]
    Output["Published file"]

    Browser --> Policy
    Policy --> Browser
    Browser --> Media
    Media --> Queue
    Queue --> Transfer
    Transfer --> Output
    Transfer --> Queue
```

A pasted direct URL can create a job through the download screen. A shared link opens a browser tab for discovery or enters the download flow when the user identifies it as a direct file. Starting from the picker snapshots the selected candidate and tracks so a subsequent tab change cannot redirect the job to a different file.

## Browser sessions and navigation

Each tab has a stable tab ID and a new document ID when a top-level navigation commits. Engine sessions are independently attachable to the UI. Persist ordinary tab metadata and restore tabs on demand. Release inactive engine sessions without discarding their tab entries. Use separate browser state for private tabs, keep private browsing metadata in memory, and require an explicit action before creating a durable download from a private tab.

Evaluate navigation before a popup becomes a tab, before an unwanted request replaces the current page, and before an external application opens. Browser callbacks and built-in filtering cover different events and should feed the same policy state. Keep individual block events bounded and visible in the tab's protection panel.

| Event | Policy |
|---|---|
| Address bar, tab controls, or explicitly requested destination | Allow ordinary navigation and associate it with the active tab. |
| Popup or current-tab redirect associated with an ad rule or unsolicited action | Suppress the navigation, retain focus, and record a short reason. |
| Player frame and media requests | Evaluate the request type and destination. Cross-origin embeds can be legitimate. Confirm that ad filtering leaves the player controls and media usable. |
| External app launch or notification request | Keep unsolicited requests from interrupting the page. Require an explicit user action for a handoff. |
| Site feature blocked by mistake | Allow a scoped one-time action or change protection for the selected site. |

A Play tap and an ad redirect can originate from the same gesture. Use the request context and filtering rules in addition to the gesture. Avoid classifying a player solely by its domain or hiding every overlay. Browser integration needs fixtures that combine a legitimate third-party player, unwanted new tabs, and same-tab redirects.

## Media recognition and picker

1. Observe direct media responses, embedded player sources, and playlists that the browser can access during normal navigation and playback. Associate every observation with its tab and document. Ignore late observations from the previous document.
2. Identify direct files, HLS, DASH, audio, and subtitle candidates. Group a manifest, its renditions, and its media segments under the same candidate. Represent a subtitle as a track when it can be linked to a video.
3. Rank by player association, playback activity, duration, and available qualities. A short clip may be genuine, so keep lower-ranked candidates selectable. Show unknown metadata as unknown.
4. Present one row per video with a quality selector when variants are available. Offer preview when available and show a clear status while waiting for playback or when the host reports a delay or access requirement.
5. Build a download request for the selected file or compatible set of tracks. Preserve the actual source URL, including its query parameters, for the transfer. Keep session credentials scoped to requests that legitimately require them, and redact them from logs.

## Data and ownership

| Record | Owned by | Key fields and lifetime |
|---|---|---|
| Tab and document | Browser | Tab ID, document ID, URL, title, privacy mode, and last activity. Only ordinary tab metadata is durable. |
| Media candidate | Media catalog | Tab and document IDs, source type, playback association, duration, variants, subtitles, and availability. Retained for the current document. |
| Download job | Downloads | Job ID, chosen source and tracks, destination, transfer state, error reason, checkpoint reference, and timestamps. Persisted once explicitly queued. |
| Transfer checkpoint | Downloads | Partial-file location, byte offset or completed segments, and source validators where available. Scoped to a single job. |
| App and site preferences | Storage | Global settings, queue limits, and scoped site overrides. One-time overrides expire with their intended action. |

## Transfer lifecycle

```mermaid
stateDiagram-v2
    [*] --> Queued
    Queued --> Running
    Running --> Paused
    Paused --> Queued
    Running --> RetryPending
    RetryPending --> Queued
    Running --> ActionRequired
    ActionRequired --> Queued
    Running --> Finalizing
    Finalizing --> Completed
    Finalizing --> Failed
    Running --> Failed
    Completed --> [*]
```

- Use one active runner per job. Persist checkpoints so an app restart can reconcile interrupted jobs against their actual temporary files. Implement cancellation from the queue, transfer, and finalization paths and remove temporary artifacts when safe.
- For direct files, verify that range responses and source validators match the partial file before appending. Switch to a clean restart when resumption cannot be verified.
- For recorded HLS and DASH media, transfer the selected tracks in playlist order and record completed segments. Reconcile the selected rendition and segment inventory before reusing a checkpoint after a source change.
- Retry temporary failures with backoff. If a signed URL expires or sign-in is required, move the job to **Action required** and let the user reopen the source through the browser. Reuse existing bytes only after validating that the renewed source matches.
- Stage output privately, validate finalization, then publish one completed file to the chosen destination. Store enough publication state to recover from an interruption without exposing a partial file as completed or creating duplicates.
- Report transfer state through the same persistent job record in the browser, downloads screen, and notification. Display actionable errors for unavailable storage, network constraints, or an expired source.

## Engine decisions to verify

| Decision | Evidence needed |
|---|---|
| GeckoView integration | Real-device proof that supported hooks preserve embedded playback while suppressing unwanted popup, redirect, and external-app requests. |
| Android transfer execution | An app restart and background execution test across the Android versions selected for support. |
| FFmpeg and output formats | Packaging and licensing review plus tests of remuxing, audio and video synchronization, and cancellation. |
| aria2 and yt-dlp | Evaluate size, maintenance, licensing, and reliability once the native browser-to-download path works. Adopt each only for a demonstrated capability or performance improvement. |

Keep the initial browser and transfer flow usable with the built-in capabilities. Treat optional engines as integrations behind the same extractor or transfer contracts.
