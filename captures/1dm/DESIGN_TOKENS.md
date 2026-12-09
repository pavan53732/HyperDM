# 1DM+ v20.0 (Premium) - Design Tokens & Screen Inventory

Third-party reference app, reverse-engineered from its APK. HyperDM copies patterns only, never
branding or assets.

| Item | Value |
|---|---|
| APK | `1DM v20.0 (Premium).apk` (repo root) |
| Package / version | `idm.internet.download.manager.plus` / versionName `20.0`, versionCode `30257` |
| Built against | minSdk 24, targetSdk 35, compileSdk 37 (APK metadata) |
| UI stack | Lightning Browser fork (`acr.browser.lightning`) + 1DM download manager + AppCompat/Material 3 libraries |
| Extraction | APK copied to `%TEMP%\1dm_extract_*`, unzipped there, read with `aapt2` 36.1.0 (`dump xmltree`, `dump resources`, `dump badging`) and plain file reads |
| Capture reference | `captures/1dm/*.png|*.xml` (1080x2400, API 37 emulator, density 420 dpi = 2.625x, derived from a 126 px = 48 dp action target) |

Trust note: the APK is untrusted data. Nothing from it was executed or installed during this
extraction; only its resources and manifest were read. The build is a repackaged "premium" APK
whose first launch shows a third-party ad dialog.

Where a value is a library default (AppCompat, Material, CardView, ExoPlayer) rather than an
app-authored decision, it is labelled as such. Values in `#AARRGGBB` are exactly as stored in
`resources.arsc`.

---

## 1. Screen inventory

### 1.1 Component totals

From `AndroidManifest.xml`: **52 app-owned activities + 14 activity aliases + 13 services +
2 receivers + 1 provider** (the manifest also merges Firebase, Play services, Dropbox and
AndroidX components, not counted here).

Resource inventory:

| Family | Count |
|---|---|
| `res/layout*` files | 517 (29 `activity_*`, 72 `dialog_*`, 46 `row_*`, 21 `video_overlay_*`, 14 `tab_*`, 11 `toolbar_*`, 10 `bottom_sheet_*`, 7 `browser_*`) |
| `res/menu*` files | 51 (55 with `menu-large`/`menu-xlarge` variants) |
| String resources | 3402 unique names |
| Color resources (app-authored, excluding standard-library prefixes) | 159 names |
| Dimension resources (same filter) | 131 names |
| `ic_*` icon assets | 325 unique base icons, 511 files once light/dark variants are counted |

The activity-to-layout binding was not decompiled; layout links below are inferred from exact
resource naming, IDs seen in the capture XML, and the visible UI.

### 1.2 Main destinations

**Home / download manager**

| Activity | Purpose | Layouts / menus |
|---|---|---|
| `idm.internet.download.manager.MainActivity` (launcher via `LauncherDefault` alias) | Download home: status tabs, drawer, speed-dial FAB | `activity_main_idm`, `app_bar_main`, `download_list`, `download_row_new`; `main_menu_idm`, `multi_row_download`, `menu_download_row` |
| `idm.internet.download.manager.Downloader`, `DownloaderForSkipEditor` | Add / edit a download | `new_download`, `new_download_audio_video`, `new_download_batch`, `download_option`, `download_option_header*`, `import_download`, `change_settings_dialog`, `select_download_location` |
| `idm.internet.download.manager.TorrentDetails` | Torrent status / files / peers / trackers | `activity_torrent_details`, `fragment_torrent_details`, `tab_torrent_*`; `menu_torrent_details` |
| `idm.internet.download.manager.Archive` | Saved pages archive | `activity_archive`, `archive_row`; `menu_archive_row` |
| `idm.internet.download.manager.FolderPicker` | Folder chooser for download location | `activity_folder_picker`, `folder_picker_row`; `folder_picker` |
| `idm.internet.download.manager.ColorSelection`, `CustomThemePreviewActivity` | Theme color picker / theme preview and store | `activity_color_selection`, `activity_custom_theme_preview`, `download_theme_list`, `downloaded_theme_row`; `menu_custom_theme` |
| `idm.internet.download.manager.WebsiteDownloadLimit`, `DomainPartLimitActivity` | Per-site concurrency limit / per-domain part limit | `activity_website_limit`, `activity_domain_part_limit`, `domain_part_limit_row`; `menu_domain_part_limit` |
| `idm.internet.download.manager.AppIconRestartActivity`, `NotificationOptOutActivity`, `ExitDownloadService`, `ExitAppUiAndDownloadService`, `IDMTileSettingsActivity` | Icon swap restart, notification opt-out, exit helpers, QS-tile settings | `dialog_app_icon_chooser`; dialog themes; mostly no own UI |

**Settings / adblock / hosts**

| Activity | Purpose | Layouts / menus |
|---|---|---|
| `idm.internet.download.manager.IDMSettingsActivity` | 1DM settings: General, Automation, Notification, Retry, Proxy, Torrent, Advanced, Overlay notification window, Browser settings | Preference screens (`pref_general`, `pref_automation`, ...), `toolbar_settings_idm`, `bottom_sheet_settings_search`, `row_settings_*` |
| `acr.browser.lightning.activity.SettingsActivity` | Browser settings: General, Media, Bookmark, Display, Privacy, Website permissions, Site settings list, Userscripts, Accessibility, Advanced, FAQ | Preference screens, `toolbar_settings` |
| `HostsManagement`, `HostsSourceManagement`, `HostsWhitelistManagement` | Hosts blocking sources and whitelist | `activity_hosts_*`, `hosts_source_row`; `host_management`, `hosts_sources`, `hosts_whitelist_sources` |
| `AdblockWhitelistActivity`, `BadFiltersManagement`, `ManualFilterSourceActivity`, `HideElementFilterSourceActivity`, `AdblockerSourceManagementActivity`, `PageResourceListActivity` | Adblock whitelist, bad filters, manual/cosmetic filters, source list, per-page request list | `activity_adblock_whitelist`, `activity_bad_filters_management`, `activity_manual_filters`, `browser_hide_element_*`, `row_adblocker_source_list`, `activity_page_resource_list`, `row_page_resource_*`; `menu_adblocker_*`, `menu_page_resources_*`, `menu_hide_element_filters` |

**Browser**

| Activity | Purpose | Layouts / menus |
|---|---|---|
| `acr.browser.lightning.activity.MainActivity`, `BrowserLauncher`, `IncognitoActivity` | Browser, incognito, external link/text handler | `activity_main` / `activity_main_bottom`, `browser_content`, `toolbar`, `toolbar_bottom`, `toolbar_content*`, `search`, `tab_strip`, `tab_drawer`, `bookmark_drawer`, `translate_bar`, `bottomsheet_*`; `main`, `main_browser`, `incognito` |
| `ReadingActivity`, `TextViewerActivity` | Reader mode, page source viewer | `reading_view`, `activity_page_source`; `reading`, `menu_text_viewer` |
| `BrowserHistoryActivity`, `WebSiteSettingsActivity`, `WebsiteSettingsListActivity` | History, per-site settings | `activity_browser_history`, `history_row`, `activity_web_site_settings`, `row_site_settings`; `menu_browser_history`, `menu_history_row`, `menu_site_settings*` |
| `GrabberActivity` | Media link grabber | `activity_grabber`, `dialog_grabber`, `grabber_link_row`; `menu_grabber` |
| `PasswordManagerActivity`, `SavedPasswords` | Browser password manager (PIN + biometrics), legacy saved passwords | `activity_password_manager`, `row_password_item`, `dialog_add_edit_password`, `strip_password_*`, `bottom_sheet_password_credential_group`; `menu_password_manager`, `menu_password_row`, `menu_passwords` |
| `UrlToAppMappingActivity`, `ShortcutMenuStripSettingsActivity`, `FileChooserCameraActivity` | Domain-to-app mapping, shortcut strip, camera file chooser | `dialog_open_in_app_mapping`, `activity_shortcut_menu_strip`, `row_shortcut_menu_strip_*`; `menu_url_to_app_mapping`, `menu_menu_strip_row` |
| `userscript.activities.UserScript*` | Userscript list, log, permissions | `activity_userscript_*`, `item_userscript_*`; `menu_userscript_*` |

**Backup, media, miscellaneous**

| Activity | Purpose | Layouts / menus |
|---|---|---|
| `backup.BackupRestoreActivity` | Backup location, data selection, automatic backup, restore | `activity_backup_restore`, `row_backup_*`; `menu_backup_restore` |
| `MediaPlaybackService` | Background media playback + overlay player | 21 `video_overlay_*` layouts (controls, seek, subtitles, equalizer, lock) |
| `Scheduler` (tab) | Scheduled downloads | `scheduler` |
| `Import download`, `Batch download`, `Grabber` | Link import / batch / capture flows | `import_download`, `new_download_batch`, `dialog_grabber` |

---

## 2. Color palette

### 2.1 Brand, primary and accent

| Token | Value | Notes |
|---|---|---|
| `color/primary` | `#FF5E35B1` | Deep Purple 600; `colorPrimary` of `AppTheme` |
| `color/primary_dark` | `#FF5E35B1` | Same value; status bar in `AppTheme` |
| `color/accent` | `#FF7E57C2` | Deep Purple 400; `colorAccent`, checkboxes, links, selection |
| `color/purple` | `#FF715899` | Secondary purple used by theme/customization UI |
| `color/buttonColor` | `#FF7986CB` | Indigo 300-style button tint |
| `color/secondaryColorLight` | `#FF6666BB` | Muted purple for secondary text/links on light |
| `color/tabIndicator` | `#FFFFD54F` | Amber 300 underline of the active tab |
| `color/ic_launcher_background` | `#FF0C84C2` | Launcher-icon background (blue), independent of the purple UI palette |

Captured home screen shows a solid purple toolbar with white text, consistent with the
`AppTheme` brand palette. The app also ships a Theme setting and downloadable themes, so the
toolbar color is user-selectable.

### 2.2 Surfaces

| Token | Light | Dark / black |
|---|---|---|
| `color/background` | `#FFFFFFFF` | `#FF303030` (`background_dark`); black theme `#FF000000` |
| Toolbar `color/primary_color` | `#FFFFFFFF` | `#FF424242` (`primary_color_dark`) |
| `color/drawer_background` | `#FFFFFFFF` | `#FF424242` |
| Card background (9-patch center) | `#FFFFFFFF` | `#FF424242` |
| `color/secondary_color` (status bar) | `#FFFFFFFF` | `#FF2E2E2E` (`secondary_color_settings_dark`) |
| `color/address_bar_background_light` | `#FFF8F8F8` | - |
| `color/efefef` / `#FFEFEFEF`, `color/ddd` / `#FFDDDDDD`, `color/cccccc` / `#FFCCCCCC`, `color/cfcfcf` / `#FFCFCFCF` | neutrals | - |
| `color/circle_background` | `#FFF2F2F2` | - |
| `color/gray_list_bg` | `#0D000000` | 5% black row overlay |

### 2.3 Text, dividers and icon tints

| Token | Value | Usage |
|---|---|---|
| `color/textColor` | `#FF000000` | Primary text (light) |
| `color/text_color` | `#FF575757` | Secondary text on light |
| Theme `menuItemTextColor` | black (light) / white (dark) | Menu and drawer labels |
| `color/hint_text` | `#FFBDBDBD` | Input hints |
| `color/secondaryColorDark` | `#FFAAAAAA` | Secondary text on dark |
| `color/disabled` | `#FF888888` | Disabled text |
| `color/divider_light` | `#1F000000` | 12% black hairline |
| `color/divider_dark` | `#1FFFFFFF` | 12% white hairline |
| Theme `layoutDivider` | `#FFCCCCCC` (light) / `#FF575757` (`back_dark`) | List separators |
| `color/icon_light_theme` | `#8A000000` | 54% black icons |
| `color/icon_light_theme_disabled` | `#40000000` | 25% black |
| `color/icon_dark_theme` | `#FFFFFFFF` | Icon tint on dark |
| `color/icon_dark_theme_disabled` | `#8AFFFFFF` | 54% white |

### 2.4 Status and semantic colors

| Token | Value | Meaning |
|---|---|---|
| `color/successColor` | `#FF8CA638` | Success (olive green) |
| `color/failureColor` | `#FFF46C36` | Failure / upgrade accent (orange) |
| `color/warningColor` | `#FFFFA900` | Warning (amber) |
| `color/errorColor` | `#FFD50000` | Error (red) |
| `color/infoColor` | `#FF3F51B5` | Informational (indigo) |
| `color/allowed` | `#FF2E7D32` | Allowed request/resource |
| `color/blocked` | `#FFE53935` | Blocked request/resource |
| `color/redirected` | `#FF888888` | Redirected request |
| `color/ssl_valid` | `#FF66BB6A` | Valid TLS |
| `color/ssl_invalid` | `#FFFF9800` | Invalid TLS |
| `color/ssl_no` | `#FFEF5350` | No / broken TLS |
| `color/edittext_error_default` | `#FFE7492E` | Form validation error |
| `color/biometric_error_color` | `#FFFF5722` | Biometric failure |

### 2.5 Progress, tabs and browser chrome

| Token | Value | Usage |
|---|---|---|
| `color/progressview_light` | `#FFDDDDDD` | Progress track on light |
| `color/progressview_dark` | `#FF689F99` | Progress track on dark |
| `color/progressview_selection` | `#FF999999` | Progress fill neutral |
| `color/progressview_error` | `#FFF59714` | Progress fill on error |
| `color/tabNotSelected` | `#FF999999` | Inactive tab label |
| `color/darkLink` | `#FF46BDDD` | Link color in dark browser |
| `color/ellipsistextcolor` | `#FF27ABDE` | "..." overflow text |
| `color/snackview_bg_color` | `#FF323232` | Snackbar surface |
| `color/vpnHeader` | `#FFF01313` | VPN promo header (red) |
| `color/overlayBackground` | `#CCF46C36` | Overlay notification panel (80% orange) |
| `color/overlayProgressbar` | `#CC8CA638` | Overlay progress (80% olive) |

Dark-mode accent override: `AppThemeDark` sets `colorAccent` / `cbrbColor` to `#FF80CBC4`
(teal 200) instead of the purple accent, so checked controls turn teal in dark mode.

### 2.6 Theme wiring

Three parallel theme families exist:

1. `AppTheme` / `AppThemeDark` - a heavily customized AppCompat theme with ~80 app-specific
   **icon attributes** (see 4.4) plus `colorPrimary` / `colorAccent`.
2. `Theme.LightTheme` / `Theme.DarkTheme` / `Theme.BlackTheme` - modern themes derived from
   `Theme.AppCompat.Light` / `Theme.AppCompat`, with white/grey toolbars and list styling.
3. `DefaultAppTheme` (application default) - extends `AppTheme` but sets `colorPrimary`,
   `colorPrimaryDark` and `colorAccent` to `@color/transparent`, delegating the visible color
   to the toolbar/drawable itself.

This is not a single token system: the same UI element can resolve to different colors
depending on which of the three families is applied. HyperDM should take the semantic intent,
not the duplication.

---

## 3. Typography

**Family:** the base TextView style (`RobotoTextViewStyleBrowser` / `RobotoTextViewStyle`,
parent `Theme`'s textViewStyle) sets `fontFamily = "sans-serif-light"` - Roboto Light for all
default text. One font is bundled: `res/font/roboto_medium_numbers.ttf`, for tabular
numerals in progress/speed/size fields (referenced from code, not from any layout).

There is no formal type-scale resource set; sizes are set per layout. Measured distribution
across the app-owned layouts (`textSize` occurrences):

| Size | Occurrences | Observed role |
|---|---|---|
| 14sp | 298 | List-row title, body, buttons, dialog search field - the default |
| 16sp | 104 | Screen/section title, drawer header, dialog message, empty-state text |
| 13sp | 78 | Secondary line, dense labels |
| 15sp | 39 | Intermediate labels |
| 12sp | 33 | Section headers, tab labels, list header |
| 18sp | 31 | Large title (e.g. "Download file!" dialog title) |
| 11sp | 25 | Download-row metadata: status - size - percent - speed - ETA |
| 17sp | 1 | One-off |
| 10sp | badge | `badge_text_size` for counts |

Additional named sizes: `bottom_text_size` 12sp, `default_navigation_text_size` 12sp,
`default_navigation_active_text_size` 14sp, `dialog_button_font_size` 14sp,
`floating_label_text_size` 12sp, `label_font_size` 14sp.

Spans are rare: bold (`textStyle=bold`) appears on drawer/section headers; the rest is plain
Roboto Light with color and size carrying hierarchy.

---

## 4. Spacing, shape, elevation and icons

### 4.1 Spacing rhythm

The app uses a **5dp base grid**, not 4/8dp. Counts across app layouts:

| Padding | Count | | Margin | Count |
|---|---|---|---|---|
| 5dp | 87 | | 10dp | 1025 |
| 10dp | 78 | | 15dp | 307 |
| 8dp | 50 | | 5dp | 267 |
| 6dp | 36 | | 20dp | 80 |
| 12dp | 21 | | 8dp | 61 |
| 4dp | 16 | | 4dp | 62 |
| 2dp | 15 | | 2dp | 62 |
| 15dp | 13 | | 6dp | 32 |
| 20dp | 12 | | 16dp | 11 |

Named constants: `activity_horizontal_margin` / `activity_vertical_margin` 16dp,
`default_padding` 8dp, `extra_padding` 16dp, `inner_components_spacing` 8dp,
`navigation_width` 260dp, `nav_header_height` 160dp, `search_bar_height` 48dp,
`fab_margin` 16dp, `menu_min_width` 270dp.

Practical rules observed:

- 10dp is the universal gutter (card side margins, icon-to-text gaps, row insets).
- 15dp is the dialog content gutter; 20dp the dialog title inset.
- 5dp is the compact vertical rhythm inside rows and between meta lines.
- 16dp is the screen edge margin where a full-width form is used.

### 4.2 Component heights (measured or declared)

| Element | Height |
|---|---|
| Toolbar / app bar | 56dp (147 px at 2.625x) |
| Status tabs row | 48dp (126 px) |
| Download row (min) | 64dp (168 px) |
| Row leading icon | 32dp wide (84 px), full row height |
| Trailing row actions | 48dp (126 px) touch targets |
| Tab drawer row | 56dp |
| Tab strip | 30dp |
| Search bar | 48dp |
| Footer | 48dp |
| FAB | 56dp normal / 40dp mini; 36dp icon (24dp mini) |
| Navigation drawer | 260dp wide |

### 4.3 Shape and elevation

| Token | Value |
|---|---|
| Card corner radius | 2dp (`cardview_default_radius`, CardView library default) |
| Card background | 9-patch `card_background.9.png` (12x17 px at xhdpi) / `card_background_dark.9.png` (16x22 px) - a soft rounded rect, roughly 4-6dp radius |
| Control corner | 2dp (`compat_control_corner_material`) |
| Dialog / sheet corners | Material 3 library defaults (28dp for M3 dialogs, etc.) |
| Toolbar elevation | 2dp (top and bottom browser toolbars) |
| Drawer elevation | 10dp (`def_drawer_elevation`) |
| FAB elevation | Library defaults (6dp resting) |

Flat by default: elevation is used only to separate the toolbar (2dp) and the drawer (10dp);
cards rely on their 9-patch shadow and 5dp vertical margins rather than elevation.

### 4.4 Icon system

The most distinctive design decision: every action icon is a **theme attribute**, not a
hardcoded drawable. `AppTheme` defines ~80 attributes - `addIcon`, `backIcon`, `deleteIcon`,
`pauseIcon`, `shareIcon`, `settingsIcon`, ... - and `AppTheme` / `AppThemeDark` map each to a
`*_light` or `*_dark` drawable. Layouts reference `?attr/xxxIcon`, so the whole app flips
icon color with the theme.

- 325 unique `ic_*` base icons; 511 files including light/dark pairs.
- Sizes: 24dp default action icon, 32dp in download rows, 48dp touch target, 36dp FAB icon.
- Icons are line/solid single-color glyphs tinted by the theme; no multicolor icon set.
- Media file types get their own icons (`ic_action_*_file_format_*`), as do browser actions,
  torrent states, and status codes.

---

## 5. Component patterns by screen class

### 5.1 Download home (`activity_main_idm` + `app_bar_main` + `download_list`)

- **DrawerLayout** (260dp drawer) with a header row ("Settings", 16sp bold, leading icon),
  a `RecyclerView` of categories (`Everything`, `Torrents`, `Compressed`, `Documents`, `Music`,
  `Videos`, `Subtitles`, `Photos`, `Programs`, `Others`), a promo row ("Upgrade to 1DM+",
  white text on a `#FF8CA638` success-green surface), and the download location at the bottom.
- **Toolbar** 56dp: title + five 48dp icon actions (search, sort, browser, add torrent,
  overflow). No hero area; content starts immediately below.
- **Tabs as counters**: `ALL (1)`, `DOWNLOADING (1)`, `FINISHED (0)`, `ERROR (0)` in a 48dp
  horizontal scroll strip, active tab underlined with a thin amber (`#FFD54F`) indicator.
  Visible tabs are configurable in settings.
- **ViewPager** of lists, each a pull-to-refresh `SwipeRefreshLayout`.
- **Persistent warning bar** at the top of the list for a fixable condition:
  "The download location is not writable. Click to fix" (orange, tappable).
- **Empty state**: "No records found!" 16sp centered plus sticker-like TIPS / HELP / WATCH
  TUTORIAL buttons, help link, and a VPN offer row (dismissible) - an ad-bearing variant of
  an empty state.
- **FAB speed dial**: main FAB (switch to browser) + expandable menu with add-link,
  add-clipboard and add-file actions.

### 5.2 Download row (`download_row_new`)

A compact 64dp row built around a custom `ProgressView`:

- 32dp file-type icon at the left.
- 10dp gap, then a two-line text block:
  - title 14sp, single line, ellipsized (`name`);
  - meta line 11sp with three fields: status, transferred/total size and percent, speed/ETA.
    Fields are 5dp apart, each with a max width (150dp / 120dp) and ellipsis.
- Trailing 48dp actions: pause/resume and overflow.
- The row background doubles as a progress surface (`pColor = ?progressViewColor`), so
  progress is shown without a separate bar.
- Long-press enters multi-select; `multi_row_download` exposes move up/down, resume,
  refresh link, change settings, redownload, remove, copy link, properties.

### 5.3 Download editor (`new_download`, `download_option`)

- Dialog/screen title 18sp ("Download file!", "File(s) detected!").
- Label-above-field form: `Link:`, `Download/Referer page link`, `Save as:`, `Size:`,
  `Download Location:` with the storage path inline and free space ("Storage: 6.48GB/9.70GB,
  66.8% free").
- Every text field is a MaterialEditText at 14sp with a floating hint.
- Transfer options are **checkbox chips in a wrapping row**: Wifi only, Retry, Use proxy,
  Hidden file, advanced method, sequential, disable file move.
- Sliders for "Number of parts" (1-32) and download/upload speed limits.
- Bottom action bar: ADD (neutral), CANCEL (negative), CONNECT (positive), each 48dp tall.
- The multi-link variant lists detected files with checkboxes, per-file size, select-all and a
  total selected size.

### 5.4 Browser chrome (`activity_main_bottom`, `toolbar_bottom`, `tab_strip`, `tab_drawer`)

- Bottom-toolbar option: toolbar at the bottom, 2dp elevation, `colorPrimary` background,
  search/address action, tab strip directly above it (30dp), progress line.
- Address bar is a rounded pill containing SSL status icon, URL/search field, and reload.
- Tab count is a chip; the download arrow and overflow are one tap away.
- **Tab drawer**: "Tabs" header, "+" new tab, tab search, list rows 56dp tall with 24dp
  favicon, title and 11sp secondary line, 48dp close/action area; bottom bar with
  Exit / Back / Home / Forward / New Tab.
- **Bookmark drawer**: "Bookmarks" header, search, sort, list, bottom actions
  (Open, desktop toggle, add bookmark, reading mode).
- Overflow menu is a long single-column list of text items, not a grid.

### 5.5 Settings

- Each settings group is its own screen reached from a header list: 1DM has General,
  Automation, Notification, Retry, Proxy, Torrent, Advanced, Overlay window, Browser settings;
  the browser has General, Media, Bookmark, Display, Privacy, Website permissions,
  Site settings list, Userscripts, Accessibility, Advanced, FAQ.
- Rows are **cards**: `CardView` with 10dp side margins, 5dp vertical margins, inner 5dp
  top/bottom padding, 10dp icon/text margins. Variants: no-selection, selection (switch),
  icon, editable icon.
- A settings search bottom sheet (`bottom_sheet_settings_search`) is available.
- The overlay-notification settings screen exposes width, height, text size, colors,
  alignment and offsets - a mini design-token editor for one component.

### 5.6 Dialogs and sheets

72 dialog layouts, all Material/AppCompat based:

- Standard anatomy: 18-20sp title, 16sp message, content list, 48dp text buttons at the
  bottom right (ADD / CANCEL / CONNECT or OK / Cancel).
- List dialogs use a 14sp search field, optional checkbox filters, and a RecyclerView.
- Actionable lists (`dialog_actionable_list`) combine search + checkbox + message + list.
- Bottom sheets cover settings search, translation, password credential groups, start-page
  options and userscript sources.
- Pickers (date, time, number, expiration, HMS, ringtone, file) are separate layouts; the
  date/time pickers use a custom three-key keypad rather than the platform widgets.

### 5.7 Torrent details

- Tabbed detail screen: Status, Files, Peers, Trackers (`TabLayout` + ViewPager).
- Status is a label/value grid: Status, Speed, Downloaded, Uploaded, Share ratio, ETA, Peers,
  Seeders, Active time, Seeding time, Availability, Pieces.
- Files tab is a checkbox tree with priority, search, sequential and folder-view toggles,
  Select all / Reset / Apply.
- Peers/trackers are dense list rows with an empty state ("No peers connected").

### 5.8 Password manager

- List + FAB, empty state "No saved passwords".
- PIN entry dialog (`Enter PIN`, confirm, "Enable Biometric Unlock", "Use Biometric") and a
  fingerprint prompt dialog.
- Add/edit dialog with domain, username, password, notes, "Generate password", HTTPS-only
  note. Credential suggestion chips in the browser strip.

### 5.9 Media overlay player

21 `video_overlay_*` layouts: top bar, bottom controls, play/seek/status, lock button, gesture
indicator, seek preview, subtitle view + timing + popup, equalizer popup/chip/band row,
selector popup, toolbar row/column/item/icon/title/spacer, action feedback and loading
progress. Controls are icon-only over the video, with auto-hide.

### 5.10 Cross-cutting patterns

- Every list screen shares a skeleton: toolbar + "No records found!" + RecyclerView/ListView
  + FAB + progress wheel + optional ad banner.
- Contextual action mode reuses the same row layout with a selection overlay
  (`selected_light` `#0F000000`, `selected_dark` `#0FFFFFFF`).
- Destructive/attention actions are colored via the semantic palette (orange/red), not by
  changing the whole surface.
- Dark mode is a full asset swap (light/dark drawables and color selectors), not a tint.

---

## 6. What HyperDM should borrow

Focused on clarity and information density, not branding:

1. **Two-line, 64dp download row**: 14sp title + one 11sp meta line (status, size/percent,
   speed/ETA) + 48dp trailing actions. Extremely dense but scannable.
2. **Tabs as counters with a thin active underline** (`ALL (1)`) instead of a bottom nav on the
   download screen - cheap to scan with many items and easy to configure.
3. **Progress embedded in the row surface** rather than a separate progress bar per item.
4. **A persistent, tappable warning bar** for fixable conditions ("location is not writable",
   SAF permission revoked, failed job) instead of a modal or a toast.
5. **Label-above-field forms with inline context**: storage path with free-space summary,
   checkbox chips for transfer options, one primary action at the bottom.
6. **Explain-before-permission**: a short "why" screen, then the SAF tree picker, then the
   system confirmation - the sequence HyperDM's storage flow should mirror.
7. **Card-grouped settings with leading icons** and one group per screen, plus settings search.
8. **Semantic status palette** (green success, orange failure/warning, red error, indigo info,
   plus the TLS valid/invalid/none trio) used consistently in lists and details.
9. **Themed icon attributes** (light/dark pairs referenced by `?attr/...`) so dark mode is a
   resource swap rather than a code path - worth adopting as a token layer.
10. **Tabular numerals** (`roboto_medium_numbers`) for speed, size, ETA and percentages.
11. **A 5dp-based spacing rhythm with a 10dp gutter** - consistent, even if HyperDM prefers a
    4dp grid; what matters is one base unit and a dominant gutter.
12. **Restrained elevation**: 2dp for bars, one shadow level for cards, a flat content area.

What **not** to copy:

- Ad banners, VPN promo rows, "Upgrade" nags and the first-launch ad dialog.
- The three parallel theme families and the resulting color ambiguity.
- 517 layouts and per-layout magic numbers instead of a token layer.
- Roboto Light as the default for body text (thin at small sizes on low-density screens).
- Duplicated light/dark asset pairs instead of theme-aware color state lists.
