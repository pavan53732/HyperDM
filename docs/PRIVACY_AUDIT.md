# Privacy and Logging Audit

Read-only audit of the HyperDM tree against the project's privacy rules: raw media/browsing
URLs, credentials, cookies, headers, signed query parameters, API keys and page text must not
be logged, persisted outside the sanctioned metadata, sent to the ranking model, or shown in
diagnostics. Private-tab metadata must stay in memory; only ordinary tab metadata is durable.

- Repository: `C:\Users\pavan\PROJECTS\HyperDM`
- Date: 2026-12-10
- Method: full read of `app`, `browser`, `core`, `downloads`, `media`, `storage` and `testing`
  Kotlin sources (`build/` excluded), the packaged extension assets, the manifest, and
  `captures/` + `docs/`. No code was edited; no Gradle/adb/emulator run.
- Baseline rules: `AGENTS.md` ("Never include raw media URLs, credentials, or page contents in
  diagnostics or ranking requests"), `ARCHITECTURE.md` lines 29, 80, 88, 106, 134, 140, 153.

Note: the media-observer extension lives at `browser/src/main/assets/extensions/hyperdm/`,
not `app/src/main/assets/`; `app/src/main/assets/` does not exist.

## Summary counts

| Severity | Count |
|---|---|
| OK | 19 |
| review | 9 |
| fix | 4 |
| **Total** | **32** |

## Top 5 fixes

1. **Private tabs are not private at the engine level** (`G1`). "Private" tabs run in the same
   default Gecko profile as ordinary tabs, so cookies, cache and local storage persist on disk,
   and nothing is cleared when the private session closes. Set private `GeckoSessionSettings`
   and clear private data on close, or use a dedicated private runtime/profile.
2. **Disable Gecko console output in release builds** (`L2`). `GeckoRuntimeSettings.Builder()
   .consoleOutput(true)` forwards page console output (routinely containing page URLs and page
   text) to logcat.
3. **Remove the app's data from Android backup or add exclusion rules** (`P1`).
   `android:allowBackup="true"` with no `dataExtractionRules`/`fullBackupContent` makes tab
   URLs, download URLs/headers, the AI Base URL and the fingerprint marker eligible for Auto
   Backup and device transfer; the architecture requires credentials kept out of backups.
4. **Never let credentials reach the Room download row** (`P3`). `headersJson`/`referrer`
   columns persist whatever map is placed on `DownloadJob.headers`; today no production path
   populates them, but the schema and repository will store `Cookie`/`Authorization` if a future
   caller does. Strip credential headers before `upsert`, or drop the columns.
5. **Stop sending URL-derived candidate IDs to the model** (`R2`). `MediaCatalog.idFor` is
   `"c" + hex(url.hashCode())` - a deterministic 32-bit digest of the media URL: low entropy,
   correlatable across requests, and dictionary-guessable. Use per-document random IDs or an
   HMAC with a per-install key.

## Findings

### Logging

| ID | Severity | Location | Evidence | Recommended fix |
|---|---|---|---|---|
| L1 | OK | `browser/.../HyperDMBrowser.kt:55,59,80` | Only three production `Log` calls: fixed strings for extension install state; `:80` passes the GeckoView `throwable` (extension install failure; local `resource://` URI at most, no page data). | None. Keep the throwable, it carries no browsing data. |
| L2 | **fix** | `browser/.../GeckoRuntimeProvider.kt:17` | `GeckoRuntimeSettings.Builder().consoleOutput(true)` in every build. Gecko console output includes page `console.*` text and source URLs, i.e. page text and full URLs in logcat. | Enable `consoleOutput` only under `BuildConfig.DEBUG`, or set it to `false`; route a redacted subset to a debug-only sink if needed. |
| L3 | OK | tree-wide | No `println`, `printStackTrace`, `System.out/err`, `Timber` or Java `Log` uses outside the above. No `console.log` in the extension JS. | None. |
| L4 | OK | `app/src/debug/.../TabStressRunner.kt:101,108,141,300,334,337,341,359` | Debug-source-set only. `:141` logs the loopback fixture base with the query stripped (`substringBefore('?')`); `:300` logs `e.message` truncated and sanitized through `reason()`. No page URL, title, header or token. | None. Keep the `reason()` sanitizer if new fields are added. |

### Persistence (Room, DataStore, SharedPreferences, files)

| ID | Severity | Location | Evidence | Recommended fix |
|---|---|---|---|---|
| P1 | **fix** | `app/src/main/AndroidManifest.xml:17` | `android:allowBackup="true"` with no `android:dataExtractionRules` / `android:fullBackupContent`. Backed up: `files/open_tabs.txt` (tab URLs/titles), `databases/hyperdm.db` (download URLs, headers, referrer, published URI), DataStore `hyperdm_prefs` (AI Base URL, Model ID, HMAC marker), `shared_prefs/download_destination.xml` (SAF tree URI). The API-key ciphertext is in `noBackupFilesDir` and is excluded. `ARCHITECTURE.md:134` says keep credential material out of backups. | Set `allowBackup="false"`, or add backup/data-extraction rules that exclude `hyperdm.db`, `open_tabs.txt`, `hyperdm_prefs` and `download_destination`. |
| P2 | OK | `browser/.../session/TabRegistry.kt:66-67`; `browser/.../tabs/TabManager.kt:529,541`; `browser/.../tabs/TabMetadataCodec.kt:71,139-140` | Private metadata is filtered at the registry, again before saving, and again in the codec; `PRIVATE` lines are treated as corrupt on decode. Nothing private can be restored from disk. | None. |
| P3 | **fix** | `storage/.../database/DownloadJobEntity.kt:24-25`; `storage/.../database/RoomDownloadJobRepository.kt:38-39,58-64`; `downloads/.../DownloadJob.kt:19,37-38` | `headersJson` and `referrer` are persisted verbatim. The `DownloadJob` doc claims "Cookies and other credentials stay in memory and are never stored", but the repository stores any `headers` map and the referrer. Current production job builders (`app/.../browser/BrowserViewModel.kt:497-522`, `app/.../downloads/DownloadsViewModel.kt:61-80`) pass no headers, so today the row holds `{}` and `null`. | Drop `Cookie`, `Authorization`, `Proxy-Authorization`, `Set-Cookie` and similar headers (and strip userinfo/query from `referrer`) inside `toEntity()`, or remove the columns and keep the context in memory. Add a unit test that a job with a Cookie header persists no credential. |
| P4 | OK | `storage/.../preferences/DataStoreAiRankingPreferences.kt:33,62`; `storage/.../security/KeystoreSecretCipher.kt:20-70`; `storage/.../preferences/HmacCredentialFingerprinter.kt:16-21` | API key is AES-GCM ciphertext under an Android Keystore key, written to `noBackupFilesDir/ai_ranking_key.bin`. Only the HMAC-SHA256 fingerprint and a random marker are persisted. | None. |
| P5 | OK (expected) | `storage/.../database/DownloadJobEntity.kt:10`; `storage/.../database/RoomDownloadJobRepository.kt:25` | `job.url` (with signed query parameters) is persisted so a transfer can resume - explicitly expected by the task and `ARCHITECTURE.md:140` ("Protect durable job URLs"). | None required; document retention/cleanup so completed jobs' URLs are removed with the job. |
| P6 | review | `app/.../di/AppModule.kt:66`; `browser/.../tabs/TabMetadataCodec.kt:119-126`; `browser/.../tabs/TabManager.kt:541` | Ordinary tab URL and title are written to `files/open_tabs.txt`. Sanctioned by the durable-table rules (`ARCHITECTURE.md:153`), but signed query parameters persist indefinitely. | Consider persisting scheme+host+path only, or stripping known-signature parameters, when the tab is saved; document the choice. |
| P7 | OK | `app/.../downloads/DownloadDestinationStore.kt:30` | SharedPreferences stores only the user-chosen SAF tree URI (`content://…`), not browsing data. | None. |
| P8 | review | `app/.../downloads/DownloadsScreen.kt:191`; `app/.../tabs/TabSwitcherScreen.kt:323` | `rememberSaveable` holds user-entered URLs in saved instance state, which Android may write to disk across process death. | Use plain `remember` for URL text fields, matching the address bar (`BrowserScreen.kt:93`). |

### Ranking request path (`media/.../ranking/`, AI settings)

| ID | Severity | Location | Evidence | Recommended fix |
|---|---|---|---|---|
| R1 | OK | `media/.../ranking/RankingRequestBuilder.kt:24-54`; `media/.../ranking/LiveRankingCoordinator.kt:161-172`; `app/.../browser/BrowserViewModel.kt:451-491` | Payload is `candidateIds` plus `CandidateRankingMetadata` only (stream type, duration, quality count, playback flag). `tabId`/`documentId` are not serialized. The credential is used only in the `Authorization` header to the configured origin (`RankingTransport.kt:44`); status text is fixed. | None. |
| R2 | review | `media/.../MediaCatalog.kt:210` | `idFor(url) = "c" + Integer.toHexString(url.hashCode())` is the `candidateId` sent to the model. It is not the URL, but it is a deterministic 32-bit digest of it - stable across sessions and devices for the same URL, brute-forceable for known URL shapes, and collision-prone. | Mint per-document random IDs, or `HMAC(per-install key, url)` truncated to >=128 bits, and keep the URL-keyed map local. |
| R3 | review | `media/.../ranking/RankParser.kt:238,250,256,259`; `app/.../settings/ai/AiRankingViewModel.kt:152` | Format errors echo model-supplied field names/IDs and are displayed in the AI settings screen unbounded. Not page text, but model-controlled text in the UI. | Truncate IDs and field names (e.g. 64 chars) in the message. |
| R4 | OK | `media/.../ranking/RankingTransport.kt:73`; `app/.../settings/ai/AiRankingConnectionTester.kt:81,70,75` | Failure detail comes from the user's own configured endpoint (`IOException.message`, HTTP code) or parser messages; nothing is logged or persisted, and the Base URL is validated to have no userinfo (`:91`). | None; the detail is transient UI text. |
| R5 | OK | `media/.../ranking/RankingModels.kt:32-38`; `media/.../ranking/LiveRankingCoordinator.kt:55-58,174-183` | `CandidateRankingMetadata` cannot express a URL or page text; fallback statuses are fixed sentences. | None. |

### Media observer extension

| ID | Severity | Location | Evidence | Recommended fix |
|---|---|---|---|---|
| E1 | OK | `browser/src/main/assets/extensions/hyperdm/background.js:38-60,66-78`; `content.js:27-50`; `manifest.json:11-27` | Sends media response URL, content type/length/disposition, tab/document id; content script sends only `video`/`audio`/`source` `src`/`currentSrc` and `og:video` content. No cookies, request headers, page text, title, forms, storage or DOM dump. Permissions are the minimum for observation. | None. |
| E2 | review | `background.js:46-56`; `manifest.json:25` (`all_frames: true`) | Every media URL is forwarded, including private-tab traffic, with no private-mode flag; the native catalog is in memory, but URLs can later reach durable download rows or the shared Gecko profile. | Tag observations with the tab's privacy mode and refuse durable persistence (see P2/P5) for private-tab media unless the user explicitly consents (the existing `PrivateDownloadGate`). |

### Downloads, error strings, published URIs

| ID | Severity | Location | Evidence | Recommended fix |
|---|---|---|---|---|
| D1 | OK | `downloads/.../DirectTransfer.kt:136-150`; `downloads/.../DownloadQueue.kt:101,121,166,214,270,308`; `downloads/.../transfer/SegmentedExecutor.kt:68-73` | `errorReason` values are fixed text with an HTTP status code; no exception message or URL is embedded (`$message` in `SegmentedExecutor` is itself a fixed string, `:88`). | None. |
| D2 | OK | `storage/.../files/MediaStorePublisher.kt:71-79`; `storage/.../files/RoutingOutputPublisher.kt:32-45` | Persisted `publishedUri` is a MediaStore `content://` URI or a SAF document URI, never the source URL. | None. |
| D3 | OK | `app/.../downloads/DownloadForegroundService.kt:55-60,123-131` | Notification shows only job count and percent; no URL or filename. | None. |
| D4 | OK | `downloads/.../transfer/SegmentedExecutor.kt:113-170` (checkpoint sidecar) | Resume checkpoint records segment indices/init flag only, no URLs. | None. |

### Browser engine / private state

| ID | Severity | Location | Evidence | Recommended fix |
|---|---|---|---|---|
| G1 | **fix** | `browser/.../GeckoRuntimeProvider.kt:19`; `browser/.../HyperDMBrowser.kt:103`; `browser/.../GeckoBrowserSession.kt:38` | One `GeckoRuntime` with default settings and `GeckoSession()` with default settings everywhere: no `GeckoSessionSettings.usePrivateMode(true)`, and no storage clear on private-session close. "Private" tabs therefore share the ordinary profile (cookies, cache, local storage persist on disk), contradicting `ARCHITECTURE.md:29` ("Use separate browser state for private tabs, keep private browsing metadata in memory") and `TabMetadata.kt:9-13`. | Create private sessions with private settings and clear their data when `PrivateSessionController.closeAllPrivateTabs()` runs, or run a dedicated private runtime/profile. Add a test that private cookies do not survive a close. |
| G2 | review | `browser/.../GeckoRuntimeProvider.kt:16-19` | No telemetry or crash-reporting policy is set on `GeckoRuntimeSettings`; the pinned GeckoView defaults apply. | Verify the pinned GeckoView defaults (telemetry, crash reporting) and disable what is not required by the product. |

### Repository hygiene (`captures/`, `docs/`, untracked artifacts)

| ID | Severity | Location | Evidence | Recommended fix |
|---|---|---|---|---|
| H1 | OK | `captures/`, `docs/`, tests | No real signed URLs or credentials: captures show `https://example.com` and loopback fixtures; app screenshots show `http://127.0.0.1:<port>/test_page.html` and empty fields; test fixtures use `cdn.example` with fake `token=SECRET`. | None. |
| H2 | review | repo root | `1DM v20.0 (Premium).apk` (~96 MB, third-party proprietary APK) is untracked and **not** ignored (`git check-ignore` returns nothing). A stray `git add -A` would commit it. | Add `*.apk` (or the exact name) to `.gitignore`. |
| H3 | OK | `.gitignore:22-24` | `.aichain.json`, `conversation me and gemini .txt` and `docs/HERMES-HANDOFF.md` (private chat/machine paths) are ignored; `.claude/settings.local.json` is ignored too. | None. |
| H4 | review | `docs/SIXTEEN_KB_PLAN.md:67` (untracked) | Contains machine-local paths (`C:\Users\pavan\.android\avd\...`). `AGENTS.md:9` says keep machine-local paths out of commits. | Sanitize paths before committing the doc. |
| H5 | review | `app/src/main/res/xml/file_provider_paths.xml:3-6` | FileProvider exposes all of `files/`, `cache/`, `external-files/` and `external-cache/` - including `open_tabs.txt`, `downloads_tmp/` and DataStore-adjacent files - while only the published output is shared (`MediaStorePublisher.kt:96`). Any grant of a crafted URI could expose browsing metadata. | Narrow the paths to the completed-downloads directory (and any other shared file). |
| H6 | OK | `captures/1dm/` (50 files, tracked) | Reference screenshots/UI dumps of the 1DM app with `example.com` only; no user data. | None. |

## Notes and limits

- No dynamic checks were run: GeckoView's on-disk footprint (profile files, telemetry) was
  assessed from the code that configures it, not from a device image.
- Production logging surface is small (3 calls), so the logging risk is concentrated in
  Gecko's own console output (`L2`) rather than in HyperDM's own statements.
- The dominant privacy risks are engine-level private-mode handling (`G1`), backup exposure
  (`P1`) and credential columns in the download schema (`P3`).
