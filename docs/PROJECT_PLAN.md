# HyperDM project plan

HyperDM is an Android browser and download manager that lets you browse to a page, identify its video, choose a quality, and save the file. The browser should keep the selected page and its player usable while blocking unwanted ads, popups, redirects, and prompts to open other apps.

The [architecture](ARCHITECTURE.md) defines the runtime behavior. The [project structure](PROJECT_STRUCTURE.md) maps the work to Gradle modules and test locations.

## Problem statement

In the 1DM recording, a Play attempt repeatedly opened popup alerts, moved the browser away from the original page, or prompted an external-app launch. A short unrelated clip looked like a successful playback attempt. Once the original embedded player started, 1DM detected the intended **720p, 14m03s** video, estimated at **169 MB**, and reported that its transfer started. The recording ended before completion.

HyperDM should make that first tap dependable. Keep the page in focus and its player working while silently suppressing unwanted navigation. If media is already available before playback, surface it in the picker immediately.

## First-release baseline

| Decision | Proposed baseline |
|---|---|
| Android SDK | `minSdk 26` and `compileSdk 36` / `targetSdk 36`. Confirm the minimum against the selected GeckoView and library builds. |
| ABI | Ship an `arm64-v8a` APK first. Consider additional per-ABI builds after device coverage and native library size are known. |
| Distribution | Start with signed APKs on GitHub Releases. Evaluate Obtainium compatibility with the release assets. Treat F-Droid and Google Play as separate distribution reviews. Recheck [Play target SDK requirements](https://developer.android.com/google/play/requirements/target-sdk) before submission. |
| License | GPL-3.0-only proposed, subject to maintainer approval and component compatibility review before publishing a license or bundling optional engines. |

## The download flow

1. Open a page in HyperDM or share a link from another Android app.
2. Automatically update **Download (N)** in the browser toolbar, where N counts distinct, downloadable videos detected on the current page. Show new videos before Play when available, and update the list when another player or the active player loads a stream.
3. Show the likely main video first, then the other detected videos. Group fragments and alternate qualities under the same video. Show available resolution, duration, estimated size, audio, and subtitles when known. Keep subtitles out of the video count.
4. Select a quality and destination, then add the file to the queue or start it immediately.
5. Track progress in the download manager or an Android notification. Open or share the completed file from the download manager.

## Browser and ad blocking

- Include an address and search bar, back and forward navigation, refresh, tabs, bookmarks, history, private browsing, and page sharing.
- Provide built-in blocking for known ad and tracker requests, unwanted new tabs, deceptive overlays, and attempts to replace the current page. Keep the page visible on a block and show a quiet indicator with recent block reasons. An unwanted popup should require zero taps to dismiss.
- Preserve intentional navigation, legitimate embedded players on other domains, sign-in, and user-requested app launches. A page's click handler can trigger unwanted navigation even during a genuine Play tap. Evaluate popup creation, current-tab navigation, and external-app launches separately.
- Offer per-site controls and a one-time override when a legitimate page feature is blocked. Private tabs should avoid saving browsing history and require an explicit action to save a file.
- Restore ordinary tabs after restart and unload inactive tabs from memory as needed.

## Waiting times

Show media as soon as the page makes it available for download, even when a poster, cosmetic countdown, or advertisement overlay still covers the player. Block separate advertising requests and unwanted ad navigation while allowing legitimate media requests. When the host enforces a wait or sign-in, show the relevant status and continue after the host grants access. Show DRM or other unsupported stream protection as unavailable for download. Ads already embedded in a video may appear in the saved file.

## Media detection and selection

- Start with direct video and audio files and standard HLS and DASH manifests that the current page loads. Observe both the main page and its embedded players.
- Group repeated requests and individual segments into a single picker result. Rank by the active player, playback activity, duration, and available qualities. Keep uncertain results available in the picker so the user can preview and choose.
- Attribute results to the correct tab and page. Re-evaluate candidates when the user navigates away. Show clearly when resolution, duration, or size is unknown. Label size estimates as estimates.
- Associate downloads with their source tab and transfer only the request context the authorized download needs. Keep cookies, authorization headers, and signed URLs out of diagnostic logs. If a link expires, prompt the user to reopen the source or reacquire the link through the normal page flow.

## Intelligent detection

The browser should automatically apply ad filtering and navigation protection while the media picker identifies the most likely main video. Use player activity, frame association, duration, and quality options to rank candidates locally. Keep uncertain candidates accessible so users can correct the ranking. Blocking a known external ad and ranking a short clip below the main video are separate decisions. Duration alone is insufficient to block a clip.

An optional model can improve classification and ranking once the default flow passes its device tests. Detection, local ranking, and the download picker require no AI setup. Local ranking works offline on candidates the browser already has and remains available whenever model ranking is off or unreachable.

### Browser settings → AI ranking

- **Enable AI ranking** is off by default. When enabled with a saved configuration, ranking runs inside the browser without a per-page prompt.
- **Base URL**, **Model ID**, and **API key** are editable at any time. Accept a user-configured OpenAI-compatible cloud, local, or LAN endpoint. Enter the API base, such as one ending in `/v1`, and the provider's exact model ID. Allow the key to be blank for endpoints that accept unauthenticated requests.
- **Test Connection** tests the current draft using synthetic candidate metadata and reports whether the chosen model returned a valid ranking. Changing any field immediately resets the displayed result. Only a fresh test of that exact combination can restore **Verified**.
- **Save** applies the configuration without requiring a successful test. Keep the previous saved configuration active until Save. If the saved combination has no matching successful test, show **Not tested**. Mask the API key and offer a way to replace or remove it.
- External model requests use only the metadata needed for ranking. They exclude raw page text, browsing URLs, cookies, browser headers, and signed tokens.

## Streaming scope

- Support recorded HLS and static DASH. Label an HLS media playlist without `EXT-X-ENDLIST` as ongoing and a DASH MPD with `type="dynamic"` as dynamic. Show **Live or ongoing stream — download unavailable** until a supported finite presentation is available. Inspect the selected HLS media playlist before making that decision.
- Plan standard HLS `METHOD=AES-128` with default or explicit `KEYFORMAT="identity"` for the reliable-transfer milestone, when the source serves the key through the normal authorized session. Report DRM such as Widevine, PlayReady, or FairPlay, and unimplemented encryption modes, as unavailable for download.

## Download manager

| Capability | Expected behavior |
|---|---|
| Direct links and Android sharing | Start from the browser, a pasted URL, or the Android share menu. |
| Queue and background transfers | Set a concurrency limit, show progress and speed, and provide notification controls for active transfers. |
| Pause, resume, and retries | Resume from a validated byte offset or media segment when supported. If a source changes or stops supporting resume, explain when the transfer needs a restart. |
| Download recovery | Persist job and partial-file state so browser tabs can close independently and interrupted transfers can recover after restart. |
| Media output | Combine compatible audio and video tracks, save selected subtitles when available, and expose the output only after finalization succeeds. |
| Transfer options | Support destination and filename selection, Wi-Fi-only transfers, and multi-connection direct downloads when the source supports ranged requests. |

## Proposed Android architecture

| Component | Starting point |
|---|---|
| Interface | Kotlin, Jetpack Compose, and Material 3. Browser, media picker, downloads, and settings are the primary screens. |
| Browser | Evaluate GeckoView against the acceptance tests below, especially popup handling, current-tab redirects, and embedded playback. |
| Media catalog | Combine browser observations with HLS and DASH parsing. The picker reads normalized candidates and creates a download job only after selection. |
| Transfers | Give direct files and segmented media dedicated transfer paths behind one queue. Evaluate aria2 as an optional direct-transfer backend after the built-in flow works. |
| Media processing | Evaluate FFmpeg for remuxing and merging. Evaluate yt-dlp as an optional extractor for supported sources after browser capture works. |
| Persistence | Use Room for download jobs and ordinary browser state, DataStore for preferences, and app-controlled temporary storage for unfinished files. |

Confirm each optional engine's Android packaging, maintenance, and license requirements before bundling it. Validate the [background execution and storage design](ARCHITECTURE.md#android-background-execution) on the supported Android versions before release.

## Build order

1. **Browser and direct download.** Build tab navigation, the toolbar picker, a persistent queue, and one end-to-end direct-file download.
2. **Playback and ad protection.** Add the navigation guard, ad filtering, media detection for embedded players, and HLS quality selection. Prove the recorded failure scenario with a controlled test page.
3. **Reliable media transfers.** Add DASH, standard HLS AES-128, merging, subtitle selection, background progress, and recovery from interrupted and expired requests.
4. **Browser and download management.** Complete bookmarks, history, private browsing, site controls, tab restoration, and advanced transfer options.

## Acceptance tests

Use controlled pages and media with permission to download.

| Test | Passing result |
|---|---|
| Play with a popup, current-tab redirect, and external-app request | The original tab retains focus. No unsolicited tab, app launch, or Yes/No dialog appears. The legitimate embedded player still starts. |
| Video available before Play | The picker shows it as soon as HyperDM detects it, including when a cosmetic countdown is displayed. |
| Video loads only on playback | One normal Play tap starts playback and makes the main video available in the picker when its stream loads. |
| Main video, short unrelated clip, and subtitle | The main video appears first. Qualities are grouped, the short clip does not replace the main candidate, and the subtitle is clearly labeled. |
| Multiple distinct videos on one page | The toolbar count reflects the detected downloadable videos. Each is selectable, with its qualities grouped. The list updates after another video loads and clears on a new page. |
| No model configured or model request fails | Ad blocking, detection, local ranking, and direct download selection still work. |
| Switch AI endpoints or models | Edit, test, and save a custom endpoint, exact model ID, and optional key. Changing each field individually clears verification. A response from a test started before an edit cannot verify the new settings. |
| Protected or server-delayed media | The app reports the host's wait or the stream's unavailable state and avoids creating a broken download job. |
| HLS encryption, live streams, and dynamic manifests | Authorized standard AES-128 HLS finishes. DRM and unsupported encryption show their own unavailable status. Live or ongoing media cannot start a download job. |
| Transfer cancellation, restart, and manual retry | Cancel a queued, running, or finalizing job before publication. Restart after a service stop and retry a failed job without duplicating the output. |
| Storage destinations and permissions | Save through MediaStore or a user-granted document destination as appropriate for the device. Recover or prompt for a new destination after revocation. |
| Legitimate cross-origin player or sign-in | The player still loads and an intentionally requested sign-in can proceed. |
| Download and recovery | The selected file finishes and plays. Interrupting the transfer and closing the app permits recovery when the server supports it. |

## Release gates

| Milestone | Evidence before moving on |
|---|---|
| Direct download | A build installs on a physical Android device and saves a playable file from a known direct link. The job survives a browser tab close. |
| Browser and HLS | A controlled page reproduces the interruption pattern in the 1DM recording. One Play tap leaves the original page focused, starts the genuine embedded player, and surfaces its HLS variants in the picker. |
| Resilient transfers | Complete clear and standard AES-128 HLS downloads and a static DASH download, then verify pause and resume, restart recovery, cancellation, expired URLs, insufficient space, and audio/video synchronization. |
| Release candidate | Verify private browsing, site overrides, tab restoration, storage publication, and background behavior on supported devices, including API 26–28, 29+, 34, and 35+ behavior where it differs. Record device coverage and known limitations before publishing installation instructions. |
