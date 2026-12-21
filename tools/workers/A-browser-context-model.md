You are one of four parallel implementation workers on the HyperDM repo. You own ONE slice.
Other workers are editing other files **right now**. Never touch a file you do not own.

## Read first
- `AGENTS.md` — repo rules
- `docs/UI_BRAND_1DM.md` — the visual specification (brand direction: full 1DM look)
- `docs/LONG_PRESS_MENU_PLAN.md` — the feature you are implementing
- `docs/ARCHITECTURE.md`, `docs/PROJECT_STRUCTURE.md` — module boundaries

## Target
`browser/src/main/kotlin/com/hyperdm/browser/` and `browser/src/test/kotlin/com/hyperdm/browser/`

## Change
Implement the engine-neutral context-menu model and the GeckoView wiring for it.

1. New `browser/src/main/kotlin/com/hyperdm/browser/context/ContextMenuTarget.kt`:
   - A data model for a long-press target: kind (link / image / video / audio / none), the
     link URI, the media source URI, the title, the alt text and the anchor's visible text.
   - A derivation function that turns a target into an **ordered** list of actions.
   - Action ids are stable strings; the list carries the URIs it needs.
   - The action list and its order follow `docs/LONG_PRESS_MENU_PLAN.md` §"Row order HyperDM
     should ship": Download, Open in new tab, Open in background tab, Copy link, Share link,
     Preview (media only), Download image (image only).
   - A target with neither a link URI nor a media source yields **no** actions.
   - The model must not import any Android UI class and must not depend on `:app`.
2. A context-menu event sink, following the existing `NavigationEventSink` pattern in
   `browser/src/main/kotlin/com/hyperdm/browser/session/`: the engine reports the long-press
   target to the tab, the UI reads it.
3. Wire `GeckoSession.ContentDelegate.onContextMenu(session, x, y, ContextElement)` in
   `browser/src/main/kotlin/com/hyperdm/browser/geckoview/GeckoEngineSession.kt` and map it
   onto your model. `ContextElement` gives `type`, `linkUri`, `srcUri`, `title`, `altText`
   and `linkText`.
   - `type` is `TYPE_NONE` / `TYPE_IMAGE` / `TYPE_VIDEO` / `TYPE_AUDIO`.
   - Use `srcUri` for media, `linkUri` for the link.
4. Unit tests in `browser/src/test/kotlin/com/hyperdm/browser/context/ContextMenuTargetTest.kt`.

## Constraints
- **Do not edit anything under `app/`.** Another worker owns it.
- `:browser` stays independent of `:app`; `:core` stays free of Android.
- **Do not run Gradle.** The lead owns every build, emulator run and test execution. Do not
  start a Gradle daemon.
- **Do not `git commit`, `git add`, `git push`, `git stash` or `git checkout`.** The working
  tree has 73 modified files that belong to the user. Leave them alone.
- Do not reformat unrelated code.
- No raw URL may appear in a log, an exception message or a diagnostic string.

## Ownership
Every file under `browser/`. Nothing else.

## Observable acceptance
- `browser/src/test/kotlin/com/hyperdm/browser/context/ContextMenuTargetTest.kt` exists and
  covers: a link-only target yields exactly the five link actions; a video target additionally
  yields Preview; an image target additionally yields Preview and Download image; a target with
  no link and no source yields no actions; the action order is the documented order.
- The GeckoView session calls the sink on a context-menu event.
- When you finish, print a short report: the files you created or changed, the test cases you
  wrote, and anything you deliberately left out.
