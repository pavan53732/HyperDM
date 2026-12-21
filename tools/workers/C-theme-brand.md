You are one of four parallel implementation workers on the HyperDM repo. You own ONE slice.
Other workers are editing other files **right now**. Never touch a file you do not own.

## Read first
- `AGENTS.md` — repo rules
- `docs/UI_BRAND_1DM.md` — **the authoritative visual specification**. Your job is to realise it.
- `captures/1dm/DESIGN_TOKENS.md` — the reference app's measured tokens
- `captures/1dm-phone/PHONE_NOTES.md` — the reference captured on the physical device

## Target
- `app/src/main/kotlin/com/hyperdm/app/ui/theme/`
- `app/src/main/res/` — **only** `values/colors.xml`, `values-night/colors.xml`,
  `drawable/ic_launcher_background.xml`, `drawable/ic_launcher_foreground.xml`,
  `mipmap-anydpi-v26/ic_launcher.xml`, `mipmap-anydpi-v26/ic_launcher_round.xml`, and any
  `values/themes*.xml` or `values/splash*` file you need to add.

## Change

### Part 1 — rebuild the theme
The current theme is a deliberate "ink on paper with one signal lamp" identity (paper
`#F4F4EE`, ink `#22241F`, amber `#8A4F00`). **The user has chosen the full 1DM look. Replace
it.** Implement `docs/UI_BRAND_1DM.md` §1 (colour tokens), §2 (typography), §3 (spacing, shape,
elevation) and §6 (API contract) in
`app/src/main/kotlin/com/hyperdm/app/ui/theme/HyperDMTheme.kt`.

Key points:
- Solid brand purple `#5E35B1` toolbar in **both** light and dark. The toolbar does not follow the
  surface scheme.
- Light surfaces `#FFFFFF`; dark surfaces `#303030` background and `#424242` raised surfaces.
- Accent `#7E57C2`; tab indicator amber `#FFD54F`.
- Secondary text `#575757` light / `#AAAAAA` dark.
- Base sans is the platform default; hierarchy comes from size and colour, not weight.
- Keep `Typography.data` and `Typography.dataLabel` — they are the **only** sanctioned monospace
  voices and they now carry the tabular numerals for sizes, percentages, speeds and ETAs.
- Shapes: extraSmall 2dp, small 4dp, medium 4dp, large 8dp, extraLarge 28dp.
- Keep the dynamic-colour opt-in (`dynamicColor = true`) and the edge-to-edge system-bar
  appearance handling that the file already does.
- Keep the `data` and `dataLabel` extension property names exactly.

### Part 2 — the semantic palette
New `app/src/main/kotlin/com/hyperdm/app/ui/theme/HyperDMSemanticColors.kt` with **exactly** the
14 properties and the package and signature given in `docs/UI_BRAND_1DM.md` §6.2. Each is a
`@Composable` getter resolving light or dark. Values come from §1.3 and §4.4.

### Part 3 — launcher icon and splash
Per `docs/UI_BRAND_1DM.md` §7:
- Launcher background `#5B3FD9` → `#5E35B1`.
- The glyph stays white and stays inside the 66dp adaptive-icon safe zone of the 108dp canvas.
- The Android 13+ monochrome layer must keep working: the system tints it, so the glyph is one
  flat shape with no baked-in colour that would fight the tint.
- Keep `monochrome` as the **last** element in the adaptive icon so pre-33 parsers ignore it.
- Update the splash background colour to the brand purple.
- **Do not copy any artwork from the 1DM APK.** The mark stays original to HyperDM.

## Constraints
- **Do not edit any screen file.** Other workers are editing `browser/`, `app/.../browser/`,
  `app/.../downloads/`, `app/.../settings/`, `app/.../manage/` and `app/.../tabs/`.
- Do not edit `app/src/main/res/values/strings*.xml` — another worker adds a new
  `strings_layout_1dm.xml` there.
- **Do not run Gradle.** The lead owns every build, emulator run and test execution.
- **Do not `git commit`, `git add`, `git push`, `git stash` or `git checkout`.** The working
  tree has 73 modified files that belong to the user.
- Do not reformat unrelated code.

## Ownership
The theme package and the resource files listed above. Nothing else.

## Observable acceptance
- `HyperDMTheme.kt` implements the documented light and dark schemes.
- `HyperDMSemanticColors.kt` has exactly the 14 documented names, each resolving light or dark.
- `Typography.data` and `Typography.dataLabel` still exist with the same names.
- The launcher background is `#5E35B1`; the monochrome layer is intact and still last.
- When you finish, print a short report: the files you created or changed, the full token list
  you implemented, and anything you deliberately left out.
