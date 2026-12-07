# HyperDM

HyperDM is a planned Android browser and download manager with built-in ad and popup blocking, automatic video detection, and a persistent download queue.

Open a page or share a link into HyperDM. The browser automatically detects available videos and shows a **Download** button at the top with a count for the current page. Open it to see the main video first, its available qualities grouped together, and other detected videos below. If the site only loads a video after playback begins, tap **Play** and the list updates when the stream appears. Built-in protection keeps unwanted ads, tabs, redirects, and external-app prompts from interrupting the player where possible.

## Why HyperDM?

A screen recording of 1DM showed what can happen before a download even starts. Tapping the video page led to popup alerts, redirects, extra tabs, and prompts to launch other apps. One redirected page showed an unrelated short clip. The intended video appeared in 1DM's picker only after the embedded player finally started. HyperDM is designed to keep the original page in view, preserve the real player, and show the right video as soon as it becomes available. HyperDM's own interface is planned to be ad-free.

## Planned features

| Area | Features |
|---|---|
| Browser | Tabs, bookmarks, history, private browsing, address and search bar, session restoration, and per-site controls |
| Browser protection | Built-in ad and tracker filtering, silent blocking of known ad popups and redirects, and controls that preserve legitimate embedded players |
| Native download sheet | Automatic direct media, HLS, and DASH detection, a page-level video list, a quiet **Video ready** shortcut, grouped qualities, previews where available, audio, subtitles, and estimated size |
| Direct media links | A **Links** section in the native download sheet with direct media and stream links grouped by video and quality, plus session requirements when known |
| Download manager | Pasted and shared links, selected direct links from listing pages, **Download now** and **Save for later**, persistent jobs, background progress, pause and resume where supported, retries, file merging, and destination selection |

Detection and ranking run by default without an AI account or API key. An optional model can improve ranking when several candidates look alike.

HyperDM can surface media as soon as it becomes available even if a page still shows a cosmetic countdown. Host-enforced waits and access requirements still apply. Separate ad requests can be blocked, and ads already embedded in the video may appear in the saved file.

## Roadmap and stack

1. Build the browser, native download sheet, and persistent queue around one working direct video download. Record an unguarded baseline on paired test pages covering unwanted popups and intentional sign-in.
2. **Playback and ad protection.**
   - **2A — Browser protection.** Prove silent blocking for unsolicited ad popups and redirects, preserve intentional navigation and embedded playback, and compare filter engines.
   - **2B — Media discovery.** Surface media candidates before Play when the page exposes them, confirm eligible links, and show HLS qualities and **Video ready**.
3. Add reliable HLS and DASH transfers, media assembly, expired-link and restart recovery, and native preview where supported.
4. Complete browser features and verify release builds on Android devices.

Kotlin, Jetpack Compose, Room, and DataStore are the proposed foundation. GeckoView is the browser candidate. FFmpeg, aria2, and yt-dlp remain candidates to evaluate when their capabilities are needed. The first release is planned for Android 8.0 or later, with signed arm64 APKs through GitHub Releases.

## Intended use

HyperDM is intended for media you own, have permission to download, or are authorized to save by the source. Recorded streams are the first release's focus. DRM-protected media and live recording are outside its planned download support.

## License

[GPL-3.0-only](https://www.gnu.org/licenses/gpl-3.0.html) is the proposed project license, pending maintainer approval and a review of bundled dependencies. A license grant will be published in a root `LICENSE` file after that decision.

## Project status

Design stage. The repository contains planning documents. Build instructions and installation links will follow once there is a buildable Android application.

| Document | Contents |
|---|---|
| [Project plan](docs/PROJECT_PLAN.md) | Product requirements, milestones, and acceptance tests |
| [Architecture](docs/ARCHITECTURE.md) | Browser, media detection, and transfer design, including data flow and recovery |
| [Project structure](docs/PROJECT_STRUCTURE.md) | Planned Gradle modules, source layout, ownership, and test locations |
