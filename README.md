# HyperDM

HyperDM is a planned Android browser and download manager with built-in ad and popup blocking, automatic video detection, and a persistent download queue.

Open a page or share a link into HyperDM. When the app detects downloadable media, use the browser toolbar to choose the video and quality. If the page loads its video only after playback begins, tap **Play** and HyperDM updates the picker when the stream appears. The browser should stay on the selected page while it blocks unwanted tabs, redirects, and external-app prompts.

## Planned features

| Area | Features |
|---|---|
| Browser | Tabs, bookmarks, history, private browsing, address and search bar, session restoration, and per-site controls |
| Browser protection | Built-in ad and tracker filtering, silent blocking of unwanted popups and redirects, and controls that preserve legitimate embedded players |
| Media picker | Direct media, HLS, and DASH detection, video previews where available, grouped qualities, audio and subtitles, and estimated download size |
| Download manager | Pasted and shared links, persistent queue, background progress, pause and resume where supported, retries, file merging, and destination selection |

HyperDM can surface media as soon as it becomes available even if a page still shows a cosmetic countdown. Host-enforced waits and access requirements still apply. Separate ad requests can be blocked, and ads already embedded in the video may appear in the saved file.

## Project status

Design stage. The repository contains planning documents. Build instructions and installation links will follow once there is a buildable Android application.

| Document | Contents |
|---|---|
| [Project plan](docs/PROJECT_PLAN.md) | Product requirements, milestones, and acceptance tests |
| [Architecture](docs/ARCHITECTURE.md) | Browser, media detection, and transfer design, including data flow and recovery |
| [Project structure](docs/PROJECT_STRUCTURE.md) | Planned Gradle modules, source layout, ownership, and test locations |
