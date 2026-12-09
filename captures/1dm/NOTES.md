# 1DM+ v20.0 UI capture notes

Reference app: `1DM v20.0 (Premium).apk` (`idm.internet.download.manager.plus`), captured on
`Medium_Phone_API_37.0` (1080x2400, API 37). Captures are PNG screenshots plus UI Automator XML
dumps (`*.xml`) so labels and bounds are machine-readable. This folder is design reference only:
HyperDM copies patterns, never branding or assets.

## Capture index

| # | File | Screen |
|---|---|---|
| 01 | `01-home.png` | First launch: Language dialog with an ad overlay (LITEAPKS) |
| 02 | `02-battery-warning.png` | Battery-optimization warning dialog (VIEW STEPS ONLINE / OK) |
| 03 | `03-after-warning.png` | System "App battery usage" list opened from the warning |
| 04 | `04-battery-usage.png` | System 1DM+ battery page (background usage toggle) |
| 05 | `05-browser-shortcut-prompt.png` | "Create browser shortcuts?" accessibility prompt |
| 06 | `06-home.png` | Download home: purple toolbar, ALL/DOWNLOADING/FINISHED/ERROR tabs, TIPS/HELP/WATCH TUTORIAL cards, FAB, orange storage warning |
| 07 | `07-overflow.png` | Overflow menu: Action, Other stuffs, Download theme, Download Location, adblock hosts, Grabber, battery optimization, data limit, settings search, Help, Backup & Restore, Save tokens, Folder permission, open tabs, feedback, Reddit, About |
| 08 | `08-overflow-other.png` | "Other stuffs" submenu: Preview video, Batch download, Export links, Clear notifications, Password manager, parts/domain limits, site limit, Storage info, Capture log, Clear data |
| 09 | `09-drawer.png` | Navigation drawer: Settings entry, TYPES (Everything, Torrents, Compressed, Documents, Music, Videos, Subtitles, Photos, ...) |
| 10 | `10-settings.png` | Settings list (download side): General, Automation, Notification, Retry, Proxy, Torrent, Advanced, Overlay, Browser settings |
| 11 | `11-general-settings.png` | General settings: app icon, theme, language, tile actions, smart download, persistent notification |
| 12 | `12-settings-list.png` | Settings list (browser side): Media, Bookmark, Display, Privacy, Website permissions, Site settings, Userscripts, Accessibility, Advanced, FAQ |
| 13 | `13-browser-settings.png` | Browser settings sub-list (same entry set opened from the drawer path) |
| 14 | `14-browser-default-prompt.png` | "Set as default browser" prompt |
| 15 | `15-browser-ui.png` | Browser: tab-count chip, rounded search/address pill with reload, download arrow, overflow; Google start page with Add Shortcut |
| 16 | `16-fab-expanded.png` | FAB expanded: Import from text file / From clipboard / Add link |
| 17 | `17-add-link.png` | Add link dialog: link + referer fields, Save as (name/extension), Size, Storage path, Wifi only / Retry / Use proxy chips, Hidden file, advanced method, ADD |
| 18 | `18-download-row.png` | Download row anatomy (name, status line, time) in DOWNLOADING(1) |
| 19 | `19-permission-prompt.png` | "Select download location!": Phone/Emulated storage, SD card/OTG, Custom path, Disable cataloging |
| 20 | `20-scoped-storage.png` | Scoped-storage explanation before the SAF picker (TUTORIAL / NO / YES) |
| 21 | `21-saf-picker.png` | System `ACTION_OPEN_DOCUMENT_TREE` picker inside Download/1DMP |
| 22 | `22-saf-allow.png` | System "Allow 1DM+ to access folder?" confirmation |
| 23 | `23-back-to-add.png` | Return to the Add link dialog after the grant |
| 24 | `24-download-list.png` | Download list with one row after ADD |
| 25 | `25-row-context-menu.png` | Long-press attempt on a row (no context menu in this state) |

## Micro-details worth reusing

- **Toolbar**: solid brand color, title left-aligned, 4-5 compact icon actions (search, sort,
  browser, upgrade, overflow). No oversized hero; content starts immediately.
- **Tabs as text counters** (`ALL (0)`, `DOWNLOADING (0)`) directly under the toolbar, with the
  active tab underlined by a thin accent bar - cheap and readable with 1000 items.
- **Empty state**: three tilted sticker-like buttons (TIPS / HELP / WATCH TUTORIAL) instead of a
  blank screen; HyperDM can use a calmer version (icon + one-line hint + primary action).
- **Persistent bottom warning bar** (orange) for a fixable condition ("download location is not
  writable - click to fix"). HyperDM should adopt this for SAF revocation and failed jobs.
- **FAB with speed-dial chips** for add-link / clipboard / text file.
- **Add-link dialog density**: every field labelled above the input, chips for transfer options,
  storage path shown inline with free-space summary, one primary ADD button.
- **Permission flow**: explain *why* before the system SAF picker, then confirm in the picker,
  then the system allow dialog - exactly the sequence HyperDM's SAF destination should mirror.
- **Rows**: title, status line, elapsed time, trailing actions; compact enough for a long list.
- **Settings**: grouped lists with leading icons; each group is its own screen.
- **Browser**: the address pill contains reload; tab count is a chip; download action is one tap.

## Not captured

- Deep settings pages, bookmarks/history, incognito browser, video-player overlays, and the
  paid-feature screens were not fully toured: they are many and several need media/file setup.
  The screen map from the APK resources (`SCREEN_MAP.md`) and the design tokens
  (`DESIGN_TOKENS.md`) cover the structure.
