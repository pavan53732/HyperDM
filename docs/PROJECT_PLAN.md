# HyperDM project plan

HyperDM is an Android browser and download manager that lets you browse to a page, identify its video, choose a quality, and save the file. The browser should keep the selected page and its player usable while blocking unwanted ads, popups, redirects, and prompts to open other apps.

The [architecture](ARCHITECTURE.md) defines the runtime behavior. The [project structure](PROJECT_STRUCTURE.md) maps the work to Gradle modules and test locations.

## The download flow

1. Open a page in HyperDM or share a link from another Android app.
2. If a downloadable video is already available, show it in the toolbar's detected-media picker. If the player only loads media after a Play tap, update the picker as playback starts.
3. Show the main video first, with its available resolution, duration, estimated size, audio, and subtitles when known. Group fragments and alternate qualities under the same video. Keep subtitles separate from video results.
4. Select a quality and destination, then add the file to the queue or start it immediately.
5. Track progress in the download manager or an Android notification. Open or share the completed file from the download manager.

## Browser and ad blocking

- Include an address and search bar, back and forward navigation, refresh, tabs, bookmarks, history, private browsing, and page sharing.
- Provide built-in blocking for known ad and tracker requests, unwanted new tabs, deceptive overlays, and attempts to replace the current page. Keep the page visible on a block and show a quiet indicator with recent block reasons. An unwanted popup should require zero taps to dismiss.
- Preserve intentional navigation, legitimate embedded players on other domains, sign-in, and user-requested app launches. A page's click handler can trigger unwanted navigation even during a genuine Play tap. Evaluate popup creation, current-tab navigation, and external-app launches separately.
- Offer per-site controls and a one-time override when a legitimate page feature is blocked. Private tabs should avoid saving browsing history and require an explicit action to save a file.
- Restore ordinary tabs after restart and unload inactive tabs from memory as needed.

## Waiting times

Show media as soon as the page makes it available for download, even when a poster, cosmetic countdown, or advertisement overlay still covers the player. Block separate advertising requests and unwanted ad navigation while allowing legitimate media requests. When the host enforces a wait or sign-in, show the relevant status and continue after the host grants access. Surface protected streams as unavailable for download. Ads already embedded in a video may appear in the saved file.

## Media detection and selection

- Start with direct video and audio files and standard HLS and DASH manifests that the current page loads. Observe both the main page and its embedded players.
- Group repeated requests and individual segments into a single picker result. Rank by the active player, playback activity, duration, and available qualities. Keep uncertain results available in the picker so the user can preview and choose.
- Attribute results to the correct tab and page. Re-evaluate candidates when the user navigates away. Show clearly when resolution, duration, or size is unknown. Label size estimates as estimates.
- Associate downloads with their source tab and transfer only the request context the authorized download needs. Keep cookies, authorization headers, and signed URLs out of diagnostic logs. If a link expires, prompt the user to reopen the source or reacquire the link through the normal page flow.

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

Confirm each optional engine's Android packaging, maintenance, and license requirements before bundling it. Review Android background execution requirements for the selected target version before choosing the final transfer service design.

## Build order

1. **Browser and direct download.** Build tab navigation, the toolbar picker, a persistent queue, and one end-to-end direct-file download.
2. **Playback and ad protection.** Add the navigation guard, ad filtering, media detection for embedded players, and HLS quality selection. Prove the recorded failure scenario with a controlled test page.
3. **Reliable media transfers.** Add DASH, merging, subtitle selection, background progress, and recovery from interrupted and expired requests.
4. **Browser and download management.** Complete bookmarks, history, private browsing, site controls, tab restoration, and advanced transfer options.

## Acceptance tests

Use controlled pages and media with permission to download. The 1DM recording provides a comparison case. The original page repeatedly lost focus to ad pages and prompts, a separate player showed a short clip, and the actual video was later detected as **720p, 14m03s, approximately 169 MB**. 1DM showed that the transfer started. The recording ended before completion could be verified.

| Test | Passing result |
|---|---|
| Play with a popup, current-tab redirect, and external-app request | The original tab retains focus. No unsolicited tab, app launch, or Yes/No dialog appears. The legitimate embedded player still starts. |
| Video available before Play | The picker shows it as soon as HyperDM detects it, including when a cosmetic countdown is displayed. |
| Video loads only on playback | One normal Play tap starts playback and makes the main video available in the picker when its stream loads. |
| Main video, short unrelated clip, and subtitle | The main video appears first. Qualities are grouped, the short clip does not replace the main candidate, and the subtitle is clearly labeled. |
| Protected or server-delayed media | The app reports the host's wait or the stream's unavailable state and avoids creating a broken download job. |
| Legitimate cross-origin player or sign-in | The player still loads and an intentionally requested sign-in can proceed. |
| Download and recovery | The selected file finishes and plays. Interrupting the transfer and closing the app permits recovery when the server supports it. |

## Release gates

| Milestone | Evidence before moving on |
|---|---|
| Direct download | A build installs on a physical Android device and saves a playable file from a known direct link. The job survives a browser tab close. |
| Browser and HLS | A controlled page reproduces the interruption pattern in the 1DM recording. One Play tap leaves the original page focused, starts the genuine embedded player, and surfaces its HLS variants in the picker. |
| Resilient transfers | Complete an HLS and a DASH download, then verify pause and resume, restart recovery, cancellation, expired URLs, insufficient space, and audio/video synchronization. |
| Release candidate | Verify private browsing, site overrides, tab restoration, permissions, and background behavior on the supported Android versions. Record device coverage and known limitations before publishing installation instructions. |
