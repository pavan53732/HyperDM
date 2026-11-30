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

### GeckoView integration

Use native navigation and permission delegates for navigation, popups, and app handoffs. If GeckoView passes the device tests, bundle a built-in WebExtension from `browser/src/main/assets/extensions/hyperdm/` to cover subresource response metadata and embedded-player DOM observations. Register it through GeckoView's built-in extension controller.

- Observe media and manifest response metadata through `webRequest`, including the content type where available. Apply network filtering through supported blocking APIs with the permissions required by the pinned engine version.
- Run content scripts in matching permitted frames with `all_frames: true`. Inspect each frame from within that frame. Use scoped cosmetic rules for deceptive overlays and leave legitimate playback controls usable.
- Send observations through GeckoView's native message bridge. Use `nativeMessaging` and grant `nativeMessagingFromContent` only for direct content-script messaging through a session delegate. Validate message shape, origin where relevant, and current tab/document association. Expose no generic native request endpoint to page scripts.

Device tests must cover cross-origin playback, private tabs, extension startup, attribution before and after navigation, and false positives from filtering. See [GeckoView WebExtensions](https://firefox-source-docs.mozilla.org/mobile/android/geckoview/consumer/web-extensions.html), [response headers](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/webRequest/onHeadersReceived), and [content scripts](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/manifest.json/content_scripts).

## Media recognition and picker

1. Observe direct media responses, embedded player sources, and playlists that the browser can access during normal navigation and playback. Associate every observation with its tab and document. Ignore late observations from the previous document.
2. Identify direct files, HLS, DASH, audio, and subtitle candidates. Group a manifest, its renditions, and its media segments under the same candidate. Represent a subtitle as a track when it can be linked to a video.
3. Rank by player association, playback activity, duration, and available qualities. A short clip may be genuine, so keep lower-ranked candidates selectable. Show unknown metadata as unknown.
4. Present one row per video with a quality selector when variants are available. Offer preview when available and show a clear status while waiting for playback or when the host reports a delay or access requirement.
5. Build a download request for the selected file or compatible set of tracks. Preserve the actual source URL, including its query parameters, for the transfer. Keep session credentials scoped to requests that legitimately require them, and redact them from logs.

### Automatic ranking and ad handling

The browser policy handles resource blocking and page navigation. The media catalog ranks the eligible candidates the browser actually observes. Feed it normalized signals such as player association, playback state, stream type, duration, and quality count. Consume the catalog from the browser toolbar as it changes. Count distinct downloadable videos per document, excluding duplicate segments, variants, subtitles, and unavailable entries.

If enabled, a model may reorder or label candidates by opaque ID using a minimal metadata summary. The default local ranking is available immediately. Apply model results only to the same tab and document and only when all IDs match known candidates. A model result cannot supply a URL, change ad-block decisions, navigate the page, or start a download. An external provider receives no page text, raw URLs, cookies, headers, or signed tokens.

### Configurable AI endpoint

`:core` owns the Base URL, exact model ID, enable flag, and credential reference. `:storage` persists the non-secret configuration in DataStore and stores the API key as ciphertext encrypted with an Android Keystore-backed key. Exclude credential material from logs, backups, and exports. Send the API key only to the configured origin over HTTPS, with no credential forwarding across redirects. Cloud, local, and LAN endpoints can use HTTPS. If cleartext local connections are supported, make them an explicit keyless mode confined to the configured local endpoint. See [Android Keystore](https://developer.android.com/privacy-and-security/keystore) and [network security configuration](https://developer.android.com/privacy-and-security/security-config).

Use the same OpenAI-compatible model request and response validation for **Test Connection** and ranking, with synthetic candidates for the test. A reachable server alone is insufficient. Associate the result with the draft revision representing the exact Base URL, Model ID, and credential. On edit, clear the result and discard completion of any test started for an older revision. Save configuration independently of test success. Carry verification forward only when saving the successfully tested draft unchanged. Keep runtime ranking on the last saved revision until Save.

### Manifest requests and stream eligibility

`:core` owns the shared HTTP client and `RequestContext` contract. `:browser` issues scoped context from the active session. `:media` uses it to fetch authorized manifests and resolve options. `:downloads` uses the same client and policy for the selected media, segments, and standard HLS keys. `:app` wires these dependencies. Allow only the headers needed for a request. Resolve cookies against each destination in the original session and re-evaluate credentials and referrer policy after redirects so an unrelated host cannot receive them. Keep reusable credentials in memory. When the original context is lost, ask the user to reopen the source instead of persisting raw browser cookie headers. Protect durable job URLs and omit URLs containing secrets from logs and exports.

| Stream | First-release behavior |
|---|---|
| Finite HLS and static DASH | Offer supported tracks. Determine HLS completeness from the selected media playlist's `EXT-X-ENDLIST`. |
| Ongoing HLS or dynamic DASH | Mark the candidate **Live or ongoing stream — download unavailable**. Create no transfer job for it. |
| Standard HLS AES-128 | Plan support for `METHOD=AES-128` with the default or explicit `identity` key format and a key available through the authorized session. Respect key rotation and the declared or sequence-derived IV under [RFC 8216](https://www.rfc-editor.org/rfc/rfc8216.html). |
| DRM or other unsupported encryption | Show the applicable unavailable status. Widevine, PlayReady, and FairPlay are outside download support. |

## Data and ownership

| Record | Owned by | Key fields and lifetime |
|---|---|---|
| Tab and document | Browser | Tab ID, document ID, URL, title, privacy mode, and last activity. Only ordinary tab metadata is durable. |
| Media candidate | Media catalog | Tab and document IDs, source type, playback association, duration, variants, subtitles, and availability. Retained for the current document. |
| Download job | Downloads | Job ID, chosen source and tracks, destination, transfer state, error reason, checkpoint reference, and timestamps. Persisted once explicitly queued. |
| Transfer checkpoint | Downloads | Partial-file location, byte offset or completed segments, and source validators where available. Scoped to a single job. |
| Bookmarks and history | Browser | Bookmark URL, title, and saved time. Ordinary history entries record committed visits and support deletion. Private browsing creates no history entries. |
| Site overrides | Browser | Persist ordinary per-site rules when the user saves them. Keep one-time and private-session overrides in memory. |
| Global app preferences | Core | App-wide settings such as theme and default browser behavior. |
| AI ranking configuration | Core | Enable flag, API Base URL, exact Model ID, optional credential reference, and test status associated with the tested configuration revision. Storage persists the settings and encrypted credential. |
| Transfer preferences | Downloads | Concurrency, Wi-Fi-only policy, and default destination. |

`:storage` implements the persistence contracts for these records.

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
    Failed --> Queued: Retry
    Queued --> Cancelled
    Running --> Cancelled
    Paused --> Cancelled
    RetryPending --> Cancelled
    ActionRequired --> Cancelled
    Finalizing --> Cancelled: Before publication
    Failed --> [*]: Remove
    Cancelled --> [*]: Dismiss
    Completed --> [*]
```

- Use one active runner per job. Persist checkpoints so an app restart can reconcile interrupted jobs against their actual temporary files. When the user cancels, stop the runner and remove temporary artifacts after it releases them. During finalization, serialize cancellation with publication. If publication has already committed, record completion and offer normal file removal.
- For direct files, verify that range responses and source validators match the partial file before appending. Switch to a clean restart when resumption cannot be verified.
- For recorded HLS and DASH media, transfer the selected tracks in playlist order and record completed segments. Reconcile the selected rendition and segment inventory before reusing a checkpoint after a source change.
- Retry temporary failures with backoff. If a signed URL expires or sign-in is required, move the job to **Action required** and let the user reopen the source through the browser. Reuse existing bytes only after validating that the renewed source matches.
- Stage output privately, validate finalization, then publish one completed file to the chosen destination. Store enough publication state to recover from an interruption without exposing a partial file as completed or creating duplicates.
- Report transfer state through the same persistent job record in the browser, downloads screen, and notification. Display actionable errors for unavailable storage, network constraints, or an expired source.

## Android background execution

- For explicit long transfers on API 34+, prefer a user-initiated data transfer job when the scheduling conditions are met. For interactive transfers on older supported Android versions, use a foreground service started from a permitted user action. Keep scheduler and service lifecycle state separate from the persisted download job.
- If the app declares a `dataSync` foreground service, declare the service type and its `FOREGROUND_SERVICE_DATA_SYNC` permission as well as the base foreground-service permission. For apps targeting API 35 or higher on Android 15+, background `dataSync` services share a six-hour allowance per 24 hours. Handle `Service.onTimeout` by stopping promptly and recovering from a persisted checkpoint. Verify the separate `mediaProcessing` budget if a foreground service is used for remuxing.
- Use WorkManager for deferrable reconciliation or eligible bounded retries. Resume a long transfer only when the platform allows a suitable execution path. Preserve the job and require an explicit resume if no eligible path is available.

See [user-initiated data transfer jobs](https://developer.android.com/develop/background-work/background-tasks/uidt), [foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types), and [foreground service timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout).

## Output and scoped storage

`:downloads` owns the publication lifecycle. `:storage` implements the destination adapters. Download and assemble into app-controlled storage before writing to a public destination.

| Destination | Publication |
|---|---|
| Default public Downloads or video in Movies, API 29+ | Use the relevant MediaStore collection. Create a pending entry with `IS_PENDING=1`, store its URI, write and close the file, then clear the pending flag. Reconcile interrupted pending entries before creating another one. |
| User-selected folder | Use the Storage Access Framework and `ACTION_OPEN_DOCUMENT_TREE` for eligible folders. Persist URI permission when granted and verify it before publishing. If permission is revoked, ask the user to select a new destination. A document provider may expose a file during the final copy. Keep the job incomplete until the copy closes successfully and clean up abandoned output when the provider permits it. |
| API 26–28 public output | Offer a user-granted Storage Access Framework folder or an explicit save location. Keep finished files app-scoped until a destination is granted. |

See [MediaStore shared storage](https://developer.android.com/training/data-storage/shared/media) and the [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files).

## Engine decisions to verify

| Decision | Evidence needed |
|---|---|
| GeckoView integration | Real-device proof that supported hooks preserve embedded playback while suppressing unwanted popup, redirect, and external-app requests. |
| Android transfer execution | An app restart and background execution test across the Android versions selected for support. |
| FFmpeg and output formats | Packaging and licensing review plus tests of remuxing, audio and video synchronization, and cancellation. |
| aria2 and yt-dlp | Evaluate size, maintenance, licensing, and reliability once the native browser-to-download path works. Adopt each only for a demonstrated capability or performance improvement. |

Keep the initial browser and transfer flow usable with the built-in capabilities. Treat optional engines as integrations behind the same extractor or transfer contracts.
