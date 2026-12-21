# HyperDM brand and layout specification — 1DM-style

Authoritative visual specification for HyperDM. Derived from the 1DM+ v20.0 reference app
analysed in [`captures/1dm/DESIGN_TOKENS.md`](../captures/1dm/DESIGN_TOKENS.md),
[`captures/1dm/SCREEN_MAP.md`](../captures/1dm/SCREEN_MAP.md),
[`captures/1dm/PHONE_NOTES.md`](../captures/1dm/PHONE_NOTES.md) and
[`captures/1dm-phone/`](../captures/1dm-phone/) (physical Moto, API 37).

This document **replaces** the previous "ink on paper with one signal lamp" identity in
`app/src/main/kotlin/com/hyperdm/app/ui/theme/HyperDMTheme.kt`. The user chose the full 1DM
visual direction.

## Branding boundary — hard rule

HyperDM adopts 1DM's **visual language and layout grammar**. It does **not** ship 1DM's logo,
icon artwork, drawables, fonts, or their exact asset files. The mark stays original to HyperDM.

Never copy from the reference APK: the `ic_*` drawable set, the `roboto_medium_numbers.ttf`
bundled font, and any 1DM layout XML. Re-derive every shape in HyperDM's own Compose code.

## 1. Colour tokens

### 1.1 Brand

| Token | Light | Dark |
|---|---|---|
| Toolbar / app bar | `#5E35B1` | `#5E35B1` |
| Status bar | `#5E35B1` | `#5E35B1` |
| `primary` | `#5E35B1` | `#B39DDB` |
| `onPrimary` | `#FFFFFF` | `#3A1D6E` |
| `primaryContainer` | `#7E57C2` | `#4A2D7F` |
| `onPrimaryContainer` | `#FFFFFF` | `#EADDFF` |
| `secondary` (accent) | `#7E57C2` | `#CDB4DB` |
| `onSecondary` | `#FFFFFF` | `#2E1540` |
| `secondaryContainer` | `#EADDFF` | `#4A2D7F` |
| `onSecondaryContainer` | `#21005D` | `#EADDFF` |
| Tab indicator (amber) | `#FFD54F` | `#FFD54F` |

The toolbar is **solid brand purple with white content**. 1DM's toolbar does not follow the
surface scheme — it is always the brand colour, in both light and dark.

### 1.2 Surfaces

| Token | Light | Dark |
|---|---|---|
| `background` / `surface` | `#FFFFFF` | `#303030` |
| `surfaceVariant` (address field) | `#F8F8F8` | `#2E2E2E` |
| `surfaceContainer` | `#F2F2F2` | `#383838` |
| `surfaceContainerHigh` | `#EFEFEF` | `#424242` |
| `onSurface` / `onBackground` | `#000000` | `#FFFFFF` |
| `onSurfaceVariant` (secondary text) | `#575757` | `#AAAAAA` |
| `outline` / divider | `#CCCCCC` | `#575757` |
| `outlineVariant` (hairline) | `#E0E0E0` | `#424242` |
| `scrim` | `#000000` | `#000000` |

### 1.3 Semantic status palette

Used consistently in rows, badges and detail lists. Never used as a whole-surface tint.

| Role | Value |
|---|---|
| Success / completed | `#8CA638` |
| Failure / attention | `#F46C36` |
| Warning | `#FFA900` |
| Error | `#D50000` |
| Info | `#3F51B5` |
| Allowed request | `#2E7D32` |
| Blocked request | `#E53935` |
| Redirected | `#888888` |
| TLS valid | `#66BB6A` |
| TLS invalid | `#FF9800` |
| TLS none | `#EF5350` |

### 1.4 Launcher brand

| Token | Value |
|---|---|
| Launcher icon background | `#5E35B1` |
| Launcher glyph | `#FFFFFF` |
| Splash background | `#5E35B1` |

## 2. Typography

1DM's base is **Roboto Light** (`sans-serif-light`) with hierarchy carried by size and colour
rather than weight, plus tabular numerals for machine figures.

| Role | Size | Weight | Colour |
|---|---|---|---|
| Dialog / sheet title | 18sp | Regular | onSurface |
| Screen title | 16sp | Regular | onSurface |
| Row title | 14sp | Regular | onSurface |
| Row meta line | 11sp | Regular | onSurfaceVariant |
| Body | 14sp | Regular | onSurface |
| Section header | 12sp | Medium | onSurfaceVariant, uppercase-ish |
| Toolbar title | 16sp | Regular | onPrimary (white) |

**Tabular numerals.** Sizes, percentages, speeds and ETAs use monospaced digits so columns
align. HyperDM already has a monospace voice for machine facts (`Typography.data` /
`Typography.dataLabel` in the current theme) — keep it and extend it to every numeric field
in a row. Keep the sans for language.

The `roboto_medium_numbers.ttf` font bundled in the reference APK is **not** copied. Use the
platform monospace family for tabular figures.

## 3. Spacing, shape and elevation

1DM uses a **5dp base grid** with a **10dp gutter**.

| Token | Value |
|---|---|
| Screen horizontal margin | 16dp |
| Universal gutter (row insets, icon-to-text gap) | 10dp |
| Compact vertical rhythm inside rows | 5dp |
| Card side margin | 10dp |
| Card vertical margin | 5dp |
| Dialog content gutter | 15dp |
| Dialog title inset | 20dp |

| Element | Height |
|---|---|
| Toolbar / app bar | 56dp |
| Status tab row | 48dp |
| Download row (min) | 64dp |
| Row leading icon | 32dp |
| Row trailing action touch target | 48dp |
| Action icon | 24dp |
| FAB | 56dp (mini 40dp, icon 36dp) |
| Settings row | 56dp |
| Dialog / sheet text button | 48dp |

| Shape | Value |
|---|---|
| Card corner | 4dp |
| Control corner | 2dp |
| Toolbar item corner | 4dp |
| Dialog / sheet corner | 28dp (Material 3) |

Elevation is restrained: **2dp** for the toolbar and browser bars, one soft shadow level for
cards, flat content areas. No elevation on list rows.

## 4. Component patterns

### 4.1 Download home

- Solid **purple toolbar, 56dp**: title left-aligned, white; then 4–5 compact 48dp icon actions
  to the right (search, sort, browser, overflow). No hero area — content starts immediately.
- **Status tabs as counters**, 48dp row, horizontally scrollable: `ALL (0)`, `DOWNLOADING (0)`,
  `FINISHED (0)`, `ERROR (0)`. Plain text, no pill. The active tab is marked by a **thin amber
  `#FFD54F` underline**, 2dp, under the label. Cheap to scan with many items.
- **Persistent warning bar** at the top of the list for a fixable condition: orange `#F46C36`
  surface, one line, tappable, e.g. "Download location is not writable. Click to fix". This
  replaces modals and toasts for *fixable* conditions. Non-fixable errors stay in the list.
- **Empty state**: one short line, then action affordances. 1DM uses tilted sticker cards
  (TIPS / HELP / WATCH TUTORIAL); HyperDM uses a calmer equivalent — icon + one-line hint +
  one primary action.
- **FAB speed dial**: main FAB plus an expandable set of chips — add link, add from clipboard,
  add from text file.

### 4.2 Download row

Compact **64dp** row:

- 32dp file-type icon at the left.
- 10dp gap, then a two-line block: title 14sp single-line ellipsized; meta line 11sp with
  **status · transferred/total size and percent · speed/ETA**, fields 5dp apart, tabular
  numerals.
- Trailing 48dp actions: pause/resume and overflow.
- **Progress is embedded in the row surface**, not a separate bar per item.
- Long-press enters multi-select with the same row layout under a selection overlay.

### 4.3 Download / add-link sheet

- Title 18sp.
- **Label-above-field** form. Every field: label above, input below, 14sp.
- **Inline context**: the storage path shows free space in the same row ("6.48 GB / 9.70 GB,
  66.8% free").
- Transfer options are **wrapping chips**: wifi only, retry, use proxy, hidden file, advanced.
- One primary action at the bottom, 48dp tall.

### 4.4 Browser chrome

- **Address bar is a rounded pill** containing the SSL status icon, the URL field and reload.
- Tab count is a **chip**; the download action and overflow are one tap away.
- Browser toolbar is purple with white content, matching the download toolbar.
- Overflow menu is a **long single-column list of text items**, never a grid.

### 4.5 Settings

- One group per screen, reached from a header list.
- Rows are **cards**: 10dp side margin, 5dp vertical margin, leading icon, 14sp label, optional
  switch on the right.
- A settings **search** is optional; if absent, no gap — but the group-per-screen structure is
  required.

### 4.6 Cross-cutting

- List skeleton everywhere: toolbar → empty line → list → FAB.
- Destructive and attention actions take the **semantic palette** colour, not a whole-surface
  change.
- Dark mode is a **resource/token swap**, not a separate code path.

## 5. What HyperDM does not copy

- Ad banners, VPN promo rows, "upgrade" nags, the first-launch ad dialog.
- 1DM's three parallel theme families and their colour ambiguity — HyperDM keeps one scheme
  per light/dark.
- Any 1DM asset file.

## 6. Theme API contract — fixed, so parallel work composes

The theme is rebuilt, but the **API other screens call** does not change shape. Workers code
against these exact names. Do not rename them.

### 6.1 Standard Material 3 roles

Every screen uses the ordinary roles: `MaterialTheme.colorScheme.primary`,
`.onPrimary`, `.primaryContainer`, `.onPrimaryContainer`, `.secondary`, `.onSecondary`,
`.secondaryContainer`, `.onSecondaryContainer`, `.background`, `.onBackground`, `.surface`,
`.onSurface`, `.surfaceVariant`, `.onSurfaceVariant`, `.outline`, `.outlineVariant`,
`.error`, `.onError`, `.errorContainer`, `.scrim`, and the `surfaceContainer*` ladder.

### 6.2 Semantic palette

New file: `app/src/main/kotlin/com/hyperdm/app/ui/theme/HyperDMSemanticColors.kt`

```kotlin
package com.hyperdm.app.ui.theme

object HyperDMSemanticColors {
    val success: Color
    val failure: Color
    val warning: Color
    val error: Color
    val info: Color
    val allowed: Color
    val blocked: Color
    val redirected: Color
    val tlsValid: Color
    val tlsInvalid: Color
    val tlsNone: Color
    val tabIndicator: Color
    val addressField: Color
    val toolbar: Color
    val onToolbar: Color
}
```

Each property is a `@Composable` getter that resolves light or dark. Call sites use
`HyperDMSemanticColors.tabIndicator` directly.

### 6.3 Typography

`MaterialTheme.typography` keeps its existing shape. Two extras stay:

```kotlin
val Typography.data: TextStyle      // machine facts, monospace, tabular digits
val Typography.dataLabel: TextStyle // smaller machine tag
```

`data` and `dataLabel` are the **only** sanctioned monospace voices. Use them for sizes,
percentages, speeds, ETAs and counts; use the sans for language.

### 6.4 Shapes

`MaterialTheme.shapes` roles: `extraSmall` 2dp (controls), `small` 4dp (cards),
`medium` 4dp, `large` 8dp, `extraLarge` 28dp (sheets).

## 7. Logo and icon

The mark stays **original to HyperDM**. Current mark: a white download arrow inside a rounded
bracket, on `#5E35B1`, reused for the Android 13+ monochrome layer and the Android 12+ splash
screen.

Required changes:

1. Background `#5B3FD9` → `#5E35B1`.
2. Glyph stays white and stays inside the **66dp adaptive-icon safe zone** of the 108dp canvas.
3. The monochrome layer keeps working — the system tints it, so the glyph must be a single
   flat shape with no baked-in colour that would fight the tint.
4. Keep `ic_launcher.xml` and `ic_launcher_round.xml` as adaptive icons with the
   `monochrome` element last, so pre-33 parsers ignore it.

No new artwork from the reference app is used anywhere.
