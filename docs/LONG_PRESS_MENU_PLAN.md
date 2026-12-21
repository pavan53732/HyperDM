# Long-press context menu for links and media

## Goal

A long press on a link, image, video or audio element in the HyperDM browser raises an action
menu, the way 1DM+ does. The reference behaviour is captured on the physical device in
[`captures/1dm-phone/`](../captures/1dm-phone/PHONE_NOTES.md), especially
`06-phone-longpress-menu` (a direct `.mp4` link) and `16-phone-youtube-longpress` (a video
thumbnail on a real video site).

HyperDM currently wires **no** context-menu handler at all: a long press in the GeckoView session
does nothing. This plan closes that gap.

## Reference behaviour

1DM presents a floating menu card: the URL as the title row, then one action per row. Its link
variant has 12 rows; long-pressing a media element adds five image rows and reorders the media
row below the incognito row.

Rows HyperDM adopts, in 1DM's order:

| Row | Source | Action |
|---|---|---|
| Download | `srcUri` for media, else `linkUri` | Open the native download sheet for that URL |
| Open in new tab | `linkUri` | Background tab, focused |
| Open in background tab | `linkUri` | Background tab, not focused |
| Open in incognito tab | `linkUri` | Private tab, focused; forced even from a normal tab |
| Copy link | `linkUri` | Clipboard |
| Share link | `linkUri` | Android share sheet |
| Preview | `srcUri`, media only | Native preview of the media |
| Download image | `srcUri`, image only | Download the image |

1DM-only rows that HyperDM does not ship: *Preview (Block Images)*, *Hide element*,
*Hide element (open panel)*, *Open in App*, *Open link in download editor* (HyperDM's own
**Download** row replaces it), *Search by image*, *Copy image link*, *View image*.

HyperDM drops *Preview (Block Images)*, *Hide element* and *Open in App* deliberately: the first is
a blocking-adjacent feature, the second belongs to the filter engine's element rules, the third
to domain-to-app mapping. Each is a separate feature, not a menu row.

## Engine surface

GeckoView `161.0.20261118180411` (the pinned version) exposes the needed data through
`GeckoSession.ContentDelegate.onContextMenu(session, x, y, ContextElement)`. Verified present in
the pinned AAR.

`ContextElement` fields:

| Field | Meaning |
|---|---|
| `type` | `TYPE_NONE`, `TYPE_IMAGE`, `TYPE_VIDEO`, `TYPE_AUDIO` |
| `linkUri` | The anchor's `href`, empty when the press was not on a link |
| `srcUri` | The element's media source, empty for a plain link |
| `title` | The element's `title` attribute |
| `altText` | The element's `alt` attribute |
| `linkText` | The anchor's visible text, distinct from `linkUri` |

Both `linkUri` and `srcUri` may be empty. A press with both empty raises no menu.

## Module ownership

The graph stays acyclic and `:core` stays free of Android.

| Layer | Module | File | Responsibility |
|---|---|---|---|
| Model | `:browser` | `browser/src/main/kotlin/com/hyperdm/browser/context/ContextMenuTarget.kt` | Engine-neutral target: kind, link URI, media URI, title, alt text, link text |
| Derivation | `:browser` | same file | Target → ordered list of actions |
| Engine | `:browser` | `browser/src/main/kotlin/com/hyperdm/browser/geckoview/GeckoEngineSession.kt` | Map `onContextMenu` onto the model; route through the existing sink pattern |
| Sink | `:browser` | `browser/src/main/kotlin/com/hyperdm/browser/session/` | Extend the navigation-event sink pattern with a context-menu event |
| UI | `:app` | `app/src/main/kotlin/com/hyperdm/app/browser/ContextMenuSheet.kt` | Compose modal sheet that renders the action list |
| Wiring | `:app` | `app/src/main/kotlin/com/hyperdm/app/browser/BrowserViewModel.kt` | Hold the pending target; expose the actions and their dispatch |

`:app` owns the sheet; `:browser` owns the target and the action list; `:core` is untouched.

## Behaviour rules

1. The menu is a **modal bottom sheet**, anchored to the press point where the platform allows it,
   dismissible by tap-outside, back, or choosing a row.
2. **Download** opens the existing native download sheet for that URL. It must not create a
   transfer directly: the destination, the candidate snapshot and the transfer validation all
   still apply, exactly as for a link pasted into the sheet.
3. **Open in new tab** and **Open in background tab** create a tab through the existing tab
   registry. They are user-initiated activations, so the navigation policy allows them; the
   one-time approval path stays available for a cross-site destination.
   **Open in incognito tab** uses the same registry with `PrivacyMode.PRIVATE`; it selects the
   new tab and forces private mode even when the press came from a normal tab.
4. **Copy link** copies `linkUri`. When the press was on an anchor with visible text, 1DM offers a
   separate *Copy link text*; HyperDM ships one **Copy link** row for `linkUri`.
5. **Share link** uses the Android share sheet with the URI as text.
6. **Preview** and **Download image** appear only when `srcUri` is present and the element kind
   matches. They never appear for a plain link.
7. A press inside a **private tab** raises the menu, but **Download** must respect the existing
   private-download policy: an explicit action is required before a durable download is created.
8. The menu holds no raw URL in logs or diagnostics. Rows are identified by their action id; the
   URI stays in memory for the lifetime of the sheet.
9. Only one menu is open at a time. A new press replaces the open menu.
10. A press on a **non-link, non-media** element (`TYPE_NONE` with no `linkUri`) raises nothing.

## Acceptance gates

| Gate | Evidence |
|---|---|
| Link long press raises the menu with the right rows | Instrumentation test on the local fixture page; screenshot to `captures/hyperdm/` |
| Media long press adds the media rows | Same, against the fixture MP4 |
| **Download** opens the native sheet with the pressed URL, and creates no transfer until the sheet is submitted | Sheet state assertion + no job created before submit |
| Open in new tab creates a tab; background tab does not steal focus | Tab registry assertion |
| Copy link puts the URI on the clipboard | Instrumentation assertion |
| Private tab: Download still requires the explicit action | Private-download policy test |
| No URL appears in logcat or diagnostics | Log scan over the interaction |
| Long press does not regress the direct MP4 emulator flow | Existing MP4 regression suite still passes |

## Not in this change

Domain-to-app mapping, cosmetic element hiding, image search, video player overlays, and the
1DM grabber's own screens. Each is a separate feature with its own acceptance gate.
