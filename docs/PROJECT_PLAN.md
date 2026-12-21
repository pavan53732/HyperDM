# HyperDM project plan

HyperDM is an Android browser and download manager that lets you browse to a page, identify its video, choose a quality, and save the file. The browser should keep the selected page and its player usable while blocking unwanted ads, popups, redirects, and prompts to open other apps.

The [architecture](ARCHITECTURE.md) defines the runtime behavior. The [project structure](PROJECT_STRUCTURE.md) maps the work to Gradle modules and test locations.

## Problem statement

In the 1DM recording, a Play attempt repeatedly opened popup alerts, moved the browser away from the original page, or prompted an external-app launch. A short unrelated clip looked like a successful playback attempt. Once the original embedded player started, 1DM detected the intended **720p, 14m03s** video, estimated at **169 MB**, and reported that its transfer started. The recording ended before completion.

HyperDM should make that first tap dependable. Keep the page in focus and its player working while silently suppressing unwanted navigation. If media is already available before playback, surface it in the native download sheet as soon as it is confirmed.

## First-release baseline

| Decision | Proposed baseline |
|---|---|
| Android SDK | `minSdk 26` and `compileSdk 37.2` (AGP `compileSdkMinor = 2`) / `targetSdk 36`. Confirm the minimum against the selected GeckoView and library builds. |
| ABI | Ship an `arm64-v8a` APK first. Consider additional per-ABI builds after device coverage and native library size are known. |
| Distribution | Start with signed APKs on GitHub Releases. Evaluate Obtainium compatibility with the release assets. Treat F-Droid and Google Play as separate distribution reviews. Recheck [Play target SDK requirements](https://developer.android.com/google/play/requirements/target-sdk) before submission. |
| License | GPL-3.0-only proposed, subject to maintainer approval and component compatibility review before publishing a license or bundling engines, filter lists, or optional integrations. |

Implementation status: the seven-module Android app exists (see [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md)), with the dependency direction recorded in [ARCHITECTURE.md](ARCHITECTURE.md#module-graph-and-dependency-direction). Verified build and device results live in [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md); the API 37 emulator direct-MP4 flow is the current regression gate. 16 KB runtime coverage is NOT VERIFIED, and the new instrumentation gates are PENDING.

## The download flow

1. Open a page in HyperDM or share a link from another Android app.
2. Automatically update **Download (N)** in the browser toolbar, where N counts distinct, downloadable videos detected on the current page. Show new videos before Play when available, and update the list when another player or the active player loads a stream.
3. Show the likely main video first, then the other detected videos. Group fragments and alternate qualities under the same video. Show available resolution, duration, estimated size, audio, and subtitles when known. Keep subtitles out of the video count.
4. Select a quality and destination. **Download now** requests the next eligible transfer slot. **Save for later** creates a held job for manual start and warns when the source may expire or needs the current session. Both respect Wi-Fi-only and concurrency settings.
5. Track progress in the download manager or an Android notification. Open or share the completed file from the download manager.

## Browser and ad blocking

- Include an address and search bar, back and forward navigation, refresh, tabs, bookmarks, history, private browsing, and page sharing.
- Provide built-in blocking for known ad and tracker requests, unwanted new tabs, deceptive overlays, and attempts to replace the current page. Keep the page visible on a block and show a quiet indicator with recent block reasons. An unwanted popup should require zero taps to dismiss.
- Preserve intentional navigation, legitimate embedded players on other domains, sign-in, and user-requested app launches. A page's click handler can trigger unwanted navigation even during a genuine Play tap. Evaluate popup creation, current-tab navigation, and external-app launches separately.
- Offer per-site controls and a one-time override when a legitimate page feature is blocked. Private tabs should avoid saving browsing history and require an explicit action to save a file.
- Restore ordinary tabs after restart and unload inactive tabs from memory as needed.

In Milestone 2A, test transparent click traps, fake controls, and bursts of unwanted tab requests from a single tap. Block corroborated traps and preserve real controls, cross-origin players, and intentional sign-in. Check that filtering preserves authorized manifest and segment requests. Test compatibility fixes narrowly against affected players and use the existing reversible per-site recovery control when a site still breaks.

## Direct links

Open the native download sheet from `Download (N)` and expand **Links** under a video to view its direct file or manifest and available audio or subtitle sources. Group HLS qualities under the same video. Show the redacted `host/…` label by default. Reveal or copy the full media URL on an explicit user action. Label a link **Session required** when normal browser traffic shows an authentication challenge followed by successful media delivery, or demonstrates that the same resource needs a specific cookie or referrer. Otherwise show **Session requirement unknown**. Discovery makes no extra request to test portability.

When the active document gains its first confirmed downloadable video, show **Video ready** once as a quiet shortcut to the native download sheet. Keep the toolbar count visible. When there is one clear video, present its primary action first and keep quality and track options visible. Show resolution, codec or container, duration, and estimated size when known. Label live streams and DRM as unavailable.

Show uncertain candidates under **Possible links**. They stay out of the toolbar count until the app has evidence of playable, supported media. If no video is ready, show a short status explaining what the browser knows.

## Waiting times

Show media as soon as the page makes it available for download, even when a poster, cosmetic countdown, or advertisement overlay still covers the player. Block separate advertising requests and unwanted ad navigation while allowing legitimate media requests. When the host enforces a wait or sign-in, show the relevant status and continue after the host grants access. Show DRM or other unsupported stream protection as unavailable for download. Ads already embedded in a video may appear in the saved file.

| Evidence | Status and behavior |
|---|---|
| Supported media is already available while a cosmetic timer is visible | Show it immediately in the native sheet. |
| Player has yet to load media | Show **Press Play to detect video** when the page exposes a player without a usable source. |
| Host explicitly reports a wait | Show **Host asks you to wait**. Show a duration only when the host provides one. |
| Host temporarily refuses the request or rate-limits it | Show **Retry later** when the response supports that advice. Treat a generic refusal as unavailable unless the page or response identifies a reason. |
| Sign-in required | Show **Sign in on the page** when the normal source flow indicates it. |

## Media detection and selection

In Milestone 2B, discover potential video sources from HTML media elements and structured page metadata before playback when available. Show them under **Possible links** until the browser confirms supported media or the user explicitly confirms an eligible link. A metadata-only result does not affect **Download (N)** or **Video ready**.

- Start with direct video and audio files and standard HLS and DASH manifests that the current page loads. Observe both the main page and its embedded players.
- Group repeated requests and individual segments into one result in the native download sheet. Rank by the active player, playback activity, duration, and available qualities. Keep uncertain results available under Possible links so the user can preview and choose.
- Attribute results to the correct tab and page. Re-evaluate candidates when the user navigates away. Show clearly when resolution, duration, or size is unknown. Label size estimates as estimates.
- Associate downloads with their source tab and transfer only the request context the authorized download needs. Keep cookies, authorization headers, and signed URLs out of diagnostic logs. If a link expires, prompt the user to reopen the source or reacquire the link through the normal page flow.

## Intelligent detection

The browser should automatically apply ad filtering and navigation protection while the native download sheet identifies the most likely main video. Use player activity, frame association, duration, and quality options to rank candidates locally. Keep uncertain candidates accessible so users can correct the ranking. Blocking a known external ad and ranking a short clip below the main video are separate decisions. Duration alone is insufficient to block a clip.

An optional model can improve classification and ranking once the default flow passes its device tests. Detection, local ranking, and the native download sheet require no AI setup. Local ranking works offline on candidates the browser already has and remains available whenever model ranking is off or unreachable.

### Browser settings → AI ranking

- **Enable AI ranking** is off by default. When enabled with a saved configuration, ranking runs inside the browser without a per-page prompt.
- **Base URL**, **Model ID**, and **API key** are editable at any time. Accept a user-configured OpenAI-compatible cloud, local, or LAN endpoint. Enter the API base, such as one ending in `/v1`, and the provider's exact model ID. Allow the key to be blank for endpoints that accept unauthenticated requests.
- **Test Connection** tests the current draft using synthetic candidate metadata and reports whether the chosen model returned every supplied candidate ID exactly once, in order, using the [shared ranking response contract](ARCHITECTURE.md#ranking-response-contract). Changing any field immediately resets the displayed result. Only a fresh test of that exact combination can restore **Verified**.
- **Save** applies the configuration without requiring a successful test. Keep the previous saved configuration active until Save. If the saved combination has no matching successful test, show **Not tested**. Mask the API key and offer a way to replace or remove it.
- External model requests use only the metadata needed for ranking. They exclude raw page text, browsing URLs, cookies, browser headers, and signed tokens.

## Streaming scope

- Support recorded HLS and static DASH. Label an HLS media playlist without `EXT-X-ENDLIST` as ongoing and a DASH MPD with `type="dynamic"` as dynamic. Show **Live or ongoing stream — download unavailable** until a supported finite presentation is available. Inspect the selected HLS media playlist before making that decision.
- Plan standard HLS `METHOD=AES-128` with default or explicit `KEYFORMAT="identity"` for the reliable-transfer milestone, when the source serves the key through the normal authorized session. Report DRM such as Widevine, PlayReady, or FairPlay, and unimplemented encryption modes, as unavailable for download.

## Download manager

| Capability | Expected behavior |
|---|---|
| Direct links and Android sharing | Start from the browser, a pasted URL, or the Android share menu. Later, cap listing selection at 20 and display a selected / 20 counter. Retain the current selection at the cap. Confirm eligible selected links with no more than two probes at once, then enqueue confirmed selections. Selecting rows alone sends no requests. Batch-only entries use display names and stay out of the toolbar count and Video ready. |
| Queue and background transfers | Set a concurrency limit, show progress and speed, and provide notification controls for active transfers. |
| Pause, resume, and retries | Resume from a validated byte offset or media segment when supported. If a source changes or stops supporting resume, explain when the transfer needs a restart. |
| Download recovery | Persist job and partial-file state so browser tabs can close independently and interrupted transfers can recover after restart. |
| Media output | Combine compatible audio and video tracks, save selected subtitles when available, and expose the output only after finalization succeeds. |
| Transfer options | Support destination and filename selection, Wi-Fi-only transfers, and multi-connection direct downloads when the source supports ranged requests. |

## Android architecture

| Component | Current baseline |
|---|---|
| Interface | Kotlin 2.4.21, Jetpack Compose (Compose BOM 2025.06.00), and Material 3. Browser, native download sheet, downloads, and settings are the primary screens. |
| Browser | GeckoView 161.0.20261118180411 is the browser engine, pinned in `gradle/libs.versions.toml`. The acceptance tests below, especially popup handling, current-tab redirects, and embedded playback, remain the evidence required for its integration. |
| Media catalog | Combine browser observations with HLS and DASH parsing in `:media`. The native download sheet reads normalized candidates and creates a download job only after selection. |
| Transfers | Direct files and segmented transfers share one queue in `:downloads`. Evaluate aria2 as an optional direct-transfer backend after the built-in flow works. |
| Media processing | Evaluate FFmpeg for remuxing and merging; it is not bundled. Evaluate yt-dlp as an optional extractor for supported sources after browser capture works. |
| Persistence | Room for download jobs, bookmarks, history, and site controls, DataStore for preferences, and app-controlled temporary storage for unfinished files, implemented as adapters in `:storage`. |

Confirm each optional engine's Android packaging, maintenance, and license requirements before bundling it. Validate the [background execution and storage design](ARCHITECTURE.md#android-background-execution) on the supported Android versions before release.

## Build order

1. **Browser and direct download.** Build tab navigation, a native download sheet, a persistent queue, and one end-to-end direct-video download. Add paired synthetic embedded-player fixtures with a decoy Download button and a Play-triggered popup in one case, and an explicit sign-in window in the other. Record an unguarded device baseline. Populate the minimal sheet from browser-confirmed direct video responses.
2. **Playback and ad protection.**
   - **2A — Browser guard and filtering.** Evaluate filter-engine integration on the paired fixtures, including memory and battery measurements, and choose a viable engine for the guard. Deliver same-tab and new-tab protection, accessible one-time **Open anyway?**, and **Page broken?** with Undo. Defer the WASM adapter if packaging or the pinned-engine policy makes it impractical, and record the reason.
   - **2B — Media discovery.** Integrate discovery before Play, `:media` confirmation, HLS quality selection, and **Video ready** into the existing native download sheet. Add a choice for pasted and shared URLs between opening the page for discovery and setting up a direct-file transfer. Re-run the paired browser-guard fixtures to preserve the 2A gate.
3. **Reliable media transfers.** Add DASH, standard HLS AES-128, merging, subtitle selection, background progress, and recovery from interrupted and expired requests. Add native preview for confirmed supported variants. On authorized real pages in Milestone 3, record the number and share of confirmed signed variants that cannot be previewed because reusability is unknown. Record the sample size and reason totals without storing full URLs. Keep the existing preview rule while measuring.
4. **Browser and download management.** Complete bookmarks, history, private browsing, site controls, tab restoration, and advanced transfer options, including batch selection on direct-media listing pages. Verify temporary protection recovery alongside durable site controls for network filtering, cosmetic rules, overlay neutralization, and revocable user-activated popup exceptions created from the protection panel scoped to the source site and exact destination origin.

Later, evaluate labels for explicitly marked ad breaks in supported streams. Keep the original media intact while validating the labels.

## Acceptance tests

Use controlled pages and media with permission to download.

| Test | Passing result | Fixture |
|---|---|---|
| Play with a popup, current-tab redirect, and external-app request | The original tab retains focus. A denied popup followed by a script redirect to the same destination stays blocked, whether or not an ad rule matched. An ad-rule match produces no chip. No unsolicited tab, app launch, or dialog appears. An ordinary same-site link and a trusted cross-site link or form still work. The legitimate embedded player starts. | Player with independent media |
| Fake Download button | The user can open HyperDM's native download sheet and save the real video without using the webpage's decoy. | Player with independent media |
| Link confirmation and session requirements | Confirmed eligible videos count once. Uncertain candidates appear under Possible links, a known session-bound source is labeled, and logs exclude full URLs. | Session and link evidence |
| Host wait versus transient error | An explicit wait shows a host-wait status. A transient rate limit or service failure shows retry guidance instead of an inferred countdown. Neither creates a new download job before the source is available. | Host responses |
| Video available before Play | A successful browser-observed response that identifies supported media confirms the candidate immediately, including while a cosmetic countdown is displayed. A manifest must still pass eligibility checks before its video counts. | Discovery and variants |
| Media declared before Play | A source declared in HTML, Open Graph, or JSON-LD appears in Possible links without a media request. A later supported browser response promotes the same candidate without a duplicate. A stale document and an embed-page URL cannot populate the confirmed list. | Discovery and variants |
| Pasted and shared links | A page opens in the browser only after the user chooses discovery. A known direct file opens transfer setup without opening a browser tab or automatically queueing the file. | Transfer and storage |
| Video loads only on playback | One normal Play tap starts playback and makes the main video available in the native download sheet when the stream is confirmed. | Player with independent media |
| Main video, short unrelated clip, and subtitle | The main video appears first. Qualities are grouped, the short clip does not replace the main candidate, and the subtitle is clearly labeled. | Discovery and variants |
| Multiple distinct videos on one page | The toolbar count reflects the detected downloadable videos. Each is selectable, with its qualities grouped. The list updates after another video loads and clears on a new page. | Discovery and variants |
| No model configured or model request fails | Ad blocking, detection, local ranking, and direct download selection still work. | AI settings and ranking |
| Switch AI endpoints or models | Edit, test, and save a custom endpoint, exact model ID, and optional key. Changing each field individually clears verification. A response from a test started before an edit cannot verify the new settings. | AI settings and ranking |
| Protected or server-delayed media | The app reports the host's wait or the stream's unavailable state and avoids creating a broken download job. | Host responses + Stream eligibility |
| HLS encryption, live streams, and dynamic manifests | Authorized standard AES-128 HLS finishes. DRM and unsupported encryption show their own unavailable status. Live or ongoing media cannot start a download job. | Stream eligibility |
| Transfer cancellation, restart, and manual retry | Cancel a queued, running, or finalizing job before publication. Restart after a service stop and retry a failed job without duplicating the output. | Transfer and storage |
| Storage destinations and permissions | Save through MediaStore or a user-granted document destination as appropriate for the device. Recover or prompt for a new destination after revocation. | Transfer and storage |
| Legitimate cross-origin player and explicit sign-in | The paired fixture preserves embedded playback and opens the user-requested sign-in window. A Play-triggered ad popup on the other fixture remains blocked. | Legitimate sign-in |
| Expired source | A source confirmed as expired offers **Reopen original page**. A fresh eligible source can resume the existing job after compatibility checks. | Session and link evidence |
| Native preview | A confirmed reusable variant previews without navigating away or creating a job. A possibly single-use or signed link of unknown reusability sends no preview requests. | Session and link evidence |
| Protection recovery | **Page broken?** relaxes protection temporarily for the selected site in the active tab, including disabling the overlay neutralizer. Unsolicited navigation, app launch, and drive-by download protections stay active. **Undo** restores the previous level, and other tabs keep their current settings. | Player with independent media + Player with ad dependency + Legitimate sign-in |
| Intentional new tabs and one-time approval | Matching visible links open via tap and keyboard. A denied non-ad Share or pop-out shows at most one chip per trusted activation. A second deliberate tap can show it again. Approval opens one fresh tab without an opener. Ad-listed Play popups and no-input attempts stay silent and appear in the protection panel. Expired approvals cannot be used. | New-tab controls |
| Same-tab hand-off and redirect chain | A non-ad cross-site JS-button navigation offers one approval and then opens in the current tab. A normal shortlink chain may cross sites. An ad-rule match, external-app hop, or destination denied for the same activation stays blocked. An eligible media-looking blocked destination may appear unconfirmed in Possible links and sends no probe. | Player with independent media |
| Navigation filter rules | On the chosen engine, explicit popup and document rules and approved navigation domains block at their intended scope. Ordinary subresource and domain-only list rules do not block the top-level document on their own. A deliberate visible ad-listed link shows a quiet notice and requires an explicit one-time Proceed. An ad popup without that visible-link activation stays silent. | New-tab controls + Player with independent media |
| Accessible approval timeout | On API 29+, the chip respects the recommended system timeout for text and controls. On API 26–28 it uses the base timeout with accessibility disabled and stays available until dismissal, approval, navigation, or tab close when enabled. | New-tab controls |
| Durable site overrides | Disabling overlay neutralization for one site survives restart without changing other sites. Create a trusted-input popup exception from the protection panel, verify its exact origin and source-site scope, then revoke it. One-time approval and private-session changes do not persist. | New-tab controls + Player with independent media |
| Download and recovery | The selected file finishes and plays. Interrupting the transfer and closing the app permits recovery when the server supports it. | Transfer and storage |

### Additional test cases

| Test | Passing result | Fixture |
|---|---|---|
| Transparent trap, tab burst, and blocked ad resources | The genuine player starts after one Play tap, no unsolicited tabs open, and the manifest and segments remain available. Legitimate sign-in still works in the paired fixture. | Player with ad dependency |
| Video ready shortcut | First confirmation in the active document shows one shortcut. Repeated media events, background tabs, Possible links, and batch-only listing entries do not trigger it. Opening it preserves grouped variants and tracks. | Discovery and variants |
| Download now and Save for later | Download now respects the scheduler limits. Held jobs survive restart and wait for explicit start. An expired source or lost required session leads to Action required. | Transfer and storage |
| Batch direct-media list | Rows show distinct display names and selecting them sends no request. Selection stops at 20, retains the selected rows, and displays a selected / 20 counter. Confirm selected links checks eligible selected links with no more than two probes at once. Successful rows stay selected for review and explicit enqueueing. Other rows remain unconfirmed and out of the selection. Batch-only entries stay out of the toolbar count and shortcut. | Direct-media listing |

## Device measurements

Start recording these measurements in Milestone 1 on the paired synthetic fixtures. Use a controlled sign-in destination so the test needs no real account. Keep the same device, build mode, fixture, and network conditions for comparisons. Record the device and Android version alongside the results.

| Measure | How to record it |
|---|---|
| Time to first confirmed video | From navigation start to the first eligible video in the native sheet. Record before-Play and after-Play cases separately. |
| Taps to the intended video | Count from page open until the intended video is visible in the native sheet. Include any required Play tap and the tap to open the sheet. |
| Confirmed before Play | In Milestone 2B, use a fixed fixture set and a documented observation window. Count pages with a confirmed video before Play and divide by all pages tested. Report Possible links separately. |
| Taps to queue the intended video | Count from page open through the action that creates the intended job. Include Play when needed, opening the sheet, and any confirmation, quality, or destination actions. Report the count separately from taps to first visible result. |
| Unwanted interruptions and false blocks | Count unexpected tabs, top-level redirects away from the player, prompts, and app launches. Also count any blocked legitimate sign-in or playback action. Record the unguarded baseline in Milestone 1. The Milestone 2A gate is zero unwanted interruptions and zero false blocks on the paired fixtures. |
| Filter-engine cost | In Milestone 2A, compare median memory and battery measurements over at least three fixed-duration playback runs per engine on the same phone. Keep brightness, network, fixture, and build mode fixed. Record elapsed time and whether embedded playback and intended navigation still work. |

## Release gates

| Milestone | Evidence before moving on |
|---|---|
| Direct download | A build installs on a physical Android device and saves a playable video using the native sheet on a controlled page with a fake Download button. The job survives a browser tab close. Record baseline paired-navigation results, time to link, and taps to the intended video. The guard pass criteria apply in Milestone 2A. |
| 2A — Browser guard and filtering | On the paired fixtures, one Play tap leaves the original page focused and starts the genuine player. Require zero unwanted interruptions and zero false blocks, including intentional sign-in. Verify popup fallback, same-tab hand-off, redirect chains, navigation rule scope, accessible approval, and Undo. Record filter-engine choice and memory and battery measurements on the same device. |
| 2B — Media discovery | On the guarded fixtures, the sheet groups confirmed HLS variants and shows pre-Play declarations under Possible links until confirmed. Record pre-Play confirmation rate and taps through job creation. Preserve the 2A guard gate. The first confirmed eligible video in the active page shows Video ready once. |
| Resilient transfers | Complete clear and standard AES-128 HLS downloads and a static DASH download, then verify pause and resume, restart recovery, cancellation, expired URLs, insufficient space, and audio/video synchronization. |
| Release candidate | Verify private browsing, site overrides, tab restoration, storage publication, and background behavior on supported devices, including API 26–28, 29+, 34, and 35+ behavior where it differs. Record device coverage and known limitations before publishing installation instructions. |
