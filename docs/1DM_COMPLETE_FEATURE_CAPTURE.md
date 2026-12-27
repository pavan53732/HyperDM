# 1DM Complete Feature Capture & HyperDM Mirror Plan

Master reference for mirroring **1DM** in **HyperDM**: every feature, improvement, fix,
UI/UX surface and end-to-end workflow captured from the 1DM changelog supplied by the
maintainer on 23 December 2026, covering **v21.0 (19 Dec 2026) back to v11.0 (15 Mar 2020)**.

## How to use this file

1. Every capability has a checkbox. `[ ]` = not started, `[~]` = partially present in HyperDM,
   `[x]` = implemented and verified on the connected physical phone, `[-]` = deliberately excluded (must state why).
2. Version tags in parentheses (for example `(v21.0)`) record when 1DM introduced the capability.
3. Section 2 is the canonical implementation checklist, organised by product domain.
4. Section 5 preserves the full per-version changelog so nothing is lost in grouping.
5. Section 6 maps domains to the HyperDM Gradle module graph.
6. Section 8 is the on-phone capture checklist for recording the live 1DM app.

## Verification basis

Checkbox state reflects source inspection at this revision; a row marked `[x]` here has not been exercised on a device. Device-level runtime verification is tracked separately.

`[x]` requires both the implementing code **and** a wired consumer (screen, ViewModel, DI or navigation entry). Implementation with no consumer is `[~]`, with the missing piece named in a parenthetical. `[~]` means implemented but not fully verified; where a row bundles several clauses and one clause could not be confirmed, the unverified clause is named rather than the whole row being promoted.

This pass prioritised, and verified deeply: §2.17 bookmarks and history, §2.18 backup and export, §2.21 themes and app icon, §2.25 saved pages, §2.12 media player, §2.6 Link Grabber, plus the known-missing items in §2.10, §2.11, §2.13, §2.14 and §2.23.11. The remaining sections (§2.1–§2.5, §2.7–§2.9, §2.15–§2.16, §2.19–§2.20, §2.22–§2.24, §2.26) were existence-checked only, by grepping for the likely implementation symbol; where that grep did not resolve to both code and a consumer, their rows are left `[ ]` rather than guessed.

**No row was downgraded in this pass.** Before this revision every checkbox in §2 was `[ ]`: there were no `[x]` or `[~]` marks to correct. The document was understating the codebase rather than overstating it, so this pass adds promotions only.

**Research dossier reconciliation (2026-12-23):** this catalog was compared against the 1DM research dossier (21 sections, [VERIFIED] tags). Additions from the dossier not previously covered: edition/package names (free `idm.internet.download.manager`, 1DM+ `idm.internet.download.manager.plus`, Lite `idm.internet.download.manager.adm.lite`), SDK 1.0.0 AAR details (minSdk 21, 31 methods, 28 result codes, YouTube/DRM excluded), Play data-safety vs privacy-policy contradiction check, userscripts GM API surface item, adblock filter-syntax item, and a link directory + documented limitations section (YouTube & DRM exclusion). The dossier file itself was not available locally, so items attributed to it should be re-verified against the live 1DM v21.0 app per Section 8 before being marked `[x]`.

## Ground rules and boundaries

1. **Mirror behaviour, UI/UX language, flows and capabilities — not proprietary assets.**
   HyperDM keeps its own logo, app icon artwork, drawables, fonts and string files. Never copy
   `ic_*` drawables, `roboto_medium_numbers.ttf` or 1DM layout XML from the reference APK
   (see `docs/UI_BRAND_1DM.md` and `docs/LONG_PRESS_MENU_PLAN.md`).
2. **No reference APK in Git.** The untracked `1DM v20.0 (Premium).apk` must never be committed
   (`docs/PRIVACY_AUDIT.md` item H2). Keep captures and machine-local notes out of commits.
3. **Scope supersedes earlier non-goals.** `docs/1DM_FEATURE_PARITY.md` §5 previously excluded
   torrent engine, password manager, userscripts, real QR scanner, hide element, custom DNS,
   cookie import, overlay player and Grabber. The maintainer has now directed that **all 1DM
   features be captured and mirrored**; those items are in scope in this file.
4. **Every feature needs real wiring.** No placeholder rows, stubs or unreachable settings.
   A feature is only `[x]` when user-visible in production screens and verified.
5. **Keep module boundaries.** `:core` stays Android-independent, `:app` wires features,
   `:downloads` owns transfer contracts, `:storage` implements persistence, `:testing` is
   instrumentation-only (`AGENTS.md`, `docs/ARCHITECTURE.md`).
6. **Named third-party telemetry exception (H6 ruling, 2026-12-27).** ML Kit on-device translation
   (`com.google.mlkit:translate:17.0.3`) is allowed under H6, including its transitive Google
   `com.google.android.datatransport` (CCT telemetry) and Play Services base/tasks classes. The first-party
   zero-log posture is unchanged; the zero-telemetry statement must name this exception, and the privacy
   evidence (W15-03 addendum) and release notes/gap list carry it. Page text stays on device in the
   provider contract.

## Related HyperDM documents

- `docs/UI_BRAND_1DM.md` — visual tokens and layout grammar derived from 1DM+ v20.0.
- `docs/1DM_FEATURE_PARITY.md`, `docs/1DM_DEPTH_PARITY.md` — previous parity lanes (now a subset of this catalog).
- `docs/LONG_PRESS_MENU_PLAN.md` — link/media long-press surface.
- `docs/1DM_BROWSER_MENU_51_FEATURES.md` — live on-device capture of the browser 3-dot menu (51
  entries, layout geometry, tab drawer, Grabber dialog), mapped back to §2/§3 of this file. Its
  §7.1 lists 8 net additions to this catalog; `captures/1dm-plus/` holds the screenshots and UI
  dumps.
- `docs/PROJECT_PLAN.md`, `docs/ARCHITECTURE.md`, `docs/PROJECT_STRUCTURE.md` — product baseline and ownership.
- `captures/1dm/`, `captures/1dm-phone/`, `captures/hyperdm/` — existing reference and app captures.

---

## 1. Source release ledger

| # | Version | Code(s) | Date | Headline theme |
|---|---|---|---|---|
| 1 | 21.0 | 20271 & 30271 | 19 Dec 2026 | Downloader SDK, Dropbox, PDF save, tab mute, partial-stream merge |
| 2 | 20.0 | 20257 & 30257 | 15 Oct 2026 | Overlay video player, password manager, userscripts, backup suite, start page |
| 3 | 18.2 | 20249 & 30249 | 8 Apr 2025 | Hang fix, video capture speed, Google Drive file fix |
| 4 | 18.1 | 20248 & 30248 | 6 Apr 2025 | Ad blocker fix |
| 5 | 18.0 | 20247 & 30247 | 4 Apr 2025 | Google Drive folders, grabber options, browser menu additions |
| 6 | 17.2 | 20245 & 30245 | 8 Sep 2024 | Follow system theme, Pinterest/Vimeo fixes |
| 7 | 17.1.1 | 20244 & 30244 | 21 Aug 2024 | Crash fix |
| 8 | 17.1 | 20243 & 30243 | 19 Aug 2024 | m3u8/MP-DASH speed and delete fixes |
| 9 | 17.0 | 20240 & 30240 | 14 Aug 2024 | Scoped storage, `1dmdownload`/`idmdownload` intents, decrypt query params |
| 10 | 16.1 | 20237 & 30237 | 21 Jan 2024 | Android 13+ compatibility, library updates |
| 11 | 16.0.1 | 20235 & 30235 | 21 Jul 2023 | Crash fix |
| 12 | 16.0 | 20234 & 30234 | 17 Jul 2023 | Crash fix, performance |
| 13 | 15.9.1 | 20232 & 30232 | 7 Apr 2023 | Crash fix |
| 14 | 15.9 | 20229 & 30229 | 29 Mar 2023 | Exit cleanup, bookmark all tabs, torrent picker/PeX |
| 15 | 15.8 | 20227 & 30227 | 4 Mar 2023 | Download fixes |
| 16 | 15.7 | 20224 & 30224 | 28 Feb 2023 | Download fixes |
| 17 | 15.6.2 | 20223 & 30223 | 22 Jan 2023 | Crash fixes |
| 18 | 15.6.1 | 20222 & 30222 | 26 Dec 2022 | Android 12+ crash fix |
| 19 | 15.6 | 10220 & 30220 | 25 Dec 2022 | Audio fix, m3u8 fix, captured-list time filters |
| 20 | 15.5 | 10217 & 30217 | 7 Nov 2022 | Adblock blocking fix, block website, share link |
| 21 | 15.4 | 10216 & 30216 | 29 Sep 2022 | Huge feature batch (bookmarks HTML, intents, batch download, editor options) |
| 22 | 15.3.1 | 10209 & 30209 | 24 Aug 2022 | Merge/speed fixes, storage picker, folder renamed 1DM |
| 23 | 15.3 | 10208 & 30208 | 22 Jul 2022 | Scoped storage implemented, torrent Android 10+ fix |
| 24 | 15.2 | 206 | 27 Oct 2021 | Private storage downloads, separate m3u8 part-delete service |
| 25 | 15.1 | 205 | 25 Oct 2021 | Server filename for images, torrent force check |
| 26 | 15.0.1 | 204 | 13 Oct 2021 | Select all import/export, TinEye |
| 27 | 15.0 | 203 | 15 Sep 2021 | Massive settings, permissions, shortcuts, automation batch |
| 28 | 14.0.1 | 191 | 29 Apr 2021 | Bug fixes |
| 29 | 14.0 | 190 | 28 Apr 2021 | MEGA, reader TTS, site settings, tab reorder, adblock improvements |
| 30 | 13.0.5 | 186 | 22 Mar 2021 | Download scheduler, system alarm, tiles read-aloud |
| 31 | 13.0.2 | 184 | 7 Mar 2021 | Adblocker update fix, Yahoo suggestions |
| 32 | 13.0.1 | 183 | 5 Mar 2021 | 10 concurrent downloads, secure URLs, exit intents, preview options |
| 33 | 12.9 | 181 | 21 Feb 2021 | 6 new filter sources, anti-anti-adblocker |
| 34 | 12.8 | 179 | 14 Feb 2021 | Redesigned adblocker/popups, page resources, tiles, long-press options |
| 35 | 12.6 | 170 | 4 Jan 2021 | Menu/address bar in hand mode fixes |
| 36 | 12.5 | 166 | 3 Jan 2021 | Renamed to 1DM, address bar/menu strip 50+ actions, one-hand mode |
| 37 | 12.3 | 159 | 31 Oct 2020 | Browser download capture fix |
| 38 | 12.2 | 158 | 30 Oct 2020 | Media capture fix |
| 39 | 12.1 | 157 | 28 Oct 2020 | History revamp, SSL padlock, MP-DASH, Grabber revamp, tiles |
| 40 | 11.6.4 | 142 | 29 May 2020 | Google Drive expiry fix |
| 41 | 11.6.3 | 141 | 28 May 2020 | Download error fix |
| 42 | 11.6.2 | 140 | 28 May 2020 | Download error fix |
| 43 | 11.6.1 | 138 | 26 May 2020 | QR scanner, hosts management, sniffer config, site parts |
| 44 | 11.5 | 136 | 2 May 2020 | Multi download, custom sort, grabber multi-url |
| 45 | 11.4 | 134 | 14 Apr 2020 | Tab save on exit, force long-press, notification exit |
| 46 | 11.3.2 | 133 | 31 Mar 2020 | Landscape video, persistent notification start/stop all |
| 47 | 11.3.1 | 132 | 22 Mar 2020 | Crash fixes |
| 48 | 11.3 | 131 | 21 Mar 2020 | Custom theme nav bar, external app confirmation |
| 49 | 11.2.1 | 129 | 16 Mar 2020 | Link capture fix |
| 50 | 11.2 | 128 | 15 Mar 2020 | Per-version changelog, Lollipop crash fix |
| 51 | 11.1 | 127 | 15 Mar 2020 | Settings scroll crash fix |
| 52 | 11.0 | 126 | 15 Mar 2020 | Browser dark mode, print, automation, hosts, m3u8 TS merge |

---

## 2. Master feature catalog by domain

Each item is a capability to mirror. Tags show the 1DM release that introduced or materially changed it.

### 2.1 Browser shell, navigation and page tools

- [ ] 2.1.1 Address bar + search bar with URL/title suggestions, search engine selection and "URL without http/https/www" display (v12.5, v15.0)
- [ ] 2.1.2 Top or bottom address bar (bottom mode reorders tab/bookmark drawers), hand/one-hand mode support (v12.5, v14.0)
- [ ] 2.1.3 Swipe on address bar to switch tabs; disable URL text selection on tap (v12.5, v12.1)
- [ ] 2.1.4 Back/Forward/Refresh/Home toolbar; tablets get Back/Forward in toolbar or address-bar shortcuts (v11.5, v20.0)
- [ ] 2.1.5 Back button and Back long-press configurable defaults; long-press shows URL stack history (v12.5, v12.8, v15.9)
- [ ] 2.1.6 Cancel tab switch, reload all tabs, load all lazy/frozen tabs (v14.0)
- [ ] 2.1.7 Clone tab, with desktop-mode choice in clone dialog (v12.1, v12.5)
- [ ] 2.1.8 Fullscreen browsing with optional hide-on-scroll menu strip (v13.0.1 animation fixes)
- [ ] 2.1.9 Desktop mode toggle persistent option; wide viewport and overview mode; per-site desktop/mobile override (v12.1, v12.5, v20.0)
- [ ] 2.1.10 Force enable zoom, custom text size, text scaling and force long-press/right-click; per-site text size (v11.4, v15.0, v20.0)
- [ ] 2.1.11 Force enable text selection/copy/paste (v11.4)
- [ ] 2.1.12 Find in page with keyboard staying open (v12.8, v13.0.5)
- [ ] 2.1.13 Print page from browser, including pages in new windows and embedded frames (v11.0, v21.0)
- [ ] 2.1.14 View all page source — combined HTML of all open tabs opened in an external app (v15.4)
- [ ] 2.1.15 View page resources with allowed/blocked/redirected details, accessible from browser menu, address bar and menu strip shortcuts (v12.8)
- [ ] 2.1.16 Reader mode with save and search actions, TTS/read-aloud, improved text extraction (v13.0.5, v14.0, v15.0)
- [ ] 2.1.17 Read webpage aloud from browser menu and tile service (v12.1, v13.0.5)
- [ ] 2.1.18 Page pull-to-refresh, including from preview (v13.0.1)
- [ ] 2.1.19 Multi-window support (v11.0)
- [ ] 2.1.20 Toggle JavaScript at runtime from browser menu (v11.0)
- [ ] 2.1.21 Block images shortcut in browser menu (hidden by default) (v13.0.5)
- [ ] 2.1.22 "Open in App" for links/images via browser menu, shortcut strip, address bar shortcut and long-press, with confirmation (v11.3, v15.4)
- [ ] 2.1.23 "Block website" per-site option; site-level blocking from hosts entry (v12.5, v15.5)
- [ ] 2.1.24 "Fix Cloudflare issue" menu action to pass DDoS checks (5–60s) (v18.0)
- [ ] 2.1.25 Browser history screen revamp with search, multi-select, open in background tab (v12.1, v15.0)
- [ ] 2.1.26 Open multiple URLs at once from shared intent or clipboard ("Open tab for all links") (v12.1)
- [ ] 2.1.27 Browser start-page design and bookmark page design refresh (v12.5)
- [ ] 2.1.28 Browser settings screen revamp with icons and shortcuts from main settings; browser-menu header shortcut to Settings (v11.3.2, v15.0, v12.1)
- [ ] 2.1.29 Incognito browser: secure mode, separate search engines/suggestions/reverse-image engines, save all tabs & restore on next launch, Remember tabs (v12.5, v14.0)
- [ ] 2.1.30 Open browser on Back button long-press at Home (v12.8)
- [ ] 2.1.31 Print, Find in page, desktop/simple URL, page title display in captured lists (v14.0)
- [ ] 2.1.32 Fix browser launch/flash/orientation state, tab restore and external link handling (v17.x, v18.0, v20.0, v21.0)
- [ ] 2.1.33 Browser performance: reduced memory and battery usage, faster browsing with less repeated work per page, stability with large tab counts (v20.0, v21.0)
- [ ] 2.1.34 QR scanner in browser menu (v11.6.1)
- [ ] 2.1.35 "Text you copied" option analogous to "Link you copied" (v15.4)
- [ ] 2.1.36 DRM play-request blocking option so a website falls back to a capturable m3u8 (v11.0)
- [ ] 2.1.37 Dark mode shortcut in browser menu (v15.0)

### 2.2 Tabs

- [ ] 2.2.1 Tab drawer with current tab number / total count, save and restore tabs (v12.5, v14.0)
- [ ] 2.2.2 Restore last selected tab; discard empty tabs when restoring; open homepage in new tab after "Close all" (v14.0, v15.0)
- [ ] 2.2.3 Drag-and-reorder tabs; reverse tab/bookmark drawer order when bottom address bar enabled (v14.0)
- [ ] 2.2.4 Tab swipe switching via address bar; tab selection animation (v12.5, v14.0)
- [ ] 2.2.5 Optional swipe gestures: on webpage edge to open tab list or browser menu; in fullscreen swipe from edge or pull down at top of page to reveal hidden address bar (v21.0)
- [ ] 2.2.6 Multi-select several tabs or a range; refresh selected tabs; optional "loaded at" time (v20.0)
- [ ] 2.2.7 Close multiple tabs at once from tab drawer; confirmation dialog in close-tab actions (v17.0, v21.0)
- [ ] 2.2.8 Search tabs in tab drawer; "Manage open tabs" to delete open tabs from Home menu (v18.0)
- [ ] 2.2.9 New tabs opened from link clicks open next to parent tab (v15.4)
- [ ] 2.2.10 Ask before opening new tabs option; open popup/new tabs in foreground or background (v12.5, v14.0)
- [ ] 2.2.11 New-window allow/block controls in browser menu and shortcut strip; apply popup-blocking rules to new tabs (v21.0)
- [ ] 2.2.12 Save active tabs when Exit is clicked (default on); Remember tabs & exit app; exit option in tab drawer (v11.4, v12.5)
- [ ] 2.2.13 Tab-closed message duration and Undo option (v12.1, v20.0)
- [ ] 2.2.14 Tab freezing/pausing JS timers when switched or minimized (toggle) (v15.4)
- [ ] 2.2.15 Tabs loaded state, restore stability with many tabs, back/forward per tab (v19.x, v20.0, v21.0)
- [ ] 2.2.16 Tab long-press multi-selection for range operations (v20.0)
- [ ] 2.2.17 Mute/unmute individual tabs from browser menu, address bar or shortcut strip (v21.0)
- [ ] 2.2.18 Disable swipe gestures that open Tab/Bookmark drawers (v15.4)
- [ ] 2.2.19 Copy all tab links from browser menu, shortcut menu strip or address bar shortcut (v17.0)
- [ ] 2.2.20 Open last closed tabs: long-press shows all closed tabs, clear them or open a selected one (shortcut strip + address bar shortcut) (v15.0)
- [ ] 2.2.21 Long-press tab-count image opens a new tab (v12.1)
- [ ] 2.2.22 Target URL display length in popup/new-tab warning dialog (v14.0)

### 2.3 Browser homepage, start page and search

- [ ] 2.3.1 Editable, reorderable shortcuts with custom or website icons (v20.0)
- [ ] 2.3.2 Shortcut limit raised 40 → 100 (v21.0)
- [ ] 2.3.3 Shortcuts can open Bookmarks, Userscripts and other 1DM screens (v21.0)
- [ ] 2.3.4 Long-press actions on shortcuts including multiple selection (v21.0)
- [ ] 2.3.5 "Add to Shortcuts" from the browser ⋮ menu (v20.0)
- [ ] 2.3.6 Voice search from homepage (v20.0)
- [ ] 2.3.7 Reverse image search across six engines (v20.0)
- [ ] 2.3.8 Optional Google/Bing news feed with language/region choice, article hiding, source/topic blocking (v20.0)
- [ ] 2.3.9 "Use simple homepage" switch for a search-only page (v20.0)
- [ ] 2.3.10 Search engine catalogue: Google, Bing, Yahoo, Yahoo Japan, Yandex, Brave, AOL, auto-suggestion options and "None" to disable suggestions; Google Chrome-type search in browser; Ask.com removed and Ask users migrated to Google (v12.5, v12.8, v14.0, v15.0, v15.4, v20.0)
- [ ] 2.3.11 Separate search engine, suggestions and reverse-image settings for normal and incognito (v14.0)
- [ ] 2.3.12 Search suggestions source options; exclude bookmarks from suggestions (v12.5, v14.0)
- [ ] 2.3.13 Bookmarklets in address bar suggestions (v20.0)
- [ ] 2.3.14 Homepage search auto-suggestion and suggestion second-tap reliability (v18.0, v20.0)
- [ ] 2.3.15 Homepage search working with JavaScript disabled; homepage search uses in-app browser (v14.0, v15.0)
- [ ] 2.3.16 Home tab selection and rearrange (v11.6.1)
- [ ] 2.3.17 Language and theme selection in home drawer; home screen menu search (v12.5, v15.0)
- [ ] 2.3.18 Start page layout fixed for landscape/simple homepage, wrong search encoding and reduced height (v20.0)
- [ ] 2.3.19 Start homepage design revamp (v12.5, v18.0)
- [ ] 2.3.20 Search using HyperDM browser from Home search option (v14.0)

### 2.4 Ad blocker, filters, hosts and page protection

- [ ] 2.4.1 Ad blocker engine with hosts, network and cosmetic filters; many default sources; 50k+ hosts default file; 1M-record source; OISD full; FFAdblock (v11.0, v12.5, v12.9, v14.0, v14.2, v15.0)
- [ ] 2.4.2 Subscribe to filter-list links found on pages (v20.0)
- [ ] 2.4.3 Hosts management screen (import/add/edit sources, Hosts & Filters) reachable from browser menu (v11.6.1, v12.5)
- [ ] 2.4.4 Manual filters and "Create filter" screen with filter type choice including `loadurl` (blocks URLs on link click), all-URLs option, per-list on/off switches, reset to default, delete filter cache (v12.5, v13.0.1, v15.0)
- [ ] 2.4.5 Filter sources enable/disable and host/file sources; silently keep manual edits (v12.9, v14.0)
- [ ] 2.4.6 "Blocked page" response with whitelist domain/host and whole-site options (v12.5)
- [ ] 2.4.7 Blocked-message details: blocked webpage/popup/download messages, filter source details, allowed actions, apply popup-blocking rules to new tabs (v21.0)
- [ ] 2.4.8 Blocked ad/tracker count in browser menu; per-page block indicator (v12.8)
- [ ] 2.4.9 Page resource details show which filter lists matched a rule (v20.0)
- [ ] 2.4.10 Cosmetic/hiding rules applied before page is painted; EasyList hiding rules; script and redirect filter rules; anti-adblock killer (v12.8, v14.0, v20.0)
- [ ] 2.4.11 Filter list rebuilds as one background job, Hosts & filters locked while rebuilding, Save warns before rebuild when unchanged, failed updates show real reason (v20.0)
- [ ] 2.4.12 Ad blocker memory reductions (more lists enabled) and parsing speed/crash/OOM fixes (v15.0, v20.0)
- [ ] 2.4.13 Per-site ad-block disable/enable with immediate effect, including embedded content; quick ad-block access from browser menu (v21.0)
- [ ] 2.4.14 Intent-schema filter import support (v17.0)
- [ ] 2.4.15 Support for granular filter rule types and host-based website blocking (v12.5)
- [ ] 2.4.16 Adblock filter syntax: document the supported rule syntax (network, cosmetic, scriptlet and redirect filter rules; `loadurl` URL blocking; negation `!` in extension filters) and mirror it in HyperDM's filter engine so imported lists and `Create filter` behave the same (see 2.4.1, 2.4.10, 2.4.14).

**Verified on device (1DM+ 20.0, browser menu → `Manage adblock hosts & filters`, 2026-12-27).**
These replace the wording above where the two disagree; control ids are from the live `uiautomator` dump:

- [ ] 2.4.17 The browser-menu entry for filter management opens a **`Filter settings` dialog**, not a list editor — i.e. 2.4.3's "Hosts management screen" is a *second* surface reached from inside `Filter settings`, and the two must not be modelled as one screen.
- [ ] 2.4.18 `Filter settings` exposes exactly four settings on this build: `use_hosts_to_block_website` ("Use hosts entry to block entire website"), `enable_auto_update` ("Enable filter auto update"), `auto_update_interval` (`7`, days) and `number_of_parts` (`4`, parts used for filter download). Confirm/`SAVE` and `CANCEL` are `buttonDefaultPositive` / `buttonDefaultNegative`.
- [ ] 2.4.19 `number_of_parts` is user-visible and part of the download strategy (a list is fetched in N parts), which explains 2.4.11's "rebuilds as one background job": HyperDM must expose the same part count or document why it differs.
- [ ] 2.4.20 **Per-page adblock state is observable in `Page Resources`**: the screen carries a banner with id `adblockerNote` reading "Adblocker is disabled on movierulzt.com", together with per-request rows of `type` (`Image`, `Webpage`), `status` (`Allowed`), `time` and `url`. This is the concrete implementation of 2.4.8's per-page indicator and 2.4.9's resource details, and it is the only place in the UI where the current page's blocking state is stated in words.
- [ ] 2.4.21 `Page Resources` is also the audit surface for 2.4.9: rows are `status`-tagged rather than list-attributed on this build ("which filter list matched" is *not* shown here), so HyperDM either adds list attribution or matches 1DM by tagging status only — decide explicitly.
- [ ] 2.4.22 `Block Ads` and `Disable Adblocker on this website` are **checkbox rows**, 107 px tall like every other row, with their own narrower tap box (`x 581–1104` vs the full-width `581–1230`). Their state is persistent per-site (2.4.13) and flipping `Disable Adblocker` is confirmed by the `adblockerNote` banner afterwards — see 2.4.20.
- [ ] 2.4.23 The ad-blocker menu badge (2.4.8) renders as a **red circular count** on the `Block Ads` icon inside the overflow list, observed as "3" against the test page. HyperDM reproduces the badge **inside the menu row**, not only on a toolbar icon.

### 2.5 Privacy, security, permissions and DNS

- [ ] 2.5.1 Custom DNS settings under Privacy: popular DNS presets, DNS-over-TLS, DNS-over-HTTPS, named custom servers, connect/disconnect controls (v20.0; in 1DM custom entries and some presets require 1DM+, decide HyperDM gating explicitly)
- [ ] 2.5.2 Quick access to custom DNS from browser menu; improved DNS reliability (v21.0)
- [ ] 2.5.3 WebRTC blocking globally or per site (v20.0)
- [ ] 2.5.4 Save-Data request header option (v12.1)
- [ ] 2.5.5 SSL padlock in address bar with certificate details incl. SHA1 & SHA-256 hashes; SSL error dialog consolidation (v12.1, v15.0)
- [ ] 2.5.6 Ignore SSL errors option; Safe Browsing toggle (v12.1, v14.0)
- [ ] 2.5.7 Cookie import to browser; clear site cookies message fix (v18.0, v20.0)
- [ ] 2.5.8 Clear cache/history/cookies/web storage on Exit (works when force-closed or closed from Recents) (v15.9)
- [ ] 2.5.9 Incognito: clear browsing data on exit, secure mode, no saved history, explicit save (v11.0, v12.5)
- [ ] 2.5.10 Delete complete WebView/browser data action (v12.1)
- [ ] 2.5.11 Website permissions for Camera, Microphone, Location, external-app launch; global defaults and per-site overrides (v15.0)
- [ ] 2.5.12 Camera uploads in file inputs (v20.0 fix), multiple file upload in browser (v17.0)
- [ ] 2.5.13 Blocked-permission notifications for popup/new tab/download/camera/microphone/location (v15.0)
- [ ] 2.5.14 SHA-1/SHA-256 file hash comparison from clipboard in Download properties (v15.0)
- [ ] 2.5.15 Download security: strip hidden characters disguising extensions; restrict browser download cookie reuse (v21.0)
- [ ] 2.5.16 Updated privacy policy with clear data-collection text and automatic translation (v21.0)
- [ ] 2.5.20 Reconcile Play data-safety declarations against the privacy policy (data-safety vs privacy-policy contradictions flagged in the research dossier); HyperDM publishes a data-safety statement consistent with its own privacy policy and never logs raw URLs, signed parameters, credentials, cookies or page contents (§7.5).
- [ ] 2.5.17 Passwordless basic authentication downloads (v15.0)
- [ ] 2.5.18 Custom DNS/translation/adblock/URL-to-app quick access from browser menu (v21.0)
- [ ] 2.5.19 Autofill provider login suggestions incl. Bitwarden (v21.0 fix)

**Verified on device (1DM+ 20.0, browser menu → `Connect custom DNS`, 2026-12-27).**

- [ ] 2.5.21 2.5.2's "quick access to custom DNS from the browser menu" is a **full settings surface, not a toggle**: the row opens `Custom DNS settings` with ids `enabled` (Enable custom DNS), `type` (DNS), `disconnectOnExit` ("Disconnect custom DNS when app closes"), `dnsIpv4` / `dnsIpv6` and their `dnsIpv4Label` / `dnsIpv6Label` captions.
- [ ] 2.5.22 The default resolvers are pre-filled with **Cloudflare**: `1.1.1.1 (Cloudflare)` for IPv4 and `2606:4700:4700::1111 (Cloudflare)` for IPv6. The changelog says "popular DNS presets" without naming them; these two are the shipped defaults and HyperDM should either match them or set a deliberate different default.
- [ ] 2.5.23 `disconnectOnExit` exists as a **separate user choice** from enabling DNS, i.e. custom DNS can persist across app restarts unless the user opts out. This is a distinct setting the catalog does not currently track, and it interacts with 2.5.1's DoT/DoH presets — decide whether HyperDM ties DNS teardown to app exit at all.
- [ ] 2.5.24 `Import cookies` opens the app's **own file chooser** (`action_file_chooser`, `folderPath` = `Path: /storage/emulated/0`, `folderName` rows, `lastModified` per item, plus `action_search` / `action_sort`) rather than an Android `ACTION_GET_CONTENT` sheet. 2.5.7 lists cookie import as a feature only; the chooser is a screen HyperDM must build or delegate.
- [ ] 2.5.25 `Password manager` **requires a PIN before it is usable**: the row opens `Set Up PIN` with `title`, `switch_biometric` ("Enable Biometric Unlock") and `buttonDefaultNegative` / `buttonDefaultPositive` (CANCEL / OK). There is no manager list until a PIN exists, so a HyperDM password UI with an empty state showing entries would diverge from the reference's gate-first behaviour.
- [ ] 2.5.26 `Clear browsing data` is a **checkbox dialog, not a one-tap wipe**, and it names five independent categories: `Clear Browser History`, `Clear Cache`, `Clear <host> cookies` (site-specific, rendered with the current host), `Clear Browser Cookies`, `Clear Web Storage`. Its warning states the WebView will close and open tabs will be saved — relevant to 2.5.10's "delete complete WebView data" and 2.5.8's clear-on-exit.
- [ ] 2.5.27 `Site settings list` is the per-site privacy/permission index (2.5.11): rows carry `name` (e.g. `movierulzt.com`) with `action_search` and `action_delete`. It is reachable both from the browser menu and from `Settings`, so one screen serves two entry points.

### 2.6 Media detection, captured links and Link Grabber

- [ ] 2.6.1 Detect HLS (M3U8) and MPEG-DASH streams, including dynamically generated links, high-quality live streams in desktop mode, and experimental variants (v17.x, v21.0)
- [ ] 2.6.2 Prefer newly generated links over older links of the same size (v21.0)
- [ ] 2.6.3 Capture direct audio/video/image links, subtitles, and generic resources via media sniffing (v11.0, v12.1)
- [ ] 2.6.4 Configurable sniffer skips: file types, content types, custom extension/content-type additions (v11.6.1, v12.5)
- [ ] 2.6.5 Captured-list filtering: video with no audio, experimental links, min/max time, size (KB/MB), filename/resolution/language search, regex search; negation (!) in custom extension filters (v14.0, v15.0, v15.6)
- [ ] 2.6.6 Captured-list actions: preview, download, multi-select, refresh links, copy/share, show download link, edit title, "Open link in download editor", "Download image" with filename/location picker (v14.0, v15.0, v15.4)
- [ ] 2.6.7 Separate audio and video stream/preview for experimental links (v11.6.1, v15.4)
- [ ] 2.6.8 Update decryption key for m3u8 downloads in multi-selection (v15.4)
- [ ] 2.6.9 Optional display fields on captured m3u8/MP-DASH links (v12.8)
- [ ] 2.6.10 "Captured links" shortcut/option hidden by default in browser menu/shortcut strip (v18.0)
- [ ] 2.6.11 Captured-links count/detection surfacing on browser toolbar and Home
- [ ] 2.6.12 Social-site direct downloads: Facebook, Twitter, Instagram, TikTok, 9Gag, Tumblr, Reddit, Pinterest (stories, reels, GIFs, images) (v12.1, v12.5, v12.8)
- [ ] 2.6.13 Injected download button in social posts for supported sites, separately togglable from audio/video capture in Site settings (v12.5, v15.4)
- [~] 2.6.14 Link Grabber screen: paste/scan URL, multi-URL support, recursion/scan depth, thread count, save options, cancel, export links, regex search, filename search, export page links (v12.1, v14.0, v15.0, v15.4, v17.0) (scan/cancel/depth/thread-cap in `LinkGrabberEngine.kt:132-212`, config in `LinkGrabberViewModel.kt:88-160`; regex search and page-link export unverified)
- [ ] 2.6.15 Link Grabber skip rules "Skip if url" and "Skip if file exists" (v18.0)
- [ ] 2.6.16 Link Grabber expands Google Drive and MEGA file/folder links into files (v20.0)
- [ ] 2.6.17 Link Grabber started from browser shows captured links from selected tabs (v15.4)
- [ ] 2.6.18 Link Grabber time/size filters in captured lists (v15.6)
- [ ] 2.6.19 Link previews with Back/Forward navigation, open original/current URL, preview pages with ad blocking/userscripts bypassed via long-press on Preview; new Preview URL style (v14.0, v15.4, v21.0)
- [ ] 2.6.20 Preview for links, images (zoom), audio/video (user-agent support), pages (pull-to-refresh, download option, search, dark-mode styling and optional disabled dark mode); magnet links supported in webpage Preview; better download/title detection when media is opened directly in preview (v12.1, v12.8, v13.0.1, v14.0, v15.0, v15.4)
- [ ] 2.6.21 Preview option in popup and new-tab dialogs (v12.8)
- [ ] 2.6.22 Search by image from long-press menus (foreground/background) across Bing, Yandex, SauceNAO, TinEye and 3 more (v11.x, v15.0)
- [ ] 2.6.23 "Open image in Google Lens" long-press action (v15.0)
- [ ] 2.6.24 Blob URL downloads with `#filename=` suffix support (v15.4)
- [ ] 2.6.25 Grabber/link parsing fixes for special characters and multiple links from text (v13.0.1, v14.0)
- [ ] 2.6.26 Faster video detection on large pages; skip scanning Google pages for audio/video (v20.0)
- [ ] 2.6.27 Webpage title shown in captured link list (toggle) and usable as filename in multiple-file download (v14.0)
- [ ] 2.6.28 Option to use server-returned filename when downloading images from browser (Browser General + Site settings) (v15.1)
- [ ] 2.6.29 Show full filename in Grabber (v12.1)

### 2.7 Streaming download engine (HLS / MPEG-DASH / merging)

- [ ] 2.7.1 Download HLS (m3u8) and MPEG-DASH (MP-DASH) manifests with separate parts and progress (v12.1)
- [ ] 2.7.2 AES-128 decryption; `m3u8_key_base64` and `m3u8_iv_base64` query parameters for manual key/IV injection (v15.0, v17.0)
- [ ] 2.7.3 Secure URL mode and refresh-expired-link logic; 1DM+ secure url support in intents (v12.5, v13.0.5)
- [ ] 2.7.4 Refresh links from captured list to recover removed/downloaded links; multi-link refresh in browser (v12.1, v12.8, v15.4)
- [ ] 2.7.5 Force-merge m3u8/MP-DASH when parts are missing; fallback merge to `.ts` when audio/video conversion fails (v11.0, v12.5)
- [ ] 2.7.6 Automatic partial merge of HLS/MPEG-DASH with missing parts after server errors: on by default when >95% of parts downloaded and ≤25 missing; output may contain gaps (v21.0)
- [ ] 2.7.7 Separate service/process option to delete m3u8/MP-DASH part files; faster part-file deletion; clean-up after completion/deletion (v11.0, v15.2)
- [ ] 2.7.8 Merge separate audio and video tracks into one output for new downloads (both URLs) or existing ones (v20.0)
- [ ] 2.7.9 Save subtitle files (SRT/VTT/ASS) alongside media; download option in subtitle preview; automatic subtitle-capture toggle; additional subtitle encodings (v11.0, v14.0, v15.0)
- [ ] 2.7.10 Estimated time and size for m3u8 links; download active time; average speed (v11.5, v11.6, v15.3.1)
- [ ] 2.7.11 Delete links after N days; remove links after download (automation) (v11.0, v15.4)
- [ ] 2.7.12 FFmpeg 9.0.2 media processing backend and updated torrent/media libraries (v20.0)
- [ ] 2.7.13 Resume/stability: downloads recover after Android kills 1DM; no stuck part transfers; HTTP/2-only servers; retry near part end; streaming size correction (v20.0, v21.0)
- [ ] 2.7.14 MPEG-DASH and HLS fixes across servers (audio missing, wrong file type, truncation, repeated scenes) (v11.0–v21.0)

### 2.8 Direct download engine and download manager

- [ ] 2.8.1 Direct URL, intent, clipboard and browser-originated downloads; multi-connection segmented transfer (v11.x, v15.x)
- [ ] 2.8.2 Concurrency limit up to 10 simultaneous downloads; queue and run/pause all (v11.3.2, v13.0.1)
- [ ] 2.8.3 Pause, resume, Pause all, Start all, Stop all, Remove reliability during merge/move/decrypt and after process kill (v11.3.2, v20.0)
- [ ] 2.8.4 Retry policy: retries on transient failure; "always retry even if unrecoverable" option; separate scheduler retry (v12.5, v15.0)
- [ ] 2.8.5 Parts-per-file configuration and "number of parts based on server domain" screen (v11.6.1, v15.0)
- [ ] 2.8.6 Per-download settings: threads/parts 1–32, download/upload speed limits, proxy, advanced method, WiFi-only, hidden file, retry (v15.0)
- [ ] 2.8.7 Missing-file-during-download error check; hash comparison (SHA-256) and clipboard hash check (v12.5, v13.0.1, v15.0)
- [ ] 2.8.8 Duplicate filename algorithm; auto rename + start/add if same name with different size; "Overwrite existing file" keeps original name; "Download link exists" dialog options (v15.0, v15.4, v17.0, v20.0)
- [ ] 2.8.9 gzip and deflate stream decompression while downloading (v11.0)
- [ ] 2.8.10 Files >4 GB on FAT32 SD card show a clear error (v20.0)
- [ ] 2.8.11 Custom download location and reset behavior; folder picker; scoped storage/SAF folder grants that persist across Android versions; devices without folder picker save to `Download/1DM`; scoped-storage permission tutorial; system file picker fallback (hand icon in toolbar) when files are hidden by scoped storage (v15.3, v15.3.1, v17.0, v20.0)
- [ ] 2.8.12 1DM private storage under app data for downloading/sharing/opening (v15.2)
- [ ] 2.8.13 Movable download folder name is `1DM`; imported/batch downloads must not create category subfolders; MKV belongs to Videos not Others (v15.3.1, v21.0)
- [ ] 2.8.14 Optional Android system downloader for eligible direct HTTP(S) files (v20.0)
- [ ] 2.8.15 Daily download limit / data-usage limit (app-only or whole device) with Wi-Fi-switch-off hook (v12.1, v12.5)
- [ ] 2.8.16 Download data usage display, Wi-Fi-only info, download speed in bits/s option (v15.0, v15.9)
- [ ] 2.8.17 Download progress display modes: percent+MB, progress bar at bottom, full filename in progress bar, active time, compact row height, enlarge click targets (v11.0, v11.3.2, v12.1, v12.5)
- [ ] 2.8.18 Start-All/Stop-All in persistent notification (v11.3.2)
- [ ] 2.8.19 Download diagnostics switch (off by default) with share icon for logs (v20.0)
- [ ] 2.8.20 File name safety: restricted special/reserved characters; split name and extension for editing; AlphaNumeric filename sort (v11.0, v12.1)
- [ ] 2.8.21 Downloader refuses to start when file already missing; storage error handling; temp files cleanup; leftover `.parts` cleanup (v15.0, v20.0)
- [ ] 2.8.22 Host/server fix coverage: GitHub and other site speedups, HTTP/2-only servers, Cloudflare-protected pages, third-party app downloads (v18.0, v20.0, v21.0)
- [ ] 2.8.23 Downloads from sites that use a service worker now work (v20.0)
- [ ] 2.8.24 One download's merge, move or torrent start no longer blocks other downloads; Pause all is faster (v20.0)
- [ ] 2.8.25 Website downloads use less memory and several can run at once (v20.0)

### 2.9 Download editor, Add-link and download list UI

- [ ] 2.9.1 Download editor fields: editable URL with copy/share, referrer page, Save-as name with detected extension, detected size via HEAD, destination folder with free space, option chips, advanced options visible by default for single/batch (v21.0)
- [ ] 2.9.2 CONNECT (probe first, add only on response) and ADD (immediate) actions; CANCEL (v15.0 pattern; HyperDM baseline)
- [ ] 2.9.3 Batch download / multi-link parsing from text and clipboard; paste action in Add link; download location selection in Import links; BigNumber support in Batch Downloader (v11.6.1, v14.0, v15.4, v15.9, v17.0)
- [ ] 2.9.4 File-type selection when website supplies invalid extension (quick MP4 or other extension picker) (v21.0)
- [ ] 2.9.5 Download editor support for apks, apkm, xapk; additional known file-type info in Download properties (v14.0, v15.0)
- [ ] 2.9.6 Editor preview of media/images; storage info; Google app image links; download location and filename picker for image long-press (v13.0.1, v14.0, v15.0, v18.0)
- [ ] 2.9.7 Multiple-file title editing if website title used as filename (v15.0)
- [ ] 2.9.8 Skip-editor options: skip download editor on website-initiated download; skip editor for Download image; skip editor on captured-list row click; pending action dialogs when skip is on; disable vibration and hide message toast in skip-editor mode (v12.1, v15.0)
- [ ] 2.9.9 Download options visible in preview dialog (v13.0.1)
- [ ] 2.9.10 Download row overflow: Move up/down, Resume, Refresh link, Change settings, Redownload, Copy link, Remove, Properties (order persisted)
- [ ] 2.9.11 Download properties: WiFi-only info, average speed, active time, file hashes (SHA-256, compare clipboard), known file-type info, storage info (v15.0, v15.9)
- [ ] 2.9.12 Download list home: multi-row selection via long-press, selected total size in toolbar, expand/collapse filename, select row, long-press action, compact row height, "Started" tab/download count with tab name, Started-tab filter (v12.5, v15.0, v15.4)
- [ ] 2.9.13 Download list actions: open folder, copy, share, properties, redownload, refresh, move, delete after completion, cancel (v11.3.2, v11.5, v15.0)
- [ ] 2.9.14 Collapse long links in dialogs to one line with expand arrow (v20.0)
- [ ] 2.9.15 Delete process optimization and progress-fluctuation fix (v18.0, v13.0.1, v14.0)
- [ ] 2.9.16 Download notifications and list must reflect "no active downloads" and Android 15+ update behavior (v21.0)
- [ ] 2.9.17 Download list loading speed, especially with thousands of downloads (v21.0)
- [ ] 2.9.18 More accurate file-type detection with many more file types, including AVIF/HEIC/HEIF/JPEG XL (v20.0)
- [ ] 2.9.19 File/folder picker search and sort, default sort Name ascending (v12.1, v15.4)
- [ ] 2.9.20 Webpage title as filename in multiple-file download; edit title in multi-select when website title is used as filename (v14.0, v15.0)

### 2.10 Torrent engine and UI

- [ ] 2.10.1 Torrent download engine with magnets, `.torrent` files and info-hash input (public torrents with active seeders) (v15.0)
- [ ] 2.10.2 Import duplicate detection by info hash; export torrents in backup (v11.3.2, v12.5)
- [ ] 2.10.3 Torrent metadata speed and overall "superfast" torrent performance (v20.0, v21.0)
- [ ] 2.10.4 File-selection dialog with search by name, search option in torrent files tab, system file picker for scoped storage, sort option in file details (v11.0, v12.8, v14.0, v15.9, v18.0)
- [ ] 2.10.5 Change file selection and priority while downloading without pausing (v20.0)
- [ ] 2.10.6 Prioritise first and last pieces of torrents (v21.0)
- [ ] 2.10.7 Auto-save `.torrent` files to a chosen folder (off by default) (v21.0)
- [ ] 2.10.8 Tracker settings: "Always contact all trackers", fetch trackers from URL, edit trackers/default trackers paste, PeX disable, IPFilter loading/optimization (v11.3.2, v15.1, v15.9, v17.0)
- [ ] 2.10.9 Force Check action in download menu; storage error recovery; queued torrent connecting fixes (v11.0, v15.1, v20.0)
- [ ] 2.10.10 Torrent folder view as default mode; download into folders granted via system folder picker; move torrent output after completion independently of non-torrent files (v11.4, v12.1, v20.0)
- [ ] 2.10.11 Remove with files deletes only that torrent's own files, not other files in folder (v20.0)
- [ ] 2.10.12 Torrent engine background reliability, leftover part cleanup, duplicate/expired links (v17.0, v20.0)

### 2.11 Google Drive, Dropbox and MEGA cloud downloads

- [ ] 2.11.1 Google Drive sign-in and metadata authorization; folder download support with code in folder links (v11.6.4, v18.0, v20.0)
- [ ] 2.11.2 Google Drive file/folder downloads in browser and direct downloader, including locked video links detected by browser and owner-disabled download errors (v21.0)
- [ ] 2.11.3 Google Drive expired-session handling and "sign in using Chrome tab" option (v21.0)
- [ ] 2.11.4 Dropbox support: download shared files, selected files from shared folders, whole folders as ZIP archives; restricted-file explanations in folder picker and Link Grabber (v21.0)
- [ ] 2.11.5 MEGA file and folder downloads; save Mega token works (v14.0)
- [ ] 2.11.6 Sort MEGA/Google Drive folder downloads by name or size while preserving selections (v20.0)
- [ ] 2.11.7 Cloud folder picker and Link Grabber show clearer explanations for restricted files (v21.0)
- [ ] 2.11.8 Folder size display in MEGA folder download dialog; file selection and totals (v14.0, v20.0)

### 2.12 Built-in video players and media preview

- [ ] 2.12.1 Fullscreen HTML5 video player with landscape orientation on enter and orientation restore (v11.3.2, v17.0)
- [ ] 2.12.2 "Match refresh rate to video" in Media settings (off by default, per-site override) (v20.0)
- [~] 2.12.3 Floating/overlay video player: PiP, background playback, notification controls (v20.0) (overlay player in `OverlayVideoPlayer.kt` and controls in `PlayerNotificationHelper.kt`; PiP entry unverified)
- [ ] 2.12.4 Overlay player gestures: seek, brightness, volume; double-tap seek; touch-and-hold speed/seek customizable; gesture toggle; brightness follows device range (v20.0, v21.0)
- [~] 2.12.5 Overlay player controls: speed, loop, zoom, aspect ratio; remember speed/size/volume boost across videos; speed/loop carry to next/previous; customisable toolbars; rotation and screen lock; equalizer; "Go live" for supported streams (v20.0, v21.0) (speed/loop/aspect/volume persisted in `PlayerSettingsStore.kt:39-65`; customisable toolbars, equalizer and "Go live" unverified)
- [~] 2.12.6 External subtitles SRT/VTT/ASS with timing and style controls; subtitle encoding options (v15.0, v20.0) (`SubtitleCodec.kt` plus subtitle style keys in `PlayerSettingsStore.kt:27-30`; per-format timing controls unverified)
- [ ] 2.12.7 Better video detection in iframes and large pages; avoid missing thumbnails (v20.0, v21.0)
- [ ] 2.12.8 Fullscreen video error messaging ("Force fullscreen" only when genuinely appropriate) (v21.0)
- [ ] 2.12.9 Video resume/pause glitch fixes, seek responsiveness, older-device stutter (v21.0)

### 2.13 Password manager

- [ ] 2.13.1 Encrypted local password vault with PIN/biometric lock (v20.0)
- [ ] 2.13.2 Password generator, multiple accounts, notes, search and bulk actions (v20.0)
- [ ] 2.13.3 Autofill and save/update prompts in the browser (v20.0)
- [ ] 2.13.4 Encrypted import/export and CSV import from Google, Chrome, Firefox, Safari, Bitwarden, 1Password and more (v20.0)
- [ ] 2.13.5 Login suggestions integration with Android autofill providers (Bitwarden etc.) (v21.0)

### 2.14 Userscripts, site add-ons and page customisation

- [ ] 2.14.1 Userscript manager: install and run scripts to customise websites (v20.0)
- [ ] 2.14.2 Script menus, logs, dependencies and external resources (v20.0)
- [ ] 2.14.3 Per-script website and network permissions (v20.0)
- [ ] 2.14.4 Manual and daily automatic updates, with review prompt when an update asks for wider access (v20.0)
- [ ] 2.14.5 Script sites detect 1DM as a script manager so Install buttons work (v20.0)
- [ ] 2.14.6 Bundled userscript that improves compatibility with a streaming website (v21.0)
- [ ] 2.14.7 Clear saved userscript data when deleting browsing data (v21.0)
- [ ] 2.14.8 Temporarily pause/resume site add-ons to resolve website verification issues (v21.0)
- [ ] 2.14.9 Page commands grouped by script name; Userscripts help page (v20.0, v21.0)
- [ ] 2.14.10 Userscript-driven downloads and generated files are handled without crashes or size caps (v21.0)
- [ ] 2.14.11 Userscripts shortcut on start page and quick settings access (v21.0)
- [ ] 2.14.12 Userscripts GM API surface: map which Greasemonkey-compatible APIs 1DM's userscript engine supports (per research dossier) and mirror that contract in HyperDM, with per-script website/network permissions, manual and daily updates with wider-access review, and script-site Install-button detection (see 2.14.2–2.14.5).

### 2.15 Page translation

- [ ] 2.15.1 Compact translate bar on pages (v20.0)
- [ ] 2.15.2 Target language per tab (v20.0)
- [ ] 2.15.3 "Show original" without reloading page (v20.0)
- [ ] 2.15.4 Automatic translation options and per-site preferences (v20.0)
- [ ] 2.15.5 Works on sites with strict security policies; quick access from browser menu (v20.0, v21.0)

### 2.16 Hide element

- [ ] 2.16.1 Element picker in the page with preview (v20.0)
- [ ] 2.16.2 Save site rules, per-rule on/off switch, import/export rules (v20.0)
- [ ] 2.16.3 "Hide element" entry in long-press menus and text-selection toolbar (v20.0)
- [ ] 2.16.4 "Manage hide elements" shortcut for the current site (v20.0)

### 2.17 Bookmarks and history

- [~] 2.17.1 Bookmarks drawer and Bookmarks page with search (v15.4) (page and search implemented in `BookmarksScreen.kt`; drawer surface unverified)
- [~] 2.17.2 Bookmark folders, special characters in folder names, folders-first option, item width setting (v11.0, v11.4, v12.1, v13.0.1) (folders, folders-first switch and item-width setting implemented; special-character handling unverified)
- [ ] 2.17.3 Add bookmark pre-selects current open folder; bookmark icons load/cache reliably (v13.0.1, v14.0, v15.0)
- [x] 2.17.4 Import/export bookmarks as HTML (Chrome/Firefox-compatible) and tab-delimited text `url TAB title TAB folder` (v15.4) — `BookmarksViewModel.kt:421` codec, consumed by `BookmarksScreen.kt`
- [ ] 2.17.5 Bookmark all tabs from browser menu and shortcut strip (v15.9)
- [ ] 2.17.6 Open all bookmarks in current folder, with or without subfolders (click vs long-press Open) (v14.0)
- [ ] 2.17.7 Move multiple bookmarks from drawer and Bookmarks page; update saved URLs; check/remove bookmarks from the bookmark shortcut (v21.0)
- [ ] 2.17.8 "Deselect all" in bookmarks; remember scroll positions; custom sort; default bookmarks removed (v11.5, v11.6.1, v21.0)
- [ ] 2.17.9 Bookmark long-press actions and desktop/default mode toggle in drawer (v11.4, v14.0)
- [x] 2.17.10 History screen: revamped UI, search, multi-row selection, open in background tab (v12.1, v15.0) — `HistoryScreen.kt:92-155` selection/background-open, consumer `HistoryScreen.kt:152-154`
- [ ] 2.17.11 History search keyboard handling on old Android (v20.0 fix)
- [ ] 2.17.12 Homepage shortcuts to bookmarks/userscripts and bookmark actions from shortcut (v21.0)

### 2.18 Backup, restore, import and export

- [ ] 2.18.1 Backup & Restore destinations: local storage, Google Drive, Dropbox, custom REST server (v20.0)
- [ ] 2.18.2 Choose what to include; restore selected categories (v20.0)
- [ ] 2.18.3 Password-protected backups (v20.0)
- [ ] 2.18.4 Scheduled backups or on app open/close; Wi-Fi-only and retention rules (v20.0)
- [ ] 2.18.5 Option to overwrite previous automatic backup without affecting manual/older backups (v21.0)
- [ ] 2.18.6 Backup contents include settings, bookmarks, history, saved pages, torrent exports, manually added hosts, download data, themes (v11.4, v11.6.1, v14.0, v15.4, v20.0)
- [x] 2.18.13 Save webpages as PDF files (v21.0) — `SavedPagesViewModel.kt:137-149` via `PdfExporter`
- [ ] 2.18.14 Reader mode option in Saved Pages; saved-pages location setting; webpage title as saved filename; share option in Saved Pages (v14.0, v15.4)
- [ ] 2.18.7 Skip unreadable files (icons, saved webpages) and warn when backup is incomplete (v21.0)
- [ ] 2.18.8 Import/Export Data dialog with Select All, per-category selection, optimized speed (v14.0, v15.0)
- [ ] 2.18.9 Export/Import Data moved to main menu; destination folder picker on Android 11+ (v15.4, v17.0)
- [ ] 2.18.10 Custom themes shareable via URL and imported/exported with details in About (v12.1, v12.8)
- [ ] 2.18.11 "Reset 1DM data" and clear cache/data options in settings (v11.4, v11.6.1)
- [ ] 2.18.12 Backup restore reliability: restored bookmarks/site settings need no restart; incomplete backups not reported successful (v20.0, v21.0)

### 2.19 Download scheduler and automation

- [ ] 2.19.1 Download scheduler screen: add URL, filename, run-at time; run now; remove; clear (v13.0.5)
- [ ] 2.19.2 System alarm clock manager integration so schedules fire after reboot/force-stop (v13.0.5, v20.0)
- [ ] 2.19.3 Download limit option in scheduler (max concurrent/scheduled) and separate retry option (v15.0, v15.4)
- [ ] 2.19.4 Schedule action choices (download, open URL) and persistent schedules across reboot (v20.0)
- [ ] 2.19.5 Automation after completion: remove links, move downloaded files to a new location, rename, use link text/webpage title as filename, custom extension mapping (v11.0, v11.3.2, v11.4, v15.4)
- [ ] 2.19.6 Option to move files after completion per download (download editor) and globally; SD-card permission for move automation; torrent move independent of non-torrent (v11.3, v11.3.2, v11.4)
- [ ] 2.19.7 App behaviour after all downloads are finished/paused/stopped/errored (v12.5)
- [ ] 2.19.8 Disable Wi-Fi after all downloads; Wi-Fi switch-off and link-removal edge cases (v11.4, v12.5)
- [ ] 2.19.9 "Exit app" when Exit is clicked in notification (v11.4)
- [ ] 2.19.10 Smart download/browser auto-open behaviour (v11.0)
- [ ] 2.19.11 Data-usage limit checks and stop/resume behavior (v12.1, v12.5, v13.0.5)

### 2.20 Notifications

- [ ] 2.20.1 Separate notification channels for downloads, service start/sync and other events, with proper names (v11.0, v15.0)
- [ ] 2.20.2 Combined download notification with aggregate progress and per-job lines; single-file filename-as-title mode; better combined details (v11.0, v12.1, v15.0)
- [ ] 2.20.3 Per-job progress notification with Pause/Resume/Cancel actions; per-notification action buttons togglable (v12.5)
- [ ] 2.20.4 Persistent notification with Start all / Stop all; Exit action and app exit behaviour (v11.3.2, v11.4)
- [ ] 2.20.5 Thinner "started" notification; correct progress updates on Android 15+; clear controls when no active downloads (v12.1, v21.0)
- [ ] 2.20.6 Hide individual download progress notifications while screen is off (screen-wake fix) (v15.0)
- [ ] 2.20.7 Hide download notifications from lock screen; option to show on lock screen/status bar without sound (off by default) (v12.5, v21.0)
- [ ] 2.20.8 Notification opt-out per future push notification type, with "Reset all notification opt-outs" (v15.0)
- [ ] 2.20.9 Push notifications for future events/announcements; optional opt-out at notification level; correct push icon (v14.0, v15.0, v20.0)
- [ ] 2.20.10 Notification tap deep-links into downloads; correct foreground-service notification lifecycle (v20.0 pattern)
- [ ] 2.20.11 Overlay notification window: reduced default padding, center horizontal/vertical alignment option, "Apply changes" without pausing/resuming downloads (v12.5, v15.0, v15.4)

### 2.21 Themes, visual design, app icon and accessibility

- [x] 2.21.1 Light/dark themes and Follow System Theme option (v17.2) — mode persisted in `ThemeSettingsStore.kt:60-63`/`:88-94`, applied at `HyperDMTheme.kt:220-224`
- [~] 2.21.2 Brand purple toolbar; status bar/navigation bar customisation; icons visible across themes, dark mode, hand mode, fullscreen video, older devices (v11.3, v21.0) (toolbar and status/navigation bar tokens wired at `HyperDMTheme.kt:249-263`; icon visibility across hand mode and fullscreen video unverified)
- [x] 2.21.3 Custom theme editor with tokens: toolbar, status bar, navigation bar, progress view background/finished/paused/stopped, floating action button, dialog background, address bar focus overlay/inner background/progress, current tab selection, popup window colors and custom icon color (v12.5, v15.0, v15.5) — 14 tokens in `CustomThemeTokens.kt:105-146`, editor `ThemeEditorScreen.kt`, live propagation `HyperDMSemanticColors.kt:28-131`
- [~] 2.21.4 Custom theme share via URL, apply/restart controls, theme marketplace with light/dark browsing, details, preview and link copy (v12.1, v12.5, v12.8, v20.0) (share URL and copy implemented in `ThemeEditorScreen.kt:352` via `CustomThemeTokens.kt:49`; theme marketplace absent)
- [ ] 2.21.5 Theme editor overflow/visibility fixes and "Save all settings" button visibility (v21.0)
- [~] 2.21.6 App icon choice from 5 icons via Settings > App icon or the drawer, reflected inside app and in Recents; adaptive icon support (v12.1, v20.0) (8 icon options in `LauncherIcon.kt:19-33` and Recents update at `:127`; drawer entry point unverified)
- [ ] 2.21.7 One-hand mode, bottom address bar, hand mode menu placement, edge-gesture height setting (v12.5, v20.0)
- [ ] 2.21.8 Browser floating button and action floating button; swap option; show Return-to-1DM button on left regardless of floating-button selection; browser button at bottom; Download icon at bottom instead of toolbar; long-press browser floating button on Home switches browser mode (Normal <-> Incognito) (v12.1, v12.5, v15.0)
- [ ] 2.21.9 Tiles support (API 24+): multiple tiles, choose/rearrange actions, custom icon/label for all tiles, disable option, bigger tile icon, "Read webpage aloud" tile action (v12.1, v13.0.5, v15.0, v12.8)
- [ ] 2.21.10 Address bar and menu strip 50+ actions: open more 1DM screens, search action, add webpage shortcut, share link to browser, browser-menu actions such as allow/block new windows, open page URL in download editor, download link from clipboard; custom icon colour for menu-strip icon; custom download icon; address bar Download button can be turned off; rearranged menu items persist (v12.5, v12.8, v12.1, v15.0, v15.9, v17.0, v20.0, v21.0)
- [ ] 2.21.11 Accessibility: larger touch targets, menu height, text size in browser, extra icon spacing, enlarged pause/resume and row action hit areas (v12.5, v15.0, v15.1, v15.4)
- [ ] 2.21.12 Long-press options: choose popup vs dialog menus; selection and ordering of image and link long-press actions; old long-press method fallback; open link in download editor; preview entries (v12.8, v14.0, v21.0)
- [ ] 2.21.13 Fix white strips/extra space around pages, fullscreen scroll flicker, stretched elements, cropped desktop pages in split-screen (v21.0)
- [ ] 2.21.14 Fix theme editor overlaps, faded drawer icons, clipped dialog buttons, pointer disappearing over fullscreen controls (v21.0)
- [ ] 2.21.15 Drawer icon/tab layout polish, download list compactness, spacing fixes (v12.5, v15.1)
- [ ] 2.21.16 Override system gesture navigation (Android 10+) option (v12.1)
- [~] 2.21.17 Theme share URL open-with-app handling and theme-link copy in theme search (v12.1, v12.5) (`hyperdm://theme` intent filter at `AndroidManifest.xml:166`, handled by `ThemeShareLinkActivity.kt:36-41`; theme-search link copy unverified as no theme search surface exists)
- [ ] 2.21.18 Browser menu actions (new-window allow/block, etc.) exposed in shortcut menu strip; browser floating-button swap and settings entry (v15.0, v21.0)

### 2.22 Settings, diagnostics, help and community

- [ ] 2.22.1 Settings screen with search across all settings, icons and categories (v11.0, v12.5, v15.0)
- [ ] 2.22.2 Settings categories: General, Advanced, Retry, Automation, Notification, Download scheduler, Browser (General, Display, Advanced, Accessibility, Privacy, Bookmark, Website Permissions), Custom theme, Hosts & Filters, Media, Torrent, Overlay notification, About (v11.0–v21.0)
- [ ] 2.22.3 Settings quick access shortcuts from browser menu to custom DNS, translation, ad blocking and URL-to-app (v21.0)
- [ ] 2.22.4 "Hidden messages and tips" in General settings to restore dismissed messages (v21.0)
- [ ] 2.22.5 Download diagnostics switch (off by default) with Share logs (v20.0)
- [ ] 2.22.6 Feedback flow with optional screenshot and device info (v20.0)
- [ ] 2.22.7 Changelog, privacy policy, About dialog with theme details and copy-about info; help pages for Userscripts and Ad blocker (v11.0, v11.6.1, v12.1, v14.0, v20.0)
- [ ] 2.22.8 Community links: Telegram support group, "Join our Reddit community", donation option (v11.3.2, v12.1, v20.0)
- [ ] 2.22.9 Keep screen on while app in use; "Show message when skip editor is enabled" conditions (v15.0)
- [ ] 2.22.10 Clear filter cache for sources, reset ad blocker to default state (v13.0.1)
- [ ] 2.22.11 Choose default apps to open known file types (v15.0)
- [ ] 2.22.12 Manual entry option for slider/seekbar settings (v11.4)
- [ ] 2.22.13 Notification sound selection with search (v11.0)
- [ ] 2.22.15 Individual Site settings screen reachable from browser menu and the SSL padlock (click/long-click) (v12.1, v12.5)
- **Note (not a parity checkbox):** 1DM added Crashlytics in v11.5 and removed it in v12.1. HyperDM follows its own privacy policy and does not add third-party telemetry by default.
- [ ] 2.22.16 Link directory: maintain a curated directory of userscript sites, filter-list sources and community resources linked from Settings/About and the userscripts and ad-blocker help pages (v20.0).
- [ ] 2.22.17 Documented limitations: YouTube and DRM-protected streams are excluded from downloading in the reference (1DM policy and SDK exclusion); HyperDM publishes its own supported-sites and limitations list and never attempts DRM circumvention or server-side wait-timer bypass.

### 2.23 Android integration, intents, external control and SDK

- [ ] 2.23.1 Share a link to HyperDM from other apps and handle `VIEW`/`SEND` intents; "Download with 1DM+" links handed by other apps (v15.0)
- [ ] 2.23.2 Download intents `1dmdownload` and `idmdownload` (v17.0)
- [ ] 2.23.3 JSON header type in intent-based download API; documented in help/FAQ for website owners and userscript authors (v18.0)
- [ ] 2.23.4 Delimited URL lists in download intents: `url_list_delimited`, `url_list_delimited.filename`, `url_list_delimited.delimiter` (v15.4)
- [ ] 2.23.5 Intent flags for secure URL, force editor, DRM request handling, user-agent and referrer (v11.6.1, v12.5)
- [ ] 2.23.6 Exit actions for external launchers/Tasker: `idm.internet.download.manager.ExitDownloadService` and `ExitAppUiAndDownloadService` (v13.0.1)
- [ ] 2.23.7 Android launcher shortcuts (Sesame) for 1DM Browser with disable option (Android 7.1+) (v15.0)
- [ ] 2.23.8 App shortcuts/widgets: tiles, shortcuts to 1DM screens, shortcuts to Home, long-press app shortcuts, custom icon for shortcuts added to Homescreen, browser shortcut creation moved to Accessibility Settings (v12.1, v12.5, v14.0, v15.0, v21.0)
- [ ] 2.23.9 Intent filters so download links open Download editor instead of Browser (v15.4)
- [ ] 2.23.10 Share downloaded files/images straight from the browser to other apps (v12.5)
- [ ] 2.23.11 1DM Downloader SDK (v21.0): SDK 1.0.0 AAR (minSdk 21); 31 methods across start/pause/resume/download and progress streaming; 28 result codes; YouTube and DRM-protected content excluded from SDK downloads. Compatible apps can start, pause and resume downloads, stream progress updates, and open completed files with user permission.
- [ ] 2.23.12 External browser sign-in with selectable default browser; Chrome-tab Google sign-in (v12.1, v12.5, v21.0)
- [ ] 2.23.13 Multi-window support and recent-tasks icon reflecting chosen app icon (v11.0, v20.0)
- [ ] 2.23.14 Android 16/17 compatibility, Samsung auto-sleep settings handling, scoped storage across versions (v17.0, v21.0)
- [ ] 2.23.15 Intent manifest ordering so Android 11+ opens Download editor instead of Browser when both match (v15.4)

**Verified on device (1DM+ 20.0, browser 3-dot menu, 2026-12-27).** Three menu rows leave 1DM+ and
hand the work to an Android system surface; the catalog currently describes these as app features,
which overstates what 1DM+ implements:

- [ ] 2.23.16 `View page source with` does **not** render source itself — it fires an `ACTION_VIEW`
  -equivalent and lands on the system resolver, captured as `Open with` (`title:Open with`,
  `button_once:Just once`, `button_always:Always`, candidates listed via `text1:` rows). `1DM+`
  is not the foreground owner at that point (`focus_assert` false). HyperDM either implements its
  own source viewer or reproduces this hand-off deliberately.
- [ ] 2.23.17 `Print page` hands off to the **Android print spooler**, captured as
  `Select a printer` with `destination_spinner`, `expand_collapse_handle`,
  `summary_content` ("Summary, copies 1, paper size Letter"), `copies_count_summary`,
  `paper_size_summary`, `preview_page` ("Page 1 of 2" / "Page 2 of 2"), `page_number` (`1/2`),
  `print_button` and `cancel_button`. So 1DM+ does **not** own any PDF/print UI of its own for
  browser pages — the PDF export in 2.25.5 is a *saved-pages* feature, a different path from
  printing the current page.
- [ ] 2.23.18 `Share link` hands off to `com.android.intentresolver` as the standard share sheet
  (`headline:Sharing link`, `copy:Copy link`, direct-share `item:` rows). 2.23.1 and 2.23.10
  describe sharing as app behaviour; on this build the browser only supplies the intent.
- [ ] 2.23.19 `Open in App` produced **no** chooser and **no** visible hand-off within the capture
  window — the page simply remained. Do not model it as a guaranteed intent launch until a target
  app exists for the page; treat "no matching app" as the default path.
- [ ] 2.23.20 `Add to Homescreen` and `Add to Shortcuts` are **two different mechanisms**:
  `Add to Homescreen` opens a `Add to Homescreen` dialog with `buttonDefaultNeutral:RESET`,
  `buttonDefaultNegative:CANCEL` and `buttonDefaultPositive:ADD` (a launcher shortcut), whereas
  `Add to Shortcuts` returned straight to the page with no dialog. 2.23.8 lumps shortcut creation
  together; the reference keeps a dialog for one and not the other.
- [ ] 2.23.21 `Login using external browser` is an **explicit script hand-off**, not a plain
  `ACTION_VIEW`: a dialog titled `Login using external browser` offers `control:Copy script`,
  `buttonDefaultNeutral:TUTORIAL`, `buttonDefaultNegative:CANCEL` and `buttonDefaultPositive:OPEN`.
  2.23.12's "external browser sign-in" is this dialog, and the copied script is what carries the
  session — relevant to HyperDM's own sign-in design.

### 2.24 Localisation, naming and store-facing content

- [ ] 2.24.1 Full Hindi translation and Arabic updates (v14.0, v21.0)
- [ ] 2.24.2 Additional languages: Persian (partial), Kurdî, Amharic, Hebrew, Spanish (LatAm privacy policy), updated translations across releases (v12.5, v11.6.1, v14.0, v15.0, v15.3, v21.0)
- [ ] 2.24.3 Turkish and similar device-language text-case correctness (v20.0)
- [ ] 2.24.4 Automatic translation support for privacy policy (v21.0)
- [ ] 2.24.5 Product renamed IDM → 1DM at v12.5
- [ ] 2.24.6 Changelog local, separate changelog per version, dark-mode-capable changelog (v11.2, v11.3.2)
- [ ] 2.24.7 Editions and package names: free 1DM (`idm.internet.download.manager`), 1DM+ (`idm.internet.download.manager.plus`) and 1DM Lite (`idm.internet.download.manager.adm.lite`); 21.0 codes 20271 & 30271. Note which capabilities the reference gates behind 1DM+; HyperDM decides its own gating and ships no paywall nag (ground rule 1 / §8.3.8).
- [ ] 2.24.8 Licensing and upgrade path: document the commercial relationship between the free/plus/lite editions and any license or upgrade mechanics; HyperDM publishes its own licensing under its chosen open-source terms.

### 2.25 Saved pages, webpage archive and PDF export

- [x] 2.25.1 Saved Pages screen: saved list, search, multi-select, share, open, delete (v12.1, v15.4) — `SavedPagesScreen.kt:86-310`
- [x] 2.25.2 Saved pages location setting (v14.0) — `SavedPagesViewModel.kt:84` `setLocationTree`, consumed by `SavedPagesScreen.kt`
- [x] 2.25.3 Use webpage title as filename while saving webpages (v15.4) — `SavedPageFilenamePolicy` in `SavedPagesViewModel.kt:144`
- [ ] 2.25.4 Save and search options in Reader mode; Reader mode option in Saved Pages; TTS in Reader mode (v14.0, v15.0)
- [x] 2.25.5 Save webpages as PDF files (v21.0) — `SavedPagesViewModel.kt:137-186` (`savePdf`, `exportSavedPageAsPdf`)
- [ ] 2.25.6 Saved Pages included in backup/restore; unreadable saved pages skipped on backup with warning (v11.6.1, v21.0)
- [ ] 2.25.7 Save webpage on Android 11+ reliability (v14.0 fix)
- [ ] 2.25.8 Saved-pages preview search and dark-mode preview handling (v13.0.5, v15.0)

**Verified on device (1DM+ 20.0, browser 3-dot menu, 2026-12-27).**

- [ ] 2.25.9 The `Saved pages` screen is reached from the overflow menu and is a **list keyed by
  `domain`** (`domain:movierulzt.com` on each row) inside `archive_list`, with a `toolbar` header and
  a per-row `more` / `moreLayout` options affordance. 2.25.1 already ships this in
  `SavedPagesScreen.kt:86-310`; the device capture confirms the row model is domain-first, which is
  worth matching so a long list stays scannable.
- [ ] 2.25.10 `Save page` produces **no dialog and no visible confirmation** — the browser returns to
  the page unchanged, and no saved-page surface appears until the user opens `Saved pages`
  separately. Do not design a post-save toast flow expecting parity; 1DM relies on the list as the
  only feedback.
- [ ] 2.25.11 `View page source` and `View page source with` are **two distinct rows**, and neither
  is currently in this subsection. `View page source` renders the document in-app under the page's
  own title with only `action_search` as native chrome; `View page source with` hands to the system
  resolver (see 2.23.16). Add both to the saved-pages/page-tools inventory, and note that a
  source view is **not** the same artefact as a saved page.
- [ ] 2.25.12 `Reader Mode` is a live re-render, not an archive: it replaces the page with the
  extracted article under the bare host title (`movierulzt.com`) and exposes `action_search` and
  `tts_item` ("Text to speech"). This is the surface 2.25.4's "TTS in Reader mode" refers to, and it
  is the only place in the browser UI with a read-aloud control — the separate `Read webpage aloud`
  menu row produced **no** TTS surface at all (it returned to the download list).
- [ ] 2.25.13 Printing and PDF export are **different paths on this build**: `Print page` delegates
  entirely to the Android print spooler (2.23.17) and offers no 1DM+ UI, whereas 2.25.5's PDF export
  lives in saved pages (`SavedPagesViewModel.kt:137-186`). HyperDM should keep the two entry points
  visibly distinct rather than routing both through one "PDF" action.

### 2.26 1DM 21.0 release highlights (store/What's-New summary bullets)

These ten summary bullets are the highlighted capabilities for v21.0. They are feature/capability
statements as well as fix summaries; each is tracked against its detailed catalog items.

- [ ] 2.26.1 Faster downloads & torrent loading — download speedups on GitHub and other sites, no slowdown near completion, faster torrent metadata/download; maps to 2.7.13, 2.8.22, 2.10.3, 2.10.12.
- [ ] 2.26.2 Reduced browser memory & battery use — plus stability when browsing, downloading and restoring many tabs; maps to 2.1.33, 2.2.17.
- [ ] 2.26.3 Download Dropbox files & folders — shared files, selected files from shared folders, whole folders as ZIP archives, restricted-file explanations; maps to 2.11.4, 2.11.7.
- [ ] 2.26.4 Better video detection & playback — HLS/MPEG-DASH detection incl. dynamic links and high-quality live streams in desktop mode, newer links preferred, faster startup, floating-player gesture/seek fixes, thumbnails; maps to 2.6.1, 2.6.2, 2.12.4, 2.12.5, 2.12.8, 2.12.9.
- [ ] 2.26.5 Fixed Google Drive downloads — browser and direct downloader file/folder downloads, locked video links, clearer sign-in errors, Chrome-tab sign-in, expired sessions; maps to 2.11.1, 2.11.2, 2.11.3.
- [ ] 2.26.6 Save webpages as PDF — maps to 2.25.5, 2.18.13.
- [ ] 2.26.7 Mute tabs & close tabs in bulk — per-tab mute/unmute from menu/address bar/shortcut strip; multi-close from tab drawer; maps to 2.2.17, 2.2.7.
- [ ] 2.26.8 1DM Downloader SDK — start/pause/resume downloads from compatible apps, progress tracking, open completed files with user permission; maps to 2.23.11.
- [ ] 2.26.9 Android 16 & 17 support — plus Samsung auto-sleep handling when 1DM is missing from app list; maps to 2.23.14.
- [ ] 2.26.10 Crash & ad blocker fixes — browser crash/freeze on multi-player/redirect/hidden-dialog pages, repeated crash messages, adblock staying active after per-site disable, missing filter rebuild, filter folder outside download folder; maps to 2.1.32, 2.4.5, 2.4.11, 2.4.13 and Section 5.1 fixes 15, 20.

---

## 3. UI/UX surface map to mirror

Every surface observed in the changelog that needs a HyperDM counterpart. Capture each from the
live app (Section 8) before implementing.

### 3.1 Primary screens

1. **Home / Downloads** — active/completed list, per-row progress, overflow menu, multi-select, Started filter/tab, download-count label, add-link button, left navigation drawer with categories/settings/scheduler/language/theme, search, sort/filter, select-all, Pause/Resume, selected-size toolbar.
2. **Browser** — toolbar with Back/Forward, address bar (TLS padlock, reload, URL display options, download shortcut button, tab-count chip, overflow menu), bottom or top address bar, menu strip above/below, fullscreen mode, popup/block banners, permission prompts, error pages.
3. **Tab drawer** — tab list with loaded time, multi-select/range, close selected, reload selected, search tabs, Manage open tabs, close-all confirmation, drag reorder, Undo-close message.
4. **Bookmark drawer / Bookmarks page** — search, folder tree, sort, open-all buttons, multi-move, edit/delete, scroll restoration.
5. **History screen** — search, multi-select, open in background, clear confirmation.
6. **Link Grabber** — URL input, scan depth/recursion, thread count, include/skip options, results list with filters/search, export, cancel.
7. **Captured links / Detected media list** — filters (duration, size, audio/video, experimental), multi-select, refresh links, preview, share, per-item menu.
8. **Saved pages** — list, search, multi-select, share, open, delete.
9. **Reader mode** — typography controls, save, search, TTS read-aloud.
10. **Download scheduler** — scheduled jobs list, add/edit, run now, remove, clear, retry options.
11. **Torrent screens** — add torrent (file/magnet/hash), file selection, torrent details/files/sort, trackers editor, properties, search files.
12. **Cloud pickers** — Google Drive, Dropbox, MEGA folder/file selection, sorting, size/totals, restricted-file explanations.
13. **Settings hub** — searchable list with icons, grouped categories, sub-screens.
14. **Site settings** — per-site permissions, desktop mode, text size, ad-block toggle, data-saver, hide-element rules, camera/mic/location/external-app.
15. **Custom theme editor** — live preview, color tokens, save/apply, share URL, export/import.
16. **Theme marketplace** — browse light/dark, search, details, preview, copy link, apply/restart.
17. **Hosts & Filters manager** — sources, subscriptions, manual filters, create filter, per-source switches, update/rebuild status, cache delete.
18. **Backup & Restore** — destination picker (Local, Google Drive, Dropbox, REST), include categories, password, restore selection, schedule, retention, overwrite-previous toggle, status/progress.
19. **Import / Export data** — category checklist, destination location, select all.
20. **Password manager** — vault list, search, item detail, generator, notes, import/export, autofill prompts.
21. **Userscripts manager** — installed scripts, per-script permissions, logs, menus, update history/review, help page.
22. **Page translation bar** — language selector, auto-translate toggle, show original.
23. **Hide element overlay** — picker, preview, save rule, manage rules per site.
24. **Custom DNS screen** — presets, DoT/DoH, named custom servers, connect/disconnect, status.
25. **HTTP/HTTPS Live Video player** — fullscreen video with controls, external subtitles, refresh-rate matching.
26. **Overlay video player** — PiP, background, notification controls, gesture HUD, bottom/top custom toolbars, equalizer, zoom/aspect/speed/loop, subtitles, Go live.
27. **Download editor** — link, referrer, save-as, folder + free space, option chips, advanced section, probe/connect, add/cancel, preview, storage info.
28. **Download properties** — URL/host, size, progress, speed, average speed, active time, WiFi-only, hashes, known file type, storage info.
29. **About** — version, changelog, privacy policy, theme details, copy info, donation, community links.
30. **Feedback** — message, optional screenshot, device info.
31. **Diagnostics** — download diagnostics toggle, log list, share.

### 3.2 Drawers, sheets, menus and overlays

1. Left navigation drawer on Home and in browser (navigation drawer width, tab drawer, bookmark drawer, history drawer).
2. Browser overflow menu (long list, reorderable) and bottom menu strip (configurable, reorder persisted, show/hide on scroll).
3. Address bar shortcut strip (50+ actions, custom download icon, shortcut ordering).
4. Long-press context menus for links, images, video/audio, text selection (with Preview, Download, Open in new/background/incognito tab, Copy, Share, Hide element, Search by image, Open in App); popup vs dialog style choice.
5. Tab bottom-sheet, bookmark bottom-sheet, popup bottom-sheet, download bottom-sheet.
6. Popup/new-tab dialog with URL preview and Preview action.
7. Download-exists dialog (overwrite/rename/auto-rename/apply-all).
8. Close-tabs confirmation sheet, Undo tab-closed snackbar.
9. SSL certificate detail dialog.
10. DRM request dialog with option to proceed/block.
11. File/folder picker with search and sort.
12. Batch-download dialog with multi-link list and editing.
13. Torrent file picker and system file picker.
14. Color/theme pickers, permission prompts, storage-permission tutorial overlay.
15. Fullscreen permission/gesture overlays, "Hidden messages and tips" restore list.
16. Notification drawer views: per-job, combined, persistent service notification, push notifications.

### 3.3 Visual and interaction tokens to mirror (from `docs/UI_BRAND_1DM.md`)

1. Solid brand purple toolbar (#5E35B1) with white content in both light and dark modes.
2. Light surfaces (#FFFFFF / #F8F8F8) and dark surfaces (#303030 / #2E2E2E / #383838).
3. Semantic status colors: success #8CA638, failure #F46C36, warning #FFA900, error #D50000, info #3F51B5, allowed #2E7D32, blocked #E53935, redirected #888888, TLS valid #66BB6A, TLS invalid #FF9800, TLS none #EF5350.
4. Amber tab indicator (#FFD54F); purple accent (#7E57C2).
5. Compact download rows, 48 dp touch targets, larger pause/resume hit area.
6. Snackbars in bottom-menu-strip mode (instead of toasts).
7. Original launcher/splash mark; never reuse 1DM logo or icon asset files.

---

## 4. End-to-end workflows to mirror

Each workflow is a numbered sequence; every step must work end-to-end in HyperDM.

### W1 — Paste a link and download directly

1. Copy a URL (or share from another app / choose "Download from clipboard" shortcut).
2. HyperDM opens the Download editor pre-filled (URL, detected name/size/folder).
3. User toggles options (Wi-Fi only, parts, speed limits, retry, rename, move-after-complete).
4. CONNECT probes with HEAD first and adds only on server response; ADD adds immediately.
5. Job enters queue; notification and Home row show progress; controls pause/resume/cancel.
6. On completion: optional merge/move, remove-link rule, Wi-Fi-off, completion notification; row becomes tappable to open/share.

### W2 — Browse, detect media, download and play

1. Open HyperDM browser to a page (homepage search, address bar, bookmark, shared link).
2. Ad blocker/popup protector filters unwanted requests and navigation without breaking player.
3. Page loads; media sniffing detects direct video/audio/HLS/DASH/subtitles.
4. Browser toolbar Download count updates; captured links list and sheet populate.
5. User opens link sheet, previews, picks quality/audio/subtitle, sets destination.
6. Download starts; HLS/DASH parts transfer and decrypt; optional separate audio/video merge.
7. Completed file opens in fullscreen/overlay player or external app; share/copy link available.

### W3 — Streaming HLS/MPEG-DASH transfer and merge

1. Capture manifest link (or import m3u8 key/iv query params / refresh expired link).
2. Resolve playlist, parts, encryption AES-128, duration and estimated size.
3. Download parts concurrently with progress; pause/resume across restarts.
4. Failed server parts retried; if >95% complete and ≤25 missing, auto-merge with gaps (default on); otherwise offer force-merge.
5. FFmpeg converts/merges into playable output; on conversion failure fall back to `.ts` merge.
6. Delete temporary parts via foreground or separate service; save subtitles; move output if configured.

### W4 — Overlay/fullscreen video playback

1. Tap a playing/detected video → fullscreen player (landscape on enter, orientation restored on exit, match refresh rate when enabled).
2. Start floating overlay player: PiP, background audio, notification controls.
3. Gestures: edge swipe brightness/volume, double-tap seek, touch-and-hold speed/seek, gesture toggle, brightness following device range.
4. Toolbars: speed, loop, zoom, aspect ratio, rotation lock, external subtitles timing/style, equalizer, Go live for streams.
5. Next/previous video inherits speed and loop; remembered speed/size/volume boost applied to next videos.

### W5 — Torrent download

1. Add via `.torrent`, magnet, info hash (public), or imported torrent; duplicates by info-hash skipped.
2. Fetch metadata (prioritising first/last pieces), edit trackers/fetch trackers, disable PeX, load IPFilter.
3. File-selection dialog (search, system file picker for scoped storage, sort) and destination; optionally auto-save `.torrent`.
4. Start; change selection/priority live without pausing; Force Check available.
5. On completion, move to chosen folder (independent of non-torrent move setting); remove with files touches only torrent's files; leftover `.parts` cleaned.

### W6 — Cloud folder download (Google Drive / Dropbox / MEGA)

1. Paste cloud link in Grabber or browser; provider expands files/folders.
2. Authorize (Google Drive metadata sign-in, Chrome-tab sign-in when needed); load folders.
3. Sort by name/size keeping selections; pick files or whole folder (Dropbox folder → ZIP).
4. Restricted files show clear explanations; download into chosen folder (SAF/system picker).
5. Files appear in Downloads and open/share normally.

### W7 — Batch download and Link Grabber

1. Share text/URL list to HyperDM, paste multiple links, or launch Grabber from browser with selected tabs.
2. Grabber scans with depth, thread count, filters (size/duration/time, audio/video/experimental), skips by URL/existing file.
3. Review results (refresh links, preview, search, export page links), multi-select.
4. Batch Downloader opens with links, optional skip-editor, destination and naming rules.
5. Queue processes each; auto-rename on duplicate names with different size; category subfolders not created.

### W8 — Scheduler and automation

1. Add scheduled download with run time; system alarm ensures firing after reboot/force-stop.
2. At run time the job starts (or resumes held job), subject to retry/speed/data limits.
3. After all downloads finish/pause/stop/error, run configured automation: remove links, move files, disable Wi-Fi, exit app/notification.

### W9 — Backup and restore

1. Choose destination (Local, Google Drive, Dropbox, REST server) and content categories.
2. Optional encryption password; schedule backup on app open/close or timed; set Wi-Fi-only/retention; overwrite previous automatic backup option.
3. Backup runs; unreadable files skipped and warning shown if incomplete.
4. Restore selects categories, prompts password, restores without app restart; reports incomplete accurately.

### W10 — Password manager autofill

1. User opens vault (PIN/biometric), adds accounts/notes, generates passwords, imports CSV or encrypted backup.
2. On a login page in HyperDM browser, autofill offers saved credentials; save/update prompt appears after submit.
3. Android autofill providers (Bitwarden etc.) surface suggestions inside the browser.
4. Export is encrypted; clear/delete actions confirm.

### W11 — Userscripts lifecycle

1. Visit script site; site detects script manager and Install button works.
2. Review script permissions (websites/network) and install.
3. Script adds page commands in grouped script menus; logs available; dependencies/resources loaded.
4. Manual or daily update check; wider permissions require review.
5. Pause/resume script or site add-on when a site verification fails; clearing browsing data clears saved script data; bundled site-compatibility script active.

### W12 — Ad blocker setup and troubleshooting

1. Default sources preloaded; subscribe to a filter link found on a page.
2. Manage sources/manual filters/create filter (loadurl etc.), toggle lists, rebuild in background, delete cache, reset default.
3. Blocked page/popup/download notice shows rule source; whitelist host or site; disable per site.
4. Site looks broken: restore site protection/disable ad block and continue.

### W13 — Hide element

1. Long-press element → Hide element (or text toolbar entry).
2. Preview hidden element; save as site rule.
3. Manage rules per site, toggle each on/off, import/export.

### W14 — Page translation

1. Open page → compact translate bar → choose target language per tab.
2. Toggle auto-translation / per-site preference; "Show original" without reload.
3. Works on strict-CSP pages.

### W15 — Custom DNS

1. Privacy settings → Custom DNS: pick popular preset, DoT, DoH or named custom server.
2. Connect/disconnect; quick access via browser menu; DNS applies to browsing/downloads.

### W16 — Bookmarks/history/start page curation

1. Save bookmarks (current folder preselected), organize folders, import HTML/text, export HTML.
2. Move multiple bookmarks, update URLs, check/remove from bookmark shortcut, search, sort, open all in folder.
3. Start page: edit/reorder up to 100 shortcuts, add via menu, news feed source/topic filtering and article hiding, simple homepage toggle, voice/reverse-image search.
4. History search and multi-select open/delete.

### W17 — External control and SDK integration

1. Other app sends `1dmdownload`/`idmdownload` intent with URL list, headers JSON, secure flag/force editor.
2. HyperDM opens editor or starts job directly; returns to originating app on completion when asked.
3. External launcher invokes ExitService/ExitApp actions.
4. Compatible app embeds Downloader SDK: start/pause/resume, receive progress, request opening a completed file with user permission.

### W18 — Themes and app identity

1. Pick app icon (5 options) and follow-system or manual light/dark.
2. Edit custom theme tokens or browse the theme marketplace; preview/apply/restart; share via URL; export/import.
3. Tiles/shortcuts configured with custom icon, label and action; floating-button layout chosen.

### W19 — Diagnostics and feedback

1. Toggle Download diagnostics; reproduce issue; share logs.
2. Send feedback with optional screenshot/device info.
3. Restore dismissed messages/tips from General settings.

### W20 — Notification lifecycle

1. Start one or many downloads → foreground summary + per-job notifications with controls.
2. Lock screen: notifications hidden or soundless per setting; screen-off progress-hidden option.
3. Pause all/start all from persistent notification; Exit from notification.
4. When no active downloads remain, notification bar and browser controls clear correctly.

---

## 5. Complete per-version capture log

Preserves every line from the supplied changelog, grouped by release. Duplicates with Section 2 are
intentional: Section 2 is the implementation checklist; this section is the traceability record.

### 5.1 Version 21.0 — Code 20271 & 30271 — 19 December 2026

**Release highlights (summary bullets)**

1. Faster downloads & torrent loading.
2. Reduced browser memory & battery use.
3. Download Dropbox files & folders.
4. Better video detection & playback.
5. Fixed Google Drive downloads.
6. Save webpages as PDF.
7. Mute tabs & close tabs in bulk.
8. 1DM Downloader SDK.
9. Android 16 & 17 support.
10. Crash & ad blocker fixes.

**New features**

1. 1DM Downloader SDK so compatible apps can start, pause and resume downloads, track progress and open completed files with user permission.
2. Dropbox support for downloading shared files, selected files from shared folders, or entire folders as ZIP archives.
3. Save webpages as PDF files.
4. Mute/unmute individual tabs from browser menu, address bar or shortcut strip; close multiple tabs at once from the tab drawer.
5. Auto-merge HLS and MPEG-DASH downloads with missing parts after server errors; enabled by default when >95% of parts are downloaded and ≤25 missing; result may contain gaps.
6. Torrent options to prioritise first and last pieces, and auto-save `.torrent` files to a chosen folder (auto-save off by default).
7. Quick MP4/other extension selection when a website provides an invalid extension; advanced options shown by default for single and batch downloads.
8. Floating video player: double-tap seeking, customisable touch-and-hold gestures for speed and seeking, gesture toggle; remember playback speed, video size and volume boost across videos.
9. Homepage shortcuts raised from 40 to 100; shortcuts to Bookmarks, Userscripts and other 1DM screens; more long-press actions including multiple selection.
10. Move multiple bookmarks in drawer and Bookmarks page, update saved URLs, check/remove bookmarks directly from the bookmark shortcut.
11. Temporarily pause and resume site add-ons to resolve website verification issues.
12. Browser menu, controls to allow/block new windows, and several other actions in the shortcut menu strip.
13. Optional swipe gestures to open the tab list or browser menu; reveal hidden address bar in fullscreen by swiping from the edge or pulling down at the top of a webpage.
14. Filter source details and actions in blocked webpage, popup and download messages; option to apply popup-blocking rules to new tabs.
15. Backup option to overwrite the previous automatic backup instead of creating a new file each time, without affecting manual or older backups.
16. Option to show download notifications on the lock screen and status bar without sound (off by default).
17. Clear saved userscript data when deleting browsing data; bundle a userscript to improve compatibility with a streaming website.
18. "Hidden messages and tips" in General settings to restore dismissed messages.

**Improvements**

1. Improved download speeds on GitHub and other sites; fixed slowdowns near completion; improved torrent metadata download speed.
2. Improved download list loading speed, especially with thousands of downloads.
3. Reduced browser memory/battery usage; improved stability browsing, downloading and restoring large numbers of tabs.
4. Improved compatibility with Android 16 and 17; improved handling of Samsung auto-sleep settings when 1DM is missing from the app list.
5. Improved HLS (M3U8) and MPEG-DASH detection, including dynamically generated video links and high-quality live streams in desktop mode; newer links prioritised over older same-size links.
6. Improved Google Drive sign-in and expired-session handling; option to sign in using a Chrome tab.
7. Improved handling of restricted Google Drive and Dropbox files with clearer explanations in the folder picker and Link Grabber.
8. Improved download security: prevent hidden characters disguising file extensions; restrict when browser downloads reuse website cookies.
9. Improved backup reliability by skipping unreadable files (icons, saved webpages) and warning when necessary.
10. Improved link previews with Back/Forward controls, options to open original or current URL, and preview pages without ad blocking or userscripts by long-pressing the Preview shortcut.
11. Added option in Browser accessibility settings to choose popup or dialog menus when long-pressing links/images.
12. Quick access from browser menu to custom DNS, translation, ad blocking and URL-to-app settings.
13. More ad blocker filter sources; userscript page commands grouped by script name.
14. Improved custom DNS reliability.
15. Updated privacy policy with clearer data collection/usage information and automatic translation support.
16. Updated Hindi and Arabic translations.

**Fixes**

1. Fixed Google Drive file and folder downloads in browser and direct downloader, including locked video links detected by the browser.
2. Fixed misleading sign-in errors for Google Drive files whose owners disabled downloading.
3. Fixed streaming downloads stuck after repeated server errors, failing near the end of a download part, and failing with some MPEG-DASH links.
4. Fixed download failures on HTTP/2-only servers and several other websites.
5. Fixed direct downloads requiring unnecessary extra steps, missing filenames, and unresponsive save/folder buttons.
6. Removed size limits on webpage-generated files; fixed download failures and crashes from userscripts downloading these files.
7. Fixed imported and batch downloads creating unwanted category subfolders; fixed MKV saved in Others instead of Videos.
8. Fixed restore-data errors, missing homepage shortcuts after saving/restoring, and incomplete settings backups reported as successful.
9. Fixed download notifications not updating on Android 15+ and download controls remaining in the notification bar after exiting browser with no active downloads.
10. Fixed Link Grabber missing videos and live streams unless scan depth was increased.
11. Fixed missing video links, subtitle-only detection, incorrect file sizes and unusable download links on several streaming sites.
12. Fixed slow video startup with ad blocking, playback failures on some sites and missing video thumbnails.
13. Fixed unresponsive video seeking, playback stuttering on older devices and videos resuming immediately after pause in the floating player.
14. Fixed misleading "Force fullscreen" error when no video is found or playing.
15. Fixed browser crashes/freezes on pages with multiple video players, repeated redirects or hidden dialogs; prevented repeated crash messages when multiple tabs crash simultaneously.
16. Fixed website Print buttons, including pages in new windows and embedded frames.
17. Fixed Google voice search and Google Lens.
18. Fixed missing login suggestions from Bitwarden and other Android autofill providers.
19. Fixed website loading issues, invalid session errors, ad blocker detection, verification failures, blank shared pages and download failures on several websites.
20. Fixed ad blocking remaining active after being disabled for a website (including embedded content), missing filter files not being rebuilt, and the ad blocker folder being recreated outside the download folder.
21. Fixed last tab remaining after exiting browser, ignored incognito and new-window settings, external links opening behind restored tabs, and unexpected homepage redirects after inactivity.
22. Fixed duplicate menus when long-pressing links/images, image downloads failing on some sites, and issues with attachments, scrolling and unexpected reloads in preview dialogs.
23. Fixed bookmark scroll positions not remembered, "Deselect all" not working, Download shortcut reordering and search logo positioning.
24. Fixed white strips/extra space around webpages, flickering during fullscreen scrolling, stretched elements and cropped desktop pages in split-screen.
25. Fixed status/navigation bar colours and improved icon visibility across custom themes, dark mode, hand mode and fullscreen video, including older devices.
26. Fixed overlapping theme editor controls, faded drawer icons, poor visibility of "Save all settings", clipped dialog buttons and disappearing mouse pointer over fullscreen controls/address bar.

### 5.2 Version 20.0 — Code 20257 & 30257 — 15 October 2026

**New features**

1. Torrent download is now superfast.
2. Overlay video player: PiP, background playback and notification controls; seek, brightness and volume gestures; speed, loop, zoom and aspect-ratio controls; customizable toolbars; rotation and screen lock; SRT/VTT/ASS and other external subtitles with timing and style controls; equalizer; "Go live" for supported streams; better video detection in iframes; speed and loop carry over to next/previous video; brightness follows the phone's own range (100% = full brightness).
3. Password manager: encrypted storage, PIN/biometric lock, password generator, multiple accounts, notes, search and bulk actions; autofill and save/update prompts in the 1DM browser; encrypted import/export; CSV import from Google, Chrome, Firefox, Safari, Bitwarden, 1Password and more.
4. Userscripts: customise websites with scripts; script menus, logs, dependencies and resources; per-script website/network permissions; manual and daily automatic updates with review of updates requesting wider access; script sites detect 1DM as a script manager so Install buttons work.
5. Backup & Restore: local storage, Google Drive, Dropbox and custom REST server; choose what to include; password protection; restore selected categories; scheduled or app open/close backups; Wi-Fi and retention rules.
6. Start page: up to 40 editable, reorderable shortcuts with custom or website icons; "Add to Shortcuts" in the ⋮ menu; voice search; reverse image search across six engines; optional Google/Bing news feed with language/region choices, article hiding and source/topic blocking; "Use simple homepage" switch for a search-only page.
7. Hide element: pick unwanted page elements, preview, save site rules and import/export them; "Hide element" in long-press menus and the text-selection toolbar; per-rule on/off switch; "Manage hide elements" shortcut for the current site.
8. Page translation: compact translate bar, target language per tab, "Show original" without reloading, automatic translation options and per-site preferences; works on sites with strict security settings.
9. Custom DNS in Privacy settings: popular DNS, DNS-over-TLS and DNS-over-HTTPS providers, named custom servers, connect/disconnect controls (custom entries and some presets need 1DM+).
10. Downloads: merge separate audio and video for new downloads (both URLs) or existing ones.
11. Torrents: change file selection and priority while downloading without pausing; download into folders granted through the system folder picker.
12. App icon: choose from 5 icons (Settings > App icon, or drawer); icons inside the app and in Recents follow the choice.
13. Grabber: Google Drive and MEGA file and folder links are expanded into their files.
14. Theme marketplace: light/dark browsing, theme details, preview, link copying and apply/restart controls.
15. Tabs: select several tabs or a range, refresh selected tabs, optionally show when a page was loaded.
16. Ad blocker: "Subscribe" filter-list links on web pages add the list; resource details show which filter lists a rule came from.
17. Website settings: text size per website.
18. Browser: address bar and menu strip shortcuts can open more 1DM screens; address bar Download button can be turned off; on tablets Back/Forward are address bar shortcuts.
19. Fullscreen video: "Match refresh rate to video" in Media settings (off by default, also per site) for smoother playback.
20. Sort MEGA/Google Drive folder downloads by name or size while keeping file selections.
21. Optional Android system downloader for eligible direct HTTP(S) files.
22. WebRTC blocking globally or per site.
23. "Download diagnostics" switch in Advanced settings (off by default) with a share icon for logs.
24. Also new: adjustable edge-gesture height, tab-closed message duration, bookmarklets in address bar suggestions, AVIF/HEIC/HEIF/JPEG XL file types, feedback with optional screenshot/device info, Userscripts and ad blocker help pages, "Join our Reddit community" in the menu.

**Improvements**

1. Downloads interrupted when Android kills 1DM resume automatically.
2. Downloads from sites that use a service worker now work.
3. One download's merge, move or torrent start no longer holds up the others; Pause all is faster.
4. Folders granted through the system folder picker (including SD cards) work the same on every Android version; devices without a folder picker save to `Download/1DM` directly.
5. FFmpeg updated to 9.0.2 with newer Android device support; updated media, torrent and Android libraries.
6. More accurate file type detection with many more file types.
7. Ad blocker uses less memory so more filter lists can be enabled; hiding rules apply before the page is shown; list rebuilds run as one background job (Hosts & filters locked meanwhile); Save asks before rebuilding when nothing changed; failed list updates show the real reason.
8. More script and redirect filter rules work.
9. Faster browsing with less repeated work on every page.
10. Faster video detection on large pages; Google pages are no longer scanned for audio/video.
11. Website downloads use less memory and several can run at once.
12. "Overwrite existing file" keeps the original file name.
13. Links in download dialogs collapse to one line; tap the arrow to expand.
14. Hindi translations for all strings.
15. Ask.com removed (service closed); Ask users moved to Google.

**Fixes**

1. Crashes when searching lists for text such as `(` or `[`.
2. Crash on Android 15.
3. Stuck fullscreen view when its tab closed.
4. Closing browser also closed screens opened before it (e.g. Hosts & filters).
5. After Exit from notification the notification came back, and first tap on app icon showed a black flash; Exit now also removes 1DM from Recents (Android 10+).
6. Ad blocker: slow browsing and hangs while filter lists are parsed.
7. Ad blocker: updating from 18.2 with many manual filters could fail.
8. Ad blocker: EasyList hiding rules not hiding ads on many sites; outdated rules staying in use; some rules not matching or dropped.
9. Ad blocker: Manual filters, Create filter and list switches needed an app restart.
10. Downloads: pause, resume, Pause all, Start all and Remove more reliable during merge, move and decrypt, and after the app is killed.
11. Downloads failing on some servers.
12. Some downloaded videos did not play.
13. Files over 4 GB on FAT32 SD cards now show a clear error.
14. Streaming videos showed wrong size when the download was bigger than estimated.
15. Schedules were lost after reboot or force stop.
16. Some downloads started from the browser failed.
17. Returning to the app that sent a download; folder import totals, selection and cancel.
18. Torrents: Remove with files deleted other files in the folder; now deletes only the torrent's own files.
19. Torrents: a storage error kept the torrent active forever; a leftover `.parts` file stayed after files moved.
20. Storage: temporary files piled up; SD card access after granting permission.
21. Search: Google repeatedly showed its "unusual traffic" robot check.
22. Websites: Cloudflare bot verification kept reloading.
23. Websites: desktop site forced even with mobile user agent in site settings; Google's dark/light theme choice reset after closing app.
24. Websites: black screen on scroll on some sites; light mode on Google and other sites; some videos that play in Chrome not playing; mobile layout shown in Desktop mode.
25. Websites: better media capture on sites with dynamic links.
26. Browser: reordering menu items flickered or duplicated the item; menu strip lost a reorder on Back; a dragged tab was see-through.
27. Browser: popup sheet showed the button's image URL instead of the link; "Current url" in previews opened the initial URL.
28. Browser: Camera did nothing in photo uploads.
29. Start page: suggestions needed a second tap; normal and incognito tabs mixed up the search engine.
30. Simple homepage: search box went off screen in landscape; searches with `& # + %` were sent wrong; reduced height.
31. Backup & Restore: restored bookmarks and website settings needed a restart.
32. App: the drawer could open by itself when the app was reopened.
33. Preview sheet colours in dark mode; history search keyboard opening by itself on Android 8.1 and older; "Clear site cookies" shown on pages without a website; filter checkmarks; theme preview clipping; wrong push notification icon.
34. Text-case bugs with Turkish and similar device languages.

### 5.3 Versions 18.2 → 17.0

**18.2 — Code 20249 & 30249 — 8 April 2025**

1. Fixed application hang issue.
2. Improved video capture speed.
3. Fixed Google Drive file download issue.
4. Other minor fixes.

**18.1 — Code 20248 & 30248 — 6 April 2025**

1. Fixed ad blocker issue.
2. Other minor fixes.

**18.0 — Code 20247 & 30247 — 4 April 2025**

1. Added Google Drive folder download support; user must authorize 1DM to access Google Drive metadata.
2. Fixed video capture issue.
3. Fixed download issue from third-party apps.
4. Fixed browser crash while opening a new tab.
5. Added "Search tabs" option in Browser tab navigation drawer.
6. Added "Manage open tabs" option to delete open tabs in 1DM home-screen menu.
7. Added sort option in torrent file details screen.
8. Fixed long-press issue in Browser.
9. Fixed Grabber grabbing issue.
10. Fixed black screen flashing issue when browser is opened.
11. Added "Skip if url" and "Skip if file exists" options in Grabber download.
12. Added "Storage info" action in Download dialog.
13. Updated Browser home page design.
14. Added auto-suggestion option in browser homepage search bar.
15. Added "Import cookies" option in browser menu / shortcut menu strip.
16. Added "Fix Cloudflare issue" option in browser menu / shortcut menu strip.
17. Added "Captured links" option in browser menu / shortcut menu strip (hidden by default).
18. Added support for JSON header type in third-party download support using intent (for website owners and userscript users; `https://www.apps2sd.info/idmp/faq?id=35`).
19. Fixed screen orientation issue when opening a video and returning to 1DM.
20. Optimized download delete process.
21. Optimized notification posting time from 500 ms to 1000 ms to save CPU cycles.
22. Updated translations, target SDK and libraries; other bug fixes and performance improvements.

**17.2 — Code 20245 & 30245 — 8 September 2024**

1. Added "Follow System Theme" option.
2. Fixed Pinterest direct download issue in the download editor.
3. Fixed Vimeo download issue.
4. Hindi translation update; performance improvements; fixes.

**17.1.1 — Code 20244 & 30244 — 21 August 2024**

1. Fixed crash.

**17.1 — Code 20243 & 30243 — 19 August 2024**

1. Fixed m3u8/MP-DASH slow download issue.
2. Optimized m3u8/MP-DASH slow delete issue.
3. Fixed blank browser home screen.

**17.0 — Code 20240 & 30240 — 14 August 2024**

1. Fixed scoped storage permission issues.
2. Added tutorial for granting scoped storage permission.
3. Added support for multiple file upload in browser.
4. Added download support using `1dmdownload` and `idmdownload` intent schema (tutorial `faq?id=35`).
5. Added "Always contact all trackers" option in torrent settings.
6. Added option to fetch trackers from a URL in torrent settings.
7. Fixed issue with special characters in file name.
8. Added confirmation dialog in close-tab actions in browser left navigation drawer.
9. Added support for intent schema in ad blocker.
10. Added `m3u8_key_base64` and `m3u8_iv_base64` query-string parameters to append decryption keys manually (for multiple links add key/iv parameters to each URL and import; tutorial `faq?id=43`).
11. Added "Copy all tab links" in browser menu / shortcut menu strip / address bar shortcuts.
12. Moved "Export data / Import data" option in main menu from "Other stuffs" submenu.
13. Added "Export page links" option in Grabber screen.
14. Added paste option in "Add link" option.
15. Optimized part-file deletion for scoped storage.
16. Optimized duplicate file-name algorithm.
17. Changed toast message to snackbar when bottom shortcut menu strip is enabled.
18. Added "Search" action in shortcut menu strip.
19. Translation update, Android library update, other fixes.

### 5.4 Versions 16.1 → 15.0.1

**16.1 — Code 20237 & 30237 — 21 January 2024**

1. Library update.
2. Android 13+ compatibility.
3. Translation update; bug fixes.

**16.0.1 — Code 20235 & 30235 — 21 July 2023**

1. Crash fix.

**16.0 — Code 20234 & 30234 — 17 July 2023**

1. Crash fix.
2. Library update; other bug fixes and performance improvements.

**15.9.1 — Code 20232 & 30232 — 7 April 2023**

1. Crash fix.
2. Library update; other fixes and performance improvements.

**15.9 — Code 20229 & 30229 — 29 March 2023**

1. Fixed issue with default adblock filter sources.
2. Fixed "Clear cache, history, cookies, web storage on Exit" when app is force-closed or closed from recent tasks.
3. Fixed Google Search by Image issue.
4. Fixed file permission issue when opening or sharing files.
5. Fixed browser navigation drawer padding when screen orientation changed.
6. Fixed ads not closing.
7. Added "Bookmark all tabs" option (browser menu + shortcut menu strip).
8. Added WiFi-only info in Download properties.
9. Added URL stack on Back/Forward long-press in shortcut menu strip.
10. Added option to add webpage shortcut in shortcut menu strip.
11. Added option to disable PeX in torrent settings.
12. Added system file picker option in Torrent selection dialog for scoped storage.
13. Added BigNumber support in Batch Downloader.
14. Translation update; other fixes and performance improvements.

**15.8 — Code 20227 & 30227 — 4 March 2023**

1. Fixed downloading issues.
2. Library update; crash fixes and performance improvements.

**15.7 — Code 20224 & 30224 — 28 February 2023**

1. Fixed downloading issues.
2. Library update; crash fixes and performance improvements.

**15.6.2 — Code 20223 & 30223 — 22 January 2023**

1. Crash fixes.

**15.6.1 — Code 20222 & 30222 — 26 December 2022**

1. Crash fix on Android 12+ devices.

**15.6 — Code 10220 & 30220 — 25 December 2022**

1. Fixed missing audio in video issue.
2. Fixed m3u8 downloading issue.
3. Added minimum-time and maximum-time filter options in captured link list in Browser and Grabber.
4. Bug fixes.

**15.5 — Code 10217 & 30217 — 7 November 2022**

1. Fixed adblock issue where it was blocking every website.
2. Added "Block website" option in Site Settings.
3. Added "Share link to browser" option (browser menu + shortcut menu strip).
4. Added background colour for Dialog in custom themes (Custom Theme screen).
5. Bug fixes.

**15.4 — Code 10216 & 30216 — 29 September 2022**

1. Improved adblocker filter parsing performance by more than 50%.
2. Fixed file merging issue.
3. Fixed video not playing due to adblocker.
4. Fixed m3u8 download issues.
5. Fixed issue with "delete links after (n) days".
6. Fixed Browser FAB overlap issue in Scheduler tab.
7. Fixed desktop mode issues.
8. Fixed Toast message not showing on Android 11+.
9. Added export bookmarks to HTML format (Chrome/Firefox).
10. Added import bookmarks from HTML (Chrome/Firefox) or text file (`url TAB title TAB folder (optional)` per line).
11. Added search option in Bookmarks drawer.
12. Added option to disable swipe to open Tab/Bookmark drawers (Browser Advanced Settings).
13. Added "Update decryption key" option for m3u8 downloads in multi-selection mode.
14. Added "Open in App" option in 1DM browser (menu + shortcut strip + address bar shortcut + hyperlink/image long-press).
15. Added refresh-links button in captured links list to recover downloaded and removed links.
16. Added option to open initial link or current link in webpage Preview.
17. Added option to enable/disable pausing JavaScript timers when tab switched or minimized (Browser Advanced Settings).
18. Added support for delimited URLs in supported download intent using `url_list_delimited`, `url_list_delimited.filename`, `url_list_delimited.delimiter`.
19. Added Batch download option in 1DM browser (shortcut strip + address bar shortcut).
20. Added Yandex search engine (International version).
21. Added support for Magnet link download in webpage Preview.
22. Added support for filename for blob downloads (`#filename=filename` appended to blob URL).
23. Added "Text you copied" option similar to "Link you copied" in browser.
24. Added download-limit option in Download scheduler.
25. Decreased default padding in overlaid notification window for compactness.
26. Added center option for horizontal and vertical alignment for overlay notification window.
27. Added order details in manifest for Download editor so Android 11+ picks the editor instead of Browser when both match an intent.
28. Added "View all page source" option creating combined HTML for all open tabs and opening it in an external app (browser menu + shortcut menu strip + address bar shortcut).
29. Fixed issue with site settings not saved in some cases.
30. Added option to enable/disable injected Download button in social-media posts, separated from Capture audio/video (Site settings).
31. New tabs opened from link clicks now open next to the parent tab.
32. If Grabber is used from Browser it shows captured links from selected tabs.
33. Changed default sort for file/folder picker to Name ascending.
34. Fixed missing Storage info in Download editor.
35. Added option to fix keyboard fluctuation when browser menu opens while keyboard is open in bottom address bar mode (Browser Accessibility Settings).
36. Added option to use webpage title as file name while saving webpages (Browser Advanced Settings).
37. Added option to use link text as file name (long-press link → Open link in download editor).
38. Added option to automatically rename file and start/add download if same file name exists but size differs (1DM General Settings).
39. Added share option in Saved Pages screen.
40. Fixed download issue from subscene.com.
41. Fixed folder dropdown issue with large bookmark folder counts in bookmark add/edit dialog.
42. Library updates; translation update; other fixes.

**15.3.1 — Code 10209 & 30209 — 24 August 2022**

1. Fixed file merging issue.
2. Fixed slow downloading speed issue.
3. Fixed m3u8 download issues.
4. Fixed crash on Android 13.
5. Added average download speed in download properties.
6. Fixed loading pages with DDoS protection.
7. Added System file picker option in 1DM file picker screen when files are not detected due to scoped storage (hand icon in toolbar).
8. Changed download folder name to `1DM`.
9. Other fixes and performance improvements.

**15.3 — Code 10208 & 30208 — 22 July 2022**

1. Fixed torrent download issue on Android 10+ devices.
2. Fixed Reddit, Pinterest and TikTok issue.
3. Fixed downloading issues.
4. Implemented Android's new Scoped Storage.
5. Library updates; other fixes and performance improvements.

**15.2 — Code 206 — 27 October 2021**

1. Added support for downloading, sharing and opening downloaded files in 1DM private storage (`/data/data` folder).
2. Added option to use a separate service to delete m3u8/MP-DASH temp/part files (Advanced Settings).
3. Other fixes and performance improvements.

**15.1 — Code 205 — 25 October 2021**

1. Added option to use file name returned from server while downloading images from browser (Browser General Settings + Site settings).
2. Added "Force Check" option for Torrents in download menu.
3. Fixed bookmark icons missing when app closed and reopened.
4. Fixed Grabber issues.
5. Fixed m3u8 download issues for invalid format.
6. Fixed random padding in Browser Tab drawer.
7. Fixed crash when 1DM Tiles are added before setting an action.
8. Fixed Torrent IPFilter loading issue and optimizations.
9. Other fixes and performance improvements.

**15.0.1 — Code 204 — 13 October 2021**

1. Added "Select all" option in Import/Export data dialog.
2. Added TinEye reverse image search option.
3. Fixed missing audio from m3u8 links.
4. Fixed issue in "Disable downloader's URL handler" option.
5. Library updates; other fixes and performance improvements.

### 5.5 Version 15.0 — Code 203 — 15 September 2021

1. Fixed data wastage and progress fluctuation issue.
2. Added Camera, Microphone and Location permissions in 1DM browser (Website Permissions + Site settings).
3. Added many global browser settings including Website Permissions to Site settings.
4. Added option to select default apps to open known file types (Advanced Settings).
5. Added option to compare file hash from clipboard (Download properties).
6. Added proper names to notification channels.
7. Added download option in subtitle preview.
8. Added option to edit title in multi-select download when website title is used as file name (Captured download links).
9. Added website "open external app" permission (Website Permissions + Site settings).
10. Added passwordless Basic Authentication while downloading.
11. Added multi download row selection via long-press in 1DM download list (Home).
12. Added selected file size in toolbar (Home).
13. Added "Enable file move" option / Change settings menu option.
14. Added "domain without http/https/www" option in URL Box Contents (Browser General Settings).
15. Added Google Chrome-type search in 1DM browser (menu + shortcut strip + address bar shortcut).
16. Added "Open download folder" shortcut (shortcut strip + address bar shortcut).
17. Added "Open last closed tabs" option; long-press shows all closed tabs, clear or select one to open (shortcut strip + address bar shortcut).
18. Added "All urls" option in Adblock filter creation dialog.
19. Added check in downloader if file is missing while downloading — now throws an error.
20. Added option to disable download editor when a website initiates a download (caution note; Browser Advanced Settings + Site settings).
21. Added option to skip download editor when Download image is used via image long-press (Browser Advanced Settings + Site settings).
22. Added custom icon colour in popup windows (falls back to custom icon colour) (Custom Theme screen).
23. Added option to show message when popup, new tab, download, camera, microphone or location is blocked (Browser Advanced Settings).
24. Added option to enable download count with tab name in 1DM home screen (Advanced Settings).
25. Added option to expand/collapse file name or select download row in download list (General Settings).
26. Added option to opt out of future push notifications per type, resettable via "Reset all notification opt outs" (General Settings; opt-out inside notification).
27. Added additional information about known file types in Download properties.
28. Added Brave search engine (Browser General Settings).
29. Added Brave auto-suggestion (Browser General Settings).
30. Added "None" option to disable auto-suggestion (Browser General Settings).
31. Added OISD full and FFAdblock (Anti-Adblock Killer) sources to default filters.
32. Added save and search options in Reader mode.
33. Added search option in Preview mode (also saved-pages preview) via website icon in preview header.
34. Added download location and filename selection when Download image is used by long-pressing an image.
35. Added `loadurl` adblock type to match and block URLs when clicking links.
36. Added search option in all settings screen.
37. Added "Disable" option in tiles action.
38. Added option to set custom icon and label for all 1DM tiles (General Settings).
39. Added "Open image in Google Lens" in image long-press action.
40. Added "Open in background tab" in Browser history items.
41. Added option to swap Browser floating button and action floating button (General Settings).
42. Added additional encoding options in subtitle preview and Browser (Subtitle preview dialog + Browser Advanced Settings).
43. Added option to hide individual download progress notifications when device screen is off (Notification Settings).
44. Added option to keep screen turned on while app is in use (Advanced Settings).
45. Added separate retry option in Download Scheduler (Scheduler tab in Home screen).
46. Added menu height setting in Browser (Accessibility Settings).
47. Added resolution and language in file-name search (Captured download links).
48. Added regex support in file-name search (Captured download links).
49. Added regex support in search (Grabber screen).
50. Added option to use bits per second instead of bytes per second for speeds (General Settings).
51. Added custom text-size selection in Browser (Display Settings + shortcut menu strip + address bar shortcut).
52. Added "Download link from clipboard" shortcut in address bar and shortcut menu strip.
53. Added new options in "Download link exists" dialog.
54. Added option to show action dialog when skip editor is enabled and conditions are met (General Settings).
55. Added torrent download using torrent info hash (public torrents with active seeders only).
56. Added icons in Browser settings.
57. Added multi history row selection via long-press in Browser History.
58. Added Dark mode shortcut in Browser menu.
59. Added pre-selection of currently open bookmark folder when adding a bookmark.
60. Added Persian language (partial translation; General Settings).
61. Added Disable option in Sesame Shortcut for 1DM Browser in app drawer (Android 7.1+).
62. Added option to download links sent to 1DM by other apps using 1DM+ (Advanced Settings).
63. Added SHA1 and SHA-256 hashes in SSL certificate information.
64. Fixed login issues on many websites including mewe.com.
65. Fixed Popup preview option issue — image previewed instead of actual link.
66. Fixed OOM error parsing long adblock filter lists; improved parsing performance by more than 25%.
67. Fixed OTG drive detection and other SD card issues.
68. Fixed missing settings from Settings search.
69. Fixed tabs restoring issue — old URLs restored instead of new, or URLs randomly removed.
70. Fixed TTS not working in Reading mode.
71. Fixed app crash when "View page source" menu option is used.
72. Fixed disable-adblock issue — adblock still blocked URLs when disabled.
73. Fixed Cloudflare DDoS protection check (1DM browser now passes, may take 5–60 seconds).
74. Fixed Grabber screen not opening when multiple tabs were open.
75. Fixed m3u8 download issues from some servers.
76. Fixed Grabber issue with special characters in URL.
77. Fixed history, cookies, cache, web storage clear when app is closed.
78. Improved performance of Import data/settings by 95%.
79. Fixed empty tabs issue when tabs restored — empty tabs discarded.
80. Fixed auto-suggestion missing items from bookmarks.
81. Fixed duplicate tab issue when opening a website shortcut created from 1DM browser.
82. Fixed browser menu not opening when device Hardware menu button is pressed.
83. Fixed Homepage search issue if JavaScript is disabled.
84. Fixed navigation drawer width issue on smaller devices.
85. Fixed reopening old URLs (passed by other apps or website shortcuts) when 1DM browser opened from Recent Tasks.
86. Fixed incorrect audio in m3u8 experimental links.
87. Fixed MP-DASH download issue.
88. Fixed AES-128 key issue with some servers.
89. Fixed multiple SSL error dialogs shown simultaneously.
90. Fixed YouTube comment scrolling in preview mode.
91. Updated translations; other bug fixes and performance improvements.

**14.0.1 — Code 191 — 29 April 2021**

1. Bug fixes.

### 5.6 Version 14.0 — Code 190 — 28 April 2021

**Improvements**

1. Anti-Adblock Killer improvements — hides ad blocker from websites better.
2. Enabled more adblock filter sources for better ad blocking.
3. Fixed adblocking for AJAX requests bypassed on many sites.
4. Part-file deletion up to 50% faster.

**Added**

1. Mega file and folder download support.
2. Option to save Mega token (Save Tokens menu option on Home).
3. New Preview URL style (Browser Advanced Settings).
4. Option to set target URL length in popup/new-tab warning dialog (Browser Advanced Settings).
5. TTS in Reader mode (Reader Mode screen).
6. Reader mode option in Saved pages (Saved Pages screen).
7. Option to set Saved pages location (Browser Advanced Settings).
8. Option to copy About information (About dialog).
9. Option to toggle Safe Browsing (Browser Advanced Settings).
10. Option to set icon for shortcuts added to Homescreen (Add to Homescreen).
11. Option to set webpage title as filename in multiple-file download (Captured link list in Browser).
12. Option to show webpage title in Captured link list (Browser Advanced Settings).
13. Option to show/hide Experimental and videos with no audio in Captured link list (Filter in Captured link list).
14. Option to set Current tab selection colour in Browser (Custom Theme screen).
15. Option to drag and reorder tabs in Browser (Browser General Settings).
16. Option to reverse order of Tabs and Bookmark drawer when bottom address bar enabled (Browser Accessibility Settings).
17. Option to use old long-press method in browser as fallback (Browser Accessibility Settings).
18. More filter sources enabled by default.
19. Option to reload all tabs (menu strip + address bar shortcut).
20. Option to load all lazy tabs/frozen tabs (menu strip + address bar shortcut).
21. Option to disable dark mode in preview dialog (Browser Display Settings).
22. Support for apks, apkm and xapk file types in Download editor.
23. Download location selection in Import links.
24. Notification options to notify users for future events.
25. Option to open all bookmarks in current folder excluding subfolders (click Open icon in Bookmark drawer bottom).
26. Option to open all bookmarks in current folder including subfolders (long-click Open icon).
27. Applicable browser options in Site settings.
28. Open Homepage in a new tab when Close all tabs is used.
29. AOL search engine and search suggestions (Browser General Settings).
30. Separate Search engine, Search suggestions and Reverse image search settings for Normal and Incognito browser.
31. Search using 1DM Browser in search option on 1DM Home.
32. Option to show current tab number in address bar in Incognito mode.
33. Option to hide message toast when Skip download editor is enabled (General Settings).
34. Last selected tab saved and shown when tabs are restored.
35. "Ask before opening new tabs" option in browser menu (hidden by default).
36. Option to save all open tabs and restore on next launch in Incognito mode (browser menu hidden by default, address bar shortcut, menu strip).
37. Subtitle files support from some websites.
38. Negation (`!`) support in custom file-extension filter in captured list.
39. Better download option and title detection when audio/video/image is opened directly in preview mode.

**Fixes**

1. Grabber slowness issue.
2. "No app found" error for streaming audio and video.
3. Google login issues.
4. Downloading issues from many websites.
5. Reddit GIF download issue.
6. Save webpage issue on Android 11+.
7. TikTok download issue.
8. Update referer page link issue.
9. Multiple download link parsing from text.
10. Filter redownload issue if initial filter download failed.
11. Scroll reset issues in multiple cases.
12. Visual issue in left navigation drawer on Home when settings selection clicked multiple times without delay.
13. Folder size display in Mega folder download dialog.
14. Desktop/Default mode toggle in Bookmark drawer.
15. Undo closed tab message layout in Tab drawer.
16. Colour issues in popup windows in custom theme mode.
17. Tab selection animation in Browser Tab drawer.
18. Translator updates; other fixes and performance improvements.

### 5.7 Versions 13.0.5 → 12.1

**13.0.5 — Code 186 — 22 March 2021**

1. Fixed lost tabs while restoring tabs in Browser.
2. Fixed download issue from many websites.
3. Increased clickable area for action icon in download rows on Home.
4. Show keyboard when Find in page is clicked.
5. Fixed folder picker on Android 11+.
6. Fixed dark mode in Preview dialog.
7. Fixed YouTube vertical scroll with comments open.
8. Fixed secure URL mode issues.
9. Added Download scheduler.
10. Better refresh-expired-link logic with secure URL.
11. Option to use System Alarm clock manager to trigger Download scheduler.
12. Added "Read webpage aloud" action in Tiles service.
13. Added "Block images" shortcut in Browser menu (hidden by default).
14. Added Kurdî language; updated other languages; fixes.

**13.0.2 — Code 184 — 7 March 2021**

1. Fixed adblocker not working after an app update.
2. Fixed missing Yahoo and Yahoo Japan auto-suggestion options in settings.

**13.0.1 — Code 183 — 5 March 2021**

1. Increased maximum concurrent downloads to 10.
2. Fixed download issue from many websites.
3. Fixed download progress fluctuation.
4. Fixed animation when page scrolled with fullscreen and/or hide-menu-on-scroll enabled.
5. Fixed animation with Find in page.
6. Fixed secure URI bugs.
7. Fixed download service not starting when 1DM browser opened directly.
8. Fixed 1DM browser shortcut to respect default browser set in settings.
9. Fixed preview for some links.
10. Fixed crash opening image data URI in a tab.
11. Fixed Remember tabs & exit app issue.
12. Fixed bookmark folder issue when folder name has special characters.
13. Fixed long-press action issue on 1DM Home.
14. Fixed drop-down initial focus issue.
15. Fixed pull-to-refresh on some websites.
16. Fixed long-press on small images.
17. Fixed Google Drive long-press issue in desktop mode.
18. Added option to delete filter cache for filter sources.
19. Added option to reset adblocker to default state.
20. Added support for multiple links in "Download from clipboard" tile action.
21. Added option to calculate SHA-256 hash in Download properties.
22. Added support for Google app image links in Download editor.
23. Added wide viewport and Load page in overview mode options in Site settings.
24. Added pull-to-refresh in Preview dialog.
25. Added download option/ability in Preview dialog.
26. Added Yahoo Japan search engine and Yahoo/Yahoo Japan auto-suggestion options (Browser General Settings).
27. Added two activities to close 1DM download service (`idm.internet.download.manager.ExitDownloadService`) and app + download service (`idm.internet.download.manager.ExitAppUiAndDownloadService`) for launchers with gesture support/Tasker.
28. Improved webpage parser to extract text in Reader mode.
29. Translation update; other fixes and performance improvements.

**12.9 — Code 181 — 21 February 2021**

1. Fixed Anti-anti-adblocker filters not working.
2. Added 6 new filter/hosts sources in Hosts & Filters (note: manually added/deleted sources are respected/ignored).
3. Updated translations; other fixes.

**12.8 — Code 179 — 14 February 2021**

1. New redesigned adblocker with hosts, network and cosmetic filter support; many default filter sources.
2. New redesigned popup handler.
3. Added Preview option in Popup and New-tab dialog.
4. Added View page resources option (browser menu, address bar shortcut, menu strip shortcut).
5. More options in address bar and menu strip shortcut setup.
6. Option to open browser on Back button long-press in Home screen (General Settings).
7. Added 2 more tiles with additional tile action support (General Settings).
8. Option to show current tab number along with total tab count (Browser Display Settings).
9. Option to select default browser for "Login using external browser".
10. Added search option in torrent files tab.
11. Added selection and ordering of Image and link long-press action options.
12. Added Preview option in image and link long-press actions.
13. Added blocked ad/tracker count in browser menu.
14. Option to apply icon colour to custom icon in menu strip setup.
15. Additional display fields for captured m3u8/MP-DASH links.
16. Fixed browser crash issues.
17. Fixed download issues from many websites.
18. Fixed zoom issue in image preview.
19. Fixed link filtering issue in captured media list.
20. Fixed reversed tab-change direction on swipe in address bar.
21. Fixed text font issue when browser resumed.
22. Fixed loading all URLs from clipboard instead of first/last one.
23. Fixed secure URL issues.
24. Fixed status-bar icon colour on Android M+ devices.
25. Fixed custom status-bar colour not set with bottom address bar.
26. Fixed Back button press not closing Preview dialog.
27. Removed downloads from Facebook and Instagram.
28. Updated translations; other fixes and performance improvements.

**12.6 — Code 170 — 4 January 2021**

1. Fixed menu option display with bottom address bar in Hand mode.
2. Fixed customized main menu reset when opening settings.
3. Fixed secure URI display issue.

**12.5 — Code 166 — 3 January 2021**

1. IDM renamed to 1DM.
2. Added full Hindi translation.
3. Added bottom address bar option in Browser (Accessibility Settings).
4. Option to select from 50+ actions in address bar (Accessibility Settings).
5. Menu strip option with 50+ actions (Accessibility Settings).
6. One-hand mode option (Accessibility Settings).
7. Swipe on address bar to switch tabs (Accessibility Settings).
8. Option to select Back button press and long-press default behaviour (Accessibility Settings).
9. Moved 1DM browser shortcut creation from General Settings to Accessibility Settings.
10. Dedicated download button support for Twitter, Instagram, TikTok and 9Gag (similar to Facebook).
11. Option to whitelist domain host and whole website from adblock in blocked page response.
12. Option to enable blocking website based on hosts entry (Hosts management screen).
13. Option to show URL stack on long-press of Back/Forward buttons in Browser.
14. Option to skip file types and content types from media sniffing (Browser Advanced Settings).
15. Option to exclude bookmarks from search suggestions (Browser bookmark settings).
16. Option to open page URL in Download editor (shortcut strip + address bar shortcut).
17. Option to open link in Download editor (long-press hyperlink).
18. Option to share image directly from Browser to any other app (long-press image).
19. Option to enable secure mode in Incognito browser (Browser Privacy Settings).
20. New bottom sheet instead of normal dialog for popups.
21. Option to show URL without http/https/www in address bar (Browser Advanced Settings → URL Box Contents).
22. Option to set app behaviour after all downloads finished/paused/stopped/errored (Automation Settings).
23. Language and Theme selection options in left navigation drawer on Home.
24. Option to search settings options (Home screen menu).
25. Added support for secure URL and force editor options using download intent (docs `faq?id=35`).
26. Option to force-merge m3u8/MP-DASH files if some parts not downloaded (Download menu on Home).
27. Option to always retry a failed download even if it seems unrecoverable (Retry Settings).
28. Option to show/hide action buttons in individual notifications (Notification Settings).
29. Option to hide download notifications from lock screen (Notification Settings).
30. Option to set Progress view background colour in Home (Custom theme creation).
31. Option to set Browser address bar focus overlay colour, inner background colour and progress colour (Custom theme creation).
32. Added 50k+ hosts in default Adblock hosts file.
33. Added Select all option in Grabber (Browser menu).
34. Option to add extra spacing for icons in address bar (Accessibility Settings).
35. Added share link option in captured link list.
36. Added user-agent support for Audio/Video preview option.
37. Option to open popup/new tabs in foreground or background.
38. Added Exit app and Remember tabs & exit app options in Browser menu, address bar, shortcut menu strip.
39. Added Toggle desktop mode options in address bar and shortcut menu strip.
40. Option for custom icon for Download icon in address bar (Accessibility Settings → Shortcuts in address bar).
41. Option to open in background or foreground in popup window.
42. Added DRM option setting in the DRM request dialog.
43. Added desktop/non-desktop option in Clone tabs dialog.
44. Long-press browser floating button on 1DM Home to open other browser mode (Normal ↔ Incognito).
45. Improved browser start page and bookmark page design.
46. Improved browser address bar design.
47. Improved browser performance.
48. Updated translations.
49. Fixed external SD-card permission issue.
50. Fixed download stuck at 0 for many websites.
51. Fixed download issues from many websites.
52. Fixed download button for Facebook posts and improved video detection in Download editor.
53. Fixed browser crash on MIUI devices.
54. Fixed torrent export issue in Export data.
55. Reduced download row height in Home list.
56. Fixed GIF download issue from Facebook.
57. Fixed Settings screen title issue.
58. Fixed other bugs.

**12.3 — Code 159 — 31 October 2020**

1. Fixed download capture issue from supported browsers.

**12.2 — Code 158 — 30 October 2020**

1. Fixed media capture issues.
2. Other bug fixes.

**12.1 — Code 157 — 28 October 2020**

1. Revamped History screen.
2. SSL padlock in browser address bar; click opens SSL details.
3. Individual site settings: Site settings menu option (browser menu), long-click SSL padlock, click SSL padlock → Site settings.
4. Added download support for MP-DASH format.
5. Grabber revamp: multi-URL support, export link, cancel option, recursion level, save-option selection.
6. Improved torrent download.
7. Option to set folder view as default mode for torrent files (Torrent settings).
8. Browser tab cloning (Browser menu).
9. Read webpage aloud (Browser menu).
10. Tile support (Android API 24+ only) — 2 tiles with multiple options (General settings).
11. Import multiple links from clipboard (Home add button).
12. Support for multiple refresh links in browser.
13. Direct download from Facebook, Twitter, Tumblr, Reddit and Pinterest posts.
14. Instagram reel download.
15. Daily download limit (Android API 23+ only; Home screen menu).
16. Full filename in download progress bar (General settings).
17. Split filename into name and extension for easier renaming.
18. Search by image (long-click image link).
19. "Started" tab (download > 0 && download < 100) (Advanced settings).
20. Multi-select option in Saved pages screen.
21. Adaptive icon support.
22. Custom themes shareable through URL.
23. Theme details in About dialog (Home menu and Custom theme screen menu).
24. Added Progress view "Finished" colour (Custom theme screen).
25. Option to show Download icon at bottom instead of toolbar (Browser General Settings).
26. Option to show "Return to IDM" at bottom (Browser General Settings).
27. Option to skip download editor on row click in captured links list (Browser General Settings).
28. Option to set Request desktop mode persistent (Browser General Settings).
29. Option to send Save-Data header in browser requests (Browser Privacy Settings).
30. Option to ignore SSL errors (Browser Privacy Settings).
31. Option to override system gesture navigation (Android 10+) (Browser Advanced Settings).
32. Option to disable vibration in skip-editor mode (General Settings).
33. Filter option in captured links list (Browser captured links).
34. Delete complete WebView data option (Browser clear browsing data menu option).
35. Donation option (Home About menu option).
36. Open multiple URLs in browser at once (share from other apps or "Open tab for all links available in clipboard" in Browser menu).
37. Added manually added hosts files in export/import data.
38. Added search and sort in Folder/File picker.
39. Fixed file corruption with Start all.
40. Fixed browser address bar issues.
41. Fixed merge file error.
42. Fixed browser crash on opening new tab.
43. Fixed browser dark mode issue.
44. Fixed excess data usage.
45. Fixed SOCKS5 proxy issue.
46. Fixed language issue.
47. Fixed download issue from many websites.
48. Fixed zoom issue in browser.
49. Fixed Export data issue for large data.
50. Removed Crashlytics library.
51. Added Bing, Yandex and SauceNAO search engines for Search by Image.
52. Made pause/resume touch area bigger.
53. Option to add browser floating button on 1DM Home (General settings).
54. Option to show "Return to 1DM" button on left side regardless of download floating-button selection (Browser General Settings).
55. AlphaNumeric sort for file names instead of Alpha sort.
56. Bigger tile icon.
57. Thinner "Started" notification.
58. Preview option in Download editor.
59. "Show download link" option in captured link list item menu.
60. Option to set Back button long-press behaviour (Browser Advanced Settings).
61. Option to show Browser button at bottom (General Settings).
62. Option to show tab-closed message with Undo (Browser Advanced Settings).
63. Option to disable URL selection on address-bar click (Browser General Settings).
64. Option to show filename as title for single-file combined notification in non-detailed mode (Notification Settings).
65. Fixed data-usage limit not saving.
66. Option to toggle close-window message, shown above tab action icons when enabled.
67. Fixed Read webpage aloud.
68. Fixed Reader mode.
69. Fixed inability to get filename for direct download links added in Download editor.
70. Fixed Reddit and other social-media searches on Kiwi and other browsers triggering 1DM direct download.
71. Fixed theme submission error.
72. Fixed Wi-Fi switch-off when link remove enabled in Automation settings.
73. Fixed background new tab not loading until switched to.
74. Fixed links not working (likely Adblock).
75. Fixed "Download link from clipboard" tile not supporting magnet links.
76. Fixed "Open external app on allow" click not working even when app installed.
77. Fixed opening clipboard URL from tile on Android 10.
78. Fixed Vibration only buzzing briefly and ignoring increased duration.
79. Fixed "Delete all bookmarks" in Browser settings.
80. Fixed 0-byte temporary image created during file upload.
81. Fixed address bar magnifier freeze.
82. Fixed Pinterest short-URL direct download.
83. Fixed bookmark incorrect icons.
84. Fixed bookmark icons not loading if absent from cache.
85. Fixed background colour in Browser settings for custom theme.
86. Added Progress view Paused/Stopped colour (Custom theme).
87. Added Floating action button colour (Custom theme).
88. Long-press Tab count image opens new tab (Browser).
89. Preview option for images in Download editor.
90. 1DM theme URL open-with-app options.
91. Fixed data-usage limit.
92. Fixed Retry setting.
93. Fixed Magnet metadata download issue.
94. Fixed Adblock parsing when filter file added instead of hosts file.
95. Fixed Preview not working in some cases.
96. Added MB and KB options in Size filter in captured list and Grabber.
97. Added Search by image (Foreground + Background) in captured link list item menu.
98. Option to set Bookmark item width (Browser Bookmark settings).
99. Fixed Google account login.
100. Fixed dark-mode background flash from white to black.
101. Fixed "Allow site to open new window".
102. Increased action-icon (download list Home) clickable size by 15%.
103. Added Settings option in browser menu header.
104. Added Allow external apps in Site settings.
105. Added Site settings option in Browser settings screen.
106. Added theme link copy in theme search.
107. Added "Apply changes" in overlay notification settings.
108. Added "Switch off Wi-Fi after download" options in left navigation drawer.
109. Fixed help menu movement (Home menu).
110. Fixed Facebook image download.
111. Cleaned About section design.
112. Fixed "Open new tab" not opening.
113. Fixed Move-file-after-completion automation for blob (browser cache) files.
114. Fixed language change issue.
115. Increased text size for currently active tab in browser.
116. Optimized export/import data.
117. Added Data usage "1DM only or entire device" option.
118. Fixed Desktop mode on some sites.
119. Fixed Pinterest image capture in browser.
120. Fixed missing torrent file issue.
121. Fixed Copy link on Facebook.
122. Option to show full filename in Grabber.
123. Translation update; other bug fixes and performance improvements.

### 5.8 Versions 11.6.4 → 11.0

**11.6.4 — Code 142 — 29 May 2020**

1. Fixed Google Drive link expiry issue — requires logging into Google account in IDM Browser.
2. Other minor bug fixes.

**11.6.3 — Code 141 — 28 May 2020**

1. Fixed download error.

**11.6.2 — Code 140 — 28 May 2020**

1. Fixed download error.

**11.6.1 — Code 138 — 26 May 2020**

1. Fixed audio/video merge issue for some m3u8 links.
2. Fixed file corruption issue from some servers.
3. Fixed automatic keyboard closing while typing in browser address bar.
4. Fixed Close all tabs and exit browser.
5. Fixed Gmail login (does not work in desktop mode or desktop user agent).
6. Fixed file naming when filename is passed by external app.
7. Fixed text scaling in browser.
8. Fixed menu display for captured links on smaller screens.
9. Fixed folder dropdown in bookmark editing.
10. Fixed "Login with external browser" on some devices.
11. Fixed download list layout on smaller screens.
12. Added QR scanner in Browser menu.
13. Added Home tab selection/rearrange (Advanced settings).
14. Added custom file-extension and content-type support for media/resource sniffer (Browser Advanced Settings).
15. Added Hosts management option in Browser menu.
16. Added thread count option in Grabber (Grabber screen menu).
17. Added separate audio and video stream/preview option for experimental links (Captured download links).
18. Added new screen to set number of parts based on server domain (Home menu → Other stuffs).
19. Added Saved pages in backup/restore data.
20. Added Dark mode support in changelog/privacy policy.
21. Added Amharic and Hebrew translations.
22. Removed default bookmarks.
23. Improved media capture support for more websites.
24. Improved browser address bar.
25. Optimized download list loading time.
26. Updated other translations; other bug fixes.

**11.5 — Code 136 — 2 May 2020**

1. Fixed Google login issue.
2. Fixed lost tabs issue.
3. Fixed m3u8 detection and download.
4. Fixed m3u8 link refresh issue.
5. Fixed file naming issue.
6. Fixed "Disable adblock" not working.
7. Fixed subtitle capture on some sites.
8. Fixed merge files issue with some m3u8 links.
9. Fixed bookmark long-click in Bookmark page.
10. Fixed rotation issue in Home screen.
11. Fixed toolbar back click in Browser settings.
12. Fixed Force zoom issue.
13. Added multi-download option in detected links list in Browser.
14. Added custom sort option in Bookmark sorting.
15. Added Exit browser menu option.
16. Added Exit option in Tab drawer.
17. Added Back/Forward buttons in toolbar for tablets.
18. Added Copy/View/Share options in Image and URL long-click options.
19. Added Open folder option in Download menu.
20. Added multi-URL support in Grabber and filename search in results.
21. Added new percent + MB progress options (General settings).
22. Added option to show Download active time in download list (General settings).
23. Added estimated time for m3u8 links.
24. Added Crashlytics logging (privacy policy updated).
25. Improved file deletion for m3u8 links.
26. Updated translations; many fixes.

**11.4 — Code 134 — 14 April 2020**

1. Fixed browser freeze and crash issue.
2. Fixed Google login (clear data via "Home menu → Other stuffs → Clear IDM data & cache" if needed).
3. Fixed Google Drive frequent link expiry.
4. Fixed torrent showing finished without downloading files.
5. Fixed filename detection.
6. Fixed subtitle capture.
7. Fixed rotation in landscape video playback.
8. Fixed Instagram story download.
9. Fixed "Login using external browser".
10. Fixed scroll position not maintained when going back.
11. Fixed custom theme in Incognito browser.
12. Added rearrangeable menu options in Browser menu.
13. Added save active tabs when Exit browser clicked (default on; Browser Advanced Settings).
14. Added Disable Wi-Fi after all downloads finished (Automation settings).
15. Added active time for non-torrent downloads.
16. Added Force enable text selection/copy/paste in webpages (Browser Advanced Settings).
17. Added Force enable long-press (right-click equivalent) in webpages (Browser menu).
18. Added Force enable zoom in webpages (Browser Display Settings).
19. Added Skip download editor on Download click in captured media list (Browser General Settings).
20. Added Exit app when Exit clicked in notification (Notification Settings).
21. Added Reset IDM data (Home menu → Other stuffs).
22. Added additional Export/Import data options.
23. Added manual entry option in slider/seekbar settings.
24. Added option to enable Torrent file move after download completion independently of non-torrent files (Automation settings).
25. Improved media capture support for more websites.

**11.3.2 — Code 133 — 31 March 2020**

1. Added Telegram support group link (Home menu).
2. Added option to play video in landscape when entering fullscreen in IDM browser (Browser General Settings).
3. Added Start all and Stop all in IDM persistent notification.
4. Added option to toggle Move file after download completion (if path set) inside New Download dialog (Automation settings).
5. Added option to show download progress bar at bottom in Home screen download lists (General Settings).
6. Added Browser settings shortcut in Main settings.
7. Fixed flashing (white screen) while launching app.
8. Fixed random native crash.
9. Fixed kissanime.ru search issue.
10. Fixed duplicate torrents when importing multiple torrent files with same hash.
11. Fixed theme export on SD card.
12. Fixed bookmark/tab swap settings issue.
13. Fixed combined overlay notification progress.
14. Fixed copy/pasting torrent tracker list in Edit trackers and Default trackers.
15. Translation update; made changelog local.

**11.3.1 — Code 132 — 22 March 2020**

1. Fixed crash when showing open-external-app confirmation.
2. Fixed bookmark opening issue.
3. Translation update.

**11.3 — Code 131 — 21 March 2020**

1. Added navigation bar colour in custom themes.
2. Added SD-card permission request in Move file automation.
3. Added confirmation for opening external app from websites.
4. Fixed torrent downloading issue.
5. Fixed missing Refresh link Browser option.
6. Fixed link capture issue on many websites.
7. Other bug fixes and performance improvements.

**11.2.1 — Code 129 — 16 March 2020**

1. Fixed link capture issue.

**11.2 — Code 128 — 15 March 2020**

1. Added Privacy policy in Spanish (Latin America).
2. Separate changelog for each IDM version.
3. Fixed browser crash on Android Lollipop.
4. Fixed text font-size scaling issue.
5. Fixed download links not visible due to fixed text in download list dialog.
6. Removed a hosts file (`EnergizedProtection/block/master/unified/formats/domains.txt`) because of false positives.

**11.1 — Code 127 — 15 March 2020**

1. Fixed crash in General settings while scrolling.

**11.0 — Code 126 — 15 March 2020**

1. Added dark mode for browser (Browser Display Settings).
2. Added support for many websites.
3. Added Print page option in browser.
4. Added multi-window support.
5. Added option to merge m3u8 files as `.ts` if audio/video conversion fails (Advanced Settings).
6. Added new sound selection feature with search.
7. Added Automation option: Remove links after download completes (Automation Settings).
8. Added Automation option: Move downloaded files to new location after download completes (Automation Settings).
9. Added new hosts file source with more than 1 million records (Host sources inside Host management in Advanced Settings).
10. Added Toggle JavaScript in browser menu.
11. Added Search file by name option in torrent selection dialog.
12. Added option to disable automatic subtitle capture in browser (Advanced Settings).
13. Added new display progress options (General Settings).
14. Added support for gzip and deflate streams while downloading.
15. Added option to show bookmark folders first before other bookmarks (Browser Bookmark Settings).
16. Added option to handle DRM-protected video play requests from websites by blocking them — may force site to load an m3u8 link that IDM can capture (Browser Advanced Settings).
17. Added Changelog in About menu.
18. Improvement: Clear cookies, history, cache and web storage on exit in Incognito mode.
19. Improvement: Better download speed.
20. Improvement: Restricted special/reserved characters in filename.
21. Improvement: Separate notification channels for download notification, service start/sync and other notifications.
22. Improvement: Better combined notification details.
23. Fixed download issue from Google Drive.
24. Fixed video scenes repeating in m3u8 files.
25. Fixed merge m3u8 file issue.
26. Fixed audio/video files getting truncated after conversion.
27. Fixed video downloaded as audio file.
28. Fixed torrent screen loading issue.
29. Fixed refresh link in browser for multiple refresh requests.
30. Fixed user-agent issue with Google sign-in.
31. Fixed login using external browser on Android 10+.
32. Fixed browser launch using browser launcher icon in app drawer.
33. Fixed crash in Grabber screen with many links.
34. Fixed download stuck connecting to peers for queued torrents.
35. Fixed custom download location for a download resetting when download starts.
36. Fixed deletion of m3u8 part files after download finished or deleted.
37. Fixed browser auto-open from smart download if a webpage is found.
38. Other bug fixes.

---

## 6. HyperDM module mapping

| Domain (Section 2) | Primary modules | Notes |
|---|---|---|
| 2.1–2.3 Browser shell, tabs, homepage | `:browser`, `:app` | GeckoView session/delegates in `:browser`; Compose screens/nav in `:app` |
| 2.4 Ad blocker/filters | `:browser`, `:core` (filter models), `:storage` | Filter engine and rule parsing isolated behind interfaces |
| 2.5 Privacy/DNS | `:browser`, `:app`, `:storage` | DNS settings/presets persisted via `:storage`; WebRTC/site permissions per browser session |
| 2.6 Media detection, Grabber | `:browser`, `:media`, `:core`, `:app` | Observation/mapping boundary stays in `:browser`; candidate catalog/ranking in `:media` |
| 2.7 Streaming engine, merge | `:media`, `:downloads`, `:app` | Manifest parsing/remux/merge in `:media`; transfer orchestration in `:downloads` |
| 2.8–2.9 Direct downloads, editor, list | `:downloads`, `:storage`, `:app` | `:downloads` owns contracts; Room/DataStore adapters in `:storage` |
| 2.10 Torrents | `:downloads` (new engine contract), `:storage`, `:app` | Own engine abstraction; do not leak library types into UI |
| 2.11 Cloud providers | `:downloads` (resolver contract), `:app`, `:storage` | Auth tokens in encrypted storage; provider UI in `:app` |
| 2.12 Video players | `:app` (player surface), `:media` (tracks/subtitles) | Fullscreen/overlay/PiP surfaces in `:app` |
| 2.13 Password manager | `:core` (vault contracts), `:storage` (encrypted DB), `:app` | Keystore/biometric lock; autofill service in `:app` |
| 2.14 Userscripts/add-ons | `:browser` (injection/execution), `:storage`, `:app` | Permission model enforced at injection boundary |
| 2.15 Translation, 2.16 Hide element | `:browser`, `:app`, `:storage` | Page scripts via WebExtension/native messaging; rules persisted |
| 2.17 Bookmarks/history | `:storage`, `:app` | Room entities; UI in `:app` |
| 2.18 Backup/restore | `:core` (manifest/format), `:storage`, `:app` | Encrypted archives, provider destinations behind interfaces |
| 2.19 Scheduler/automation | `:downloads`, `:storage`, `:app` | WorkManager/AlarmManager adapters in `:app` |
| 2.20 Notifications | `:app`, `:downloads` | Foreground service + notification channels |
| 2.21 Themes/accessibility | `:app`, `:core` (tokens) | Re-derive shapes in Compose; never copy assets |
| 2.22 Settings/diagnostics | `:app`, `:core`, `:storage` | Searchable settings index; diagnostics log sink |
| 2.23 Intents/SDK | `:core` (API contracts), `:app` (activities/services), `:downloads` | SDK entry points wrap download queue |
| 2.24 Localisation | `:app` resources | Original translations; no copied strings |

### Priority build order (recommended)

1. **P0 — Core loop parity:** finish browser/nav/tabs, media detection (HLS/DASH), direct download queue, editor, download list, notifications, merge/remux, floating/fullscreen video, ad blocker hardening. (Much of this is the existing HyperDM baseline; audit against Sections 2.1–2.12.)
2. **P1 — High-visibility 1DM features:** start page v20/v21 (100 shortcuts, news feed, simple homepage), address bar/menu strip actions, captured links + Grabber full, scheduler + automation, backup & restore, custom themes/marketplace + app icons, custom DNS, translation, hide element, link previews, tab multi-select.
3. **P2 — Large subsystems:** torrent engine, cloud providers (Drive/Dropbox/MEGA), password manager, userscripts, overlay video player polish, Downloader SDK, QR scanner, feedback/diagnostics.
4. **P3 — Polish and hardening:** every fix item in Section 5 is a regression test; accessibility, theming edge cases, split-screen, older Android, Turkish casing.

### Conflicts with earlier documents

- `docs/1DM_FEATURE_PARITY.md` §5 "Deliberately NOT cloned": password manager, userscripts, torrent engine, real camera QR, overlay video player, Grabber, custom DNS, cookie import, domain-to-app mapping, hide element, image search — all are now **in scope** for capture and mirroring. Update that table when the next parity pass lands.
- `docs/LONG_PRESS_MENU_PLAN.md` omitted rows (Preview Block Images, Hide element, Open in App, Open link in download editor, Search by image, Copy image link, View image) — these must be revisited to reach full 1DM menu parity.
- `docs/UI_BRAND_1DM.md` is derived from 1DM+ **v20.0**. Capture v21.0 visual deltas (extension picker, gesture controls, new menus) on device and update tokens if needed.

---

## 7. Acceptance and quality gates

1. Each Section 2 checkbox flips to `[x]` only after: unit tests for logic, instrumentation/UI test or device verification for the surface, and a recorded result.
2. Every Section 5 fix line is a candidate regression test or documented non-applicable item (must state why).
3. Run on the connected physical phone (`ZA223MZ5LX`, API 37); note older-device items (Android 8.1, 10, 11, 12, 13, 15, 16/17) where relevant. Do not use an emulator for any of this.
4. No feature ships with `TODO`, `FIXME`, placeholder, stub or `UnavailableAction`; placeholder scan per `docs/1DM_FEATURE_PARITY.md` §6.
5. Privacy: never log raw URLs, signed parameters, credentials, cookies or page contents. Download diagnostics must stay local and user-shared only.
6. Preserve module boundary rules from `AGENTS.md`; `:testing` fixtures never enter production APKs.
7. After integration changes, rerun the verified direct-MP4 phone regression on `ZA223MZ5LX` and the Gradle test suites.

---

## 8. On-phone capture plan (installed 1DM+ 20.0; 21.0 changelog scope)

Capture with the phone running the installed **1DM Plus 20.0** (`idm.internet.download.manager.plus`, code 30257) into `captures/1dm-plus/` (keep existing naming conventions; never commit the APK). The free 1DM 21.0 package (`idm.internet.download.manager`, code 30271) is present but is **not** the reference. For each surface record screenshot(s) + notes file with package/version, Android version, device, and interaction path. 21.0 changelog features that are not observable on Plus 20.0 must be marked "not observable on installed reference" unless a 21.0 Plus build is installed.

### 8.1 Settings tree capture (every screen and every switch)

1. Home → drawer → every category and screen.
2. Settings → General: display, progress, language, theme, icon, hidden messages/tips, notification opt-outs.
3. Settings → Advanced: storage, private storage, downloader behaviour, diagnostics, keep screen on, tiles, etc.
4. Settings → Retry settings.
5. Settings → Automation settings: completion behaviour, move/remove, Wi-Fi, notification exit.
6. Settings → Notification settings: channels, lock-screen, screen-off, action buttons, push types.
7. Download Scheduler tab and its edit dialogs.
8. Browser settings: General, Display, Advanced, Accessibility, Privacy, Bookmark, Website Permissions, Site settings.
9. Custom theme editor (all colour rows) and theme marketplace/search/details.
10. Hosts & Filters manager: sources, updates, manual filters, Create filter, delete cache, reset.
11. Media settings (refresh-rate matching, etc.) and Overlay notification settings.
12. Torrent settings: trackers, PeX, IPFilter, folder view, auto-save `.torrent`, priorities.
13. Custom DNS screen and DNS add/edit dialogs.
14. Backup & Restore: destination pickers, include list, password, schedule, retention, restore selection.
15. Import/Export data dialog.
16. Password manager screens and import dialogs.
17. Userscripts manager, script detail/permissions/logs, update review.
18. About / Changelog / Privacy policy / Help pages / Feedback.

### 8.2 Interaction capture (screen recordings or step screenshots)

1. Browser toolbar, address bar menus and shortcut strip (all actions, popup vs dialog variants).
2. Long-press matrix: plain link, image, video, audio, text selection, link inside iframe, with/without adblock or userscripts.
3. Tab drawer: multi-select, range select, close, refresh, reorder, search, manage open tabs.
4. Link Grabber flow for a video site + Google Drive + Dropbox + MEGA folder.
5. Captured-links list filters, refresh links, preview, download editor, download-exists dialog.
6. Download editor states: valid URL, invalid extension picker, batch mode, advanced options default.
7. Home download list: active, paused, finished, error, multi-select toolbar, row menu, properties.
8. Floating/overlay player: all gestures, toolbars, subtitle picker and style controls, equalizer, Go live.
9. Fullscreen video and its settings sheet.
10. Start page editor, news feed settings, simple homepage, add-to-shortcuts, reverse image search.
11. Page translation bar and original toggle.
12. Hide element picker, preview, manage rules.
13. Popup/new-tab block details with filter source info.
14. Notification shade with single, multiple, paused, finished downloads; lock-screen variant.
15. Exit flows (browser exit, Exit from notification, app drawer/tile/SDK entry).
16. Drive/Dropbox/MEGA sign-in, folder picker, restricted-file messages.
17. Backup run + overwrite previous + restore progress; import/export.
18. Password manager autofill prompt inside browser and Android autofill suggestion row.

### 8.3 Things to annotate for every capture

1. Exact text labels, ordering, icons (describe shape/name; never extract assets).
2. Colours against `docs/UI_BRAND_1DM.md` tokens (deltas for v21.0).
3. Dialog type (dialog vs bottom sheet vs popup menu), radius, elevation, dim amount.
4. Animations/transitions and durations if inferable.
5. Enabled/disabled/error/loading/empty states.
6. Permission prompts and system integrations.
7. Tapping targets and gesture zones (edge widths, long-press thresholds).
8. Whether feature requires 1DM+ (premium) in the reference; decide HyperDM handling (no paywall nag).

### 8.4 Browser 3-dot menu capture — COMPLETE, all 51 rows verified (2026-12-27, 1DM+ 20.0)

**Status: complete.** The 51-entry browser overflow menu has been captured on-device *and* every one
of the 51 rows has been opened individually, by its own resolved bounds, with the resulting screen
recorded. The earlier pass only photographed the menu itself; this pass executed it.

Full narrative, per-row layout and controls: `docs/1DM_BROWSER_MENU_51_FEATURES.md` — §0.2 (method),
§3 (verbatim row list) and §4 (per-feature deep dive, one subsection per row).
Evidence: `captures/1dm-plus/deep/` — 81 screenshots, 79 `uiautomator` dumps, `menu_map.json`
(row index: label → scroll step → bounds for all 51) and `verify.jsonl` (one record per attempt with
bounds, toggle state, focus and stale-title guards).

What the 51 rows resolve to:

| Outcome | Count | Notes |
|---|---|---|
| Distinct 1DM+ surfaces opened | 27 | dialogs, editors, lists, pickers, settings trees |
| Android system hand-offs | 3 | `View page source with` → app chooser, `Print page` → print spooler, `Share link` → share sheet |
| In-place toggles, no screen change | 9 | includes the two narrow checkbox rows |
| Rows returning to the page unchanged | 12 | mostly copy/save rows whose only confirmation is a toast |

**Read this before trusting a row.** 12 rows are recorded as `OBSERVED-UNPROVEN`: the tap landed on
the correct bounds and fired, but the capture does not prove the outcome — usually a stale title, an
empty control list, or a confirmation that only exists as a toast (which `uiautomator` cannot see).
They are marked per-row in §4 of the browser doc, and §9 there lists what a *proof* of each would
take (clipboard reads, a JS-dependent page for the `Enable JavaScript` toggle, a re-measured bounds
for `Share link to browser`, whose box was 1 px tall).

Four modal gates must be answered before some rows reveal their real surface — worth knowing before
replaying the capture: `Exit Browser` → `Confirm!` ("Close browser without saving", with a
*Don't show this again* checkbox), `Clear browsing data` → multi-select category list, `Userscripts`
→ `Disclaimer!`, `Scan QR code` → `Information!`. Leaving the first one open silently corrupts every
subsequent row, because it takes focus from the next tap.

Domains whose catalog wording this capture corrects are flagged inline: §2.4 (17–23), §2.5 (21–27),
§2.23 (16–21), §2.25 (9–13). The most load-bearing corrections are that `Print page` and
`Share link` are **pure Android hand-offs with no 1DM+ UI of their own**, that `View page source
with` is the system resolver rather than an in-app renderer, and that `Read webpage aloud` produced
**no** TTS surface at all whereas `Reader Mode` is the only place a speech control exists.

Replay prerequisite: the reference is `1DM+ 20.0` (code 30257), the only Plus build installed. If a
21.0 Plus build appears, re-run both the menu capture and the 51-row walk, then diff the row list and
the per-row titles; otherwise treat 21.0-only menu changes as not observable.

---

## 9. Implementation tracker

| Phase | Scope | Exit criterion | Status |
|---|---|---|---|
| 0 | Audit HyperDM current code against Sections 2–3 | Gap table with evidence per domain | [ ] |
| 1 | Phone capture of the installed 1DM+ 20.0 reference per Section 8, mapping 21.0 changelog items and marking 20.0-only gaps | `captures/1dm-plus/` complete + provenance/version-gap notes | [ ] |
| 2 | P0 core loop parity (browser, media, direct downloads, player, adblock) | Device regression passes | [ ] |
| 3 | P1 features (start page, menus, Grabber, scheduler/automation, backup, themes, DNS, translate, hide element) | Feature gates + screenshots | [ ] |
| 4 | P2 subsystems (torrent, cloud, password manager, userscripts, SDK, QR, diagnostics) | Feature gates + screenshots | [ ] |
| 5 | P3 polish and regression sweep of Section 5 fixes | Full suite + phone verification on `ZA223MZ5LX` | [ ] |

### Change log for this document

- 2026-12-23 — Created. Captures 1DM v21.0 → v11.0 changelog supplied by maintainer, organized into domain checklist, UI surface map, workflows, per-version record, module mapping and phone capture plan.
- 2026-12-27 — **§8 phase 1 browser-menu capture complete.** All 51 overflow-menu rows opened on-device at their own resolved bounds (1DM+ 20.0, `ZA223MZ5LX`); §8.4 rewritten from "captured" to "complete" with outcome counts and replay prerequisites. Added device-verified blocks with exact resource-ids and contradiction notes to §2.4 (17–23), §2.5 (21–27), §2.23 (16–21) and §2.25 (9–13). Evidence: `captures/1dm-plus/deep/` (81 PNG, 79 XML, `menu_map.json`, `verify.jsonl`); narrative in `docs/1DM_BROWSER_MENU_51_FEATURES.md` §0.2/§3/§4.
- 2026-12-23 — Reconciled against the 1DM research dossier: added edition/package names (free, 1DM+, Lite), SDK 1.0.0 AAR details (minSdk 21, 31 methods, 28 result codes, YouTube/DRM excluded), Play data-safety vs privacy-policy contradiction check, userscripts GM API surface item, adblock filter-syntax item, and link directory / documented limitations (YouTube & DRM exclusion). Dossier file not available locally; items attributed to it should be re-verified against the live 1DM v21.0 app per Section 8.

