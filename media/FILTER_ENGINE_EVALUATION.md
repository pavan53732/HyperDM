# Filter engine evaluation — Assignment 9 (FILTER EVALUATION)

Status: authored + JVM-verified standalone (Kotlin 2.2.21 compiler from the Gradle cache; no
Gradle build, no device run — see [Verification](#verification)).

## Decision

**Ship a minimal, dependency-light heuristic rule matcher** as `FilterEngineAdapter` in
`:media` for the Milestone 2A browser guard, and keep a `FilterRuleSource` seam for loading a
real community list later. The full uBlock Origin–class engines are **not** adopted yet; each
was evaluated below and remains a candidate for the later network-filtering milestone, with the
plan's existing placements (uBO as a separate WebExtension, Ghostery inside the WebExtension,
adblock-rust as WASM).

## Candidate comparison

| Candidate | License | Maintenance | Android/Java integration cost | False-positive risk on the paired fixtures |
|---|---|---|---|---|
| uBlock Origin static network filtering semantics (reference engine; uBO + uAssets) | uBO core and uAssets filter lists: GPL-3.0 | Very active; large community; list churn is high | High for native use: uBO is a full WebExtension codebase; a native port is unrealistic. Reuse as a WebExtension (plan's candidate) or re-implement syntax | Low on the tested flows **if** policy gates categories (popup/document only for top-level). Bulk real lists carry FP risk on odd pages; needs unbreak-style exceptions |
| Ghostery adblocker (`@ghostery/adblocker`) | MPL-2.0 | Active (v2.20.x, frequent releases) | Medium: TypeScript/JS library; must be bundled and run inside HyperDM's WebExtension (JVM call requires a JS bridge) | Moderate: real-list driven; same unbreak/exception discipline needed |
| Brave adblock-rust | MPL-2.0 (incl. WASM builds) | Active | High: WASM package requires CSP/WebExtension packaging checks (deferred per plan) or an NDK/Rust + JNI build for native calls | Moderate: same list-driven profile as above |
| Minimal heuristic rule matcher (this assignment) | Original code under the project license (GPL-3.0) | Ours: small surface, no external churn | Very low: ~300 LOC Kotlin, stdlib only, runs in-process on the JVM; satisfies the two browser matcher contracts directly | Lowest by construction for the fixtures: only a narrow synthetic whitelist is loaded; explicit category gating prevents subresource/domain-only rules from blocking navigation |

## Licensing record

Verified against upstream sources on 2026-12-07:

- **EasyList / EasyPrivacy**: dual-licensed **GPL-3.0** or **CC BY-SA 3.0**
  (easylist.to/pages/licence.html). Compatible with HyperDM's proposed GPL-3.0; if a list is
  bundled later, record source, pinned snapshot version, hash, and the CC attribution/share-alike
  notice with the data (the lists are data, not linked code).
- **uBlock Origin filter lists (uAssets)**: **GPL-3.0** (github.com/uBlockOrigin/uAssets
  LICENSE). Treat updates as data; pin and validate before activation; keep the last working list.
- **Ghostery adblocker**: **MPL-2.0** (github.com/ghostery/adblocker LICENSE; npm
  `@ghostery/adblocker`). File-level copyleft: modified library files must remain MPL-2.0;
  code that only calls it is unaffected.
- **Brave adblock-rust**: **MPL-2.0** (github.com/brave/adblock-rust LICENSE; `adblock-rs-wasm`).
- **Nothing is bundled in this assignment.** `SyntheticFilterRules` is original code; no
  EasyList content is included.

## Adapter design

- One class, `FilterEngineAdapter`, implements **both** existing contracts:
  `AdRuleMatcher` (popup policy) and `NavigationAdRuleMatcher` (redirect guard); created via
  `FilterEngineFactory`. Pure and side-effect free, immutable after construction.
- Three rule categories with strict gating, per ARCHITECTURE.md "filter engine and list
  selection": `POPUP` (new-tab requests), `DOCUMENT` (top-level current-tab navigation), and
  `SUBRESOURCE` (network-layer only; never gates navigation). Domain-only rules parse to a null
  path and never gate top-level documents on their own.
- Syntax: `popup||host^path`, `document||host^path`, `||host^path` (subresource), `!`
  comments, `^` separates host/path. Wildcards: `*` matches any run; `^` matches one URL
  separator or end-of-string (uBO-style, simplified). Matching is case-insensitive for host and
  path; query and fragment are ignored; non-HTTP(S) and malformed URLs never match.
- Rules compile to anchored regexes once; match cost is microseconds for list-sized rule sets.
  A real list will need a host-bucket index — matching semantics stay the same.

## Fixture evaluation (JVM tests)

Positive coverage — `FilterEngineAdapterTest` asserts:

- new-tab ↔ POPUP and same-tab ↔ DOCUMENT separation; the navigation matcher uses DOCUMENT
  for every evaluated hop;
- the ad-listed fallback destination (`jump.redirect.test/ad-landing.html`) and trap
  (`trap.html`) block in both dispositions; subresource rule `cdn.media.test/ads/fill.js`
  never blocks navigation;
- case-insensitive host/path, `*` wildcards, `^` separator behavior, domain-only host scope,
  query/fragment tolerance;
- non-HTTP(S) schemes (external-app scheme, `javascript:`, `mailto:`) and malformed URLs never
  match.

Negative coverage (zero false positives on legitimate flows):

- `player.media.test` pages, media clip, audio, poster, HLS master/media playlists and all
  segments; `cdn.media.test` embed player, clip, HLS; `files.delivery.test` landing, clip,
  playlist, segments;
- sign-in destination `signin/destination.html` in both dispositions, sign-in submit, same-site
  link;
- the deliberately unmatched popup target `popup-target.html`, the allowed redirector hop, and
  the delivery landing;
- same paths on unrelated hosts.

Observed design note: blocking `cdn.media.test/ads/fill.js` starves the ad-dependency player's
`ok` variant by fixture design. This is a policy decision for the guard (subresource vs
navigation scope, Relaxed/Page-broken recovery), not an engine defect — the engine exposes the
category so the browser can decide.

## Verification

- Done: standalone compile of all `media/filter` sources + the two browser contract files
  (`AdRuleMatcher.kt`, `NavigationAdRuleMatcher.kt`, `PopupupModels.kt`) with the **pinned
  Kotlin 2.2.21** compiler; **27 JVM tests green** (JUnit 4.13.2 on Microsoft OpenJDK 21).
- Not done (blocked by assignment rules / ownership): no Gradle sync or build; no
  `:media` module compile with AGP/GeckoView on the classpath; no device/emulator launch; no
  memory/battery measurements (Milestone 2A device milestone).
- Failures during authoring, all fixed: nested `/*` in a KDoc (unclosed comment), a nested-class
  reference to an outer private function, two test assertions that mis-specified rule
  categories.

## Next dependency (wiring owner)

- Pass `FilterEngineFactory.createDefault()` (or a `FilterRuleSource`-backed instance) as both
  `PopupPolicy(adRules = …)` and the redirect guard's `NavigationAdRuleMatcher`.
- Module graph change: `:media` now declares `implementation(project(":browser"))` to reach the
  two contract interfaces — same direction as `:storage` → `:browser`/`:downloads`; acyclic
  because `:browser` does not depend on `:media`. If that edge is unwanted, move the contracts
  to `:core` (needs Assignment 6/7 owners) and drop the dependency.
- Real list path: implement `FilterRuleSource` over a pinned, verified EasyList-compatible
  snapshot (loaded at runtime, never committed); record version/hash/license; keep last-good on
  refresh failure. An index over compiled host buckets should accompany the first real list.
