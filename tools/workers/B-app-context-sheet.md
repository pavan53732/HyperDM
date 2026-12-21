You are one of four parallel implementation workers on the HyperDM repo. You own ONE slice.
Other workers are editing other files **right now**. Never touch a file you do not own.

## Read first
- `AGENTS.md` — repo rules
- `docs/UI_BRAND_1DM.md` — the visual specification (brand direction: full 1DM look)
- `docs/LONG_PRESS_MENU_PLAN.md` — the feature you are implementing
- `docs/ARCHITECTURE.md`, `docs/PROJECT_STRUCTURE.md` — module boundaries

## Target
`app/src/main/kotlin/com/hyperdm/app/browser/` only.
Specifically: `BrowserScreen.kt`, `BrowserViewModel.kt`, `StartPage.kt`, and a new file
`ContextMenuSheet.kt`.

## Change

### Part 1 — the long-press context menu sheet
1. New `app/src/main/kotlin/com/hyperdm/app/browser/ContextMenuSheet.kt`: a Compose modal
   bottom sheet that renders a context-menu target's action list as rows, with the target's
   URL or title as the header row. Dismissible by tap-outside, by back, and by choosing a row.
2. Hold the pending target in `BrowserViewModel.kt`. The browser session reports a long-press
   target; the view model holds it until a row is chosen or the sheet is dismissed.
3. Row actions, and where each one goes:
   - **Download** — open the **existing native download sheet** for that URL. It must NOT
     create a transfer by itself: the destination, the candidate snapshot and the transfer
     validation all still apply, exactly as for a link pasted into the sheet.
   - **Open in new tab** — create a tab through the existing tab registry; it becomes the
     active tab.
   - **Open in background tab** — create a tab through the same registry; the current tab
     keeps focus.
   - **Copy link** — put the link URI on the clipboard.
   - **Share link** — the Android share sheet with the URI as text.
   - **Preview** — the existing native preview, media targets only.
   - **Download image** — image targets only.
   Rows and their order follow `docs/LONG_PRESS_MENU_PLAN.md`.
4. Respect the existing **private-tab download policy**: a long press in a private tab raises
   the menu, but Download still requires the explicit action the policy already demands.
5. No raw URL may be written to a log, a diagnostic, an analytics payload or a crash report.

### Part 2 — browser chrome in the 1DM look
Apply `docs/UI_BRAND_1DM.md` §4.4 to the browser screen:
- The browser toolbar is **solid brand purple** with white content, matching the download
  toolbar. Use `HyperDMSemanticColors.toolbar` / `.onToolbar`.
- The **address bar is a rounded pill** containing the SSL status indicator, the URL field and
  the reload action.
- The tab count is a **chip**.
- The download action and the overflow are one tap away.
- The overflow menu is a long single-column list of text items, never a grid.

## Constraints
- **Do not edit** `app/src/main/kotlin/com/hyperdm/app/ui/theme/` — another worker owns the
  theme and its API.
- **Do not edit** anything under `app/src/main/res/` — another worker owns resources.
- **Do not edit** `app/src/main/kotlin/com/hyperdm/app/downloads/`, `.../settings/`,
  `.../manage/` or `.../tabs/` — other workers own them.
- Use the theme API exactly as specified in `docs/UI_BRAND_1DM.md` §6. Read it; do not guess
  names. `HyperDMSemanticColors` is being written by another worker to the signature in §6.2 —
  code against that signature.
- **Do not run Gradle.** The lead owns every build, emulator run and test execution.
- **Do not `git commit`, `git add`, `git push`, `git stash` or `git checkout`.** The working
  tree has 73 modified files that belong to the user.
- Keep the existing screen behaviour: navigation policy, approval prompts, protection panel,
  permission prompts, fullscreen handling, tab memory pressure. Do not change what the browser
  *does*, only how it looks and the new menu.

## Ownership
Every file under `app/src/main/kotlin/com/hyperdm/app/browser/`. Nothing else.

## Observable acceptance
- `ContextMenuSheet.kt` exists, renders one row per action, and is dismissed on selection.
- The five link actions and the two media-only actions are wired to real behaviour.
- Download opens the native download sheet and creates **no** transfer before that sheet is
  submitted.
- The browser toolbar is purple with white content; the address field is a rounded pill that
  contains the reload action.
- When you finish, print a short report: the files you created or changed, how each row is
  wired, and anything you deliberately left out.
