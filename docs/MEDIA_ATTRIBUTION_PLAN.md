# Media attribution plan: stale media counts

Status: plan only. No production code was changed while writing this document.

Scope: why `Download (N)` goes to zero (or shows the wrong tab's media), and the smallest
fix that removes the data loss before adding a cache fallback.

Evidence base: source read at the current working tree plus the cached GeckoView
`130.0.20240913135723` AAR. No Gradle, adb or emulator run was made.

Related prior observation: `docs/VERIFICATION_REPORT.md` ("Cached media after
navigation", reproduced once).

---

## 0. Recommendation in one paragraph

Keep one catalog per Gecko tab instead of one global catalog, and never reset a catalog
just because the user selected another tab. Attribute observations by the identity that
is actually present on them (Gecko's `tabId`/`documentId`), reset only that tab's catalog
when *its* document changes, and choose which catalog the sheet displays on selection.
That removes the current data loss (the selection reset poisons the document forever) and
keeps a tab's media when the user switches away and back, including a page served from
Gecko's cache, because the catalog is memory, not a re-observation. A content script that
reports existing `<video>`/`<source>`/`og:video` entries is the follow-up for the cases
memory cannot cover: process death and a document that was never observed at all.
Confidence and open questions are in section 6.

---

## 1. Data flow from Gecko webRequest to the sheet

### 1.1 The path today

```
page / player request
        |
        v
Gecko network or cache
        |
        v
built-in extension background.js
  browser.webRequest.onHeadersReceived  (browser/src/main/assets/extensions/hyperdm/background.js:37)
  -> reads content-type / content-length / content-disposition
  -> browser.runtime.sendNativeMessage("hyperdm", {
         kind, url, contentType, statusCode,
         tabId: String(details.tabId),          // Gecko tab id
         documentId: String(details.documentId),// Gecko document id
         contentLength, contentDisposition, resourceType })
        |
        v
HyperDMBrowser.MessageDelegate.onMessage      (browser/.../HyperDMBrowser.kt:44-53)
  -> toObservation(JSONObject)                 (HyperDMBrowser.kt:72-86)
  -> _observations.tryEmit(MediaObservation)   (SharedFlow, buffer 128, DROP_OLDEST)
        |
        v
BrowserViewModel init collector               (app/.../BrowserViewModel.kt:161-165)
  -> catalog.observe(observation)              (no DocumentObserver in this path)
        |
        v
MediaCatalog.observe                          (media/.../MediaCatalog.kt:58-96)
  -> classify content type, keep 2xx only
  -> gate on currentDocumentId / staleDocumentIds
  -> dedupe by URL in byUrl
  -> publish() -> candidates + confirmedCount
        |
        v
BrowserViewModel candidates collector         (BrowserViewModel.kt:166-181)
  -> sheetModel.build(...)                     (downloads/.../DownloadSheetModel.kt:21-30)
  -> _sheetState -> BrowserScreen downloadCount (app/.../BrowserScreen.kt:115)
  -> VideoReadyGate.evaluate(...)              (BrowserViewModel.kt:175-179)
```

`Download (N)` is `DownloadSheetState.confirmedVideoCount`
(`downloads/.../DownloadSheetState.kt:46`), which the sheet model computes as the number
of grouped videos whose availability is `AVAILABLE`
(`DownloadSheetModel.kt:28`). Only browser-confirmed direct media reaches it.

### 1.2 The catalog's document gate

`MediaCatalog` keeps one `currentDocumentId` and a growing `staleDocumentIds` set
(`MediaCatalog.kt:28-29`):

- `observe()` ignores an observation whose `documentId` is in `staleDocumentIds`.
- If `currentDocumentId` is null, the first observation's document becomes current.
- If it is set and differs, the observation is dropped.
- `reset(expectedDocumentId)` marks the current document stale, clears the candidates,
  and adopts `expectedDocumentId` if one was given (`MediaCatalog.kt:46-55`).

The only production call is on tab selection, with no expected document:

```kotlin
// BrowserViewModel.kt:154-160
tabManager.selected
    .map { it?.tabId }
    .distinctUntilChanged()
    .collect { catalog.reset() }
```

### 1.3 Where the count is lost

**(A) Selecting a tab poisons the document that is still on screen.** `reset()` with
`expectedDocumentId = null` marks the document it was tracking stale and sets current to
null. Any later observation from that same document is rejected by the stale check. The
sequence is:

```
tab A, document a      -> current = a
select tab B           -> stale = {a}, current = null
tab B, document b      -> current = b
select tab A           -> stale = {a, b}, current = null
A is cached, no events -> Download (0)
A re-observes a        -> rejected (a is stale) forever
```

The stale set is never pruned, so every document ever shown becomes permanently
unattributable after one round trip. This is a logic bug independent of caching.

**(B) An in-tab document change is never a catalog boundary.** Nothing calls reset when
the top-level document of the *same* tab commits. `GeckoBrowserSession` mints a new
document id on commit (`GeckoBrowserSession.kt:94-105`), and `TabSession` does the same
(`session/TabSession.kt:104-112`), but neither reaches `MediaCatalog`. After a full
navigation, `currentDocumentId` is still the old Gecko document, so the new document's
media is dropped (`doc != currentDocumentId`, `MediaCatalog.kt:68`). Media on a
navigated page is only seen again after a tab switch, which then triggers (A).

**(C) Cached responses produce no `onHeadersReceived`.** The extension only learns about
media from response headers. An MP4 served from Gecko's memory/disk cache (or a restored
page after the app returns) does not go through a response-header phase, so no message is
sent. Nothing on the native side can re-invent the URL. The debug fixture server already
sends `Cache-Control: no-store` (`FixtureServer.kt:213`), so the cached case needs a
deliberately cacheable route to reproduce deterministically.

**(D) One global catalog mixes tabs.** Observations from every Gecko tab arrive on one
global flow and are judged by one `currentDocumentId`. The first document to produce media
wins; media from every other tab is silently dropped until a reset, and after a reset the
next tab to emit wins. Selection does not scope ingestion, only clearing.

**(E) Process death loses everything.** `MediaCatalog` is an in-memory `@Singleton`
(`AppModule.kt:59-61`). If the process is recreated, only a new network observation can
refill it; a cached page will not.

**(F) The attribution boundary is not wired.** `DocumentObserver`
(`browser/.../observation/DocumentObserver.kt`) exists and is tested, but a repository
search finds it only in its own test. If it were wired as written it would reject
everything, because it compares Gecko-provided ids with the app's minted ids (section 2).

---

## 2. The id spaces, and why filtering by tab is unreliable

There are more than two identities in play. They are all opaque strings, and some are
UUID-shaped, which makes a wrong comparison look plausible.

| # | Producer | Tab identity | Document identity | Lifetime / notes |
|---|---|---|---|---|
| 1 | Gecko webRequest (extension) | `details.tabId` (integer, stringified) | `details.documentId` (opaque string) | Gecko-internal. `documentId` is the *requesting document*, so iframes and subdocuments have their own. `tabId` can be `-1` for non-tab requests; `documentId` can be absent. Not exposed to app code. |
| 2 | `GeckoBrowserSession` / `NavigationEventRouter` | `id` = `"pool-N"` / `"overflow-tab-N"` (`GeckoTabEngine.kt:113-121`) | UUID minted by `IdGenerator.random()` (`GeckoBrowserSession.kt:38, 54, 94-101`) | In `BrowserTabState.documentId`. Used by the ranking target and passed to `VideoReadyGate` as the session side (`BrowserViewModel.kt:379, 345`). |
| 3 | `TabSession` / `TabRegistry` | `"tab-N"` (`TabManager.kt:516-521`) | UUID minted by the same generator type (`TabSession.kt:178`, `IdGenerator.kt:18`) | What `DocumentObserver` compares against. In production nothing feeds engine navigation into it (the engine forwards to `GeckoBrowserSession`), so it stays at the initial UUID. |
| 4 | `MediaCatalog` candidate | copied from observation `tabId` (space 1) | copied from observation `documentId` (space 1) | What the sheet groups by (`DownloadSheetModel.kt:141`) and what `VideoReadyGate` actually evaluates (`BrowserViewModel.kt:175-179`). |

Why tab filtering is unreliable today:

1. `DocumentObserver.isCurrent(tabId, documentId)` looks up `TabRegistry` by the Gecko
   tab id (`"1"`, `"2"`) while the registry is keyed by `"tab-1"`, `"tab-2"`. It would
   return null for every observation.
2. Even with matching keys, the document ids come from independent generators: Gecko's
   document id versus a minted UUID. They can never be equal.
3. Space 2 and space 3 are both "minted document ids" but from different generators and
   different objects. The session state used by the ranking target is not the registry
   state used by `DocumentObserver`.
4. Gecko tab ids identify Gecko sessions, and Gecko sessions are pooled and reused across
   app tabs (`GeckoTabEngineFactory`, `GeckoTabEngine.kt:98-149`). A Gecko tab id is
   therefore not a stable app-tab identity over time.
5. There is no public API to read a `GeckoSession`'s Gecko tab id: `GeckoSession.getId()`
   is package-private in the pinned GeckoView 130 AAR (verified by `javap`).
6. The native message delegate is registered runtime-wide (`HyperDMBrowser.kt:44-53`).
   Background-script messages carry no session object, so the native boundary sees only
   the ids inside the JSON payload.

What *is* available (verified in the GeckoView 130 AAR with `javap`):

- `WebExtension.MessageSender` has public fields `webExtension`, `session`, `url`,
  `environmentType`, and `isTopLevel()`.
- `GeckoSession.getWebExtensionController()` is public, and the returned
  `WebExtension.SessionController` has `setMessageDelegate(WebExtension, MessageDelegate,
  String nativeApp)`.
- `WebExtensionController` refuses native-app delivery of content-script messages
  ("This NativeApp can't receive messages from Content Scripts"), so a content script
  normally has to forward through the background script, which loses the session object.

The session-scoped delegate is the one promising path to exact tab mapping, but its
runtime behavior for content scripts has not been verified on the emulator.

---

## 3. Options and tradeoffs

### (a) Content script enumerates existing media elements

On `pageshow`, on navigation events, and through a `MutationObserver`, a content script
collects `video`/`audio` `src`/`currentSrc`, child `source[src]`, and `meta[property=
"og:video:*"]` / `og:audio`, resolves them to absolute `http(s)` URLs, and forwards them
through the background script to native.

Pros:
- Works when no network request happens: cached pages, restored pages, media already in
  the DOM, and pages whose media was fetched before the app started observing.
- Can also act as a document-lifecycle signal ("this document is showing"), which is
  exactly what the catalog needs for in-tab navigation.
- The background script knows `sender.tab.id` and `sender.url`, so the message still has
  a Gecko tab id and a top-level URL for local correlation.

Cons:
- Sees the DOM. Must be restricted to media attributes and `og:` media metadata; it must
  never read text, title, forms, cookies or storage.
- Cannot know status code, content type, length or disposition, so a URL found this way is
  not "browser-confirmed" by the architecture's definition. Counting it in `Download (N)`
  would weaken the confirmation guarantee.
- `blob:`/`data:` URLs from MSE players are not directly downloadable; they must be
  rejected or shown as unsupported.
- Relative URLs, `srcset`, `<track>`, cross-origin iframes, and SPA mutations all need
  handling; duplicate reports are frequent.
- The page controls the DOM, so its claims are untrusted input, not evidence.
- Runs on every page: a privacy and performance cost that must be justified.

### (b) Per-tab `MediaCatalog` instances keyed by `TabSession` document id

Keep a catalog per tab and expose the selected tab's catalog to the sheet.

Pros:
- Structurally removes cross-tab contamination and makes late callbacks harmless: a late
  observation can only touch its own tab's catalog.
- Switching away and back needs no re-observation; the data is still in memory. This
  directly fixes symptom (A)/(D), including the cached page while the process lives.
- A document change resets one tab, not everything.
- Memory cost is small (a few candidates per tab), and private-tab catalogs can be dropped
  on close.

Cons:
- Keying by `TabSession` document id requires the mapping from Gecko ids that does not
  exist yet. The *semantic* key is right; the *available* key is Gecko's tab id.
- The UI must follow the selected catalog, and the ViewModel's sheet/ranking flows must be
  re-pointed.
- Does not fix (C) by itself: a cached document still produces no observation if it was
  never observed in this process.
- Needs cleanup on tab close and bounded stale sets.

### (c) Use Gecko's documentId only and drop the minted id for attribution

Make Gecko's `documentId` the single document identity, scoped by Gecko `tabId`.

Pros:
- It is the only document identity that appears on webRequest observations.
- It is monotonic within a Gecko session, so "newer than current" is well-defined.
- It removes the impossible cross-space comparison and the unused minted-id machinery
  from the attribution path.
- Adding `webNavigation.onCommitted` (with `webNavigation` permission) or a content-script
  `pageshow` signal gives a native-visible document boundary, including top-level vs
  subdocument (`isTopLevel`), which fixes (B).

Cons:
- Native code never sees it except through extension messages; it cannot be minted,
  persisted, or compared across restarts.
- It identifies the requesting document, including iframes, so one visible tab can have
  several document ids. The top-level boundary needs an explicit signal, not just the
  first media observation.
- It still does not identify the app tab; Gecko `tabId` is needed alongside it.
- The minted ids remain useful for UI state (`BrowserTabState`) and ranking targets; they
  should be removed from *attribution*, not from the app.

### (d) Cache bypass for fixtures only

Make the debug fixture route cacheable when a test asks for it (or add a cache-busting
query / clear the Gecko cache between runs) so the regression is deterministic.

Pros:
- Cheap, deterministic, no production complexity.
- Lets the emulator reproduce the exact cached path instead of hoping for it.

Cons:
- Does not fix any real page.
- Risky if it leaks into product behavior or hides the bug behind a reload.
- The existing fixture server already sends `no-store`, so this needs an explicit
  debug-only route or header override.

---

## 4. Recommended minimal fix

Order matters: stop the data loss first (JVM-testable), then add the cache fallback.

### Phase 1 - remove the poisoning (smallest change)

1. Delete the unconditional `catalog.reset()` in `BrowserViewModel`'s tab-selection
   collector.
2. If a reset is still wanted on selection, only reset with an explicit
   `expectedDocumentId` for the selected tab and only when it differs; never call
   `reset(null)` on a live catalog.
3. Make `MediaCatalog.reset` safer regardless: a null expected id must not move the
   current document into the permanent stale set (or the stale set must be bounded and
   cleared when a document is re-adopted).

This alone restores the count after a same-process app round trip when the catalog already
held the media, but it leaves cross-tab mixing.

### Phase 2 - per-tab catalogs, Gecko ids, real document boundary

Add a JVM coordinator in `:media` (for example `MediaAttributionCoordinator`) that owns:

- `Map<String /* Gecko tabId */, TabMediaState>` where each state holds a `MediaCatalog`,
  its `currentDocumentId`, a bounded stale set, and the last top-level URL/document URL.
- `observe(observation)`: drop observations with no tab id or `tabId == "-1"`; route by
  Gecko tab id; if the observation's document id differs from that tab's current one,
  reset *that tab only* with the new id.
- `select(appTabId)`: changes which catalog the sheet observes; it never clears another
  tab's catalog.
- `onTabClosed(appTabId)`: drops the catalog (and any private-tab data).

Then bridge app tab to Gecko tab id. Two mechanisms, in order of preference:

- **Preferred, needs runtime verification:** register a `MessageDelegate` on each
  `GeckoSession` through `session.getWebExtensionController().setMessageDelegate(...)`,
  which is public in GeckoView 130, so `MessageSender.session` can identify the exact
  session. Whether content-script messages reach a session-scoped delegate must be tested
  on the emulator.
- **Fallback:** carry the top-level document URL in each message (`details.documentUrl`
  if GeckoView provides it, or `sender.url` from the content script) and correlate it with
  `BrowserTabState.url`. Keep the last-known mapping, prefer the selected tab on a tie,
  and treat same-URL tabs as ambiguous. The URL is used in memory only and is never
  logged or sent to ranking.

`DocumentObserver` should not be wired as written. Either delete it, or re-scope it to
Gecko ids plus this mapping, with tests that use the real id spaces.

### Phase 3 - content-script fallback for cache and process death

Add `content.js` to the built-in extension (`content_scripts`, top frame plus
same-origin/all frames as decided, `run_at: document_idle`) that:

- reports existing `video`/`audio`/`source` and `og:video`/`og:audio` URLs on `pageshow`
  and on relevant DOM mutations;
- sends only `{kind: "dom-media", url, tag, declaredType}` plus the background's
  `sender.tab.id` / `sender.url`;
- rejects `blob:`, `data:`, `javascript:` and non-http(s) URLs;
- caps the number and length of reported URLs and never reads page text.

Native merge policy, to preserve the confirmation guarantee:

- If the URL is already confirmed in that tab's in-memory catalog (same document or a
  previously seen one), restore the confirmed candidate. This makes a cached revisit and
  a tab switch show the right count without a network request.
- Otherwise add it as an unconfirmed "Possible link", visible in the sheet but not in
  `Download (N)`, until a webRequest observation confirms it.
- Do not probe the URL automatically; the architecture forbids probing blocked
  destinations and this would add uncontrolled traffic.

This means the exact count after process death is not guaranteed, but the user still gets
an actionable link. That limitation should be stated in the UI/test notes rather than
inflating the count with unconfirmed URLs.

### Phase 4 - fixture-only cache knob

Add a debug-only cacheable route (or header override) to `FixtureServer` so the cached
regression can be driven deterministically. This is test infrastructure, not a fix.

### Files this touches (proposed)

- `media/src/main/kotlin/com/hyperdm/media/MediaCatalog.kt` - document-scoped reset,
  bounded stale set.
- `media/src/main/kotlin/com/hyperdm/media/attribution/MediaAttributionCoordinator.kt` -
  new per-tab router (JVM-testable).
- `core/src/main/kotlin/com/hyperdm/core/media/MediaObservation.kt` - optional
  top-level document URL field for correlation (local use only).
- `browser/src/main/kotlin/com/hyperdm/browser/HyperDMBrowser.kt` - parse the new message
  fields; expose a session/id mapping hook.
- `browser/src/main/kotlin/com/hyperdm/browser/observation/DocumentObserver.kt` -
  re-scope or remove.
- `browser/src/main/assets/extensions/hyperdm/manifest.json` and `background.js`, plus a
  new `content.js`.
- `app/src/main/kotlin/com/hyperdm/app/browser/BrowserViewModel.kt` - consume the
  coordinator; remove the selection reset; selected-catalog flows for sheet, ranking and
  `VideoReadyGate`.
- `app/src/main/kotlin/com/hyperdm/app/di/AppModule.kt` - provide the coordinator.
- `app/src/main/kotlin/com/hyperdm/app/FixtureServer.kt` - debug cache route.
- `docs/VERIFICATION_REPORT.md` - record the result once verified.

### Tests to add

JVM (preferred):

- `MediaCatalogTest`
  - `resetWithoutExpectedDocumentDoesNotPoisonTheCurrentDocument` (fails on today's code:
    observe a, reset(), observe a again).
  - `documentChangeAcceptsTheNewDocumentAndRejectsTheOldOne`.
  - `staleDocumentSetIsBounded`.
- `MediaAttributionCoordinatorTest` (new)
  - observations route by Gecko tab id;
  - selecting another tab preserves the first tab's candidates;
  - a late observation from tab A's old document does not touch tab B;
  - unknown or missing tab id is dropped, not attributed to the selected tab;
  - switching back shows the same count with no new observation;
  - closing a tab drops its catalog.
- Extension payload parsing
  - `dom-media` resolves relative URLs, accepts `<video src>`, `<source src type>` and
    `og:video`, rejects `blob:`/`data:`/`javascript:`, dedupes, caps, and carries no page
    text fields.
- Privacy
  - the ranking request builder never includes media URLs, document URLs, or page text
    (extend the existing ranking tests).

Emulator (API 37, `Medium_Phone_API_37.0`):

1. Fixture page with one MP4 -> `Download (1)`.
2. Home, then return without reload -> still 1 (same process).
3. Tab B with a different MP4, switch A <-> B -> each count is correct, no cross-tab
   contamination.
4. Navigate tab A to a second media page -> count follows the new document; a delayed
   response from the first document never appears.
5. Cacheable fixture route: load, leave and return -> count restored from memory; force
   process death and return -> content-script fallback shows the link as Possible (count
   not inflated).
6. Private tab: media appears, close the tab -> catalog gone, nothing persisted.
7. Logcat scan -> no media URL, document URL, cookie or header is logged.

---

## 5. Privacy constraints

- Never log raw media URLs. Diagnostics use `UrlRedaction.hostLabel` only; the full URL
  stays in memory for the transfer or an explicit reveal/copy action.
- The top-level document URL used for tab correlation is in-memory routing data. It must
  not be logged, persisted, or included in ranking requests.
- The ranking model receives only opaque candidate IDs and fixed metadata fields. No
  URLs, document URLs, page text, titles, cookies, headers, or tokens.
- The content script may read only media element attributes (`src`, `currentSrc`,
  `type`) and `og:video`/`og:audio` meta content. It must not read `innerText`, title,
  forms, storage, cookies, or credentials.
- Do not widen the extension's observation surface: it already sees all request URLs via
  `webRequest`; the content script adds DOM reads, not network access.
- Private tabs stay in memory only. Per-tab catalogs for private tabs are dropped on tab
  close and never reach persistence, history, diagnostics, or ranking.
- Bound memory: cap candidates per tab, prune stale document ids, and drop catalogs on
  tab close.

---

## 6. Confidence and open questions

High confidence (code-evidenced):

- The selection reset with a null expected document poisons the live document in
  `MediaCatalog`'s stale set, and the stale set only grows.
- There is no catalog reset on in-tab document commit, so a new document's media is
  dropped until a tab switch.
- `DocumentObserver` is not wired in production, and its id comparison cannot succeed
  against the Gecko ids carried by observations.
- The three id spaces are independent; Gecko's `tabId`/`documentId` are the only ones on
  the wire.
- GeckoView 130's `MessageSender` carries `session` and `url`, and
  `GeckoSession.getWebExtensionController()` is public (verified in the AAR).

Medium confidence (needs emulator verification):

- Whether a session-scoped `MessageDelegate` can receive content-script messages, which
  would remove URL-based correlation.
- Whether `details.documentUrl` is populated by GeckoView's `webRequest`.
- Whether Gecko's `documentId` survives reload/back-forward cache as the same value, which
  determines how aggressive the stale pruning can be.
- How much of the reported symptom is same-process ViewModel recreation (fixed by Phase 1
  and 2) versus process death (only Phase 3 helps).

Low confidence / deliberately deferred:

- Counting DOM-discovered media as confirmed. The recommendation keeps it unconfirmed
  unless a webRequest confirmation or an in-memory prior confirmation exists, which means
  a cold-start cached page shows a Possible link rather than `Download (1)`.
