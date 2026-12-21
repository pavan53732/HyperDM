You are one of four parallel implementation workers on the HyperDM repo. You own ONE slice.
Other workers are editing other files **right now**. Never touch a file you do not own.

## Read first
- `AGENTS.md` — repo rules
- `docs/UI_BRAND_1DM.md` — the authoritative visual specification. Your job is §4.2, §4.3,
  §4.5 and §4.6, plus §2 and §3.
- `captures/1dm/DESIGN_TOKENS.md` §5.1–5.5 — the reference app's measured component patterns
- `captures/1dm-phone/PHONE_NOTES.md` — the reference captured on the physical device

## Target
- `app/src/main/kotlin/com/hyperdm/app/downloads/`
- `app/src/main/kotlin/com/hyperdm/app/settings/`
- `app/src/main/kotlin/com/hyperdm/app/manage/`
- `app/src/main/kotlin/com/hyperdm/app/tabs/`
- New string file only: `app/src/main/res/values/strings_layout_1dm.xml`

## Change — the 1DM layout grammar on the download and settings sides

### 4.2 Download row → 64dp, two lines, embedded progress
In `downloads/DownloadsScreen.kt`:
- The row is a compact **64dp** block: a 32dp file-type icon at the left, a 10dp gap, then a
  two-line text block — title 14sp single-line ellipsized, and a meta line 11sp carrying
  **status · transferred/total size and percent · speed/ETA**, the fields 5dp apart.
- Sizes, percentages, speeds and ETAs use `MaterialTheme.typography.data` (monospace, tabular
  digits). Language uses the sans.
- **Progress is embedded in the row surface**, not a separate bar per item.
- Trailing actions keep a 48dp touch target.

### 4.1 Download home → counter tabs and a persistent warning bar
In `downloads/DownloadsScreen.kt`:
- **Status tabs as counters** in a 48dp row: `ALL (0)`, `DOWNLOADING (0)`, `FINISHED (0)`,
  `ERROR (0)` — plain text, no pill. The active tab is marked by a **thin 2dp amber
  `#FFD54F` underline** (`HyperDMSemanticColors.tabIndicator`). Use the real counts.
- Replace the `FilterRow` with this counter tab row, and keep the filtering behaviour it had.
- **Persistent warning bar** at the top of the list for a *fixable* condition — orange
  `#F46C36` surface, one line, tappable, e.g. "Download location is not writable. Click to
  fix". It replaces a modal or a toast for fixable conditions only. Non-fixable errors stay in
  the list.
  - The SAF-destination-revoked and destination-not-writable conditions are the ones to
    surface. Find the existing state for them; if one does not exist, add the smallest honest
    one in the `downloads` package and say so in your report.
- **FAB speed dial**: the main FAB plus an expandable set of chips — add link, add from
  clipboard, add from text file. Only wire the actions that already exist; say which ones you
  could not wire.
- **Empty state**: one short line, then the affordances. 1DM uses tilted sticker cards; the
  calmer HyperDM equivalent is an icon, a one-line hint and one primary action.

### 4.3 Download / add-link sheet
In `downloads/` (the sheet UI lives in `DownloadSheetUi.kt` or `DownloadsScreen.kt` — use
whichever already owns it):
- **Label-above-field** form: every field has its label above the input.
- **Inline context**: the storage path shows free space in the same row.
- Transfer options become **wrapping chips**: wifi only, retry, use proxy, hidden file,
  advanced method.
- One primary action at the bottom, 48dp tall.

### 4.5 Settings → card groups, one group per screen
In `settings/`:
- Rows are **cards**: 10dp side margin, 5dp vertical margin, a leading icon, a 14sp label and an
  optional switch on the right.
- One group per screen, reached from a header list.
- The existing behaviour stays: every entry still navigates to what it navigated to before.

### 4.6 Cross-cutting
- A list skeleton everywhere: toolbar → empty line → list → FAB.
- Destructive and attention actions take the **semantic palette** colour
  (`HyperDMSemanticColors.failure`, `.warning`, `.error`), not a whole-surface change.
- Dark mode is a token swap, not a separate code path.

## Constraints
- **Do not edit** `app/src/main/kotlin/com/hyperdm/app/browser/` — another worker owns it.
- **Do not edit** `app/src/main/kotlin/com/hyperdm/app/ui/theme/` — another worker owns the
  theme and its API.
- **Do not edit** any existing file under `app/src/main/res/`. The only resource file you may
  add is `app/src/main/res/values/strings_layout_1dm.xml`, and it must be new.
- Use the theme API exactly as specified in `docs/UI_BRAND_1DM.md` §6. Read it; do not guess
  names. `HyperDMSemanticColors` is being written by another worker to the signature in §6.2 —
  code against that signature.
- **Do not run Gradle.** The lead owns every build, emulator run and test execution.
- **Do not `git commit`, `git add`, `git push`, `git stash` or `git checkout`.** The working
  tree has 73 modified files that belong to the user.
- Do not change what the download manager *does*. Only how it looks, plus the new tab row and
  the warning bar. Every existing action must still work.
- Do not reformat unrelated code.

## Ownership
The four package directories above, plus one new strings file. Nothing else.

## Observable acceptance
- The download screen shows a counter tab row with real counts and a 2dp amber underline on the
  active tab.
- A fixable condition shows the persistent tappable warning bar.
- Download rows are 64dp with a two-line block, a monospace meta line and embedded progress.
- The FAB expands into chips.
- The add-link form is label-above-field with wrapping option chips and inline free space.
- Settings rows are cards with leading icons.
- When you finish, print a short report: the files you created or changed, which patterns you
  implemented, which actions you could not wire, and anything you deliberately left out.
