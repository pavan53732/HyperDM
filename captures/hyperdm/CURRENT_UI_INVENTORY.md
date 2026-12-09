# HyperDM Current Compose UI Inventory

- **Repo:** `C:\Users\pavan\PROJECTS\HyperDM` (branch `main`, HEAD `aceddb5`, large uncommitted working tree)
- **Method:** read-only static analysis of `app/src/main/kotlin/com/hyperdm/app` plus `MainActivity.kt`, the theme, resources, manifest, and the foreground-service notification. No adb, no Gradle, no code changes.
- **Scope read:** 9 Kotlin UI files, roughly 2,318 lines and 33 `@Composable` functions at the latest read.
- **Snapshot:** 2026-12-09 23:58 IST. Four files were being modified by another process while this inventory was taken (`BrowserScreen.kt` 23:55:10, `MainActivity.kt` 23:44:45, `DownloadsScreen.kt` 23:41:20, `HyperDMTheme.kt` 23:39:35) and were re-read at their latest content. `DownloadsScreen.kt` grew from 153 to 338 lines and `BrowserScreen.kt` from 256 to 293 lines during the read. Line numbers below match the latest content read; they can drift if editing continues.

## Screen count

**6 primary UI surfaces** = 5 navigation destinations (Browser, Tabs, Downloads, Settings/AI ranking, Manage) + 1 modal (Download sheet). In addition, **4 protection components are defined but not referenced by any screen** (dead UI), and 1 system surface (download foreground notification) exists outside Compose.

| # | Surface | Entry point | File:line | ViewModel |
|---|---|---|---|---|
| 1 | Browser | route `browser` (start destination) | `browser/BrowserScreen.kt:53` | `BrowserViewModel` (Hilt) |
| 2 | Tab switcher | route `tabs`, opened from Browser top bar only | `tabs/TabSwitcherScreen.kt:59` | `TabsViewModel` (Hilt) |
| 3 | Downloads | route `downloads` | `downloads/DownloadsScreen.kt:80` | `DownloadsViewModel` (Hilt) |
| 4 | AI ranking ("Settings") | route `settings/ai-ranking` | `settings/ai/AiRankingScreen.kt:46` | `AiRankingViewModel` (Hilt) |
| 5 | Manage | route `manage` | `manage/ManageScreens.kt:41` | `ManageViewModel` (manually constructed) |
| 6 | Download sheet | modal over Browser | `downloads/DownloadSheetUi.kt:45` | state from `BrowserViewModel` |
| - | Protection chip/panel/notice | **not wired** | `protection/ProtectionUi.kt:48,120,165,198` | none |
| - | Download notification | foreground service | `downloads/DownloadForegroundService.kt:118-142` | `DownloadQueue` + repository |

`docs/PROJECT_PLAN.md:103` states the intended primary screens: "Browser, native download sheet, downloads, and settings". There is no Settings hub screen; the Settings bottom-nav item goes straight to AI ranking.

---

## 1. App shell and navigation

**File:** `MainActivity.kt:108-166` (`AppNav`), hosted by `HyperDMTheme` from `MainActivity.kt:52-57`. Edge-to-edge is enabled at `MainActivity.kt:47`.

### Structure

- `Scaffold` with a `NavigationBar` bottom bar (`:110-138`).
- Four `NavigationBarItem`s (`:113-136`), in order: Browser (`Home` icon), Downloads (`Download`), Settings (`Settings`), Manage (`Star`).
- `NavHost` (`:140-164`) padded with the Scaffold `PaddingValues` (`:143`); routes: `browser` (`:145`), `tabs` (`:149`), `downloads` (`:153`), `settings/ai-ranking` (`:157`), `manage` (`:160`).

### Strengths

- Simple, flat graph; each destination gets its ViewModel via `hiltViewModel()` (Manage is the exception, `:161`).
- The bottom bar gives one-tap access to the four main areas.
- `enableEdgeToEdge()` is now called, which is the right foundation for full-bleed browser content.

### Weaknesses

- **No selected state:** every `NavigationBarItem` hardcodes `selected = false` (`:114,120,126,132`). The bar never indicates where the user is.
- **Back-stack duplication:** `navigate(route) { popUpTo(route) }` does not clear the stack when the route is not on it and does not dedupe the current route, so repeated taps push duplicate destination instances (no `launchSingleTop`, no `saveState/restoreState`).
- **Misleading information architecture:** "Settings" opens AI ranking directly; there is no settings list. "Manage" uses a `Star` icon (bookmark semantics) while the screen also holds history, private mode, import and site controls.
- **Tabs is not a top-level destination** and is only reachable from a text button inside the Browser toolbar.
- **Incoming links are not routed:** the manifest declares a `VIEW` filter for `http`/`https` (`app/src/main/AndroidManifest.xml:37-43`), but `handleSendIntent` (`MainActivity.kt:82-86`) only handles `ACTION_SEND` `text/plain` and nothing reads `intent.data`.
- Shared text is accepted into in-memory `PendingShare` but is only surfaced when the Manage → Import/Share section is composed; otherwise it is silently ignored.
- `onNewIntent` does not call `setIntent(intent)` before handling.
- The bottom bar stays visible on the Browser and Tab switcher, reducing the GeckoView viewport and unlike the 1DM browser.

### Redesign proposal (shell)

- Keep four bottom destinations, but make Downloads the home/start destination (1DM opens on the download manager), give the bar a real selected state driven by `navController.currentBackStackEntryAsState()`, and use `launchSingleTop` + `saveState/restoreState`.
- Add a real `SettingsScreen` hub (General, Downloads, Browser, Protection, AI ranking, About) and make AI ranking a child route with a back arrow.
- Hide the bottom bar on Browser and Tabs (full-screen browser, as in 1DM) or auto-hide on scroll.
- Route `VIEW` intents into the Browser.
- Files: `MainActivity.kt`, new `settings/SettingsScreen.kt`, `settings/ai/AiRankingScreen.kt`.

---

## 2. Design system and theme

**File:** `ui/theme/HyperDMTheme.kt` (111 lines).

### Current state

- M3 `MaterialTheme` wrapper (`:100-111`) with a custom light scheme (`:24-49`) and dark scheme (`:51-76`): violet primary `#5B3FD9`, teal secondary, amber tertiary; full container/outline roles.
- Custom `Shapes` (`:78-84`, 6/10/14/20/28 dp) and `Typography` (`:86-98`): default `Typography()` with semibold titles/labels and a 13sp/18sp `bodySmall`.
- XML themes: `res/values/themes.xml` uses `android:Theme.Material.Light.NoActionBar`; `res/values-night/themes.xml` uses `android:Theme.Material.NoActionBar`. Both set `windowBackground` to `@color/background`.
- `res/values/colors.xml` still holds the old template palette (`#6200EE` primary, `#03DAC6` secondary, white background) and has **no night variant**, so the night XML theme references a white `@color/background` (white flash before Compose draws in dark mode).
- `res/values/strings.xml` has 11 template strings (`navigation_drawer_open`, `welcome_to_hyperdm`, …); Compose screens never use them.
- No `@Preview` composables exist anywhere in `app/src`.

### Strengths

- The Compose palette is coherent and dark-mode aware; shapes give a consistent rounded language.
- Typography raises title/label weight without adding a custom font dependency.

### Weaknesses

- **No semantic status colors.** Screens overload `tertiaryContainer` for guard banners, "video ready" and "protection relaxed"; `secondaryContainer` for the browser title strip, the selected tab row and sheet quality selection; `error` for failure text. There is no success/warning/info role.
- **No shared component library.** Each screen re-implements badges, rows, empty states and dividers; both `Divider` (deprecated; `ManageScreens.kt:102,147,172,216,232,302`) and `HorizontalDivider` are used.
- **All user-visible text is hardcoded English** in Kotlin (e.g. `BrowserScreen.kt:95`, `DownloadsScreen.kt:107`), so no localization or string review is possible.
- **Spacing is ad hoc:** 2, 4, 6, 8, 10, 12, 14 and 16 dp are all used as page/row paddings across screens with no scale.
- **No icon/illustration system:** Material icons only; empty states and rows use generic glyphs.
- **Dark XML resources lag the Compose theme** (white window background at night).
- No dynamic color option, no elevation/tone policy, no motion specification.

### Redesign proposal

- Keep the violet/teal identity; add semantic roles (success, warning, info, plus their containers) via a small `HyperDesignTokens` object, and stop using one container color for unrelated meanings.
- Add a spacing scale (4/8/12/16/24), a list-row/typography contract (title, secondary, meta), shared composables (`StatusBadge`, `EmptyState`, `SectionHeader`, `DownloadRow`, `Banner`), night `colors.xml`, and move strings into resources.
- Files: `HyperDMTheme.kt`, `res/values/colors.xml`, `res/values-night/`, `res/values/themes.xml`, `res/values/strings.xml`, new `ui/components/*.kt`.

---

## 3. Browser screen

**File:** `browser/BrowserScreen.kt:53` (`BrowserScreen`), route `browser` (`MainActivity.kt:145`), `BrowserViewModel` (`BrowserViewModel.kt`).

### Navigation

- Entry: app start destination.
- Exit: tab-count `AssistChip` → `tabs` route (`BrowserScreen.kt:249-255`); download sheet modal (`:183-196`).
- No route to settings/manage/history from inside the browser.

### Layout structure

```
Scaffold(snackbarHost only; no top/bottom bar)             :98
└─ Column                                                :99-181
   ├─ BrowserToolbar (Surface)                            :100-111, :204-258
   │  └─ Row: Back(40dp) Forward(40dp) Reload(40dp)
   │          OutlinedTextField (weight 1f, pill, IME Go, trailing Go)
   │          Download(40dp)  AssistChip "tabCount"       :217-256
   ├─ LinearProgressIndicator (LOADING)                    :112-117
   ├─ GuardBanner (redirect held)                          :118-125
   ├─ GuardBanner (external app launch)                    :126-133
   ├─ VideoReadyBanner                                    :134-142
   ├─ Surface(errorContainer) error text + Retry           :143-158
   └─ Box: GeckoView via AndroidView, or centered status   :159-179
└─ DownloadSheetContent (if sheetOpen)                    :183-196
```

**Components used:** `Scaffold`, `Surface`, `Row`, `OutlinedTextField`, `IconButton`, `Icon`, `AssistChip`, `LinearProgressIndicator`, `TextButton`, `SnackbarHost`, `AndroidView` (`GeckoView`), `DownloadSheetContent`, `VideoReadyBanner`, local `GuardBanner` (`:265-285`).

### Strengths

- **One compact toolbar** (`:204-258`) with no duplicate URL row; submission works from the field through both IME Go (`:238-239`) and the trailing Go icon (`:240-244`).
- The address pill uses `weight(1f)` so it absorbs the remaining width, is prefilled with the selected tab's URL while the user is not typing (`:101`), and is cleared when the selected tab changes (`:83-86`). The tab count is a chip and the download icon's content description carries a count.
- Loading progress, an `errorContainer` banner with Retry (`:143-158`), and clearer empty/status copy ("Open a tab to start browsing." vs "Preparing tab…", `:162-166`).
- Guard banners disclose only the destination host and require an explicit Open/Dismiss decision; the video-ready banner feeds the sheet.
- `normalize()` (`:287-292`) gives a reasonable search-vs-URL heuristic; snackbar reports tab-limit and renderer-crash events (`:87-96`).

### Weaknesses

- **No enabled state for Back/Forward/Reload** (`:221-229`); they always look actionable, even at history edges.
- **No site security indicator** in the address pill (no lock/scheme emphasis) and no label or content description beyond the placeholder; focusing the field does not select the URL for quick replacement.
- **Still crowded at phone width:** four 40 dp icon buttons plus the tab chip leave roughly 110-130 dp for the address field at 360 dp.
- **No overflow menu** (bookmarks, share, find in page, desktop site, history, settings, protection).
- **Protection UI is not connected.** `ProtectionPanel`, `ApprovalChip`, `QuietBlockedNotice` and `ProtectionRelaxedIndicator` are never composed; only the guard banners are live.
- **Up to three banners can stack** above the page, pushing GeckoView down.
- **No page title, private-mode indicator/toggle, new-tab button, or tab strip** in the chrome.
- The tab chip label is just the number (`:251`) - "3" rather than "3 tabs" for screen readers.
- No keyboard-focus clearing after submit.
- Debug-only fixture navigation on start (`:74-82`).

### Redesign proposal

- Keep: the single compact toolbar, guard-banner redaction, the error banner, video-ready banner, and sheet wiring.
- Borrow 1DM's browser toolbar (`captures/1dm/15-browser-ui.png`) for the overall shape and add its overflow menu; add a shield/protection icon opening `ProtectionPanel`, a site/security indicator in the pill, and a descriptive tab chip label.
- Replace: always-enabled history buttons (add enabled state or move back/forward into a compact row/overflow).
- Files: `BrowserScreen.kt`, `BrowserViewModel.kt` (expose current URL, can-go-back/forward, protection state), `protection/ProtectionUi.kt`.

---

## 4. Tab switcher

**File:** `tabs/TabSwitcherScreen.kt:59`, route `tabs` (`MainActivity.kt:149`), `TabsViewModel` (`TabsViewModel.kt:21`).

### Navigation

- Entry: Browser "Tabs (n)" button (`BrowserScreen.kt:118`).
- Exit: Back arrow `onBack = popBackStack` (`TabSwitcherScreen.kt:73-75`) or selecting a row, which also calls `onBack()` (`:131-134`).

### Layout structure

```
Scaffold
└─ TopAppBar: back | "Tabs (n)" | "Free memory", "Close all"    :70-90
└─ Column
   ├─ OutlinedTextField "Search tabs" + clear trailing icon       :93-107
   ├─ HorizontalDivider                                          :108
   ├─ Empty state centered text (no tabs / no match)              :110-117
   └─ LazyColumn
      └─ TabRow (title, lock, url, StateBadge, progress,
                 error, Retry, Close) + divider                    :119-140, :147-229
```

**Components:** `Scaffold`, `TopAppBar`, `OutlinedTextField`, `IconButton`, `Icon`, `TextButton`, `Surface`, `LinearProgressIndicator`, `LazyColumn`, `HorizontalDivider`, `StateBadge`.

### Strengths

- Proper virtualization: keyed lazy rows with `contentType`, rendering metadata only; documented as cheap for 1,000 tabs (`:51-56`).
- Filter/sort is a pure function (`TabsViewModel.kt:72-89`) with selected tab first.
- Empty states distinguish "no tabs" from "no match".
- Per-row load state, progress, error text, retry and close; private tabs carry a lock icon with a content description.
- Search has a clear action.

### Weaknesses

- **No new-tab action.** The switcher cannot create a tab.
- **No visual tab identity:** no favicon, thumbnail, or domain emphasis; rows are dense text.
- **Destructive actions are bare text buttons** in the top bar: "Close all" (`:82-87`) runs without confirmation.
- **"Free memory"** is engineer jargon (`:79-81`).
- Every row shows a close `X` plus a Retry button on failure, crowding the right edge.
- State badge is an uppercase enum (`QUEUED`, `LOADED`, …) with color only (`:231-247`).
- No multi-select, swipe-to-close, duplicate/share, sort order, or grouping of private vs normal tabs.
- Selected tab has only a background tint and semibold title; no check/selected semantics (`:155-157`).
- Top bar title plus two text actions can squeeze the title on small screens.
- Progress indicator has no accessibility semantics.

### Redesign proposal

- Borrow 1DM's tab-count chip and its simple, icon-led lists: a card/list of tabs with favicon/domain, title, state dot, and a trailing close; a prominent "+ New tab" action; long-press for multi-select (close selected, bookmark selected).
- Keep: virtualized keyed list, search, selected-first ordering, private lock indicator.
- Replace: top-bar text actions with an overflow (Close all behind a confirmation, "Release memory" moved to overflow), uppercase badge with a state dot + label, and the row layout.
- Files: `TabSwitcherScreen.kt`, `TabsViewModel.kt`.

---

## 5. Downloads screen

**File:** `downloads/DownloadsScreen.kt:80`, route `downloads` (`MainActivity.kt:153`), `DownloadsViewModel` (`DownloadsViewModel.kt:20`). Re-read after a concurrent edit; current file is 338 lines.

### Navigation

- Entry: bottom nav "Downloads".
- Exit: none (no per-item detail route); `Open` launches an external player via `ACTION_VIEW` (`DownloadsViewModel.kt:59-70`).

### Layout structure

```
Scaffold
└─ TopAppBar "Downloads" | "Default folder" (only when custom)      :104-114
└─ Column
   ├─ DestinationBar "Save to: …" + "Change" (SAF picker)           :117-120, :152-169
   ├─ FilterRow: FilterChips All/Active/Done/Failed with counts     :121-125, :171-190
   ├─ HorizontalDivider                                            :126
   ├─ EmptyState (icon, title, hint)                                :128-129, :192-214
   └─ LazyColumn
      └─ JobCard: state icon, file name, status line, cancel X,
                  progress, error, one action button                :131-147, :216-291
```

**Components:** `Scaffold`, `TopAppBar`, `TextButton`, `FilterChip`, `Surface`, `LinearProgressIndicator`, `Icon`, `IconButton`, `TextButton` actions, `LazyColumn`, `HorizontalDivider`, `EmptyState`, `JobCard`.

### Strengths

- Now has a title bar, destination affordance, filter chips with live counts, a real empty state, and richer rows (state icon/tint, human-readable status line with size, progress for running/finalizing, error text, contextual action).
- SAF destination is persisted and snapshotted into each job (`BrowserViewModel.kt:369`), so changing the folder does not move in-flight jobs.
- Jobs are keyed lazy rows; state icons are tinted by outcome.
- Filter selection survives configuration changes (`rememberSaveable`).

### Weaknesses

- **Filter chips overflow.** Four chips with counts in a non-scrollable `Row` (`:178-189`) need roughly 430 dp at 360 dp available; the last chip is clipped on typical phones.
- **No way to add a download.** There is no FAB or "add link" entry (1DM has a `+` FAB); downloads can only start from the browser.
- **No speed, ETA, or remaining time** in the row; only bytes transferred/total (data available in `DownloadJob` is limited to counts).
- **No per-row overflow:** one primary action plus an immediate cancel `X`. Cancel is destructive with no confirmation or undo (`:254-258`).
- **Raw state vocabulary** in the status line (`state.name.lowercase().replace('_',' ')`, `:308`), e.g. "retry pending", "action required".
- **Flat list:** no date grouping, no search, no sort, no multi-select, no finished/active sections.
- **No queued indicator** and no indeterminate progress for `QUEUED`/`PAUSED`; only RUNNING/FINALIZING draw a bar.
- **All cards share `surfaceVariant`**; a failed download is not visually distinct except by icon tint and error text.
- **No confirm/undo for "Default folder"** (resets destination) and no storage-permission state shown in the destination bar.
- Empty-state copy ("Media you download from the browser appears here.") is identical for the Failed filter (`:204-211`).
- Only the leading icon conveys state visually; no accessibility semantics on progress.

### Redesign proposal

- Borrow 1DM's download-manager home (`captures/1dm/06-home.png`): category strip with counts (already approximated by chips - make it a scrollable `TabRow`/`PrimaryScrollableTabRow` or 1DM-style underline tabs), a `+` FAB that opens an "Add download" sheet (link, destination, wifi-only), a writable-location warning bar when SAF access is missing, and a row anatomy with file icon, name, size/speed/status, and a trailing overflow (pause/resume, cancel with confirm, open, share, retry).
- Make Downloads the start destination so it is the product's home.
- Keep: destination snapshotting, filter counts, status line, empty state.
- Replace: chips row, single action button, bare cancel icon, flat list.
- Files: `DownloadsScreen.kt`, `DownloadsViewModel.kt`, new `downloads/AddDownloadSheet.kt`, `DownloadForegroundService.kt` (if speed/progress data is added), `MainActivity.kt`.

---

## 6. Download sheet (modal)

**File:** `downloads/DownloadSheetUi.kt:45` (`DownloadSheetContent`), shown from `BrowserScreen.kt:207-220` when `sheetOpen`; state lives in `BrowserViewModel.kt:93-106,252-303`.

### Layout structure

```
ModalBottomSheet(onDismissRequest)                          :58
└─ Column(horizontal padding 16dp)
   ├─ Text "Download (n)"                                    :60-63
   ├─ Empty text "No video detected yet…"                     :64-70
   └─ LazyColumn
      ├─ VideoGroupCard
      │  ├─ display name / host subtitle (host · HLS/DASH · duration · size)
      │  ├─ unavailable status (LIVE / DRM / UNSUPPORTED)     :141-148
      │  ├─ "Session required" note                           :149-157
      │  ├─ "Links" tracks: label + host                      :159-180
      │  ├─ "Quality" rows (selectable Surface)               :182-195, :216-240
      │  ├─ action row: Download now / Save for later /
      │  │              Reveal URL / Copy link                :197-205, :243-271
      │  └─ revealed full URL block (monospace) + Hide        :208-210, :274-285
      └─ "Possible links" header + non-actionable cards       :90-101, :288-306
```

**Components:** `ModalBottomSheet`, `Surface`, `Button`, `TextButton`, `IconButton`, `Icon`, `LazyColumn`, `Text`; `VideoReadyBanner` (`:310-332`) is a separate inline banner.

### Strengths

- Strong privacy discipline: only redacted labels are rendered; the full URL appears only after an explicit Reveal and can be hidden again.
- Quality selection, per-source availability (live/DRM/unsupported), session-required hint, track list, save-for-later, copy link.
- Possible (unconfirmed) links are visually separated and not actionable.
- Duration/size formatting helpers (`:353-366`).
- Empty state tells the user to press Play.

### Weaknesses

- **Action row can overflow.** Up to four actions (filled "Download now" plus three text buttons) in a non-wrapping `Row` (`:250-270`) exceed 360 dp and clip.
- **Quality rows lack selection semantics.** `Surface(onClick)` (`:221-227`) has no `selected`/`role = RadioButton` or state description; selection is color + border only.
- **No thumbnails or per-quality details** beyond resolution/label; all qualities show the same generic layout.
- "Possible links" cards look like the interactive cards above but do nothing.
- Header has no close button; dismissal relies on drag handle, scrim or back.
- The toolbar download icon can open an empty sheet at any time; only the content explains what to do.
- Revealed URLs can be extremely long; the monospace block wraps without a copy-again affordance.
- Download-now gives no in-sheet confirmation (the sheet just closes).
- `saveForLaterSupported = true` is hardcoded by the caller (`BrowserScreen.kt:210`).
- No bulk/batch download of several detected videos.

### Redesign proposal

- Borrow 1DM's "Download file!" dialog (`captures/1dm/18-download-row.png`): editable link with copy/share, save-as name/extension, size and free-storage line, destination picker, wifi-only/retry/proxy toggles, and a bottom-anchored ADD/CANCEL/CONNECT action bar.
- Keep: redaction/reveal model, quality selection, availability states.
- Replace: the wrapping action row with a primary bottom action + overflow, quality rows with proper radio semantics and per-quality size, possible-link cards with a disabled/expanded style, and add a thumbnail + close affordance.
- Files: `DownloadSheetUi.kt`, `BrowserViewModel.kt`.

---

## 7. Manage screen

**File:** `manage/ManageScreens.kt:41` (`ManageScreen`), route `manage` (`MainActivity.kt:160`), `ManageViewModel` (`ManageViewModel.kt:18`) built without Hilt (`MainActivity.kt:161`).

### Navigation

- Entry: bottom nav "Manage".
- Exit: none; all six areas are internal sections held in local `section` state (`:52`), so leaving the screen resets it.

### Layout structure

```
Column(fillMaxSize, 12dp padding, 12dp spacing)                 :54-73
├─ Row of 6 OutlinedButtons:
│  Bookmarks | History | Private | Import/Share | Batch | Sites  :58-64
└─ when(section)
   ├─ BookmarksSection: filter field, list rows with Remove      :77-107
   ├─ HistorySection: filter field, "Recent history (n)" + Clear, list :110-151
   ├─ PrivateSection: status + session button, explanation,
   │                   durable-download consent                    :154-188
   ├─ ImportSection: link field, Import / Use share,
   │                  imported result + 2 placeholder buttons,
   │                  developer note, Export bookmarks             :191-242
   ├─ BatchSection: count/cap, explanation, row-id field,
   │                 Toggle select / Confirm / Clear               :245-275
   └─ SitesSection: per-site protection switches                   :278-305
```

**Components:** `OutlinedButton`, `OutlinedTextField`, `Button`, `Switch`, `Text`, `LazyColumn`, `Row/Column`, deprecated `Divider`. No Scaffold or TopAppBar.

### Strengths

- One screen covers bookmarks, history, private mode, import/export, bounded batch selection and per-site protection.
- Consent flows are explicit (private durable download; batch confirm before enqueue).
- Lists are lazy and keyed; empty states exist for bookmarks, history and sites.
- Import strips credentials/fragments and reports what was imported.

### Weaknesses

- **No top bar, title, or back affordance**, unlike every other destination.
- **Section selector overflows.** Six `OutlinedButton`s in a plain `Row` (`:58-64`) cannot fit 360 dp and are clipped; no horizontal scroll, no wrap, no selected state.
- **Shared search state:** bookmarks and history both bind to `viewModel.query` (`:80,113`), so typing in one filter changes the other.
- **Dead controls in production UI:** "Open in browser to detect media" and "Download a direct file" have `onClick = {}` (`:222-223`), followed by developer-facing copy "Routing these actions … is the next integration step." (`:228`).
- **Opaque inputs:** Batch requires typing a "Link row id" (`:256-262`); there is no visual row selection.
- **Destructive actions without confirmation:** history Clear (`:128`), per-row Remove.
- **Heavy per-row buttons:** `OutlinedButton("Remove")` on each bookmark/history row.
- Share text is auto-imported by `LaunchedEffect` (`:194-199`) while a "Use share" button (`:210`) also exists - redundant behavior.
- Sections are stacked in a Column with lazy lists; each section takes the remaining height, but there are no section headers inside a scroll container.
- `Divider` (deprecated) mixed with `HorizontalDivider` elsewhere.
- Private-mode copy is legalistic ("Confirm durable download (explicit)"); switch rows are only togglable via the switch itself.

### Redesign proposal

- Borrow 1DM's drawer/hub model (`captures/1dm/09-drawer.xml`): a titled list of entries (Bookmarks, History, Private, Import/Share, Batch, Sites, Settings) instead of a clipped button row; each opens a sub-page with its own top bar and back arrow.
- Keep: the explicit consent and bounded-batch semantics, import sanitization.
- Replace: button row with a list or scrollable segmented control with selected state; remove or debug-gate the placeholder buttons; replace the row-id field with a real selectable list; add confirmations for clear/remove; split the two search queries.
- Files: `ManageScreens.kt`, `ManageViewModel.kt`, `MainActivity.kt`.

---

## 8. AI ranking settings

**File:** `settings/ai/AiRankingScreen.kt:46`, route `settings/ai-ranking` (`MainActivity.kt:157`), `AiRankingViewModel` (`AiRankingViewModel.kt:68`).

### Navigation

- Entry: bottom nav "Settings" (there is no settings hub).
- Exit: none; no back arrow because it is a bottom destination.

### Layout structure

```
Scaffold
└─ TopAppBar "AI ranking"                                     :49-52
└─ Column(verticalScroll, 16dp padding, 16dp spacing)
   ├─ EnableRow: title + description + Switch                  :62, :116-131
   ├─ OutlinedTextField "Base URL" (URI keyboard)              :64-72
   ├─ OutlinedTextField "Model ID"                             :74-81
   ├─ ApiKeySection: Saved (masked + Replace/Remove),
   │                 None note, or Typed field with show/hide   :83-88, :134-184
   ├─ TestStatusCard (Verified/Failed/Not tested/Idle)          :90, :187-235
   └─ Row: OutlinedButton "Test Connection" + Button "Save"     :92-110
```

**Components:** `Scaffold`, `TopAppBar`, `OutlinedTextField`, `Switch`, `Surface`, `Button`, `OutlinedButton`, `TextButton`, `IconButton`, `Icon` (visibility), `CircularProgressIndicator`.

### Strengths

- Clear labels, placeholder examples, and correct keyboard types (`Uri`, `Password`).
- API key is never shown once saved (masked), with explicit Replace/Remove and show/hide while typing.
- Test status is tied to the exact Base URL + Model ID + credential fingerprint revision (`AiRankingViewModel.kt:18-23, 129-157`); stale completions are discarded.
- Save is allowed without a successful test, and the card explains that.
- Failure and verified states use container colors and human-readable text.

### Weaknesses

- **It is presented as "Settings" itself.** There is no settings index, no back navigation, and no other settings (downloads folder, browser, protection) on this screen.
- **No dirty-state tracking or leave confirmation**; edits can be lost by tapping another bottom item.
- **Save is enabled with blank Base URL/Model ID** (`:104-109` disables only while testing/saving); validation errors are not shown inline.
- Switch row: only the `Switch` is clickable, not the row (`:117-130`).
- `TestStatusCard` is text-heavy (three-line explanations) and has no timestamp or endpoint summary.
- No "Clear model ID" or reset-to-default action; no advanced options (timeout, ranking scope).
- No success snackbar after Save; state reloads silently.
- The masked key (bullet string) has no accessible description of which key is stored.
- `CircularProgressIndicator` in the status card has no size constraint and no semantics.

### Redesign proposal

- Create a Settings hub (1DM's drawer → Settings list) and keep this as a child screen with a back arrow and a "Save" in the top bar or a sticky bottom bar.
- Keep the revision-aware test logic and key masking.
- Replace: the lone-screen IA, the verbose status card with a compact status chip + one-line detail, and add inline field validation, a row-level toggle target, and dirty-state handling.
- Files: new `settings/SettingsScreen.kt`, `AiRankingScreen.kt`, `AiRankingViewModel.kt`, `MainActivity.kt`.

---

## 9. Protection surfaces (defined, not wired)

**File:** `protection/ProtectionUi.kt` (260 lines, 4 composables). Grep across the repository shows no call sites outside this file.

| Component | Line | Purpose |
|---|---|---|
| `ApprovalChip` | :48-110 | "Open anyway?" chip with destination host, disposition, countdown progress and auto-dismiss |
| `QuietBlockedNotice` | :120-159 | Quiet "Blocked by ad protection" notice with Proceed/Dismiss for an explicit link |
| `ProtectionRelaxedIndicator` | :165-189 | "Protection relaxed for site" + Undo |
| `ProtectionPanel` | :198-260 | Protection summary: level, "Page broken?", Undo, recent blocks (max 8) |

### Strengths

- Purpose-built copy, host-only disclosure, an accessible-timeout-aware countdown design (per its KDoc), and a bounded recent-block list.
- Panel reuses the relaxed indicator.

### Weaknesses

- **Dead UI:** none of it is reachable from the app; the browser only shows handoff/external-launch guard banners.
- `ApprovalChip`'s auto-dismissing countdown and progress bar need semantics/state descriptions to be accessible.
- `ProtectionPanel` uses tertiary/surface roles inconsistently with the rest of the app.
- No loading/empty affordance for protection state beyond "No blocks yet."

### Redesign proposal

- Wire `ApprovalChip` above the page content, `QuietBlockedNotice` as a snackbar/callout, and `ProtectionPanel` behind a shield icon in the browser toolbar (1DM's globe/protection affordance).
- Keep the host-only disclosure and Undo.
- Files: `ProtectionUi.kt`, `BrowserScreen.kt`, `BrowserViewModel.kt`.

---

## 10. Download foreground notification (system surface)

**File:** `downloads/DownloadForegroundService.kt:118-142`.

### Strengths

- Low-importance ongoing notification with aggregate progress, Pause and Cancel actions, and a tap that opens the app (`:130-136`).
- Uses the data-sync foreground type and stops when no job is active (`:67-74`).

### Weaknesses

- The percentage aggregates jobs by summing bytes (`:99-107`); when some jobs have unknown totals the percentage is misleading.
- Pause/Cancel apply to **all** active jobs, not one.
- Generic framework icons (`android.R.drawable.*`) and no "Open downloads" deep link (tap always lands on the app's start destination).
- No per-job lines or grouping; no error state.

### Redesign proposal

- Use one summary line plus per-job progress (or `setStyle(InboxStyle)`), a Cancel per job via action intents, and a deep link to the Downloads destination. Keep the low-importance channel. File: `DownloadForegroundService.kt`.

---

## 11. Cross-cutting findings

| Area | Finding | Where |
|---|---|---|
| Insets | With `enableEdgeToEdge()`, the outer `Scaffold` already pads the `NavHost` for system bars; every destination then wraps its content in another `Scaffold` (with or without a TopAppBar), which applies the system-bar insets again. Spacing is therefore likely doubled at top and bottom on Browser, Tabs, Downloads and AI ranking. Manage is the only screen without a nested `Scaffold`. | `MainActivity.kt:47,143`; each screen's `Scaffold` |
| Navigation | All bottom items `selected = false`; `popUpTo(self)` duplicates destinations; no `launchSingleTop`/state restore; Settings = AI ranking. | `MainActivity.kt:113-136` |
| Dead ends | Manage exposes two `onClick = {}` buttons and "next integration step" copy. | `ManageScreens.kt:222-228` |
| Unwired UI | Protection chip/panel/notice are never composed. | `ProtectionUi.kt` |
| Localization | All Compose strings are hardcoded English; `strings.xml` is unused template text. | all UI files; `res/values/strings.xml` |
| Previews | No `@Preview` anywhere; UI cannot be inspected without a device/emulator. | `app/src` |
| Accessibility | Selection (quality, section, tab) is color-only without roles/state descriptions; progress indicators lack semantics; several switch rows only toggle via the switch; empty states are text-only. | `DownloadSheetUi.kt:221-227`, `ManageScreens.kt:58-64`, `TabSwitcherScreen.kt:155`, `AiRankingScreen.kt:117-130` |
| Small screens | Browser toolbar (~110-130 dp address field), Downloads filter chips, Manage section row and sheet action row all squeeze or overflow at 360 dp. | see per-screen sections |
| Consistency | Chrome differs per destination: Browser has a custom toolbar, Tabs/Downloads/AI ranking use `TopAppBar`, Manage has none. Deprecated `Divider` is mixed with `HorizontalDivider`; spacing 2-16 dp is ad hoc. | `ManageScreens.kt`, `TabSwitcherScreen.kt`, `BrowserScreen.kt` |
| Color roles | `tertiaryContainer` means warning, success-ish and relaxed; `secondaryContainer` means title strip, selected row and selected quality. | `BrowserScreen.kt:151`, `DownloadSheetUi.kt:310`, `ProtectionUi.kt:170`, `TabSwitcherScreen.kt:156` |
| Empty states | Downloads now has icon/title/hint; Manage, Tabs and the sheet are plain or minimal text. | per screen |
| Long lists | All lists are `LazyColumn` and keyed (tabs, downloads, bookmarks, history, sheet, sites) - a strength; no pagination needed at current scale. | `TabSwitcherScreen.kt:119`, `DownloadsScreen.kt:131` |
| Debug in production UI | Browser auto-opens a fixture tab in debug builds; batch/row-id tooling is developer-facing. | `BrowserScreen.kt:65-73`, `ManageScreens.kt:245-275` |

---

## 12. 1DM reference patterns (from `captures/1dm`)

- **Download home** (`06-home.png`): branded top bar with search/sort/browser/profile/overflow; a category strip `ALL (0) | DOWNLOADING (0) | FINISHED (0) | ERROR (0)`; a large empty canvas; a `+` FAB; an orange "download location is not writable. Click to fix" bottom bar.
- **Drawer** (`09-drawer.xml`): Settings entry; `TYPES` (Everything, Torrents, Compressed, Documents, Music, Videos, Subtitles, Photos, Programs, Others); `DOWNLOAD` (download location, number of downloads, number of parts, speed limits).
- **Browser** (`15-browser-ui.png`): one compact row - tab-count chip, address field with reload, download button, overflow - and no bottom navigation, so the page is full-bleed.
- **Download dialog** (`18-download-row.png`): link field with copy/share, referer, save-as name/extension, size + free storage, destination picker, wifi-only/retry/proxy checkboxes, `ADD / CANCEL / CONNECT`.

---

## 13. Prioritized redesign proposal

### Top 5

1. **Downloads as the 1DM-style home.**
   - Borrow: scrollable category strip with counts, `+` FAB / add-link sheet, rich row with speed/size/ETA and overflow, writable-location warning.
   - Keep: SAF destination snapshotting, filter counts, status line, empty state.
   - Replace: overflow-prone chip row, single action button, bare destructive cancel, flat list.
   - Files: `MainActivity.kt`, `DownloadsScreen.kt`, `DownloadsViewModel.kt`, new `downloads/AddDownloadSheet.kt`.

2. **Browser chrome consolidation + protection wiring.**
   - Borrow: 1DM's single toolbar (tab chip, address with reload, download badge, overflow).
   - Keep: guard-banner redaction, video-ready banner, sheet state, snackbar events.
   - Replace: three leading icons + duplicate title/Go strip; wire `ApprovalChip`/`ProtectionPanel`/`QuietBlockedNotice`.
   - Files: `BrowserScreen.kt`, `BrowserViewModel.kt`, `ProtectionUi.kt`.

3. **App shell and information architecture.**
   - Borrow: 1DM's download-first home and drawer/hub settings.
   - Keep: four main areas, Hilt-per-destination.
   - Replace: hardcoded `selected=false`, duplicate back-stack pushes, Settings→AI direct route, bottom bar on browser/tabs; add a Settings hub and route `VIEW` intents.
   - Files: `MainActivity.kt`, new `settings/SettingsScreen.kt`, `ManageScreens.kt`.

4. **Design system and shared components.**
   - Keep: the violet/teal identity, M3 shapes, dark scheme.
   - Replace: overloaded color roles, ad-hoc spacing, per-screen one-off rows/badges/empty states, hardcoded strings, missing night colors.
   - Files: `HyperDMTheme.kt`, `res/values/*`, `res/values-night/*`, new `ui/components/*.kt`.

5. **Tab switcher.**
   - Borrow: icon-led tab list/cards with a new-tab action and count chip.
   - Keep: keyed virtualization, search, selected-first ordering.
   - Replace: text-only top-bar actions, uppercase badge, dense rows; add multi-select and confirmation.
   - Files: `TabSwitcherScreen.kt`, `TabsViewModel.kt`.

### Next (after the top 5)

6. Download sheet dialog alignment (1DM "Download file!" anatomy, radio semantics, non-wrapping actions): `DownloadSheetUi.kt`.
7. Manage hub restructure and removal of placeholder actions: `ManageScreens.kt`, `ManageViewModel.kt`.
8. Accessibility and small-screen pass across all screens (roles/state descriptions, scrollable rows, touch targets).
9. Foreground notification grouping and deep link: `DownloadForegroundService.kt`.

---

## 14. File change map

| Goal | Files that would change |
|---|---|
| Shell/nav | `app/.../MainActivity.kt`, new `settings/SettingsScreen.kt` |
| Downloads home | `downloads/DownloadsScreen.kt`, `downloads/DownloadsViewModel.kt`, new `downloads/AddDownloadSheet.kt` |
| Browser toolbar/protection | `browser/BrowserScreen.kt`, `browser/BrowserViewModel.kt`, `protection/ProtectionUi.kt` |
| Tabs | `tabs/TabSwitcherScreen.kt`, `tabs/TabsViewModel.kt` |
| Sheet | `downloads/DownloadSheetUi.kt`, `browser/BrowserViewModel.kt` |
| Manage | `manage/ManageScreens.kt`, `manage/ManageViewModel.kt` |
| AI ranking/settings | `settings/ai/AiRankingScreen.kt`, `settings/ai/AiRankingViewModel.kt` |
| Design system | `ui/theme/HyperDMTheme.kt`, `res/values/{colors,strings,themes}.xml`, `res/values-night/themes.xml`, new `ui/components/*.kt` |
| Notification | `downloads/DownloadForegroundService.kt` |

No implementation was performed; this document is read-only analysis.
