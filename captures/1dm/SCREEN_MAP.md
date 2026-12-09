# 1DM+ v20.0 (Premium) - Screen & Navigation Map

Static navigation map for driving 1DM+ in an emulator and capturing every screen.

| Item | Value |
|---|---|
| Source APK | `C:\Users\pavan\PROJECTS\HyperDM\1DM v20.0 (Premium).apk` |
| Package | `idm.internet.download.manager.plus` |
| versionName / versionCode | `20.0` / `30257` |
| minSdk / targetSdk / compileSdk | 24 / 35 / 37 (compileSdk is the APK's own build metadata) |
| Application class | `acr.browser.lightning.app.BrowserApp` (Lightning Browser base + IDM download manager) |
| App label | `1DM+`; browser label `1DM+ Browser` |
| Inspected | APK copied to `%TEMP%\1dm-recon` and unzipped; manifest/resources read with `aapt2` 36.1.0 (`dump xmltree`, `dump resources`). Nothing from the APK was executed. |

> **Trust note:** this is a repackaged "premium" build. The first launch already captured in
> `captures/1dm/01-home.xml` is a LITEAPKS ad dialog ("LITEAPKS", "Safest and Fastest",
> "Endless Modded Apps & Games, All in One Place. Get LITEAPKs App Store Now", a
> "Don't show again" switch, and `CLOSE` / `DOWNLOAD✅` buttons). Install and drive it only in a
> disposable emulator, never on a personal device or with real credentials.

---

## 1. Components

82 app-owned components were declared: **52 activities + 14 activity-aliases + 13 services + 2 receivers + 1 provider**.
The manifest also merges many third-party SDK components (Firebase, Play services, ads, Dropbox, AndroidX); those are omitted here except where they add a visible entry point.

### 1.1 Entry points and exported activities with intent filters

| Component | Type | Exported | Filters / actions |
|---|---|---|---|
| `idm.internet.download.manager.MainActivity` | activity | true | `MAIN` + `LEANBACK_LAUNCHER` (TV launcher; on phones the alias below is the icon) |
| `idm.internet.download.manager.LauncherDefault` → `MainActivity` | activity-alias | true | `MAIN` / `LAUNCHER` + `DEFAULT` - **the normal 1DM+ launcher icon** |
| `idm.internet.download.manager.LauncherAlt01..04` → `MainActivity` | activity-alias x4 | true, `enabled=false` | `MAIN` / `LAUNCHER`; alternative app icons, enabled from Settings > App icon |
| `acr.browser.lightning.activity.MainActivity` | activity | true | `MAIN` + `BROWSABLE` + `APP_BROWSER`; `info.guardianproject.panic.action.TRIGGER` |
| `acr.browser.lightning.activity.BrowserLauncher` | activity | true | `VIEW` (http/https `*/*`), `VIEW` (http/https), `SEND` (`*/*`), `SENDTO` (`*/*`), `WEB_SEARCH` x2, `PROCESS_TEXT` (`text/plain`) - **main browser entry** |
| `acr.browser.lightning.activity.IncognitoActivity` | activity | true | `INCOGNITO`; panic `TRIGGER` |
| `acr.browser.lightning.activity.ReadingActivity` | activity | true | `READING` (reader mode) |
| `acr.browser.lightning.activity.SettingsActivity` | activity | true | `SETTINGS` - browser settings |
| `idm.internet.download.manager.Downloader` | activity | true | `VIEW` (no data); `VIEW` + `BROWSABLE` for `1dmdownload:` / `idmdownload:` schemes - download editor |
| `idm.internet.download.manager.UrlHandlerDownloader` → `Downloader` | activity-alias | true | `SEND` (`*/*`), `SENDTO` (`*/*`), `VIEW` `magnet:`, `VIEW` `file:`/`content:` `*.torrent`, `VIEW` http/https with media mime types (HLS/DASH/MP4/OGG/…), `VIEW` http/https `video/*`, `application/*`, `audio/*` - **share/open handler for downloads** |
| `idm.internet.download.manager.CustomThemePreviewActivity` | activity | true | `VIEW` http/https/idmtheme for `apps2sd.info` path `/theme/id/` |
| `idm.internet.download.manager.IDMTileSettingsActivity` | activity | true | `QS_TILE_PREFERENCES` (Quick Settings tile settings) |
| `idm.internet.download.manager.ExitDownloadService` | activity | true | `VIEW` - exit helper |
| `idm.internet.download.manager.ExitAppUiAndDownloadService` | activity | true | `VIEW` - exit helper |
| `acr.browser.lightning.activity.WebsiteSettingsListActivity` | activity | true | none |
| `acr.browser.lightning.activity.AdblockerSourceManagementActivity` | activity | true | none |
| `acr.browser.lightning.activity.PageResourceListActivity` | activity | true | none |
| `acr.browser.lightning.activity.ManualFilterSourceActivity` | activity | true | none |
| `acr.browser.lightning.activity.HideElementFilterSourceActivity` | activity | true | none |

Disabled launcher aliases (present but `enabled=false`): `MainActivityLauncher` and `MainActivityLauncherAlt01..04`, `IncognitoActivityLauncher` and `IncognitoActivityLauncherAlt01..04`.

### 1.2 Internal activity screens (not exported - reach via in-app navigation)

These have no intent filter, so on a normal build `adb shell am start` cannot reach them; open them from the UI.

- **Home / downloads:** `MainActivity` (idm), `DownloaderForSkipEditor`, `FolderPicker`, `TorrentDetails`, `Archive`, `ColorSelection`, `AppIconRestartActivity`, `NotificationOptOutActivity`, `WebsiteDownloadLimit`, `DomainPartLimitActivity`.
- **Settings / adblock / hosts:** `IDMSettingsActivity`, `HostsManagement`, `HostsSourceManagement`, `HostsWhitelistManagement`, `AdblockWhitelistActivity`, `BadFiltersManagement`.
- **Backup / passwords:** `backup.BackupRestoreActivity`, `SavedPasswords`, `acr...PasswordManagerActivity`.
- **Browser internals:** `BrowserLauncherInternal`, `NormalBrowserNewTabLauncherInternal`, `IncognitoBrowserNewTabLauncherInternal`, `BrowserHistoryActivity`, `WebSiteSettingsActivity`, `FileChooserCameraActivity`, `TextViewerActivity`, `GrabberActivity`, `UrlToAppMappingActivity`, `ShortcutMenuStripSettingsActivity`, `DisableMainActivityLauncher`, `DisableIncognitoActivityLauncher`.
- **Userscripts:** `userscript.activities.UserScriptListActivity`, `UserScriptLogActivity`, `UserScriptPermissionActivity`, `UserscriptNotificationActivity`.

### 1.3 Services, receivers, providers

| Component | Type | Exported | Purpose |
|---|---|---|---|
| `idm.internet.download.manager.DownloadService` | service | true | Foreground download engine (`:DownloadService`, specialUse FGS) |
| `acr.browser.lightning.activity.MediaPlaybackService` | service | false | Media playback (`:MediaPlaybackService`, mediaPlayback FGS) |
| `idm.internet.download.manager.MediaScannerService` | service | true | MediaStore scanning (`:MediaScannerService`) |
| `idm.internet.download.manager.IDMTileServicePrimary/Secondary/Tertiary/Quaternary` | service x4 | true | Quick Settings tiles (`:IDMTileService`) |
| `idm.internet.download.manager.IDMFirebaseMessagingService` | service | true | Push (`MESSAGING_EVENT`) |
| `idm.internet.download.manager.IDMVpnService` | service | false | Custom-DNS VPN (`VpnService`) |
| `idm.internet.download.manager.CheckAppVersion` | service | false | Update check |
| `idm.internet.download.manager.backup.AppActionBackupService` | service | false | Automatic backups |
| `idm.internet.download.manager.TempFilesDeletionService` | service | false | Temp cleanup |
| `idm.internet.download.manager.LogcatCaptureService` | service | false | "Capture app log" |
| `idm.internet.download.manager.DownloadReceiver` | receiver | true | `BOOT_COMPLETED`, `QUICKBOOT_POWERON`, HTC quickboot |
| `DownloadService$SystemDownloadCompleteReceiver` | receiver | true | `DOWNLOAD_COMPLETE` |
| `androidx.core.content.FileProvider` | provider | false | `idm.internet.download.manager.plus.provider` |
| `acr.browser.lightning.constant.StartPageClipboardImageProvider` | provider | false | start-page clipboard images |

---

## 2. Menu resources

51 menu resources exist (55 files with `menu-large` / `menu-xlarge` variants of `main.xml` and `incognito.xml`). Dark/light duplicates are merged below.

| Menu | Items (label - id) |
|---|---|
| **main_menu_idm** (home overflow) | Search - action_search; Sort - action_sort (Date desc/asc, Name desc/asc, Size desc/asc, Custom); Browser - action_open_browser; Add torrent - action_add_torrent; Action - action_action (Start all, Pause all, Select all, Remove all, Remove all finished, Remove leftover part files, Import download, Other stuffs); Preview video - action_preview; Batch download; Export download links; Clear inactive notifications; Password manager; Limit number of parts for domains; Website download limit; Storage info; Capture app log; Clear data & cache; Download theme; Download Location; Manage adblock hosts & filters; Grabber; Update app; Disable battery optimization; Data usage limit; Settings search; Help; FAQs; Watch Tutorial; Scheduler not working; Fix background downloading issue; Backup & Restore; Save tokens; Give Folder permission; Export data; Import data; Manage open tabs; Submit feedback/report issue; Join our Reddit community; About |
| **main** (browser overflow) | Download count; New Tab; Switch to Incognito; Return to 1DM+; Exit Browser; Remember tabs & Exit Browser; Use proxy; Block Ads; Add/Remove domain whitelist; Capture audio/video; Login using external browser; Grabber; History; Clear browsing data; View page source / with…; Print page; Save page; Saved pages; Find in Page; Copy link; Add to Homescreen; Add to Shortcuts; Bookmarks; Share; Request desktop site; Enable JavaScript; Add Bookmark; Reader Mode; About; Settings; Clear website data; Manage open tabs; Userscripts; Translate page; Password manager; Hide element; Enter picture-in-picture; Background play; force video fullscreen; clone tab; read webpage aloud; open from clipboard; site settings; view page resources; open in app; block images; open in background. |
| **main_browser** (short browser menu) | New Tab; Switch to Incognito; Return to 1DM+; Exit Browser; Use proxy; Block Ads; Add/Remove domain whitelist; Capture audio/video; Login using external browser; Grabber; History; Clear browsing data; View page source / with…; Print page; Save page; Saved pages; Find in Page; Copy link; Add to Homescreen; Add to Shortcuts; Bookmarks; Share; Request desktop site; Enable JavaScript; Add Bookmark; Reader Mode; About; Settings |
| **incognito** | Same browser items, no "Return to 1DM+" / remember-tabs |
| **menu_download_row** | Decrypt file; Merge file; Force file merge; Open; Share; Open folder; Seed; Torrent details; Resume; Force recheck; Force start; Refresh link; Refresh link in browser; Update Download/Referer page link; Add to scheduler; Remove from scheduler; Change settings; Redownload; Redownload with additional options; Remove; Copy download link; Export download; Copy/Move/Rename file(s); Update decryption key; Properties |
| **multi_row_download** (multi-select) | Move up; Move down; Resume; Refresh link; Refresh link in browser; Change settings; Redownload; Redownload with additional options; Remove; Copy download link; Properties |
| **captured_download_row** | Stream; Preview; Download; Remove link; Copy download link; Share link; Show download link; Search by image; Search by image in background |
| **main_menu_idm** sort submenu | date_desc/asc, name_desc/asc, size_desc/asc, custom |
| **folder_picker** | File Chooser; Search; Sort (date/name/size asc/desc); Create folder |
| **menu_browser_history** | Search; Sort; Filter; Limit; Select all; Share; Delete; Open in new tab/background tab/incognito tab; Copy link; Clear History |
| **menu_history_row** | Open in new tab/background/incognito; Copy link; Share; Delete |
| **menu_saved_pages** | Select all; Delete; Reader Mode; View in browser; View live page; Share |
| **menu_archive_row** | View; Reader Mode; View in browser; View live page; Edit; Delete; Share |
| **reading** (reader mode) | Search; Text-to-speech; Invert color; Text size; Text color; Reset text color & size; Save |
| **menu_text_viewer** | Search; Save; Text size; Word wrap |
| **menu_password_manager** | Search; Settings; Delete; Import; Export; Change PIN; Lock Password Manager |
| **menu_passwords** | Delete all |
| **menu_password_row** | Update; Delete |
| **menu_password_manager_settings** | (settings switches) |
| **menu_backup_restore** | Reset configurations |
| **menu_torrent_details** | Resume; Pause; Sort (default, name, size, progress); Force recheck; Force reannounce; Copy torrent hash; Copy magnet link; Save torrent file; Remove torrent; Edit trackers; Speed limit |
| **menu_grabber** | Search; Filter; Sort (size, detected, name); File type; Set number of threads; Export links |
| **menu_adblocker_source_list** | Search; Help; Add filter source; Filter settings; Update filters; Force update filters; Manage website whitelist; Manage hosts whitelist; Manage disabled filters; Manage hide elements; Delete filter cache; Reset Adblocker to default; Watch Tutorial |
| **menu_adblocker_source_row** (dark/light) | Update; Force update; Edit; Delete; Copy link; Share link; View source file; Delete filter cache; Details |
| **menu_adblocker_manual_source_row** (dark/light) | Warning; Add filters; Edit filters; Edit filters (combined mode); Delete filters; Copy filters; Share filters; Save filters; Save filters (As high priority); Details |
| **menu_manual_filters** | Search; Edit filters; Delete filters |
| **menu_page_resources_list** | Search; Status (All, Blocked, Redirected, Allowed, Whitelisted, Cosmetic, First/Third party); Type (All, Webpage, IFrame, Popup, New Tab, Download, Load url, JS, CSS, Image, Audio, Video, Font, Ajax, WebSocket, unknown) |
| **menu_page_resources_network_row** (dark/light) | Preview; Disable blocking/whitelisting filter; Allow this resource/popup/new tab/download/load-url request; Block resource domain/url/using filter; Block popup/new tab/download/load-url using filter; Open in new tab/incognito; Open link in download editor; Copy link; Share link; Details |
| **menu_page_resources_cosmetic_row** (dark/light) | Copy; Share; Details |
| **menu_hide_element_filters** | Search; Delete; Edit filters; Import; Export |
| **menu_hosts_row** | View; Edit; Share; Delete |
| **host_sources / hosts_whitelist_sources** | Add (hosts); Search, Delete all, Import, Export (whitelist) |
| **host_management** | Hosts sources; Manage whitelist; Use hosts entry to block entire website; Disable default hosts file; Download and rebuild hosts; Auto download & rebuild every N days; Help |
| **menu_domain_part_limit** | Export data; Import data; Delete all |
| **menu_url_to_app_mapping** | Search; Help; Sort (domain name/mapping asc/desc); Delete; Import; Export; Export all; Reset |
| **menu_custom_theme** | Search; Reset; Export theme; Import theme; Share theme; Submit theme; Download theme; About |
| **menu_edit_delete_row** | Edit; Delete |
| **menu_menu_strip_row** | Edit; Delete |
| **menu_object_crud_list** | Search; Help; Delete; Import; Export; Reset |
| **menu_search / menu_search_delete** | Search (and Delete) |
| **menu_site_settings / menu_site_settings_list** | Search; Site settings list (and Delete) |
| **menu_userscript_list** | Search; Help; Sort; Enable/Disable all; Check updates automatically; Import; Export; Export all; Delete; Delete all; View logs |
| **menu_userscript_item** (and `_local`) | View; Export; Delete; View logs; Copy source url; Check for updates; Manage permissions |
| **menu_userscript_log** | Search; Delete; Filter; Settings; Newer logs; Older logs |

---

## 3. Screens, layouts and visible strings

Resource counts: **517 layouts** in `res/layout` (345 app-owned, 172 library), plus 13 layout-variant folders (~60 variants). Grouped app-owned layouts: 29 activity screens, 72 dialogs, 46 list rows, 21 video-overlay, 13 download list/rows, 12 toolbar, 12 navigation, 12 bottom sheets, 9 torrent tabs, 3 download-editor layouts.

### 3.1 Home / download manager

**`activity_main_idm.xml`** (MainActivity) - `DrawerLayout` (`drawer_layout`) with navigation drawer (`navigation_drawer`):
- `Settings` text row (`id/settings`, literal "Settings")
- navigation list (`navigation_list`) - file-type/time categories built in code
- `Upgrade to 1DM+` (`nav_upgrade`)

**`app_bar_main.xml`** - toolbar (`toolbar`, title/subtitle), `TabLayout` (`tabs`), `ViewPager` (`view_pager`), progress wheel, FABs:
- `fab_switch_browser` (open browser)
- floating actions menu (`multiple_actions`) with `action_add_file`, `action_add_clipboard`, `action_add_link`
- folder write-access note ("Download location is not writable" - `war_download_location_not_writable`)

**Tabs** (strings `tab_*`): `ALL`, `DOWNLOADING`, `FINISHED`, `ERROR`, `SCHEDULED`, `SCHEDULED FILES`, `SCHEDULER`. Which tabs show is configurable in Settings > Advanced > "Select visible tabs" (`idm_pref_select_tabs`).

**`download_list.xml`** - pull-to-refresh list (`listView`), empty state `No records found!`, buttons `Tips`, `Help`, `Watch Tutorial`, `Install shoppers search`, VPN offer row (`offer_vpn`, hide `hide_vpn_message`).

**`download_row.xml` / `download_row_new.xml` / `download_row_padded.xml`** - per-download row: progress bar (`progressView`), icon, `name`, `sizeInfo`, `status`, `eta`, `action`, `more`.

**`download_property.xml`** (Properties) - sections and labels: `Hash`, `Name`, `Download page`, `Download link`, `Path`, `Wifi only`, `Resume`, `Size`, `Finished`, `Speed`, `Date added`, `Active time`, `Date completed`, `Additional information`, `MD5 checksum` + `Calculate`, `SHA-256` + `Calculate` (shows `Calculating...`).

### 3.2 Download editor (new download)

**`new_download.xml`** - title `Download file!`; `storage_info`, `open_browser`; secure-URL banner `This is a secure url` + `Refresh link`; `Link:` with copy / stream / preview / share / paste / toggle icons; link field hint `Download link`; `Decryption key (base64 format)`; `Decryption iv (base64 format)` (hint `leave empty if not sure`); `Download/Referer page link`; `Save as:`; `Size:`; `Select files` / `Edit trackers` (torrent); `Download Location:` + location field + recent/browse icons; checkboxes: `Save to external SD card`, `Use webpage title as file name`, `Wifi only`, `Retry`, `Use proxy`, `Hidden file`, `Use advance download method`, `Sequential download`, `Disable file move`, `Advance option`, `Use system download manager (1DM+ can't manage this download)`; `Category:` spinner; `Number of parts: 4` slider (1-32); `Download speed limit: MAX` slider; `Upload speed limit: MAX` slider; `User Agent` spinner; `Use authorization:` with `Username` / `Password`, `Save password`, `Use the password for all subdomains (Note: ...)`.

**`new_download_audio_video.xml`** - title `Video + audio download`; `Video link`, `Audio link`, referrer, save-as/size/location, same download checkboxes.

**`new_download_batch.xml`** - batch editor: wildcard hint `Use the asterisk(*) wildcard for the file name pattern...`, `From:` / `To:` / `Digits:` for numbers or letters, `case sensitive`, `Discard links with error`, `Discard duplicate links`, `Skip server connection`, plus the shared options.

**`download_option.xml`** (multi-file detection sheet) - title `File(s) detected!`, settings icon, `download_list`.
**`download_option_header.xml`** - `Select any file to download`; checkboxes `Force use of Phone storage ...` and `Convert ts files to mp4 (video) and aac (audio)`.
**`download_option_header_browser.xml`** - same plus `Reset`, `Select files to download`, `Select all`, total selected/size, note fields.

**`select_download_location.xml`** - `Phone/Emulated storage`, `External SD card`, `Custom path`, `Disable cataloging`.
**`change_settings_dialog.xml`** - Wifi only / Retry / Use proxy / Skip if URL exists / Skip if file exists / advance method / disable file move / speed limits / parts / location.

Other helpers: `import_download.xml` (`Link:`, `Save as:`, location, options), `import_urls.xml` (`No download links`, `Skip server connection`, `Select all`, `Hide duplicate`), `download_link_row.xml` (`No audio`, `16 byte AES-128 decryption key in base64 format is required`), `download_link_with_title_row.xml` (+ page title), `dialog_browser_multi_link_download.xml`, `dialog_multi_post_download.xml`, `dialog_av_links.xml` (`Video link`, `Audio link`), `dialog_m3u8_aes_key.xml`, `m3u8_aes_key_row.xml`, `dialog_update_decryption_key.xml`, `dialog_folder_file_name.xml`.

### 3.3 Browser

**`browser_content.xml`** - WebView frame, swipe refresh, shortcut menu strips on all four edges (`menu_strip_left/top/right/bottom` + lists), FABs `fab_switch_idm` (go to download list) and `fab_download`, `snackview`, translate bar.
**`toolbar.xml` / `toolbar_bottom.xml`** - toolbar plus tab-strip container; bottom variant also contains the password-manager strip container.
**`toolbar_content.xml` / `toolbar_content_bottom.xml`** - arrow/back-forward, `download`, `download_count`, `more_menu`, progress bar, shortcut layout.
**`search.xml`** - address bar card: SSL status, `Search` input (`Search` hint), refresh.
**`tab_strip.xml`** - tab list + new-tab button.
**`tab_drawer.xml`** - `Tabs` header, `+` (New Tab), tab search, tab list; bottom bar: Exit, Back, Home, Forward, New Tab.
**`bookmark_drawer.xml`** - `Bookmarks` header, search, sort, bookmark list; bottom actions: Open, desktop toggle, add bookmark, reading mode.
**`browser_menu_header.xml`** - back, forward, bookmark, refresh, browser settings, settings icons.
**`menu_option.xml` / `menu_option_bottom.xml`** - popup menu list host.
**`translate_bar.xml`** - source/target language chips, progress, message, action, more (`More`), close (`Close`).
**`bottomsheet_popup.xml`** - `Popup alert`, message, `Open in background tab`, `Close current tab after opening new tab`, `Preview`, `No`, `Yes`, settings / bottom-margin / close icons.
**`bottomsheet_preview.xml`** - link preview sheet: favicon, title, SSL, refresh, open, download, close, WebView, snackbar.
**`link_preview.xml` / `link_preview_with_refresh.xml`** - preview WebView, `Allow download without confirmation`, `Show Toast Message when Downloading`.
**`reading_view.xml`** - toolbar + article text.
**`image_preview.xml`** - image viewer.

Browser drawers/sheets: `bottom_sheet_start_page_news_options.xml` (`Open in new tab`, `Preview`, `Open in incognito tab`, `Share link`, `Hide this`, topic, source), `bottom_sheet_translation.xml` (`Translate page`, `Show original`, `Target language`, `Settings`, `Apply`), `bottom_sheet_userscript_*` (add/info/sources; `Permissions`, `Close`, `Save`), `bottom_sheet_settings_search.xml` (`Settings search`), `bottom_sheet_password_credential_group.xml`.

### 3.4 Browser settings (`SettingsActivity`)

Headers from `preferences_headers.xml`: **General Settings, Media Settings, Bookmark Settings, Display Settings, Privacy Settings, Website permissions, Site settings list, Userscripts, Accessibility Settings, Advanced Settings, FAQ**.

Key preference screens and their titles:
- `preference_general.xml`: Disable refresh; Don't select URL on address bar click; floating-button options; skip-editor options; Enable Adobe Flash; Block Images; Enable JavaScript; Enable Color Mode; tab reordering; User Agent; simple homepage; Homepage; search engine/suggestions entries.
- `preference_display.xml`: dark mode; swap bookmark & tab drawers; hide status bar; force zoom; tab number; loaded time; fullscreen; wide viewport; overview mode; text reflow; text size.
- `preference_privacy.xml`: Password manager; Custom DNS settings; Block 3rd-party cookies; ignore SSL errors; secure Incognito mode; save form data; Save-Data; Do Not Track; remove identifying headers; prevent WebRTC leak; clear cache/history/cookies/web storage on exit and now.
- `preference_media.xml`: overlay video player; landscape fullscreen; PIP aspect; playback on minimize / screen off; refresh-rate match; overlay player actions, toolbar position, labels, auto-hide delay, gesture area, seek step, long-press seek, gesture help, subtitle display settings, persist settings.
- `preference_website_permissions.xml`: permission levels for camera/microphone/location (normal + incognito), `Allow sites to open new windows`, `Allow website to open external apps`, `Allow website to open preview dialog`.
- `preference_accessibility.xml`: create shortcut; move address bar to bottom; reverse drawers; translation settings; menu height; swipe gestures; shortcuts in address bar; extra icon space; shortcut menu strip; hand-mode height; back-button actions.
- `preference_advanced.xml` / `_q`: additional sniffed file types; ask/open new tabs; force text selection; popup handling; bottom margin; show target URL; max URL chars; Incognito default; disable drawer swipe; tab-closed message and duration; download-link capture behaviour; webpage title as filename; cookies; restore tabs; safe browsing; pause JS timers; DRM handling; text encoding; rendering mode; URL box contents; web-page save directory; old preview style; domain-to-app mapping; Cloudflare scriptlet skip; WebView debugging.

### 3.5 1DM settings (`IDMSettingsActivity`)

Headers from `pref_headers.xml`: **General Settings, Automation, Notification settings, Retry settings, Proxy settings, Torrent settings, Advanced Settings, Overlay notification window, Browser settings**.

- `pref_general.xml`: App icon; Theme; follow system theme; Language; Smart download (+ capture all URLs, exclude extensions); persistent notification; auto-open webpage; skip download editor / autostart; disable toasts; vibration; animations; cataloging; Wifi only; show file-type/time filters; pull-to-refresh; hide help; hide VPN offer; bits/s display; progress-bar style/height/position; multipart view; browser FAB / swap FABs; reset notification opt-outs.
- `pref_automation.xml`: remove links after finish; move files after finish; remove links after N days; switch off Wi-Fi; app behaviour after all downloads stop.
- `pref_notification.xml`: notifications; hide on lock screen; progress bar; action buttons; combine notifications; detailed mode; toasts on error/complete; sound; ringtone per event; vibrate patterns.
- `pref_retry.xml`: always retry; retry count; interval.
- `pref_proxy.xml`: Use proxy; disable WebRTC; provider; type; host; port; username; password.
- `pref_torrent.xml`: disable torrent support; client name; ports; trackers; metadata from magnet; peer info; DHT/LSD/PeX/μTP/UPnP/NAT-PMP; sequential; seeding; encryption; connection/peer limits; IP filtering; disk thread; piece/merge buffers.
- `pref_advanced.xml`: default apps per file type; manage adblock hosts & filters; keep screen on; wake/wifi locks; convert ts; phone storage for multi-part; subtitle capture; advance download method; real OkHttp provider; create empty file; schedule new links; select visible tabs; show download count with tab name; disable URL handlers; auto-restart non-resumable; timeout; User Agent; downloads/parts sliders; battery limit; speed limiter; diagnostics.
- `pref_overlay.xml`: apply changes; show notification window; combine; information shown; width/height/text size/colors/alignment/offsets.
- `pref_notification`, `pref_proxy`, `pref_retry`, `pref_torrent`, plus `pref_general_n.xml` (General with extra QS tile entries: Primary/Secondary/Tertiary/Quaternary).

### 3.6 Other app screens

| Screen / layout | Visible strings & key widgets |
|---|---|
| **Archive / Saved pages** `activity_archive.xml` + `archive_row.xml` | `No records found!`; row has domain, title, more menu |
| **Browser history** `activity_browser_history.xml` + `history_row.xml` | `No records found!`; row title/time/url/action |
| **Backup & Restore** `activity_backup_restore.xml` | `Backup location`, `Configure`, `Custom Server Setup`, API base URL/prefix/user/password, `Test`, `Data to Backup`, `Select all`, `Automatic backups` (`Off`), `Run automatically`, retention help, `Wifi only`, `Backup`, `Restore`, `Delete`, `Save all settings`; restore sheet `Restore`, `Search backups`, `No backups found`, `Retry`, `Local file` |
| **Password manager (browser)** `activity_password_manager.xml` + `row_password_item.xml` | `No saved passwords`, FAB `Add Password`; edit dialog fields domain/username/password/notes, `Generate password`, `HTTPS only`, `Only fill on pages and forms that use HTTPS.`; PIN dialog `Enter PIN`, `Enable Biometric Unlock`, `Use Biometric`; fingerprint dialog `Touch the fingerprint sensor` |
| **Saved passwords (legacy)** `activity_saved_passwords.xml` + `password_row.xml` | Note about basic authentication, `No records found!` |
| **Web site settings** `activity_web_site_settings.xml` | `Use for subdomains as well`, `Reset` |
| **Folder picker** `activity_folder_picker.xml` + `folder_picker_row.xml` | folder path, note, list, FAB; row: folder name, size, last modified |
| **File picker** `file_picker_dialog.xml` | `Select all`, folder path/list |
| **Domain part limit** `activity_domain_part_limit.xml` + `domain_part_limit_row.xml` | `No records found!`, FAB add; dialog `Domain`, limit, `Use for subdomains as well` |
| **Website download limit** `activity_website_limit.xml` + `website_limit_row.xml` | `No records found!`; dialog `Website address`, `Concurrent download limit`, `Download link`, `Download page` |
| **Hosts management** `activity_hosts_management.xml` + `hosts_row.xml` | note "hosts file should contain one domain per line…", total count, list, FAB |
| **Hosts sources / whitelist** `activity_hosts_source_management.xml`, `activity_hosts_whitelist.xml` | list + FAB; rows name/count/added/path |
| **Adblock whitelist** `activity_adblock_whitelist.xml` + `adblock_whitelist_row.xml` | `No records found!`, serial + domain |
| **Adblock sources** `row_adblocker_source_list.xml` | icon, name, count, size, date, enable switch, more action |
| **Manual filters** `activity_manual_filters.xml` + `row_manual_filter.xml` | `No records found!`; row filter text with edit/delete icons |
| **Page resources** `activity_page_resource_list.xml` + `row_page_resource_network_list.xml` / `_cosmetic_` | `No records found!`, URL header, FABs settings + filter; row time/type/status/url/action; cosmetic row `Cosmetic filter` + script |
| **Torrent details** `activity_torrent_details.xml`, `tab_torrent_status/files/peers/trackers.xml` | tabs; status fields: `Status`, `Speed`, `Downloaded`, `Uploaded`, `Share ratio`, `ETA`, `Peers`, `Seeders`, `Active time`, `Seeding time`, `Availability`, `Pieces`; files tab `Select files to download`, search, `Sequential download`, `Folder view`, `Select all`, `Reset`, `Apply`; peers `No peers connected`; files row `Priority` |
| **Color selection** `activity_color_selection.xml` + `color_selection_row.xml` | `No records found!`, FAB |
| **Custom theme preview** `activity_custom_theme_preview.xml` | `Type`, `Title`, `Author name`, `Download count`, `Date added`, `Description`, `URL`, `Preview`, FAB |
| **Theme download list** `download_theme_list.xml` + `downloaded_theme_row.xml` | row title/type/author/description/copy link |
| **Grabber** `activity_grabber.xml`, `grabber_header.xml`, `grabber_link_row.xml` | `Add`, `Download`, `Grab`; header `Select file types to grab`, `Use proxy`, `Video`, `Subtitle`, `Audio`, `Image`, `Document`, `Compressed`, `Program`, `Torrent`, `All files`, `Custom`, `Show full file name`, `Select all`, `No file to download`; row `No audio` |
| **Reading mode activity** `reading_view.xml` | toolbar + article body |
| **Page source** `activity_page_source.xml` | WebView preview |
| **Grabber dialog** `dialog_grabber.xml` | `Grabber`, `Select file`, note about using Browser Grabber when JS is needed |
| **Scheduler** `scheduler.xml` | note about task killers; `Download files` / `on a schedule`; `Start time`, `Stop time`, `Use system alarm clock for scheduling`, `Wifi only`, `Switch on wifi`, `Switch off wifi`, `Custom retry count`, speed limit, `Disable notifications`, `Enable vibration`, `Enable sound`, `Select ringtone`, FAB |
| **SD card tutorial** `sdcard_tutorial.xml` | one-time SAF steps (`%s needs write access to SD card…`, `Then click on menu and enable Show SD card`, …) |
| **Shortcut menu strip** `activity_shortcut_menu_strip.xml` + `row_shortcut_menu_strip_*` | list + FAB; header/footer rows |
| **Userscripts** `activity_userscript_log.xml`, `activity_userscript_permission.xml`, `row_userscript.xml`, `item_userscript_log.xml`, `item_userscript_permission.xml` | script rows with description + enable switch; log rows method/time/script/message/url/level; permission checkbox rows |
| **Record list** `activity_record_list.xml` | generic list screen (`No records found!`, FAB) |
| **Bad filters** `activity_bad_filters_management.xml` + `bad_filter_row.xml` | generic list screen |
| **URL to app mapping** `dialog_open_in_app_mapping.xml` | `Domain`, `App` |
| **App icon chooser** `dialog_app_icon_chooser.xml` | note "1DM+ restarts to apply the new icon…" + icon grid |
| **Pin entry** `dialog_pin_entry.xml` | `Enter PIN`, confirm field, `Enable Biometric Unlock`, `Use Biometric` |

### 3.7 Dialogs and sheets (72 app dialogs)

Grouped inventory:
- **About/legal/feedback:** `dialog_about` (Changelog, Privacy policy, Contact Me, Telegram group), `dialog_copyright_info`, `dialog_submit_feedback` (Category, Message, Include screenshot, Send device info, View device info), `dialog_battery_optimization` (`View steps online`, `Don't show this again`), `dialog_browser_shortcut` ("Do you want to create browser shortcuts…"), `dialog_home_shortcut` (Title).
- **Auth/credentials:** `dialog_auth` (Username, Password, Save password, subdomain note), `dialog_save_password` (Website address, Username, Password), `dialog_add_edit_password`, `dialog_pin_entry`, `fingerprint_dialog_layout`, `dialog_password_export_password`, `dialog_password_manager_settings` (Enable password manager, Android system Autofill, Biometric Unlock, Lock on pause).
- **Download helpers:** `dialog_browser_multi_link_download`, `dialog_multi_post_download`, `dialog_av_links`, `dialog_m3u8_aes_key`, `dialog_update_decryption_key`, `dialog_move_files_download_finish` (Disable file move, Target location, Enable move for non-Torrent/Torrent, different partitions, disable cataloging), `dialog_byte_preview` (Encoding), `dialog_mega_login` (`Set token manually`), `dialog_mega_folder_downloader`, `dialog_dropbox_token`, `dialog_facebook_downloader`, `dialog_tracker`.
- **Lists/selection:** `dialog_item_selection`, `dialog_searchable_list`, `dialog_actionable_list`, `dialog_deletable_list_multi` (tabLayout + viewPager), `dialog_menu_selection`, `dialog_ringtone_selector`, `dialog_search_engine` (Search Engine, Search Suggestions, Search by image), `dialog_select_default_app_open_file_types` (Video/Audio/Image/Apk/Archive/Text/Folder app chooser), `dialog_disabled_picker_handlers` ("Enable one of these apps in Android settings, then try again."), `dialog_set_icon_and_label` (Icon, Label, Subtitle), `dialog_edit_menu_shortcut` (Icon, URL, Label, Open in new tab, apply icon color).
- **History/bookmarks:** `dialog_browser_history_delete` ("Would you like to clear all browser history?", date selects), `dialog_browser_history_filter`, `dialog_browser_history_limit` (100/500/1000/5000/10000/All/Custom), `dialog_edit_bookmark` (Title, URL, Folder name), `dialog_view_bookmark`, `dialog_export_bookmarks` (1DM vs Chrome/Firefox, JavaScript checkbox).
- **Browser misc:** `dialog_show_link` (primary/secondary), `dialog_ssl_info` (SSL status, Issued by/to/on, Expires on, fingerprints, Error message), `dialog_clone_tab` (Clone count, Request desktop site, Load page in all cloned tabs), `dialog_remember_tabs_exit` (Remember open tabs, Don't show again), `dialog_webview_text_size_preview`, `dialog_translation_settings` (Enable translation, Target language, Page translation, Never offer…), `dialog_navigation_gesture_override`, `dialog_cloudflare_issue` (WebView), `dialog_page_resource`, `dialog_captured_list_filter` (File name, min/max size & time, Video/Audio/Image/Subtitle, experimental, no-audio, custom extension).
- **Settings-related:** `dialog_additional_file_type_sniffer` (file extension, content/mime type), `dialog_custom_dns` (Enable custom DNS, Type, Auto connect, Disconnect on exit, IPv4/IPv6), `dialog_custom_dns_entries`, `dialog_data_usage_limit` (Subscriber ID, Mobile data / Wifi data / Wifi & mobile data sections with session period, data limit, current session details, `Reset session`), `dialog_overlay_subtitle_display_settings`, `dialog_save_domain_part_limit`, `dialog_save_website_limit`, `dialog_browser_shortcut`, `dialog_adblocker_filter_settings` (hosts blocking, cosmetic filters, generic cosmetic filters, save raw lines, auto update interval, parts), `dialog_adblocker_source` (Name, Enabled, Source type, Source url, Source size, last modified, Cache path/size/updated, Last status text, Filter count), `dialog_adblocker_manual_source`, `dialog_add_filter_source` (Filter name, Online/Local file, URL/Path, `Enable filter`, `Download filter`, `Trusted filter source` + warning), `dialog_create_filter` (network requests of type / URL matches / originates from / exception / Filter text), `dialog_backup_selection` (data checkboxes + password), `dialog_hide_element_filter_bulk_review` (valid/invalid counts, list).
- **Pickers:** `file_picker_dialog`, `hms_picker_dialog`, `number_picker_dialog`, `time_picker_dialog`, `date_picker_dialog`, `expiration_picker_dialog`, `picker_manual_proxy` (Host, Port).

### 3.8 Media player overlay

21 `video_overlay_*` layouts: top bar, bottom controls, play/seek/status, lock button, gesture indicator, seek preview, subtitle view/timing/popup, equalizer popup/chip/band row, selector popup row, toolbar row/column/item/icon/title/spacer, action feedback, loading progress. Triggered by playing a video in the browser (overlay player is on by default).

### 3.9 Generic/leftover layouts

`simple_row.xml` (CheckedTextView `text1`), `stat_row.xml` (storage stats: title, path, progress, details), `row_settings_selection/no_selection`, `row_name`, `row_icon_name`, `actionable_row_name`, `actionable_icon_row_name`, `loading_overlay`, `toast_layout`, `overlay_notification` (filename, information, progress), `banner_view`/`default_banner*` (ad banners), `import_link_row`, `row_multi_post_url` (`Select`), `row_facebook_url`, `row_mega_file`/`row_mega_folder_name` (`Size:`), `website_whitelist_row`, `layout_ok_cancel_buttons`, `list_dialog`, `custom_dialog` (`Ok`), `color_preference_layout`, `cpv_*` color pickers, `hedaer_mega_file`, `expiration_picker_view`, `number_picker_view`, `hms_picker_view`, `seek_layout`, `seekbar_view_layout`, `switch_view_layout`, `three_keys_view*` (custom keypad used by pickers).

---

## 4. Suggested capture tour (ordered)

Run everything on a disposable emulator. Suggested device: 400x800-ish phone AVD, default density; set font scale 1.0 and language English for stable labels. The app was built for API 24+; the API 37 AVD is fine.

### Setup

```bash
adb install -r -g "1DM v20.0 (Premium).apk"
adb shell pm grant idm.internet.download.manager.plus android.permission.POST_NOTIFICATIONS
adb shell appops set idm.internet.download.manager.plus MANAGE_EXTERNAL_STORAGE allow
adb shell am start -n idm.internet.download.manager.plus/idm.internet.download.manager.MainActivity
```

`-g` grants normal runtime permissions; all-files access needs the appops line. If the app asks for it in the UI, grant it there.

### Tour

1. **First-launch ad gate** - on cold start the LITEAPKS dialog appears (already captured in `captures/1dm/01-home.xml`). Capture it, then tap `CLOSE` (optionally toggle `Don't show again` first).
2. **Runtime permission prompts** - Android notification permission and any storage prompt. Capture each, grant.
3. **Home, ALL tab (empty state)** - download list with `No records found!`, `Tips`, `Help`, `Watch Tutorial`, `Install shoppers search`, VPN offer row. Capture full screen.
4. **Tabs** - tap each visible tab: `DOWNLOADING`, `FINISHED`, `ERROR`, `SCHEDULED`, `SCHEDULED FILES`, `SCHEDULER`. Capture each (mostly empty states). If a tab is missing, enable it in Settings > Advanced > `Select visible tabs`.
5. **Navigation drawer** - swipe from the left edge or tap the toolbar hamburger. Capture the full drawer (file-type categories, time filter if enabled, `Settings`, `Upgrade to 1DM+`). Scroll it if needed.
6. **Toolbar overflow menu** - tap the three-dot menu. Capture the popup, then open each submenu: `Sort` → date/name/size/`Custom`; `Action` → `Start all`, `Pause all`, `Select all`, `Remove all`, `Remove all finished`, `Remove leftover part files`, `Import download`, `Other stuffs`. Capture `Help`/`FAQs`/`About` entries if they open dialogs.
7. **FAB menu** - tap the floating + to expand. Capture the three secondary buttons (add link, add clipboard, add file).
8. **Download editor** - tap add link. Capture `Download file!` top, then scroll: link field + icons, referrer, save-as/size, location, all checkboxes, category, parts/speed sliders, User Agent, authorization section. Do not start a real download yet.
9. **Download with a fixture** - start a local fixture server (or push a file and use a `file://`/`content://` link) and submit a URL. Capture:
   - `File(s) detected!` selection sheet (if a media page returns several links),
   - the started download row (progress, size, status, ETA),
   - expanded multipart progress (tap the row/file name),
   - long-press row → context menu,
   - `Properties` screen (top and scrolled),
   - paused/queued/error rows if you can produce them.
10. **Browser** - tap the browser icon (`Browser` in the overflow or the drawer/FAB). Capture the start page, address bar (`Search`), toolbar icons, and the page after loading a local URL.
11. **Browser overflow menu** - capture the full `main` menu top-to-bottom (it is long), then submenus/screens: `Bookmarks`, `History`, `Saved pages`, `Grabber`, `Settings`, `About`, `Find in Page`, `Share`.
12. **Tabs drawer** - tap the tab-count / tab button. Capture `Tabs` list, new-tab button, bottom bar (Exit, Back, Home, Forward, New Tab), and `Switch to Incognito` result (incognito activity has a different theme).
13. **Bookmarks drawer** - open Bookmarks. Capture `Bookmarks` header, search/sort, empty state, bottom action bar.
14. **Browser settings** - from browser menu `Settings`. Capture the header list, then each screen: General, Media, Bookmark, Display, Privacy, Website permissions, Site settings list, Userscripts, Accessibility, Advanced, FAQ. Capture at least the first screen of each and any switch that changes the UI.
15. **1DM settings** - from home drawer `Settings`. Capture header list: General, Automation, Notification, Retry, Proxy, Torrent, Advanced, Overlay notification window, Browser settings. Capture the General screen fully (it is long) and one dialog each for: Theme, App icon, Language, Select visible tabs, Manage adblock hosts & filters, Data usage limit.
16. **Adblock management** - Settings > Advanced > `Manage adblock hosts & filters`. Capture the source list, its overflow menu, `Filter settings` dialog, a source details dialog, `Add filter source`, manual filters, and (from browser menu) `View page resources` list + a resource row menu.
17. **Backup & Restore** - home overflow → `Backup & Restore`. Capture the whole screen (sections: Backup location, Custom Server Setup, Data to Backup, Automatic backups, Backup/Restore/Delete, Save all settings), then `Restore` → backup-files bottom sheet (`No backups found`, `Local file`).
18. **Archive / Saved pages** - browser menu → `Saved pages` (Archive activity). Capture empty state and row menu.
19. **Password manager** - home overflow → `Password manager` (`SavedPasswords`) and browser Settings > Privacy → `Password manager`. Capture PIN dialog, list empty state, add-password dialog, settings dialog; biometric prompt if the emulator has a fingerprint enrolled.
20. **Torrent** - home overflow → `Add torrent` (push a small `.torrent` fixture first). Capture the file-selection screen and `TorrentDetails` tabs: Status, Files, Peers, Trackers, plus its overflow menu.
21. **Grabber** - browser menu → `Grabber` (and the dialog version from another entry). Capture header checkboxes, empty state, and a row if a page with media is loaded.
22. **Scheduler** - tap the `SCHEDULER` tab (or Action → `Add to scheduler`). Capture the full scheduler form (times, wifi switches, retry, speed limit, notifications, ringtone) and the FAB.
23. **Media overlay player** - load a local video in the browser and play it. Capture the overlay top bar, bottom controls, seek preview, subtitle popup, equalizer popup, and the lock button. Turn the overlay off/on in Settings > Media to capture the non-overlay player too.
24. **Overlay notification window** - Settings > `Overlay notification window`: capture settings; enable `Show notification window`, start a download and capture the floating overlay (`overlay_notification.xml`: filename, information, progress).
25. **Folder picker / storage** - in the download editor tap the folder/browse icon. Capture `Folder picker` (path, list, FAB) and `Select download location` dialog (`Phone/Emulated storage`, `External SD card`, `Custom path`, `Disable cataloging`).
26. **Theme & app icon** - Settings > `Theme`, `App icon` (chooser dialog). Then open a theme link to hit `CustomThemePreviewActivity`:
    ```bash
    adb shell am start -a android.intent.action.VIEW -d "idmtheme://apps2sd.info/theme/id/1" -n idm.internet.download.manager.plus/idm.internet.download.manager.CustomThemePreviewActivity
    ```
    Capture preview, `Download theme` list, and the color-selection screen.
27. **Exit flows** - with an active download, press Back on the home screen; capture the exit/stop dialog. In the browser with tabs open, choose `Exit Browser` / `Remember tabs & Exit Browser` and capture `dialog_remember_tabs_exit`.

---

## 5. Screens reachable only through an external media/file action

These are the intents the APK registers. Replace `PKG` with `idm.internet.download.manager.plus`.

| Trigger | adb command |
|---|---|
| Share a text/URL to the browser | `adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://example.com" -n PKG/acr.browser.lightning.activity.BrowserLauncher` |
| Share any file to the browser | `adb shell am start -a android.intent.action.SEND -t "*/*" --eu android.intent.extra.STREAM "content://..." -n PKG/acr.browser.lightning.activity.BrowserLauncher` |
| Open a URL in the browser | `adb shell am start -a android.intent.action.VIEW -d "https://example.com" -n PKG/acr.browser.lightning.activity.BrowserLauncher` |
| Web search | `adb shell am start -a android.intent.action.WEB_SEARCH --es query "cats" -n PKG/acr.browser.lightning.activity.BrowserLauncher` |
| Process selected text (context menu) | `adb shell am start -a android.intent.action.PROCESS_TEXT -t text/plain --es android.intent.extra.PROCESS_TEXT "hello" -n PKG/acr.browser.lightning.activity.BrowserLauncher` |
| Incognito browser | `adb shell am start -a android.intent.action.INCOGNITO -n PKG/acr.browser.lightning.activity.IncognitoActivity` |
| Reader mode | `adb shell am start -a android.intent.action.READING -n PKG/acr.browser.lightning.activity.ReadingActivity` |
| Browser settings | `adb shell am start -a android.intent.action.SETTINGS -n PKG/acr.browser.lightning.activity.SettingsActivity` |
| Download editor for a URL | `adb shell am start -a android.intent.action.VIEW -d "https://example.com/file.zip" -n PKG/idm.internet.download.manager.Downloader` |
| 1DM/IDM download scheme | `adb shell am start -a android.intent.action.VIEW -d "1dmdownload://..." -n PKG/idm.internet.download.manager.Downloader` (also `idmdownload:`) |
| Magnet / torrent link | `adb shell am start -a android.intent.action.VIEW -d "magnet:?xt=urn:btih:..." -n PKG/idm.internet.download.manager.UrlHandlerDownloader` |
| Open a `.torrent` file | `adb shell am start -a android.intent.action.VIEW -d "content://.../x.torrent" -t "application/x-bittorrent" -n PKG/idm.internet.download.manager.UrlHandlerDownloader` |
| Media URL (HLS/DASH/MP4) straight to downloader | `adb shell am start -a android.intent.action.VIEW -d "https://example.com/video.m3u8" -t "application/vnd.apple.mpegurl" -n PKG/idm.internet.download.manager.UrlHandlerDownloader` |
| Theme preview | `adb shell am start -a android.intent.action.VIEW -d "idmtheme://apps2sd.info/theme/id/1" -n PKG/idm.internet.download.manager.CustomThemePreviewActivity` |
| Quick Settings tile settings | `adb shell am start -n PKG/idm.internet.download.manager.IDMTileSettingsActivity` |
| Home / downloads list | `adb shell am start -n PKG/idm.internet.download.manager.MainActivity` |
| IDM settings | `adb shell am start -n PKG/idm.internet.download.manager.IDMSettingsActivity` |

Notes:
- Only exported components can be started from a shell. `IDMSettingsActivity`, `Archive`, `TorrentDetails`, `FolderPicker`, `BackupRestoreActivity`, `SavedPasswords`, `GrabberActivity` and most browser sub-screens are **not exported** (no intent filter) - reach them through the UI; `adb am start` on them will be refused on a user build.
- The package is `idm.internet.download.manager.plus` but the component class names are mostly under `idm.internet.download.manager` / `acr.browser.lightning`; always use the `PKG/class` form shown above.
- To see what the system thinks is launchable: `adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER idm.internet.download.manager.plus`.
- For a repeatable link-download fixture, serve a local file over HTTP on the host and use `adb reverse tcp:8080 tcp:8080`, then enter `http://127.0.0.1:8080/file.mp4` in the download editor or browser.

---

## 6. Known quirks that affect capture

- The app is a Lightning-Browser fork; browser and download manager are two faces of the same process. Browser settings and 1DM settings are separate activities with different header lists.
- First launch is gated by a third-party ad dialog, and ad banners (`banner_view`, `default_banner`) may appear in list screens - they are not part of 1DM's own UI.
- The launcher icon is an activity-alias (`LauncherDefault`); changing the icon in Settings disables/enables `LauncherAlt01..04` and restarts the activity (`AppIconRestartActivity`).
- `MainActivityLauncher` and `IncognitoActivityLauncher` are declared but disabled; the browser is normally opened from inside the app, not from a separate launcher icon.
- Many list screens share the same skeleton (`MyToolbar` + `No records found!` + `RecyclerView/ListView` + FAB + progress wheel), so capture them by header/row content, not by shape.
- Safe to capture: no screen requires an account. Premium features may be unlocked already because this is a "premium" repack, but do not sign in to Dropbox/Mega or any real service from it.
