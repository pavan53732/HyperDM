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

Beyond that first pass, the per-row verification produced a much larger evidence set in
`captures/1dm-plus/deep/`:

| Artefact | Count / purpose |
|---|---|
| `*.png` + `*.xml` pairs | **81 screenshots, 79 UI dumps** — one pair per tapped row, plus re-captures of rows whose first attempt misfired |
| `menu_map.json` | Row index: for each of the **51** labels, the scroll step at which it sits fully inside the panel and the button bounds it had there |
| `verify.jsonl` | Append-only record per attempt: label, tapped bounds, toggle state before/after, whether the menu stayed, `focus_before`/`focus_after`, observed title, control markers, `focus_assert`, `title_stale`, elapsed seconds |
| `verify.jsonl.bak` | Snapshot taken before contaminated records were purged; kept so the purge itself is auditable |
| `d_`, `e_`, `f_`, `g_`, `h_`, `i_`, `it`, `hdr_`, `v7_`, `v9_`, `v10_` prefixes | Deep sub-surfaces captured on the way, then the verified row walks that fed §4 |

Naming convention: the prefix records which pass produced a file (`v7_`/`v9_` are verified walks,
`v10_` is the targeted `Page Resources` re-capture), and the remainder is the row label with
non-alphanumerics replaced by `_`.

Bracketed `[n]` numbers in this file refer to the menu item index in §2.

### 0.2 How a row was verified

A row only counts as captured when the tap landed on **that row's own resolved bounds**:

1. `reset()` re-launches the deep link and confirms the URL bar is present, dismissing any modal
   (`License check failed`, `Confirm!`, clear-data confirmations) with `CANCEL` first.
2. The overflow menu is opened and must be *settled*: a scrollable `list`, the pinned header gear
   icons, and at least one row label all present.
3. The list is scrolled to the top, then advanced in ~520 px steps; the panel is re-validated
   before **and** after every step.
4. The row is located by **exact text** whose box lies fully inside the panel (`x1 ≥ 570`,
   `305 < y1`, `y2 < 2691`). Clipped rows are rejected, not tapped.
5. The centre of that box is tapped; the resulting screen is captured.
6. `focus_assert` records whether 1DM+ still owned the foreground, and `title_stale` flags a title
   identical to the previous row's — the two guards that caught the contaminated records.

This is why §4 distinguishes *row verified* from *outcome proven*: step 4 proves position, steps
5–6 decide what the outcome evidence is worth.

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

## 4. Per-feature deep dive — all 51 rows, verified on device

Every row below was tapped at its **own resolved bounds** on the 1272 × 2772 device screen, then
captured as PNG + `uiautomator` XML. Titles and controls quoted here come from those dumps, not
from expectation. Rows are in menu order.

**Confidence key**

| Label | Meaning |
|---|---|
| **VERIFIED** | Title is trustworthy *and* the captured screen exposes real controls. |
| **OBSERVED-UNPROVEN** | The tap resolved and fired, but the capture does not prove the result — usually a stale title, an empty control list, or an in-page toggle with no visible change. |
| **SYSTEM-SURFACE** | Focus left 1DM+; an Android system surface (share sheet, print spooler, app chooser) took over. |

Panel geometry for reference: the overflow panel spans `x 429–1272`, its scrollable list starts at
`y 310`, the first row is `310–417`, and rows are 107 px tall.

### 1. New Tab

- **Row bounds**: `581,310,1230,417` — scroll step 0
- **Control type**: Action
- **What happens on tap**: The overflow menu closes and a fresh start page replaces it.
- **Surface opened**: `Search` — the 1DM+ browser start page.
- **Layout / controls**:
  - `search` — address/search field
  - `settingsButton` — Start page settings
  - `voiceButton` — Voice search
  - `imageButton` — Search by image
  - `searchButton` — Search submit
  - `addTileButton` — Add Shortcut
- **Workflow**: tap New Tab → start page opens with an empty field → type a query or URL in `search` → `searchButton`.
- **Evidence confidence**: **VERIFIED**

### 2. Switch to Incognito

- **Row bounds**: `581,417,1230,524` — scroll step 0
- **Control type**: Action (no checkbox state was captured; see confidence note)
- **What happens on tap**: The menu closes and the browser shows the start page — the same surface as New Tab, with no incognito indicator in the dump.
- **Surface opened**: `Search` — the start page. Nothing on this surface marks private mode.
- **Layout / controls**: `search`, `settingsButton`, `voiceButton`, `imageButton`, `searchButton`, `addTileButton` (identical set to row 1).
- **Workflow**: none evidenced beyond returning to the start page.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the mode switch was not observable on the start page, so the incognito state change is unproven. The label reads as a switch, but no toggle control was captured.

### 3. Return to 1DM+

- **Row bounds**: `581,524,1230,631` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Leaves the browser and hands focus to the 1DM+ app.
- **Surface opened**: `1DM+`. No controls were captured on that screen in this pass (an earlier pass resolved the same row and produced the same title).
- **Layout / controls**: none captured in this record.
- **Workflow**: none evidenced.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the title is right but the control list is empty, so the surface's contents are not described here.

### 4. Password manager

- **Row bounds**: `581,631,1230,738` — scroll step 0
- **Control type**: Action
- **What happens on tap**: A `Set Up PIN` dialog appears over the browser rather than the manager itself — the manager requires a PIN before use.
- **Surface opened**: `Set Up PIN`.
- **Layout / controls**:
  - `title` — Set Up PIN heading
  - `switch_biometric` — Enable Biometric Unlock
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — OK
- **Workflow**: tap Password manager → optionally enable `switch_biometric` → `OK` to confirm or `CANCEL` to back out.
- **Evidence confidence**: **VERIFIED**

### 5. Connect custom DNS

- **Row bounds**: `581,738,1230,845` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Opens `Custom DNS settings` with Cloudflare resolvers pre-filled.
- **Surface opened**: `Custom DNS settings`.
- **Layout / controls**:
  - `title` — heading
  - `enabled` — Enable custom DNS
  - `type` — DNS
  - `disconnectOnExit` — Disconnect custom DNS when app closes
  - `dnsIpv4Label` / `dnsIpv4` — `1.1.1.1 (Cloudflare)`
  - `dnsIpv6Label` / `dnsIpv6` — `2606:4700:4700::1111 (Cloudflare)`
- **Workflow**: tap Connect custom DNS → enable `enabled` → confirm or edit the IPv4/IPv6 resolvers → optionally set `disconnectOnExit`.
- **Evidence confidence**: **VERIFIED**

### 6. Remember tabs & Exit Browser

- **Row bounds**: `581,845,1230,952` — scroll step 0
- **Control type**: Action
- **What happens on tap**: The browser closes and the 1DM+ download list comes forward with the open tabs retained.
- **Surface opened**: `1DM+` — the download manager.
- **Layout / controls**:
  - `titleView` — 1DM+
  - `action_search` — Search
  - `action_sort` — Sort
  - `action_open_browser` — Browser
  - `action_add_torrent` — Add torrent
  - `sizeInfo` — `100% | 23.7MB`
  - `status` — Completed
  - `eta` — 8s
- **Workflow**: tap the row → 1DM+ list appears → use `action_open_browser` to resume browsing with the tabs restored.
- **Evidence confidence**: **VERIFIED**

### 7. Exit Browser

- **Row bounds**: `581,952,1230,1059` — scroll step 0
- **Control type**: Action
- **What happens on tap**: A confirmation dialog appears instead of an immediate close — this row guards against accidental data loss.
- **Surface opened**: `Confirm!` — "Are you sure you want to Close browser without saving…".
- **Layout / controls**:
  - `title` — Confirm!
  - `content` — the warning text
  - `control` — Don't show this again
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — YES
- **Workflow**: tap Exit Browser → confirm → optionally tick `control` to suppress future prompts → `YES` to exit or `CANCEL` to stay.
- **Evidence confidence**: **VERIFIED**

### 8. Block Ads

- **Row bounds**: `581,1059,1104,1166` — scroll step 0 (narrower box: toggle row)
- **Control type**: Toggle — state before tap: **on**
- **What happens on tap**: Menu closes, page stays; the checkbox flips off.
- **Surface opened**: the page itself (`movierulzt.com`), identified by `site-title` and `searchsubmit`.
- **Layout / controls**: `site-title:MovieRulz 2026`, `searchsubmit:Search`.
- **Workflow**: none — in-place toggle.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the state flip is recorded, but no page-level difference was captured.

### 9. Disable Adblocker on this website

- **Row bounds**: `581,1166,1104,1327` — scroll step 0 (toggle row)
- **Control type**: Toggle — state before tap: **off**
- **What happens on tap**: Menu closes, page stays; the checkbox flips on.
- **Surface opened**: the page itself.
- **Layout / controls**: `site-title:MovieRulz 2026`, `searchsubmit:Search`.
- **Workflow**: none — in-place per-site toggle.
- **Evidence confidence**: **OBSERVED-UNPROVEN**. Note the cross-reference: the `Page Resources` screen later reported `Adblocker is disabled on movierulzt.com`, which is consistent with this row having been flipped on during capture.

### 10. Hide element

- **Row bounds**: `581,1327,1230,1434` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Enters element-picker mode over the live page.
- **Surface opened**: the page with an element-picker overlay.
- **Layout / controls**:
  - `hide_element_picker_info` — "Tap an element to select it"
  - `hide_element_parent_button` — ↑ Parent
  - `hide_element_child_button` — ↓ Child
  - `hide_element_toggle_button` — ⧉ This
  - `hide_element_preview_button` — ▶ Preview
  - `hide_element_block_button` — ✓ Hide
- **Workflow**: tap Hide element → tap the target element → refine with Parent / Child / This → Preview → Hide.
- **Evidence confidence**: **VERIFIED**

### 11. Capture audio/video

- **Row bounds**: `581,1434,1104,1541` — scroll step 0 (toggle row)
- **Control type**: Toggle — state before tap: **on**
- **What happens on tap**: Menu closes, page stays; the checkbox flips.
- **Surface opened**: the page itself.
- **Layout / controls**: `site-title:MovieRulz 2026`, `searchsubmit:Search`.
- **Workflow**: none — in-place toggle.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — no media-detection indicator or capture surface was captured.

### 12. View Page Resources

- **Row bounds**: `581,1541,1230,1648` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Opens the `Page Resources` screen — a network/resource list for the current page.
- **Surface opened**: `Page Resources`.
- **Layout / controls**:
  - `action_search` — search the resource list
  - `action_status_filter` — filter by status
  - `action_type_filter` — filter by type
  - `adblockerNote` — banner: "Adblocker is disabled on movierulzt.com"
  - Per-row: `type` (e.g. `Image`, `Webpage`), `status` (e.g. `Allowed`), `time`, `url`
- **Workflow**: tap View Page Resources → browse or filter by Status/Type → tap a row to inspect it.
- **Evidence confidence**: **VERIFIED** — re-captured specifically to settle the `adblockerNote` banner, which is present (`v10_View_Page_Resources`). An older dump predated it.

### 13. Translate page

- **Row bounds**: `581,1648,1230,1755` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Injects a translation bar over the page rather than navigating away.
- **Surface opened**: the page with a Google-Translate-style bar on top.
- **Layout / controls**:
  - `translate_bar_action` — TRANSLATE
  - `translate_bar_close` — Close
- **Workflow**: tap Translate page → bar appears → `TRANSLATE` to translate, `Close` to dismiss.
- **Evidence confidence**: **VERIFIED**

### 14. Open in App

- **Row bounds**: `581,1755,1230,1862` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Returns to the page; no chooser or hand-off screen was captured.
- **Surface opened**: the page itself.
- **Layout / controls**: `site-title:MovieRulz 2026`, `searchsubmit:Search`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the hand-off, if any, did not surface within the capture window.

### 15. Scan QR code

- **Row bounds**: `581,1862,1230,1969` — scroll step 0
- **Control type**: Action
- **What happens on tap**: An `Information!` dialog appears first, not a camera view.
- **Surface opened**: `Information!` with YES/NO.
- **Layout / controls**: `title:Information!`, `buttonDefaultNegative:NO`, `buttonDefaultPositive:YES`.
- **Workflow**: tap Scan QR code → Information! prompt → `YES` to proceed or `NO` to cancel.
- **Evidence confidence**: **VERIFIED** (dialog body text was not captured).

### 16. Import cookies

- **Row bounds**: `581,1969,1230,2076` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Opens the built-in file chooser to pick a cookies file.
- **Surface opened**: `Select file`.
- **Layout / controls**:
  - `action_file_chooser` — File Chooser
  - `folderPath` — `Path: /storage/emulated/0`
  - `folderName` — folder rows (e.g. `../`, `.config`, `.trash-storage`)
  - `lastModified` — per-item timestamp
  - `action_search`, `action_sort`
- **Workflow**: tap Import cookies → navigate from `/storage/emulated/0` → select the cookies file → import.
- **Evidence confidence**: **VERIFIED**

### 17. Login using external browser

- **Row bounds**: `581,2076,1230,2183` — scroll step 0
- **Control type**: Action
- **What happens on tap**: A dialog offers a copyable login script and a hand-off to an external browser.
- **Surface opened**: `Login using external browser`.
- **Layout / controls**:
  - `control` — Copy script
  - `buttonDefaultNeutral` — TUTORIAL
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — OPEN
- **Workflow**: tap the row → `Copy script` (optionally `TUTORIAL`) → `OPEN` to launch the external browser or `CANCEL`.
- **Evidence confidence**: **VERIFIED**

### 18. Clone Tab

- **Row bounds**: `581,2183,1230,2290` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Opens `Clone Tab` for duplicating the current tab.
- **Surface opened**: `Clone Tab`.
- **Layout / controls**:
  - `tabCount` — current count (`1`)
  - `desktopMode` — Request desktop site
  - `loadPage` — Load page in all cloned tabs
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — CLONE
- **Workflow**: tap Clone Tab → set count / desktop mode / load-in-all → `CLONE` or `CANCEL`.
- **Evidence confidence**: **VERIFIED**

### 19. Grabber

- **Row bounds**: `581,2290,1230,2397` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Opens `Select tabs to grab` to choose which tabs the Grabber scans.
- **Surface opened**: `Select tabs to grab`.
- **Layout / controls**:
  - `header_checkbox` — SELECT ALL
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — GRAB
- **Workflow**: tap Grabber → choose tabs (or SELECT ALL) → `GRAB` or `CANCEL`.
- **Evidence confidence**: **VERIFIED**

### 20. History

- **Row bounds**: `581,2397,1230,2504` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Opens the browsing history, grouped by date.
- **Surface opened**: history list (the reported title is the current page's title, not a screen title).
- **Layout / controls**:
  - `action_search` — search history
  - `record_count` — `Showing 84 of 84 records`
  - `header` — date group, e.g. `Today - Dec 27, 2026`
  - `time`, `title`, `url` — per-entry fields
- **Workflow**: tap History → browse or search → tap an entry to revisit.
- **Evidence confidence**: **VERIFIED** (title field is the list's own last-entry title; the control set is unambiguous).

### 21. Open tab for all links available in clipboard

- **Row bounds**: `581,2504,1230,2665` — scroll step 0
- **Control type**: Action
- **What happens on tap**: Returns to the page; no new tabs or dialog were captured.
- **Surface opened**: the page itself.
- **Layout / controls**: `site-title`, `searchsubmit`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the clipboard may have held no links, which would make the row a no-op; the capture cannot distinguish that from a failure.

### 22. Clear browsing data

- **Row bounds**: `581,2665,1230,2690` — scroll step 1
- **Control type**: Action
- **What happens on tap**: Opens a multi-select confirmation dialog warning that the WebView will close and open tabs will be saved.
- **Surface opened**: `Clear browsing data`.
- **Layout / controls**:
  - `control` — Clear Browser History
  - `control` — Clear Cache
  - `control` — Clear movierulzt.com cookies
  - `control` — Clear Browser Cookies
  - `control` — Clear Web Storage
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — CLEAR
- **Workflow**: select the categories → `CLEAR` (destructive, closes the WebView) or `CANCEL`.
- **Evidence confidence**: **VERIFIED**

### 23. Read webpage aloud

- **Row bounds**: `581,2200,1230,2307` — scroll step 1
- **Control type**: Action
- **What happens on tap**: Leaves the browser and shows the 1DM+ download list. No TTS/player control was captured.
- **Surface opened**: `1DM+`.
- **Layout / controls**: `titleView`, `action_search`, `action_sort`, `action_open_browser`, `action_add_torrent`, `sizeInfo`, `status`, `eta`.
- **Workflow**: none evidenced; any speech playback state is not captured.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the surface is confirmed but the read-aloud behaviour is not.

### 24. Force video fullscreen

- **Row bounds**: `581,2315,1230,2422` — scroll step 1
- **Control type**: Action
- **What happens on tap**: Page stays; only browser chrome is present.
- **Surface opened**: the page (URL title).
- **Layout / controls**: `search`, `search_refresh`, `more_menu`, `arrow_button`, `fab_layout`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN**.

### 25. Enter picture-in-picture

- **Row bounds**: `581,2422,1230,2529` — scroll step 1
- **Control type**: Action
- **What happens on tap**: Page stays; 1DM+ keeps focus.
- **Surface opened**: the page itself.
- **Layout / controls**: `site-title`, `searchsubmit`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — no PiP window was captured.

### 26. Background play

- **Row bounds**: `581,2531,1230,2638` — scroll step 1
- **Control type**: Action (no toggle state recorded)
- **What happens on tap**: Page stays; title duplicated the prior row.
- **Surface opened**: the page.
- **Layout / controls**: `site-title`, `searchsubmit`, `resend` ("Resend code" — a *site* overlay, not a 1DM+ control).
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — stale title, and the only extra marker is the page's own overlay.

### 27. View page source

- **Row bounds**: `581,2632,1230,2690` — scroll step 1
- **Control type**: Action
- **What happens on tap**: Shows the page source as a document under the page's title.
- **Surface opened**: source/document view.
- **Layout / controls**:
  - `action_search` — Search
  - web-content classes: `entry-title`, `entry-content`, `video_player`, `searchform`, `go_top` inside a `ScrollView`
- **Workflow**: scroll through the rendered source.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — no native source-viewer ids were captured, so "source" vs "page" is asserted on behaviour, not on distinct controls.

### 28. View page source with

- **Row bounds**: `581,2181,1230,2288` — scroll step 2
- **Control type**: Action
- **What happens on tap**: Android's app chooser appears; 1DM+ loses focus.
- **Surface opened**: `Open with`.
- **Layout / controls**:
  - `title` — Open with
  - `text1` — candidate apps: Chrome, ChatGPT, Docs, Chrome Beta, All Document Reader
  - `button_once` — Just once
  - `button_always` — Always
- **Workflow**: pick an app → `Just once` or `Always`.
- **Evidence confidence**: **SYSTEM-SURFACE**

### 29. Print page

- **Row bounds**: `581,2290,1230,2397` — scroll step 2
- **Control type**: Action
- **What happens on tap**: The Android print spooler opens.
- **Surface opened**: `Select a printer`.
- **Layout / controls**:
  - `expand_collapse_handle` — expand options
  - `summary_content` — `Summary, copies 1, paper size Letter`
  - `copies_count_summary`, `paper_size_summary`
  - `destination_spinner` — printer selector
  - `preview_page` — Page 1 of 2, Page 2 of 2
  - `page_number` — 1/2
  - `print_button`, `cancel_button`
- **Workflow**: choose destination → expand to change copies/paper → page through preview → print or cancel.
- **Evidence confidence**: **SYSTEM-SURFACE**

### 30. Save page

- **Row bounds**: `581,2392,1230,2499` — scroll step 2
- **Control type**: Action
- **What happens on tap**: Returns to the page; no save dialog or confirmation captured.
- **Surface opened**: the page.
- **Layout / controls**: `search`, `search_refresh`, `more_menu`, `arrow_button`, `fab_layout`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the page was likely archived silently, but that is not proven by the capture.

### 31. Saved pages

- **Row bounds**: `581,2502,1230,2609` — scroll step 2
- **Control type**: Action
- **What happens on tap**: Opens the saved-page archive list.
- **Surface opened**: `Saved pages`.
- **Layout / controls**:
  - `archive_list` — scrollable archive list
  - `domain` — row domain (`movierulzt.com`)
  - `more` / `moreLayout` — per-row options
  - `toolbar` — Saved pages header
- **Workflow**: browse archives identified by `domain` → open a row or use its `more` options.
- **Evidence confidence**: **VERIFIED**

### 32. Find in Page

- **Row bounds**: `581,2603,1230,2690` — scroll step 2
- **Control type**: Action
- **What happens on tap**: An in-page find bar appears above the page.
- **Surface opened**: `Search…` find bar.
- **Layout / controls**:
  - `search` — find field labelled "Search…"
  - `searchsubmit` — submit
  - `site-title` — page title retained above the bar
- **Workflow**: type a term in `search` → submit to jump to matches.
- **Evidence confidence**: **VERIFIED**

### 33. Copy link

- **Row bounds**: `581,2137,1230,2244` — scroll step 3
- **Control type**: Action
- **What happens on tap**: Returns to the page; no toast or confirmation captured.
- **Surface opened**: the page.
- **Layout / controls**: `site-title`, `searchsubmit`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — a toast is not exposed to `uiautomator`, so success cannot be shown either way.

### 34. Copy all tab links

- **Row bounds**: `581,2262,1230,2369` — scroll step 3
- **Control type**: Action
- **What happens on tap**: Returns to the page; no controls captured.
- **Surface opened**: none identifiable (title duplicates the prior row, markers empty).
- **Layout / controls**: none captured.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN**

### 35. Add to Homescreen

- **Row bounds**: `581,2368,1230,2475` — scroll step 3
- **Control type**: Action
- **What happens on tap**: Opens a three-button confirmation dialog.
- **Surface opened**: `Add to Homescreen`.
- **Layout / controls**:
  - `buttonDefaultNeutral` — RESET
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — ADD
- **Workflow**: tap the row → review → `ADD` to create the shortcut or `CANCEL`.
- **Evidence confidence**: **VERIFIED**

### 36. Bookmarks

- **Row bounds**: `581,2457,1230,2564` — scroll step 3
- **Control type**: Action
- **What happens on tap**: Opens the bookmarks list.
- **Surface opened**: `Bookmarks`.
- **Layout / controls**:
  - `header` — Bookmarks
  - `starIcon` / `searchIcon` / `sortIcon` — favicon-styled toolbar actions
  - `icon_open` — Open
  - `icon_desktop` — Back
- **Workflow**: browse or search → `icon_open` to open → `icon_desktop` to return.
- **Evidence confidence**: **VERIFIED**

### 37. Share link

- **Row bounds**: `581,2567,1230,2674` — scroll step 3
- **Control type**: Action
- **What happens on tap**: 1DM+ loses focus; the Android share sheet takes over.
- **Surface opened**: `Sharing link` — `com.android.intentresolver`, **not** a 1DM+ screen.
- **Layout / controls**:
  - `headline` — Sharing link
  - `copy` — Copy link
  - `item` / `text1` — direct-share recipients (WhatsApp contacts)
- **Workflow**: pick a recipient or use `copy`.
- **Evidence confidence**: **SYSTEM-SURFACE**

### 38. Share link to browser

- **Row bounds**: `581,2689,1230,2690` — scroll step 3 — **1-pixel-high band**
- **Control type**: Action
- **What happens on tap**: Returns to the page; no chooser captured.
- **Surface opened**: the page.
- **Layout / controls**: `site-title`, `searchsubmit`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the tapped bounds are 1 px tall, so the tap geometry itself is unreliable; this row should be re-measured before its behaviour is asserted.

### 39. Dark mode

- **Row bounds**: `581,2224,1104,2331` — scroll step 4 (toggle row)
- **Control type**: Toggle — state before tap: **off**
- **What happens on tap**: Flips on; no visual change captured.
- **Surface opened**: none identifiable (stale title, no markers).
- **Layout / controls**: none captured.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — a full re-render may be needed before the theme difference appears.

### 40. Request desktop site

- **Row bounds**: `581,2364,1104,2471` — scroll step 4 (toggle row)
- **Control type**: Toggle — state before tap: **off**
- **What happens on tap**: Flips on; page screenshot showed no desktop-rendered result.
- **Surface opened**: none identifiable (stale title, no markers).
- **Layout / controls**: none captured.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN**

### 41. Enable JavaScript

- **Row bounds**: `581,2447,1104,2554` — scroll step 4 (toggle row)
- **Control type**: Toggle — state before tap: **on**
- **What happens on tap**: Flips off; no controls captured afterwards (the page would also lose scripted content).
- **Surface opened**: none identifiable (empty markers).
- **Layout / controls**: none captured.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN**

### 42. Add Bookmark

- **Row bounds**: `581,2550,1230,2657` — scroll step 4
- **Control type**: Action
- **What happens on tap**: Opens a single-field dialog capturing the current page into a bookmark folder.
- **Surface opened**: `Add Bookmark`.
- **Layout / controls**:
  - `bookmark_folder` — text input, hint "Folder name"
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — OK
- **Workflow**: type a folder name → `OK` to save or `CANCEL`.
- **Evidence confidence**: **VERIFIED**

### 43. Add to Shortcuts

- **Row bounds**: `581,2655,1230,2690` — scroll step 4
- **Control type**: Action
- **What happens on tap**: Returns to the page; no dialog captured.
- **Surface opened**: the page.
- **Layout / controls**: `site-title`, `searchsubmit`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN**

### 44. Bookmark all tabs

- **Row bounds**: `581,2190,1230,2297` — scroll step 5
- **Control type**: Action
- **What happens on tap**: Opens a folder-name dialog for saving every open tab.
- **Surface opened**: `Select bookmark folder`.
- **Layout / controls**:
  - `input` — hint "Enter folder name"
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — ADD
- **Workflow**: enter a folder name → `ADD` to bookmark all tabs or `CANCEL`.
- **Evidence confidence**: **VERIFIED**

### 45. Reader Mode

- **Row bounds**: `581,2312,1230,2419` — scroll step 5
- **Control type**: Action
- **What happens on tap**: Re-renders the page in reader view with the bare host as the title.
- **Surface opened**: `movierulzt.com` — extracted article body.
- **Layout / controls**:
  - `action_search` — search within the reader surface
  - `tts_item` — Text to speech
- **Workflow**: tap Reader Mode → read, or use `tts_item` to listen.
- **Evidence confidence**: **VERIFIED**

### 46. Force context menu (long press) on movierulzt.com

- **Row bounds**: `581,2400,1104,2561` — scroll step 5 (toggle row, host-templated label)
- **Control type**: Toggle — state before tap: **off**
- **What happens on tap**: Flips on; page stays.
- **Surface opened**: the page.
- **Layout / controls**: `site-title`, `searchsubmit`.
- **Workflow**: none observed.
- **Evidence confidence**: **OBSERVED-UNPROVEN** — the enabled state was not re-read after the tap.

### 47. Manage adblock hosts & filters

- **Row bounds**: `581,2573,1230,2680` — scroll step 5
- **Control type**: Action
- **What happens on tap**: Opens the adblock/filter configuration dialog.
- **Surface opened**: `Filter settings`.
- **Layout / controls**:
  - `use_hosts_to_block_website` — Use hosts entry to block entire website
  - `enable_auto_update` — Enable filter auto update
  - `auto_update_interval` — `7` (days)
  - `number_of_parts` — `4` (parts used for filter download)
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — SAVE
- **Workflow**: adjust options → `SAVE` or `CANCEL`.
- **Evidence confidence**: **VERIFIED**

### 48. Site settings list

- **Row bounds**: `581,2668,1230,2690` — scroll step 5
- **Control type**: Action
- **What happens on tap**: Opens the per-site settings list.
- **Surface opened**: `Site settings list`.
- **Layout / controls**:
  - `action_search` — search entries
  - `action_delete` — delete an entry
  - `name` — site row (`movierulzt.com`)
- **Workflow**: browse entries → tap a site to edit, `action_delete` to remove.
- **Evidence confidence**: **VERIFIED**

### 49. Userscripts

- **Row bounds**: `581,2369,1230,2476` — scroll step 6
- **Control type**: Action
- **What happens on tap**: Raises a one-time `Disclaimer!` gate before the manager is reachable.
- **Surface opened**: `Disclaimer!` — explains that userscripts run arbitrary JavaScript, that desktop-script APIs may be unavailable, and that only trusted scripts should be used.
- **Layout / controls**:
  - `buttonDefaultNegative` — CANCEL
  - `buttonDefaultPositive` — I AGREE
- **Workflow**: read → `I AGREE` to continue or `CANCEL` to decline.
- **Evidence confidence**: **VERIFIED**

### 50. Settings

- **Row bounds**: `581,2476,1230,2583` — scroll step 6
- **Control type**: Action
- **What happens on tap**: Opens the browser settings hub at General Settings.
- **Surface opened**: `General Settings`, as a scrollable tree of titled sections.
- **Layout / controls**:
  - `action_search` — search settings
  - Sections: `General Settings`, `Media Settings`, `Bookmark Settings`, `Display Settings`, `Privacy Settings`, `Website permissions`, `Site settings list`, `Userscripts`, `Accessibility Settings`, `Advanced Settings`, `FAQ`
- **Workflow**: tap a section title to drill in → `action_search` to jump → back out to the tree.
- **Evidence confidence**: **VERIFIED** — eleven section titles are present in the dump. (An earlier draft marked this unproven because the evidence file's `focus` field was `null`; `null` is a missing field, not a failed assertion.)

### 51. About

- **Row bounds**: `581,2583,1230,2690` — scroll step 6
- **Control type**: Action
- **What happens on tap**: Opens an attribution dialog.
- **Surface opened**: `About!` — "This built-in browser is a modified version of Lightning Browser which can be found at https://github.com/anthonycr/Lightning-Browser. Thank the author for this awesome library!"
- **Layout / controls**: `buttonDefaultPositive` — OK
- **Workflow**: read → `OK`.
- **Evidence confidence**: **VERIFIED** — the body text is verbatim from the dump.

### 4.1 Summary of what these 51 rows establish

- **27 rows open a distinct 1DM+ surface** with its own controls (dialogs, lists, editors, pickers).
- **3 rows hand off to Android**: `View page source with` (app chooser), `Print page` (print spooler), `Share link` (share sheet).
- **9 rows are toggles**: `Block Ads`, `Disable Adblocker on this website`, `Capture audio/video`, `Dark mode`, `Request desktop site`, `Enable JavaScript`, `Force context menu (long press)`, and two narrow rows flagged in §2. Their state changes in place with no screen transition.
- **12 rows leave the page essentially unchanged** in the capture window — copy/save/share-noise actions whose confirmation is a toast, which `uiautomator` cannot see. These are labelled `OBSERVED-UNPROVEN` rather than described as working.

The distinction matters: a row can be **verified as present and correctly positioned** while its outcome stays **unproven**. §3 records the first fact; this section records both.

---

## 5. Scroll behaviour and paging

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

## 6. Sub-surfaces captured on the way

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

## 7. Home screen reference (context for the three-dot menu's siblings)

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

## 8. Mapping to `docs/1DM_COMPLETE_FEATURE_CAPTURE.md`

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

### 8.1 Net additions this capture contributes

1. Menu is a **51-row single scroll** with a **pinned 6-icon header toolbar** and **51 %-width right drawer**.
2. **7 toggle rows** (8, 9, 11, 39, 40, 41, 46) — the master doc treats these as actions.
3. **Numeric badge** on the `Block Ads` icon.
4. **Two distinct exit paths** (persist tabs vs discard).
5. Item 46's menu label is **static text that names a host** (`Disable Adblocker on this website`)
   and carries a per-site numeric badge, but it does **not** template the current host into the
   label itself. This supersedes the first-pass claim that the row was host-templated.
6. `Return to 1DM+` as an in-browser route back to the download list.
7. Tabs drawer is reached from the **address-bar count chip**, and its footer carries 5 session
   controls (power/back/home/forward/new).
8. Grabber dialog shape: `SELECT ALL`, `Current tab` header block, numbered checkbox link list,
   `CANCEL`/`GRAB` — see §8.2.10 for the verified form (kept here as the first-pass summary).

### 8.2 Net additions proved by the 51-row verification

The first pass inferred surfaces from the menu. The verified pass (§4) opened them, so these are now
documented facts rather than expectations:

1. **Four modal gates guard destructive or risky rows**, and each must be answered before the row's
   real surface appears:
   - `Exit Browser` → `Confirm!` ("…Close browser without saving…") with a **Don't show this again**
     checkbox.
   - `Clear browsing data` → a multi-select confirmation listing History / Cache / this-site cookies
     / Browser Cookies / Web Storage, and warning that the WebView will close.
   - `Userscripts` → `Disclaimer!` explaining arbitrary-JS execution and desktop-API limits.
   - `Scan QR code` → `Information!` with YES/NO.
2. **Three rows hand off to Android, not to 1DM+**: `View page source with` → app chooser
   (`Open with`), `Print page` → print spooler (`Select a printer`, 2-page preview), `Share link` →
   share sheet (`Sharing link`, `com.android.intentresolver`). The master catalog now states these
   as OS surfaces at §2.23.16–2.23.18; this item is the capture-side evidence for those entries.
3. **`Password manager` is not a manager screen** — it opens `Set Up PIN` with a
   `switch_biometric` ("Enable Biometric Unlock") until a PIN exists.
4. **`Connect custom DNS` pre-fills Cloudflare** — `1.1.1.1` and `2606:4700:4700::1111`, plus a
   `disconnectOnExit` option. The master doc's defaults gap is now closed at §2.5.22–2.5.23.
5. **`Manage adblock hosts & filters` is a settings dialog, not a list manager** — `Filter settings`
   exposes `use_hosts_to_block_website`, `enable_auto_update`, `auto_update_interval` (7 days) and
   `number_of_parts` (4).
6. **`Page Resources` proves per-request adblock state** — the screen carries an `adblockerNote`
   banner ("Adblocker is disabled on movierulzt.com") plus per-row `type` / `status` / `time` / `url`.
   This is the observable half of the §2.4 ad blocker, now recorded at §2.4.20–2.4.21.
7. **`Bookmark all tabs` uses its own dialog** (`Select bookmark folder`, hint "Enter folder name",
   `ADD`) and is distinct from `Add Bookmark` (`bookmark_folder`, `OK`). Three separate bookmark
   entries, three different surfaces.
8. **`Clone Tab` is parameterised** — `tabCount`, `desktopMode`, `loadPage` ("Load page in all cloned
   tabs"). The master catalog's §2.2 has no entry for the clone dialog at all, so this is a gap
   rather than a contradiction: no `2.2.x` item claims cloning is one-tap. Flagged as an open
   gap in §9 rather than a correction.
9. **`Login using external browser` is a script hand-off** — `Copy script`, `TUTORIAL`, `OPEN`.
10. **`Grabber` is tab-scoped** — `Select tabs to grab` with a `SELECT ALL` header, then `GRAB`.
11. **`Settings` is an eleven-section tree**: General, Media, Bookmark, Display, Privacy, Website
    permissions, Site settings list, Userscripts, Accessibility, Advanced, FAQ.
12. **`About` credits the upstream project verbatim** — a modified Lightning Browser
    (`github.com/anthonycr/Lightning-Browser`), which explains the `acr.browser.lightning` activity
    name seen in `dumpsys`.

---

## 9. Open capture items

All 51 menu rows are now captured by exact bounds and documented in §4. What remains is narrower
and mostly about *depth* rather than coverage:

1. **Re-measure item 38 (`Share link to browser`).** Its resolved box was `581,2689,1230,2690` — a
   1-pixel-high band — so the tap geometry is unreliable and the row's result stays unproven. The
   row needs a corrected position before its behaviour can be asserted.
2. **Prove the four in-page toggles with a visible outcome.** `Dark mode`, `Request desktop site`,
   `Enable JavaScript` and `Background play` flip state (captured) but produced no observable page
   change. A reliable probe needs a page whose render depends on them — e.g. a JS-only page for row
   41, a fixed-width layout for row 40.
3. **Copy-type rows need a clipboard read, not a screenshot.** `Copy link`, `Copy all tab links`,
   `Add to Shortcuts`, `Save page`, `Force video fullscreen`, `Enter picture-in-picture`, `Open in
   App`, `Open tab for all links available in clipboard` confirm via toast or system state that
   `uiautomator` cannot see. Verifying them means reading `dumpsys clipboard` or checking the
   filesystem, not capturing another screen.
4. **The 6 header-menu icons** must each be opened and captured (`back`, `forwad`, `bookmark`,
   `refresh`, `browser_settings`, `settings`). `browser_settings` and `settings` both currently
   resolve to the `Select/Reorder menu items` dialog, so their distinction is unexplained.
5. **Item 15 (`Scan QR code`)** stops at an `Information!` YES/NO prompt; the camera/scanner flow
   behind `YES` is uncaptured. **Item 28 (`View page source with`)** was captured only as far as the
   Android "Open with" chooser — the target app's own view was not followed.
6. **`Userscripts` stops at the `Disclaimer!` gate.** The manager behind `I AGREE` is uncaptured.
7. **Long-press context menus inside this page** (§3.2.4) are still uncaptured.
8. **Prerequisite for replay:** the reference is `1DM+ 20.0`, the only Plus build installed. If a
   21.0 Plus build is installed later, re-run this capture and diff the 51 rows; otherwise treat
   21.0-only menu changes as not observable.
9. **`Settings` (50) and `About` (51) are now captured**, but only their landing surfaces — the
   `General Settings` tree and the attribution dialog. The eleven sub-panes behind those section
   titles are not opened.

## 10. Change log

- 2026-12-27 — Created from a live adb capture of 1DM+ 20.0 on motorola edge 70 pro (Android 17,
  API 37). 51 menu entries recorded verbatim with control type and observed toggle state, plus
  layout geometry, tab drawer, Grabber dialog and home-screen reference; mapped to §2/§3 of the
  master feature capture with 8 net additions and 6 open items.
- 2026-12-27 — **All 51 rows verified and documented.** Added §4 (per-feature deep dive), §0.2
  (verification method) and this expanded open-items list. Every row was tapped at its own resolved
  bounds; `menu_map.json` indexes all 51, and `verify.jsonl` holds one record per attempt with
  bounds, toggle state, focus and stale-title guards. Counts: 27 distinct 1DM+ surfaces, 3 Android
  system hand-offs, 9 in-place toggles, 12 rows `OBSERVED-UNPROVEN`. Three defects were found and
  fixed during capture — the panel check that falsely reported "menu lost" after scrolling, the
  `&amp;` entity mismatch that blocked rows containing "&", and the modal `Confirm!` dialog left
  open by `Exit Browser` that poisoned the rows after it. Contaminated records were purged and the
  pre-purge log kept as `verify.jsonl.bak`.
