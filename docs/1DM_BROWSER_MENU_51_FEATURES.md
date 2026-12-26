# 1DM+ Built-in Browser — 3-Dot Menu: 51 Features, Layout and Workflows

Companion capture to [`docs/1DM_COMPLETE_FEATURE_CAPTURE.md`](1DM_COMPLETE_FEATURE_CAPTURE.md).
This file is the on-device record of the **1DM+ browser overflow (3-dot) menu** and the surfaces
it opens. Every row below was observed live on the reference device, not inferred from the
changelog. Assets are **not** extracted; icons are described only (see ground rule 1 in the master
doc).

## 0. Capture provenance

| Field | Value |
|---|---|
| App | **1DM+** — `idm.internet.download.manager.plus` |
| Version | `versionName 20.0`, `versionCode 30257` (minSdk 24, targetSdk 35) |
| Launcher entry | `idm.internet.download.manager.LauncherDefault` |
| Device | motorola edge 70 pro, serial `ZA223MZ5LX` |
| OS | Android 17, API 37 |
| Display | 1272 × 2772 px, 450 dpi → **452 dp** logical width (1 dp = 2.8125 px) |
| Captured | 27 December 2026, via `adb` (screenshot + `uiautomator dump` per state) |
| Capture root | `captures/1dm-plus/` |
| Test URL | `https://movierulzt.com/haiwaan-2026-hdrip-telugu.html` |

### 0.1 Capture inventory

| File | State |
|---|---|
| `01-launch-home.png/.xml` | 1DM+ home / download list |
| `02-drawer.png/.xml` | Left navigation drawer (types, download options) |
| `03-browser-page.png/.xml` | Target page loaded in the built-in browser |
| `04-menu-1.png/.xml` | 3-dot menu, screen 1 (items 1–21) |
| `05-menu-2.png/.xml` | 3-dot menu, screen 2 (items 26–51) |
| `05-menu-3.png/.xml` | 3-dot menu, near-end scroll (items 29–51) |
| `05-menu-4.png/.xml` | 3-dot menu, settled end position (items 29–51) |
| `06-tab-drawer.png/.xml` | Tabs drawer opened from the address-bar chip |
| `07-grabber.png/.xml` | Grabber result dialog (link harvesting) |

Bracketed `[n]` numbers in this file refer to the menu item index in §2.

---

## 1. Where the menu lives

The browser chrome has a single row (height ~38 dp) with four zones:

```
[ tab-count chip 37 ]  [ address bar: padlock, URL, reload ]  [ download arrow ]  [ ⋮ ]
```

1. **Tab-count chip** — rounded square at the far left showing the number of open tabs
   (`37` on this device). It is a *button*, not a label: tapping it opens the **Tabs drawer**
   (`06-tab-drawer`), which is why the master doc's "tab-count chip" (§3.1.2) must be wired to
   the tab list, not to a tab picker popup.
2. **Address bar** — padlock (TLS), URL text, inline reload icon at the right edge. Tapping the
   bar switches it into `AutoCompleteTextView` edit mode with the full URL and selection.
3. **Download shortcut** — a downward-arrow tray icon; opens the 1DM+ capture/download flow for
   the current page.
4. **Overflow (⋮)** — the 3-dot menu documented here. Right edge, vertically centred in the row.

The menu is **not** a bottom sheet and **not** a popup: it is a right-anchored, full-height
**scrollable panel** that dims the page underneath.

---

## 2. Menu anatomy and visual spec

| Property | Observed value |
|---|---|
| Panel bounds | `x 581 → 1230 px`, `y 310 → 2690 px` (wallpaper inset) |
| Panel width | **649 px ≈ 231 dp** — **51 %** of the 452 dp screen width |
| Animation | slides in from the right edge, page dimmed behind it, no scrim colour change on the page itself |
| Header toolbar | 6 monochrome icons in one row, ~40 dp, centred at `y ≈ 100 px`: **Back / Forward / Star (bookmark this page) / Reload / Gear (browser settings) / Grid (menu↔tabs toggle)** |
| Row height | **107 px ≈ 38 dp** (some rows 161 px ≈ 57 dp when the label wraps to two lines) |
| Icon column | `x 596 → 636 px` (40 px ≈ 14 dp glyph), tint purple-grey |
| Label column | starts `x 659 px`, 17-item list is flush-left; single-line labels truncate with no ellipsis on mid-word wraps (e.g. `Remember tabs & Exit Brows…`) |
| Chevron / state control | right-aligned `x 1104 → 1230 px` when the row is a **toggle**; absent for pure actions |
| Toggle style | square checkbox, 2 px border, **filled purple with white tick when on**, empty when off. Toggles are *narrower* rows (`581 → 1104`) so the box never collides with a long label |
| Badge | `Block Ads` carries a small **red numeric badge "3"** on its icon — count of active filter lists / blocked groups for this page |
| Dividers | none; grouping is implied by whitespace only |
| Scroll | independent of the page; the header icon row stays pinned while items scroll |
| Dismiss | tap outside, Back, or selecting an action |

**Colour reading** (matches §3.3 tokens of the master doc): panel surface `#FFFFFF` in light
mode, labels `#212121`-class near-black, icons `#757575`-class grey-purple, active toggles brand
purple `#5E35B1`/`#7E57C2` family, badge red `#D50000` family. The toolbar underneath stays brand
purple.

---

## 3. The 51 menu entries (exact order, exact labels)

Control column: **A** = action row (full-width tap target), **T** = toggle row with checkbox.
State column: the value observed at first capture on the movierulzt page.

### 3.1 Screen 1 — items 1–21

| # | Label (verbatim) | Ctl | State | Opens / does |
|---|---|---|---|---|
| 1 | New Tab | A | — | opens a blank browser tab, keeps this menu's flow |
| 2 | Switch to Incognito | A | — | new private tab; label is a *switch*, so an existing incognito session reuses it |
| 3 | Return to 1DM+ | A | — | leaves the browser and returns to the 1DM+ download list, tabs stay resident |
| 4 | Password manager | A | — | password vault screen (master doc §2.13) |
| 5 | Connect custom DNS | A | — | DNS screen — DoH/DoT presets, custom servers (§3.1.24) |
| 6 | Remember tabs & Exit Browser | A | — | exit variant that persists the session for restore on next launch |
| 7 | Exit Browser | A | — | tears the browser session down (no tab persistence) |
| 8 | Block Ads | T | **on** | global ad-block master switch for the browser; badge `3` on the icon |
| 9 | Disable Adblocker on this website | T | off | per-site allow-list entry for the current host |
| 10 | Hide element | A | — | enters the element picker overlay (§3.1.23, §2.16) |
| 11 | Capture audio/video | T | **on** | media sniffing on this page; when on, video/audio URLs are harvested into captured links (§2.6) |
| 12 | View Page Resources | A | — | resource inspector for the loaded document (scripts, css, images, media) |
| 13 | Translate page | A | — | translation bar with source/target language (§2.15, §3.1.22) |
| 14 | Open in App | A | — | intent out to a matching installed app for the current URL |
| 15 | Scan QR code | A | — | camera QR scanner (§2.23 family) |
| 16 | Import cookies | A | — | paste/import cookie string for the current site |
| 17 | Login using external browser | A | — | hands the current site to the system browser for auth, returns with cookies |
| 18 | Clone Tab | A | — | duplicates the current tab (history preserved) |
| 19 | Grabber | A | — | link harvester dialog — see §5.1 |
| 20 | History | A | — | browsing history screen (§2.17) |
| 21 | Open tab for all links available in clipboard | A | — | batch-opens every URL found in the clipboard as tabs; two-line row |

### 3.2 Screen 1→2 boundary — items 22–25

| # | Label | Ctl | State | Opens / does |
|---|---|---|---|---|
| 22 | Clear browsing data | A | — | category checklist (history, cache, cookies, form data…) |
| 23 | Read webpage aloud | A | — | TTS reader over the document text |
| 24 | Force video fullscreen | A | — | re-enters the current video element in fullscreen |
| 25 | Enter picture-in-picture | A | — | PiP handoff to the system window (master doc §2.12 overlay player) |

### 3.3 Screen 2 — items 26–51

| # | Label (verbatim) | Ctl | State | Opens / does |
|---|---|---|---|---|
| 26 | Background play | A | — | audio keeps playing with the browser backgrounded (§2.12) |
| 27 | View page source | A | — | HTML source view of the loaded document |
| 28 | View page source with | A | — | *submenu* — same source, opened in a chosen external viewer/app |
| 29 | Print page | A | — | Android print framework → PDF |
| 30 | Save page | A | — | archive the page (mhtml/html) into saved pages (§2.25) |
| 31 | Saved pages | A | — | saved-pages list (§3.1.8) |
| 32 | Find in Page | A | — | in-page find bar over the WebView |
| 33 | Copy link | A | — | copies the current URL |
| 34 | Copy all tab links | A | — | copies every open tab URL as a list |
| 35 | Add to Homescreen | A | — | shortcut creation for the current site |
| 36 | Bookmarks | A | — | bookmark drawer/page (§3.1.4, §2.17) |
| 37 | Share link | A | — | Android share sheet for the URL |
| 38 | Share link to browser | A | — | share the URL *to another browser* specifically |
| 39 | Dark mode | T | off | forced dark rendering for this page |
| 40 | Request desktop site | T | off | UA + viewport override per site |
| 41 | Enable JavaScript | T | **on** | per-site JS toggle |
| 42 | Add Bookmark | A | — | one-tap bookmark of the current page (distinct from 36 *Bookmarks* list) |
| 43 | Add to Shortcuts | A | — | adds to the address-bar/browser shortcut strip (§3.2.3) |
| 44 | Bookmark all tabs | A | — | batch-bookmarks every open tab |
| 45 | Reader Mode | A | — | reader rendering of the article (§3.1.9) |
| 46 | Force context menu (long press) on **movierulzt.com** | T | off | **dynamic label** — host name is interpolated; forces the desktop context menu on sites that suppress long-press. In the reference screenshots the host string was `instagram.com`; live capture shows the current host. Treat as one feature with a templated label. |
| 47 | Manage adblock hosts & filters | A | — | filter manager (§2.4, §3.1.17) |
| 48 | Site settings list | A | — | per-site permission/setting list (§3.1.14) |
| 49 | Userscripts | A | — | userscript manager (§2.14, §3.1.21) |
| 50 | Settings | A | — | browser settings root |
| 51 | About | A | — | version/changelog/privacy/donation (§3.1.29) |

### 3.4 Correction to the supplied list

The supplied list of 51 matches the device exactly in wording and order. Two clarifications
recorded during capture:

1. Items **8, 9, 11, 39, 40, 41, 46** are **toggles with persistent state**, not actions. They
   render a checkbox and keep their value per site or globally.
2. Item **46 is host-templated** (`Force context menu (long press) on <host>`), so it must be
   generated at menu-build time from the current origin, never hard-coded.

---

## 4. Scroll behaviour and paging

There are not four *pages* by design — the menu is one continuous list. The four screenshots in
the reference set are four scroll positions:

| Position | First visible | Last visible | Notes |
|---|---|---|---|
| 1 | New Tab | Clear browsing data (clipped at the bottom edge) | header icon row pinned |
| 2 | View page source (clipped at top) | Userscripts | ~23 rows visible-worth |
| 3 | Save page | About | overscroll settles here |
| 4 | identical to 3 | identical to 3 | end-of-list position, no bounce |

Practical consequence for HyperDM: the overflow panel must be a single `LazyColumn`/scroll view
of **51 rows** with a pinned 6-icon header, ~38 dp rows, and a 51 %-width right drawer — not a
paged menu.

---

## 5. Sub-surfaces captured on the way

### 5.1 Grabber dialog (`07-grabber`)

Opened by item 19 over the loaded page. Structure, top to bottom:

1. Title `Select tabs to grab`, right-aligned **`SELECT ALL`** text button.
2. Section header `Current tab` followed by the current tab's **index + title** (2 lines) and its
   URL (ellipsised).
3. A numbered, checkbox-prefixed list of every link found on the page — `n. <link text>`
   (wrapping to 1–3 lines) with the resolved URL underneath in grey. Rows are pre-checked
   according to the last selection; the current tab row is checked by default.
4. Bottom action row: **`CANCEL`** / **`GRAB`** (purple text buttons, right-aligned).
5. The list scrolls independently behind the fixed title and action row.

Note: the extracted link titles are page-derived and can be arbitrary third-party text; the
capture keeps structure only, the raw titles are not reproduced in this document.

### 5.2 Tabs drawer (`06-tab-drawer`)

Opened by the tab-count chip. Left drawer, 50 % width, white:

1. Header: hamburger (`≡`), title **`Tabs`**, search icon.
2. One row per tab: **ordinal + favicon + title (1 line, ellipsised) + close ✕**; the active tab
   is bold with a darker background and shows a load timestamp (`3:14:31 AM`) on a second line.
3. Bottom 5-icon bar: **power (close all) / back / home / forward / + (new tab)**.

### 5.3 Browser page itself (`03-browser-page`)

Dark-themed site rendered inside the WebView with the brand-purple toolbar: the site's own header
(logo, tagline), search field + `Search` button, a two-row nav grid of 9 category links
(HOME, TELUGU, DUBBED, FEATURED, TAMIL, HOLLYWOOD, MALAYALAM, BOLLYWOOD, OTHERS), content
heading, poster image, Telegram CTA, and a "not loading? try mirror or VPN" notice. A floating
circular **share/asterisk FAB** overlaps the right edge mid-screen — that is 1DM+'s own overlay,
not page content.

---

## 6. Home screen reference (context for the three-dot menu's siblings)

From `01-launch-home`, so the browser entry point is unambiguous:

| Zone | Observed |
|---|---|
| Toolbar | hamburger · title `1DM+` · **Search** · **Sort** · **Browser** · **Add torrent** · **More options (⋮)** |
| Tabs strip | `ALL (1)` · `DOWNLOADING (0)` · `FINISHED (1)` · `ERROR (0)` · `SCHEDULER` (horizontally scrollable, count in parentheses, amber indicator under the active tab) |
| Promo banner | `Do you need help? Click here to join Official 1DM support group on Telegram` with a dismiss ✕ |
| Row | name `… .mp4 (Resume: Yes)` · `100% \| 23.7MB` · `Completed` · `8s` · row ⋮ |
| FAB | purple **+** bottom-right (add link) |
| Drawer (`02-drawer`) | `Settings`; **TYPES**: Everything (1), Torrents, Compressed, Documents, Music, Videos (1), Subtitles, Photos, Programs, Others; **DOWNLOAD**: Download Location, `Number of downloads: 3`, `Number of parts: 8`, Enable speed limit, Apply speed limit to all, Download speed limit: MAX, Upload speed limit: MAX |

---

## 7. Mapping to `docs/1DM_COMPLETE_FEATURE_CAPTURE.md`

Each menu item lands in exactly one primary domain (§2.x) and is reachable through one surface
(§3.x). "Gap" marks anything the master catalog does not yet state explicitly.

| Menu item(s) | Master doc domain | Surface | Gap / action |
|---|---|---|---|
| 1, 2, 18, 21, 34 | §2.2 Tabs | §3.1.3 Tab drawer, §3.2.5 | **gap** — "Clone Tab", "Open tab for all links in clipboard", "Copy all tab links" not named in §2.2 |
| 3, 6, 7 | §2.1 Browser shell | §3.2.2 overflow menu | **gap** — the two distinct exits ("Remember tabs & Exit" vs "Exit") are not itemised; add both to §2.1 |
| 4 | §2.13 Password manager | §3.1.20 | consistent |
| 5 | §2.5 Privacy/DNS | §3.1.24 | consistent |
| 8, 9, 47 | §2.4 Ad blocker | §3.1.17 | consistent; add the **badge count** on `Block Ads` |
| 10, 48 | §2.16 Hide element | §3.1.23, §3.1.14 | consistent |
| 11 | §2.6 Media detection | §3.1.7 | consistent — note the toggle gates sniffing per page |
| 12 | §2.1 page tools | §3.2.2 | consistent |
| 13, 23 | §2.15 Translation / TTS | §3.1.22 | consistent |
| 14, 38 | §2.23 Intents | §3.2.4 | consistent |
| 15 | §2.23 | §3.2.2 | consistent |
| 16, 17 | §2.5 | §3.1.14 | consistent |
| 19 | §2.6 Link Grabber | §3.1.6, §5.1 here | consistent — add the `SELECT ALL` + `Current tab` header to §3.1.6 |
| 20, 36, 42, 44 | §2.17 Bookmarks & history | §3.1.4/5 | **gap** — "Add Bookmark" vs full "Bookmarks" and "Bookmark all tabs" are three separate entries |
| 22 | §2.5 | §3.2.2 | consistent |
| 24, 25, 26 | §2.12 Players | §3.1.25/26 | consistent |
| 27, 28, 30, 31 | §2.25 Saved pages | §3.1.8 | **gap** — "View page source with" submenu is unlisted |
| 29 | §2.25 PDF/print | — | consistent |
| 32 | §2.1 page tools | §3.2.2 | consistent |
| 33, 37, 38 | §2.1 | §3.2.2 | consistent |
| 35, 43 | §2.1 shortcuts | §3.2.3 | **gap** — "Add to Shortcuts" (43) is distinct from "Add to Homescreen" (35) |
| 39, 40, 41 | §2.21 / §2.1 per-site overrides | §3.1.14 | consistent — all three are per-site toggles |
| 45 | §2.1 / §3.1.9 Reader | §3.1.9 | consistent |
| 46 | §2.14 page customisation | §3.2.2 | **gap** — host-templated label |
| 49 | §2.14 Userscripts | §3.1.21 | consistent |
| 50, 51 | §2.22 Settings/help | §3.1.13, §3.1.29 | consistent |

### 7.1 Net additions this capture contributes

1. Menu is a **51-row single scroll** with a **pinned 6-icon header toolbar** and **51 %-width right drawer**.
2. **7 toggle rows** (8, 9, 11, 39, 40, 41, 46) — the master doc treats these as actions.
3. **Numeric badge** on the `Block Ads` icon.
4. **Two distinct exit paths** (persist tabs vs discard).
5. **Host-templated** menu label for item 46.
6. `Return to 1DM+` as an in-browser route back to the download list.
7. Tabs drawer is reached from the **address-bar count chip**, and its footer carries 5 session
   controls (power/back/home/forward/new).
8. Grabber dialog shape: `SELECT ALL` → `Current tab` header → numbered checkbox link list →
   `CANCEL`/`GRAB`.

---

## 8. Open capture items

1. The 6 header-menu icons must each be opened and captured (they duplicate back/forward/star/
   reload/settings/tabs, but the body sheet layouts are unrecorded).
2. Items 28 (`View page source with`) and 15 (QR) have sub-flows not yet captured.
3. `Settings` (50) and `About` (51) bodies belong to §8.1 of the master doc; not captured here.
4. Long-press context menus inside this page (§3.2.4) are still uncaptured.
5. Prerequisite for replay: the reference uses `1DM+ 20.0`, while the master doc's §8 targets
   `21.0` — re-run this menu capture after updating the reference build and diff the 51 rows.

## 9. Change log

- 2026-12-27 — Created from a live adb capture of 1DM+ 20.0 on motorola edge 70 pro (Android 17,
  API 37). 51 menu entries recorded verbatim with control type and observed toggle state, plus
  layout geometry, tab drawer, Grabber dialog and home-screen reference; mapped to §2/§3 of the
  master feature capture with 8 net additions and 6 open items.
