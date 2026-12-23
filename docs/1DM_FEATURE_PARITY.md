# 1DM Feature Parity — Hermes lane

Maintenance document for the lead integrating the Hermes feature lane. Factual snapshot only:
contracts below are **published, not implemented**. Nothing here claims a feature exists until the
lead verifies it at integration. All visuals/patterns derive from `docs/UI_BRAND_1DM.md`,
`docs/LONG_PRESS_MENU_PLAN.md`, `captures/1dm/DESIGN_TOKENS.md`, `captures/1dm/SCREEN_MAP.md` and
`captures/1dm-phone/PHONE_NOTES.md`; no 1DM asset, drawable, font or layout is copied.

## 1. Verified baseline at HEAD `0447eb1`

Surfaces already present before this lane (read-only verification against source):

| Surface | Evidence |
|---|---|
| Downloads toolbar, **5 actions** — search, sort/filter, open browser, add-torrent (magnet, notice-only), more/overflow | `app/src/main/kotlin/com/hyperdm/app/downloads/DownloadsScreen.kt:341-398`; sort enum `:145-151`; overflow `:399-421` |
| Search / sort / **multi-select** | Search field `DownloadsScreen.kt:474-490`; sort menu `:350-383`; selection-mode toolbar (select all, pause, resume, copy link, cancel jobs) `:291-339`; row long-press enters selection per `docs/UI_BRAND_1DM.md:4.2` |
| Download **row overflow** (9 items, mirrors 1DM multi-row menu) | `DownloadsScreen.kt:698` and `docs/1DM_DEPTH_PARITY.md` Area B |
| Browser toolbar — back/forward, address pill (TLS + reload), tab-count chip, download, overflow; 48 dp targets, purple | `app/src/main/kotlin/com/hyperdm/app/browser/BrowserScreen.kt:484-569`, `:621-728` |
| Browser **overflow, 8 items** — new tab, new incognito, open downloads, reload, share page, site protection, (tabs when chip hidden), fullscreen | `BrowserScreen.kt:734-793` (items `:757-790`) |
| Browser **long-press context menu, 8 rows** — Download, Open in new tab, Open in background tab, Open in incognito tab, Copy link, Share link, Preview, Download image | `app/src/main/kotlin/com/hyperdm/app/browser/ContextMenuSheet.kt:173-180`; row list from `ContextMenuTarget.actions()` in `:browser` (see `docs/LONG_PRESS_MENU_PLAN.md`) |
| Protection — relaxed bar, banner column, bottom panel | `BrowserScreen.kt:293-295`, `:307-330`, `:389-397`; `ProtectionPanel.kt`, `ProtectionBanners.kt` |
| Tab switcher (full-screen overlay route) | `app/src/main/kotlin/com/hyperdm/app/tabs/TabSwitcherScreen.kt`; routes/motion `MainActivity.kt:168-170`, `:224-227`, `:352-363` |
| Settings hub with detail routes (about, site controls, transfers, AI ranking) | `app/src/main/kotlin/com/hyperdm/app/settings/SettingsHubScreen.kt`; `MainActivity.kt:232-263`, `:281-283` |
| Navigation skeleton — 4 bottom tabs, NavHost, stable route ids | `MainActivity.kt:145-270`; route constants `:366-374` |

`features/` exists under `app/src/main/kotlin/com/hyperdm/features/` (drawer, scheduler,
bookmarks, history, browseractions, pageresources); no worker edits `MainActivity.kt`,
`DownloadsScreen.kt`, `DownloadsViewModel.kt` or `BrowserScreen.kt`.

## 2. Contracts being added by six workers (EXACT public signatures)

Integrate against these names verbatim. Do not rename. Each worker owns only its feature folder.

### features/drawer
```kotlin
enum class DownloadCategory {
    EVERYTHING, TORRENTS, COMPRESSED, DOCUMENTS, MUSIC, VIDEOS,
    SUBTITLES, PHOTOS, PROGRAMS, OTHERS
}
fun DownloadJob.matchesCategory(category: DownloadCategory): Boolean
@Composable fun DownloadsDrawer(
    current: DownloadCategory,
    onSelect: (DownloadCategory) -> Unit,
    onDownloads: () -> Unit,
    onSettings: () -> Unit,
    onManage: () -> Unit,
    drawerState: DrawerState = rememberDrawerState(DrawerValue.Closed),
    content: @Composable () -> Unit,
)
@Composable fun CategoryDownloadsScreen(category: DownloadCategory, onBack: () -> Unit)
```
Drawer category set matches the reference (`PHONE_NOTES.md:29`; `DESIGN_TOKENS.md:5.1`).

### features/scheduler
```kotlin
data class ScheduledJob(
    val id: String, val url: String, val fileName: String,
    val runAtEpochMs: Long, val createdAt: Long,
)
class SchedulerStore {          // jobs: Flow<List<ScheduledJob>>
    val jobs: Flow<List<ScheduledJob>>
    suspend fun add(url: String, fileName: String?, runAtEpochMs: Long): Boolean
    suspend fun remove(id: String): Boolean
    suspend fun clear()
}
@Composable fun SchedulerScreen(onBack: () -> Unit, onRunNow: (String) -> Unit)
```
Maps to 1DM Scheduler tab / `scheduler.xml` (`SCREEN_MAP.md:254`).

### features/bookmarks
```kotlin
@Composable fun BookmarksScreen(onBack: () -> Unit, onOpenUrl: (String) -> Unit)
```

### features/history
```kotlin
@Composable fun HistoryScreen(onBack: () -> Unit, onOpenUrl: (String) -> Unit)
```

### features/browseractions
```kotlin
fun BrowserActions.cloneTab(tabManager: /* app tab registry */): String?
fun ClipboardLinks.readHttpLinks(clipboard: /* android.content.ClipboardManager */): List<String>
@Composable fun ClipboardLinksScreen(
    onBack: () -> Unit,
    onOpenLinks: (List<String>) -> Unit,
    onOpenUrl: (String) -> Unit,
)
```
`cloneTab` returns the new tab id or null; must not create a duplicate of an existing id.
`readHttpLinks` returns only `http`/`https` links, preserves order, de-duplicates.

### features/pageresources
```kotlin
data class PageResourceRow(val label: String, val value: String, val kind: PageResourceRow.Kind)
enum class Kind { INFO, ALLOWED, BLOCKED, REDIRECTED } // nested in PageResourceRow
@Composable fun PageResourcesScreen(
    title: String, rows: List<PageResourceRow>, onBack: () -> Unit,
)
@Composable fun QrFallbackScreen(onBack: () -> Unit, onOpenUrl: (String) -> Unit)
```
Maps to 1DM `View Page Resources` and `Scan QR code` overflow items (`PHONE_NOTES.md:27`).
`QrFallbackScreen` is a **manual URL-entry fallback**, not a camera scanner (see §5).

## 3. Integration contract for the lead

Register these routes in `MainActivity.AppNav` NavHost (`MainActivity.kt:204-268`) using the
existing `go`/`openDetail` helpers. Suggested ids (no collisions with `:366-374`):

| Route id | Screen | Wiring |
|---|---|---|
| `feature/drawer/category/{category}` | `CategoryDownloadsScreen` | Parse enum name from arg; `onBack = { navController.popBackStack() }`. Install `DownloadsDrawer` as the downloads-home wrapper: `onSelect` → `go("feature/drawer/category/$name")`, `onDownloads` → `go(ROUTE_DOWNLOADS)`, `onSettings` → `go(ROUTE_SETTINGS)`, `onManage` → `go(ROUTE_MANAGE)` |
| `feature/scheduler` | `SchedulerScreen` | `onBack` pop; `onRunNow` → `SchedulerStore.cleanUrl(job.url)` re-validates the stored link, then `PendingOpenUrl.set(url)` and `go(ROUTE_BROWSER)` (opens the job URL in the browser, not the downloads queue) |
| `feature/bookmarks` | `BookmarksScreen` | `onBack` pop; `onOpenUrl` → `PendingOpenUrl.set(url)` (see `PendingOpenUrl.kt`) and `go(ROUTE_BROWSER)` |
| `feature/history` | `HistoryScreen` | same as bookmarks |
| `feature/clipboard-links` | `ClipboardLinksScreen` | `onOpenLinks` → open all via `PendingOpenUrl` (one at a time) + browser; `onOpenUrl` → single open |
| `feature/page-resources` | `PageResourcesScreen` | Call site supplies `title` and `rows` from page data; `onBack` pop |
| `feature/qr` | `QrFallbackScreen` | `onOpenUrl` → `PendingOpenUrl.set(url)` + `go(ROUTE_BROWSER)`; `onBack` pop |

`BrowserScreen.kt` overflow (`BrowserOverflowMenu`, `:734-793`) additions — one `OverflowItem`
each, matching the reference long list (`PHONE_NOTES.md:27`; `SCREEN_MAP.md:92`):

| New overflow item | Calls |
|---|---|
| Clone Tab | `BrowserActions.cloneTab(tabManager)`; no navigation |
| History | `onOpenHistory` callback → `go("feature/history")` |
| Bookmarks | `onOpenBookmarks` callback → `go("feature/bookmarks")` |
| Open tabs from clipboard | `onOpenClipboard` callback → `go("feature/clipboard")` |
| View Page Resources | `onOpenResources` callback → `go("feature/resources")` |
| Scan QR code | `onOpenQr` callback → `go("feature/qr")` |

These require new callback params on `BrowserScreen`/`BrowserToolbar`/`BrowserOverflowMenu`
(lead-owned) and corresponding `onX` forwarding from `MainActivity`. Scheduler is reached from the
drawer/SCHEDULER tab, not the browser overflow. Do not add password manager, Grabber, custom DNS,
cookie import or ad-block rows — see §5.

## 4. Boundary to Buff (downloads stream)

`app/src/main/kotlin/com/hyperdm/app/downloads/DownloadsScreen.kt` and
`DownloadsViewModel.kt` are **Buff-owned**. Hermes must **not** edit them. Category filtering is
exposed through `CategoryDownloadsScreen(category, onBack)` and the `DownloadJob.matchesCategory`
extension only; the lead wires it in `MainActivity`, leaving Buff's files untouched.

Naming conflict to reconcile at integration: `docs/1DM_DEPTH_PARITY.md` §E Buff proposed
`com.hyperdm.downloads.DownloadCategory` with constants `ALL/RUNNING/FINISHED/ERROR/VIDEO/AUDIO/...`
plus a `DownloadCategoryFilter` interface. The Hermes drawer contract reuses the simple name
`DownloadCategory` with different constants (`EVERYTHING/TORRENTS/...`). These are **not** the same
type. Keep them in separate packages; do not merge or alias. The Hermes type is the drawer/filter
contract of record for this lane. If Buff's type is kept, reference it by fully-qualified name.

## 5. Deliberately NOT cloned (with reasons)

| Item | Reason |
|---|---|
| 1DM logo, wordmark, `ic_*` drawables, `roboto_medium_numbers.ttf`, layout XML | Branding boundary — `docs/UI_BRAND_1DM.md:13-19`, `:202-207`; HyperDM mark stays original |
| Ad banners, first-launch ad dialog, VPN promo rows, "Upgrade to 1DM+" nags | `DESIGN_TOKENS.md` §6, `PHONE_NOTES.md:28-29`; ad-bearing empty state rejected |
| Three parallel theme families (`AppTheme`, `Theme.*`, `DefaultAppTheme`) | Ambiguous token resolution; HyperDM keeps one light/dark scheme (`DESIGN_TOKENS.md:2.6`) |
| Torrent engine / torrent details | `action_add_torrent` is notice-only in baseline (`DownloadsScreen.kt:390-393`); no engine |
| Password manager (PIN/biometrics) | Separate security feature; explicit non-goal in `SCREEN_MAP.md` browser overflow |
| Userscripts | Separate extension system (`SCREEN_MAP.md:81`, `:201`) |
| Real camera QR scanner | Requires camera permission + ML decoder; `QrFallbackScreen` is a manual-entry fallback only |

Also out: domain-to-app mapping, cosmetic element hiding, image search, overlay video player,
Grabber, custom DNS, cookie import — each is a separate feature (`docs/LONG_PRESS_MENU_PLAN.md:112-115`).

## 6. Acceptance gates the lead must run

1. `compileDebugKotlin` (Kotlin compilation across all modules).
2. `:browser:testDebugUnitTest`.
3. `:app:testDebugUnitTest`.
4. `assembleDebug`.
5. Screenshot range **47-59** — capture to `captures/hyperdm/` (existing inventory ends at `46-phone-download-multiselect-refined.png`); one shot per new surface/route and each new overflow item open.
6. Placeholder scan: grep `features/` and changed files for `TODO`, `FIXME`, `placeholder`, `lorem`, `UnavailableAction`, `stub` — no results tolerated in shipped code.
7. Verify each contract signature above compiles at its call site before claiming any feature integrated.

STATUS: contracts published; all six worker feature folders are implemented under `features/`
(drawer, scheduler, bookmarks, history, browseractions, pageresources) and wired into
`MainActivity.AppNav` (routes `feature/scheduler`, `feature/bookmarks`, `feature/history`,
`feature/clipboard-links`, `feature/page-resources`, `feature/qr`, plus `feature/drawer/category/{category}`).
Translate is implemented as outbound page translation via `features/browseractions/Translate.kt`
(an `ACTION_VIEW` intent to a public translation service; no translation engine is shipped).
Real camera QR and torrent engine remain deliberately unimplemented (documented above).

## Post-integration closures (Hermes lane)

- `DownloadCategoryFilter` interface + `DefaultDownloadCategoryFilter` added in
  `features/drawer/DownloadCategoryFilter.kt`; `CategoryDownloadsScreen` now filters through it.
- Notification deep link consumed in `MainActivity.handleOpenDestinationIntent` and routed via
  `PendingDestination` (new file `app/.../PendingDestination.kt`).
- Both `docs/1DM_FEATURE_PARITY.md` and `docs/1DM_DEPTH_PARITY.md` are now marked complete.
