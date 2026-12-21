# HyperDM architecture

The design supports the user journey in the [project plan](PROJECT_PLAN.md). The [project structure](PROJECT_STRUCTURE.md) maps each responsibility to a Gradle module. The implementation uses Kotlin 2.4.21, Jetpack Compose (Compose BOM 2025.06.00), Material 3, Room 2.7.1, DataStore 1.1.7, WorkManager 2.10.1, Media3 1.11.1, and GeckoView 161.0.20261118180411, pinned in `gradle/libs.versions.toml`. Re-confirm browser integration and Android background execution requirements on a device when those pins change.

## Module graph and dependency direction

The seven modules in `settings.gradle.kts` keep this direction (verified from each module's `build.gradle.kts`):

```mermaid
graph TD
    app[":app"] --> browser[":browser"]
    app --> core[":core"]
    app --> downloads[":downloads"]
    app --> media[":media"]
    app --> storage[":storage"]
    browser --> core
    media --> core
    media --> browser
    downloads --> core
    storage --> core
    storage --> browser
    storage --> downloads
```

- `:core` has no project dependencies and stays independent of Android feature modules. It owns the shared HTTP client, `RequestContext`, URL redaction, bounded reads, media-observation types, global preference contracts, and the secret-cipher contract.
- `:app` is the composition root. It wires browser, media, downloads, and storage behind Compose screens, the Android share intent, native preview, and Hilt.
- `:downloads` owns the transfer contracts, queue, scheduler and publication lifecycle. `:storage` implements their persistence and destination adapters (Room, DataStore, MediaStore, SAF) and depends on `:downloads` only for those interfaces.
- `:browser` owns the GeckoView session, tabs, navigation policy, protection state, and source observations. `:media` depends on it for the matcher and contract types used by the filter-engine adapter; the graph stays acyclic because `:browser` does not depend on `:media`. `:app` adapts browser observations to catalog inputs.
- `:testing` carries shared instrumentation fixtures and has no production dependencies. Production modules may consume it only from instrumentation-test configurations (`androidTestImplementation`), never from `implementation` or `api`, so fixture assets stay out of the release APK. The new instrumentation gates are PENDING; see [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md).

## Runtime flow

```mermaid
flowchart TD
    Browser["Browser session"]
    Policy["Navigation policy and ad filtering"]
    Media["Media catalog and native download sheet"]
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

For an HTTP(S) link pasted or shared into HyperDM, show **Open in browser to detect media** and **Download a direct file**. A page link opens in a normal browser tab when the user chooses the first action. A known direct-file link can go straight to transfer setup without a browser tab. Create a transfer only after the user chooses the destination and submits the job. Normal transfer validation still applies. Starting from the native download sheet snapshots the selected candidate and tracks so a subsequent tab change cannot redirect the job to a different file.

## Browser sessions and navigation

Each tab has a stable tab ID and a new document ID when a top-level navigation commits. Engine sessions are independently attachable to the UI. Persist ordinary tab metadata and restore tabs on demand. Release inactive engine sessions without discarding their tab entries. Use separate browser state for private tabs, keep private browsing metadata in memory, and require an explicit action before creating a durable download from a private tab.

Evaluate navigation before a popup becomes a tab, before an unwanted request replaces the current page, and before an external application opens. Browser callbacks and built-in filtering cover different events and should feed the same policy state. Keep individual block events bounded and visible in the tab's protection panel.

| Event | Policy |
|---|---|
| Address bar, tab controls, or explicitly requested destination | Allow ordinary navigation and associate it with the active tab. |
| New tab or top-level navigation in the current tab | Apply the policy below before creating a tab or committing a navigation. |
| External app launch | Require explicit browser confirmation for a user-initiated handoff. Block page-triggered launches without trusted input and attempts linked to blocked ads or popup fallbacks. |
| Player frame and media requests | Evaluate the request type and destination. Cross-origin embeds can be legitimate. Confirm that ad filtering leaves the player controls and media usable. |
| Notification request | Apply the browser's separate permission policy. Keep unsolicited requests from interrupting the page. |
| Site feature blocked by mistake | Offer a scoped one-time action or use **Page broken?** to reload with temporary relaxation for the active site. |

A Play tap and an ad redirect can originate from the same gesture. Use the request context and filtering rules in addition to the gesture. Avoid classifying a player solely by its domain or hiding every overlay. Browser integration needs fixtures that combine a legitimate third-party player, unwanted new tabs, and same-tab redirects.

**Standard** applies network ad filtering and cosmetic rules. **Relaxed** temporarily disables network ad filtering, cosmetic rules, and heuristic overlay neutralization for the selected top-level site in the active tab. Both levels keep unwanted navigation, unsolicited app launches, and drive-by download safeguards active. Record the previous level before reloading, show **Protection relaxed** while active, and restore the snapshot on Undo, tab close, navigation to another site, or after 10 minutes, whichever comes first. Keep this state in memory, including in private tabs.

### Navigation and one-time approval

Use the registrable domain from a pinned [Public Suffix List](https://publicsuffix.org/list/) snapshot, including its private section, as the site key. Review updates and regression-test changes in grouping. Normalize hosts consistently. For IP literals, `localhost`, and hosts without a registrable domain, use the exact normalized host. Use this key for navigation classification and source-site settings. An exception's destination remains an exact origin, including scheme, host, and effective port.

Allow ordinary same-site top-level HTTP(S) navigation, subject to navigation filter rules, and direct browser actions such as entering an address. For an initial page-initiated cross-site navigation in the current tab, require trusted activation of a visible matching link or form, a recognized user-initiated sign-in flow, or a one-time approval described below. Use the active top-level document for the source site and the initiating frame for activation. Preserve ordinary iframe and media requests.

Once a navigation is allowed, permit ordinary HTTP(S) redirects, including shortlinks, tracking redirects, and sign-in hops. Treat a redirect as unexpected only if it matches a navigation ad rule, targets a non-HTTP(S) scheme or app launch, or reaches a destination already denied for the same initiating activation. Apply the corresponding guard to that hop before committing it. Scheme and app-launch safeguards stay active even after one-time approval.

Block a script-initiated cross-site navigation when it falls back to the destination of a popup the guard denied for the same document and activation. A trusted Play tap does not authorize either request. Keep the current tab focused and record the block in the protection panel. A subsequent, independently trusted action on a matching visible link is still eligible.

For page-requested new tabs, apply navigation ad rules before saved exceptions. Otherwise allow trusted activation of a visible link matching the destination, a recognized user-initiated sign-in flow, or a saved exception. Support tap, keyboard, and accessibility activation.

When the guard blocks an initial HTTP(S) destination after trusted input, show **Open anyway?** for the first eligible blocked request per activation, whether it requested a new tab or a same-tab navigation. Show the destination host and retain the requested disposition. Keep the current tab focused and create no new tab before approval. Log and silently block ad-rule matches and no-input attempts, except that a visible link the user deliberately activated can show the quiet **Blocked by ad protection** notice with a one-time **Proceed** action for that exact HTTP(S) destination. Popups triggered by Play, unrelated redirect hops, and requests without trusted input receive no ad-rule override. Coalesce repeat requests from the same activation. A fresh trusted action can show a new notice. A later same-tab fallback does not replace a pending popup approval.

Use an 8-second base timeout. On API 29+, call `AccessibilityManager.getRecommendedTimeoutMillis` with `FLAG_CONTENT_TEXT` and `FLAG_CONTENT_CONTROLS`. On API 26–28, use the base timeout when accessibility is disabled. When accessibility is enabled, keep the chip available until dismissal, approval, a new document, or tab close. Document changes and tab close invalidate pending approvals on all versions. See [Android's accessibility timeout API](https://developer.android.com/reference/android/view/accessibility/AccessibilityManager#getRecommendedTimeoutMillis(int,int)).

On approval, navigate the current tab for a same-tab request or open a fresh browser-initiated tab without an opener for a new-tab request. Apply the one-time approval only to the displayed destination and requested disposition. Continue evaluating redirect hops. GeckoView returns null to the page's original `window.open()` after a denied [new-session request](https://mozilla.github.io/geckoview/javadoc/mozilla-central/org/mozilla/geckoview/GeckoSession.NavigationDelegate.html#onNewSession(org.mozilla.geckoview.GeckoSession,java.lang.String)), so a fresh tab cannot restore that window handle. Allow recognized sign-in directly to preserve its normal flow.

Automatically close only tabs attributable to an unsolicited attempt. Use overlay geometry, transparency, misleading labels, and destination as signals. Require corroborating navigation or destination evidence before neutralizing an element. Preserve legitimate overlays and controls when evidence is ambiguous.

Validate network and cosmetic rules against playback fixtures, including a player that fails when an ad dependency is blocked. Consider narrowly scoped compatibility rules only after measuring that failure. Keep normal host access requirements and test authorized manifest and segment delivery in the paired fixtures.

### GeckoView integration

Use native navigation and permission delegates for navigation, popups, and app handoffs. If GeckoView passes the device tests, bundle a built-in WebExtension from `browser/src/main/assets/extensions/hyperdm/` to cover subresource response metadata and embedded-player DOM observations. Register it through GeckoView's built-in extension controller.

- Observe media and manifest response metadata through `webRequest`, including the content type where available. Apply network filtering through supported blocking APIs with the permissions required by the pinned engine version.
- Run content scripts in matching permitted frames with `all_frames: true`. Inspect each frame from within that frame. Use scoped cosmetic rules for deceptive overlays and leave legitimate playback controls usable.
- Send observations through GeckoView's native message bridge. Use `nativeMessaging` and grant `nativeMessagingFromContent` only for direct content-script messaging through a session delegate. Validate message shape, origin where relevant, and current tab/document association. Expose no generic native request endpoint to page scripts.

Device tests must cover cross-origin playback, private tabs, extension startup, attribution before and after navigation, and false positives from filtering. See [GeckoView WebExtensions](https://firefox-source-docs.mozilla.org/mobile/android/geckoview/consumer/web-extensions.html), [response headers](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/webRequest/onHeadersReceived), and [content scripts](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/manifest.json/content_scripts).

Evaluate the native popup, new-tab, and navigation callbacks together on the pinned GeckoView build. Treat a gesture as context because a real Play tap can also cause an unwanted popup. Use the same controlled embedded-player fixtures to compare candidate filter engines on playback preservation, blocked navigation, and false blocks before selecting an engine. Log time and taps to the confirmed video plus unwanted interruptions. Compare memory and battery over the same playback run and device.

Derive private mode from the native tab registry. Treat extension fields such as `incognito` and `frameAncestors` as optional and verify them on the pinned Android build. Where ancestry is missing from header events, reuse earlier request metadata keyed by request ID within the same session and document. Drop it when the request finishes or the document changes. Discard unattributable events.

## Media recognition and native download sheet

1. Observe direct media responses, embedded player sources, and playlists that the browser can access during normal navigation and playback. Associate every observation with its tab and document. Ignore late observations from the previous document.
2. Identify direct files, HLS, DASH, audio, and subtitle candidates. Group a manifest, its renditions, and its media segments under the same candidate. Represent a subtitle as a track when it can be linked to a video.
3. Rank by player association, playback activity, duration, and available qualities. A short clip may be genuine, so keep lower-ranked candidates selectable. Show unknown metadata as unknown.
4. Present one row per video with a quality selector when variants are available. Offer preview when available and show a clear status while waiting for playback or when the host reports a delay or access requirement.
5. Build a download request for the selected file or compatible set of tracks. Preserve the actual source URL, including its query parameters, for the transfer. Keep session credentials scoped to requests that legitimately require them, and redact them from logs.

### Discovery before Play

After document commit and as supported media elements become available, `:browser` can report HTTP(S) source URLs declared on `video` and `source` elements and in structured page metadata such as Open Graph `og:video` and JSON-LD `VideoObject.contentUrl`. Resolve relative references against the document's effective base URL and preserve signed request URLs as observed. Ignore embed-page references as direct media. Treat all page-supplied declarations as inferred. Derive provenance and the active tab and document association from the browser bridge, and invalidate candidates when that document changes.

`:media` deduplicates inferred links against browser observations for the same document without dropping query parameters or merging distinct signed URLs. An inferred link may appear under **Possible links** before Play. Confirmation uses a successful supported browser observation or an explicit user-requested probe for an eligible candidate under the existing limits. Finding page metadata does not issue a probe, count as confirmation, trigger **Video ready**, or create a download job. Only candidate metadata permitted by the ranking contract can reach the optional external model. Keep page text and raw URLs out of the model request.

### Direct links and confirmation

For a blocked same-tab destination, show a **Possible links** entry only when trusted input, a non-ad HTTP(S) destination, and visible or browser-observed media evidence agree. Keep it unconfirmed and out of **Download (N)** and **Video ready**. The entry may offer the existing one-time same-tab approval while it is valid. Never probe or enqueue the blocked destination automatically.

Use a Compose sheet outside the webpage. Each video can expose a **Links** section with its direct file or manifest and associated tracks. Preserve the observation source, tab, and document. Prefer browser-confirmed media responses over inferred page references. Only supported, confirmed videos contribute to the count. Show inferred candidates under **Possible links** until confirmed, and discard observations for previous documents.

A successful browser-observed response that identifies supported direct media establishes confirmation immediately. Use available content type and playback or response metadata. For manifests, require parsing and stream eligibility before offering a download. Probe only inferred candidates where the source is suitable for an extra request. Leave potentially single-use or signed candidates unprobed when reuse is uncertain. `:media` decides whether to probe and validates the returned content type and format signature bytes, or parses a supported manifest. It requests a bounded read through the shared `:core` HTTP client with the original authorized `RequestContext`. `:core` enforces the read limit and re-evaluates credential, cookie, and referrer scope on every redirect. `:media` does not own a second HTTP client or credential policy. HTML, a filename extension, and HTTP success alone are insufficient. A failed probe cannot demote an independently confirmed browser observation.

Set **Session required** when the browser observes a successful media response after an authentication challenge for the same resource, or equivalent ordinary browser requests demonstrate failure without a specific cookie or referrer and success with it. A bare error or the mere presence of a cookie, referrer, or Authorization header is insufficient by itself. Use **Session requirement unknown** when evidence is insufficient. Discovery performs no portability probe.

`:core` owns URL redaction. Render only the host and an ellipsis, such as `cdn.example/…`, in the native download sheet. Omit URL userinfo, path, query, and fragments. Full URLs are for the internal transfer or an explicit reveal or copy action. Keep cookies, request headers, signed tokens, and full media URLs out of diagnostic logs and report exports. A copied media URL may contain an expiring token. Keep download-job persistence scoped to the existing transfer path.

The app derives **Video ready** from the first confirmed eligible video in the active document. Show it once per document without stealing focus. The native download sheet reads grouped video, variant, and track metadata from the catalog. Batch-only listing candidates appear in their own list and neither count toward `Download (N)` nor trigger **Video ready**. A candidate independently detected by normal playback follows the normal count rules. Show a sanitized display name from successful response Content-Disposition metadata or visible link text, falling back to a numbered item when absent. Names are separate from the `host/…` URL label and never derived from hidden URL components. Selecting a row sends no request. Cap the selection at 20 rows and show a **selected / 20** counter. At the cap, keep existing rows selected and require a deselection before adding another. On **Confirm selected links**, probe the distinct eligible inferred links in the selection, at most two at a time. Cancel pending probes when the listing document changes and leave unchecked or uncertain results unconfirmed. Keep successfully confirmed rows in the user's existing selection and deselect failed or unchecked rows. Let the user review the selected results before explicitly enqueueing them.

### Native preview

`:app` owns native preview. Evaluate Media3 with a [`DataSource.Factory`](https://developer.android.com/reference/androidx/media3/datasource/DataSource.Factory) backed by the `:core` client so the authorized request context and redirect rules apply. Disable native preview for potentially single-use links and for signed links whose reusability is unknown. Show **Preview unavailable** without issuing any preview request, including requests for manifests or segments. Use no disk cache and persist no private-tab preview state. Stop the preview on dismissal and limit its lifetime to the selected candidate. Preview should leave the browser document and download queue intact. If the source cannot be previewed, return control to the sheet with a short status.

### Automatic ranking and ad handling

The browser policy handles resource blocking and page navigation. The media catalog ranks the eligible candidates the browser actually observes. Feed it normalized signals such as player association, playback state, stream type, duration, and quality count. Consume the catalog from the browser toolbar as it changes. Count distinct downloadable videos per document, excluding duplicate segments, variants, subtitles, and unavailable entries.

If enabled, a model may reorder candidates by opaque ID using a minimal metadata summary. The default local ranking is available immediately. Apply model results only to the same tab and document and only when all IDs match known candidates. A model result cannot supply a URL, change ad-block decisions, navigate the page, or start a download. An external provider receives no page text, raw URLs, cookies, headers, or signed tokens.

### Ranking response contract

The ranking client in `:media` uses one parser for synthetic connection tests and live ranking. Parse the model's response content as a JSON object with exactly one field, `rankedCandidateIds`. For example, if the request supplied `c1` and `c2`, this is a valid response:

```json
{"rankedCandidateIds":["c2","c1"]}
```

The array lists every candidate ID from that request exactly once, in preferred order. Compare IDs as case-sensitive strings. Reject malformed JSON, duplicate object members, Markdown fences or surrounding prose, additional fields, non-string IDs, duplicate IDs, missing IDs, and unknown IDs. The response format provides no fields for URLs, labels, or actions.

An invalid response fails **Test Connection** with a ranking-format error. During live ranking, an invalid response leaves the local ranking in use. Validate against the candidate snapshot sent with the request and discard results for an outdated tab, document, or candidate snapshot.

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
| Media candidate | Media catalog | Tab and document IDs, source type, playback association, observation provenance, confirmation state, session requirement, expiry evidence when known, duration, variants, subtitles, and availability. Retained for the current document. |
| Download job | Downloads | Job ID, chosen source and tracks, destination, transfer state, error reason, checkpoint reference, and timestamps. Persisted when the user chooses Download now or Save for later, including Held jobs. |
| Transfer checkpoint | Downloads | Partial-file location, byte offset or completed segments, and source validators where available. Scoped to a single job. |
| Bookmarks and history | Browser | Bookmark URL, title, and saved time. Ordinary history entries record committed visits and support deletion. Private browsing creates no history entries. |
| Site overrides | Browser | In Milestone 4, let users persist separate per-site settings for network filtering, cosmetic rules, and overlay neutralization. Offer an explicit **Allow popups to {destination origin} from {source site}** action on protection-panel entries for non-ad HTTP(S) destinations blocked after trusted activation. Save only a trusted-activation exception scoped to the source site and exact destination origin. Show and revoke it in site settings. Chip approval remains one-time. Existing app-launch, drive-by download, and no-input popup safeguards stay active. Keep one-time and private-session overrides in memory. Temporary relaxation records the tab, site, previous level for Undo, and expiry. |
| Global app preferences | Core | App-wide settings such as theme and default browser behavior. |
| AI ranking configuration | Core | Enable flag, API Base URL, exact Model ID, optional credential reference, and test status associated with the tested configuration revision. Storage persists the settings and encrypted credential. |
| Transfer preferences | Downloads | Concurrency, Wi-Fi-only policy, and default destination. |

`:storage` implements the persistence contracts for these records.

## Transfer lifecycle

**Download now** creates a queued job eligible for the next slot allowed by the scheduler. **Save for later** creates a persisted **Held** job that the scheduler cannot start. Before saving a source with expiry evidence or a known session requirement, explain that reopening the page may be necessary later. On manual start, move to **Action required** if the source is known to have expired or its required in-memory request context was lost. Keep the existing job and offer **Reopen original page**. Both actions snapshot the selected source, quality, tracks, and destination, and apply the same network and concurrency rules.

```mermaid
stateDiagram-v2
    [*] --> Queued: Download now
    [*] --> Held: Save for later
    Held --> Queued: Start with available source and context
    Held --> ActionRequired: Start with expired source or missing context
    Held --> Cancelled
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
- Retry temporary failures with backoff. If a signed URL expires or sign-in is required, move the job to **Action required** and let the user reopen the source through the browser. Reuse existing bytes only after validating that the renewed source matches. Show **Link expired** only when supported by the source response or known expiry information. Offer **Reopen original page** to detect an eligible replacement. Rebind the existing job only after validating that the updated source and selected tracks match.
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

## Filter engine and list selection

For navigation, normalize results from the chosen engine into three categories. Use explicit popup rules for new-tab requests, explicit top-level document rules for top-level navigation, and domain-only rules only when they are explicitly approved for HyperDM's navigation block list. A subresource rule or a domain-only match from a general filter list cannot block a top-level document on its own. The browser owns this decision. Engine-specific document blocking must pass through the same policy or be disabled for top-level navigation. Test the three rule categories and the quiet explicit-link notice on the engine selected in 2A. Record the rule category and redacted destination host in the protection panel.

Compare the following candidate placements on the pinned browser build. `:browser` owns each integration and the common navigation policy. For each device run, record the engine version and whether filtering ran in the WebExtension or in native code.

| Candidate | Proposed placement for the comparison |
|---|---|
| uBlock Origin | Evaluate as a separate WebExtension loaded alongside HyperDM's own extension. Keep its packaged assets separate from `extensions/hyperdm/`. |
| Ghostery's adblocker library | Evaluate as a JavaScript dependency inside HyperDM's WebExtension. |
| Brave's adblock-rust | Evaluate a packaged WASM adapter in HyperDM's WebExtension, subject to a device check of the pinned GeckoView build and its extension CSP. Account for the build and adapter work. A native comparison would require a maintained JNI adapter, an Android NDK/Rust build, and an extension-to-native path for subresource decisions. |

Use EasyList as a candidate list for the comparison. Verify each selected engine and list's license and integration before bundling. Source lists from their upstream maintainers, pin the initial list versions in releases, and record source and license notices. Treat updates as data. Validate version, integrity, and parsing before activation, and keep the last working list if a refresh fails.

## Engine decisions to verify

| Decision | Evidence needed |
|---|---|
| GeckoView integration | Real-device proof that supported hooks preserve embedded playback while suppressing unwanted popup, redirect, and external-app requests. |
| Android transfer execution | An app restart and background execution test across the Android versions selected for support. |
| FFmpeg and output formats | Packaging and licensing review plus tests of remuxing, audio and video synchronization, and cancellation. |
| aria2 and yt-dlp | Evaluate size, maintenance, licensing, and reliability once the native browser-to-download path works. Adopt each only for a demonstrated capability or performance improvement. |

Keep the initial browser and transfer flow usable with the built-in capabilities. Treat optional engines as integrations behind the same extractor or transfer contracts.
