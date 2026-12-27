package com.hyperdm.app.features.vault

import com.hyperdm.browser.autofill.AutofillFieldKind
import com.hyperdm.browser.autofill.AutofillFormDescriptor
import com.hyperdm.browser.autofill.AutofillOrigin
import java.util.Locale

/**
 * Android Autofill compatibility contract for third-party autofill providers (Bitwarden and any
 * other `AutofillService`) inside the HyperDM browser (catalog 2.13.5 / 2.5.19, ticket W13-09).
 *
 * Everything in this file is plain Kotlin/JVM: no `android.*` and no `org.mozilla.geckoview.*`
 * type is imported, so the whole hint contract is unit-testable on a bare JVM. Device-specific
 * application goes through the [AutofillStructureSession] port (implemented in the Android layer
 * over a real `ViewStructure` / `View`) and a small set of integer constants that mirror the
 * platform values (verified against `android.view.View` and geckoview 161 in the W13-09 tests).
 *
 * What "compat" means here:
 *  - [AutofillHint] is the closed vocabulary of hint tokens HyperDM emits. It covers every
 *    W13-07 field role one-to-one: `username`, `password` and the `newPassword` token Bitwarden
 *    (and other providers) need to offer a signup / password-generator suggestion.
 *
 * ## GeckoView API contract gap (W13-12)
 *
 * GeckoView 161 (`org.mozilla.geckoview.Autofill.Session#fillViewStructure`, bytecode helper
 * `hintFromBundle`, verified by `javap` on the cached
 * `geckoview-161.0.20261118180411.aar`, recorded in `_handoff/W13-09-report.md` lines 88-94)
 * maps its own hint constants `0..3` to only `emailAddress`, `password`, `url` and `username` on
 * the `ViewStructure`. `Autofill.Node` exposes `getHint()`, but the GeckoView API has no
 * new-password hint at all: **`newPassword` is never emitted by GeckoView**. A provider relying
 * on GeckoView alone therefore sees a signup / change-password field as a plain `password` (or
 * nothing).
 *
 * Fallback implemented in HyperDM (no parity claimed): the `autofill.js` content script
 * classifies `newPassword` fields from the page DOM (`autocomplete=new-password`, the
 * `current-password` token, or a group of two or more password boxes; `passwordKind` in
 * `autofill.js`) and reports them as the W13-07 `AutofillFieldKind.NEW_PASSWORD`. On form
 * submit it posts `newPasswordSubmitted` (W13-12); the bridge accepts it only for the active
 * top-level HTTPS document that reported the form and turns it into an
 * `AutofillCapture(kind = NEW_PASSWORD)` for the vault save prompt. For the Android Autofill
 * structure, [AutofillCompatHelper.resolveHintForNode] prefers the W13-07 kind (the only source
 * of `newPassword`), then the author's `autocomplete` token, then GeckoView's own hint tokens,
 * then `type`. Without a W13-07 detection, only `username` and `password` hints are derivable.
 *  - [AutofillCompatHelper.buildPlan] turns the origin-checked form detection of W13-07 into a
 *    pure [AutofillViewStructurePlan]: a document -> form -> field tree carrying virtual ids,
 *    roles, platform class names and hints.
 *  - [AutofillCompatHelper.applyPlan] drives the [AutofillStructureSession] port in a fixed,
 *    deterministic order so tests can assert the exact hint contract a provider will observe.
 *  - [AutofillCompatHelper.importantForAutofillFor] pins the `importantForAutofill` values the
 *    Android wiring must set on the browser container (`YES`) and on vault-private views
 *    (`NO_EXCLUDE_DESCENDANTS`, so a third-party provider never sees the master password field).
 *
 * ## Integration status and residual limitation (Captain, W13-09 closure)
 *
 * Wired in production: [AutofillCompatHelper.importantForAutofillFor] on the `GeckoView`
 * (`YES`, plus `setAutofillEnabled(true)`, in `BrowserScreen`) and on the vault root
 * (`NO_EXCLUDE_DESCENDANTS`, in `VaultScreen`).
 *
 * Pinning-only: [buildPlan] and [applyPlan] have **no production call site**. They are a
 * verified pure contract (`AutofillCompatHelperTest`) and are deliberately NOT presented as a
 * wired feature.
 *
 * Why (evidence from the pinned engine, `org.mozilla.geckoview:geckoview:161.0.20261118180411`):
 *  - Android requests the browser's virtual tree through
 *    `GeckoView.onProvideAutofillVirtualStructure(ViewStructure, int)`; GeckoView fills that
 *    framework-owned `ViewStructure` itself through its package-private `Autofill.Support` /
 *    `Autofill.Session.fillViewStructure(View, ViewStructure, int)` path.
 *  - The public surface on `GeckoSession` is `setAutofillDelegate(Autofill.Delegate)`,
 *    `getAutofillDelegate()` and `getAutofillSession()`. The delegate only observes node events
 *    (`onNodeFocus`, `onNodeAdd`, `onSessionCommit`, ...); it cannot write hints into the
 *    provider-visible `ViewStructure`.
 *  - `Autofill.Session.fillViewStructure(...)` needs an embedder-owned `View`/`ViewStructure`,
 *    which the framework never hands to the app for the browser content view, and while
 *    `GeckoView` is the autofill target (it owns the view id providers use) there is no public
 *    hook to replace or extend its fill.
 *
 * Consequence: third-party Android autofill providers see GeckoView's own node hints (derived
 * from HTML `autocomplete`/`type`), not HyperDM's W13-07 classification with the `newPassword`
 * token. Catalog item 2.13.5 stays open until a `GeckoView` subclass we own can override
 * `onProvideAutofillVirtualStructure` without colliding with GeckoView's fill, or upstream
 * exposes an embedder fill hook. See `_handoff/W13-09-limitation-note.md`.
 *
 * Security invariants (each asserted by `AutofillCompatHelperTest`):
 *  - hints only: no field *value* is accepted, stored or forwarded anywhere in this layer;
 *  - origin-strict: only `https` origins produce a structure at all (no insecure-origin hints);
 *  - attribute allowlist: only the `autocomplete` and `type` hint tokens may cross to the
 *    framework, never `value`, `name`, `id`, `placeholder` or other page content;
 *  - closed vocabulary: [AutofillHint] is the complete set of hint tokens HyperDM emits;
 *  - redaction-safe `toString()` on every payload type.
 */

/**
 * Closed vocabulary of Android Autofill hint tokens HyperDM emits for login fields.
 *
 * [hintValue] is the exact token handed to `View.setAutofillHints(...)` /
 * `ViewStructure.setAutofillHints(...)` and rendered as `android:autofillHints`:
 *  - [USERNAME] -> `View.AUTOFILL_HINT_USERNAME` (`"username"`);
 *  - [PASSWORD] -> `View.AUTOFILL_HINT_PASSWORD` (`"password"`);
 *  - [NEW_PASSWORD] -> `"newPassword"`, the token Bitwarden and other providers use to
 *    recognise signup / change-password fields and offer a generated password. Android has no
 *    `View.AUTOFILL_HINT_NEW_PASSWORD` constant, so the literal is pinned by the tests.
 *
 * [fieldKind] is the W13-07 field role this hint represents; the mapping is one-to-one.
 * [autofillType] mirrors `View.AUTOFILL_TYPE_TEXT` (all three hints are text fields).
 * [isSensitive] marks password-like hints whose data must never be persisted or autofilled by
 * the platform until the user explicitly fills it (`ViewStructure.setDataIsSensitive(true)`).
 * [supportsGenerator] marks the hint for which a provider should offer a password generator.
 */
enum class AutofillHint(
    val hintValue: String,
    val fieldKind: AutofillFieldKind,
    val autofillType: Int,
    val isSensitive: Boolean,
    val supportsGenerator: Boolean,
) {
    USERNAME(
        hintValue = "username",
        fieldKind = AutofillFieldKind.USERNAME,
        autofillType = AutofillCompatHelper.AUTOFILL_TYPE_TEXT,
        isSensitive = false,
        supportsGenerator = false,
    ),
    PASSWORD(
        hintValue = "password",
        fieldKind = AutofillFieldKind.PASSWORD,
        autofillType = AutofillCompatHelper.AUTOFILL_TYPE_TEXT,
        isSensitive = true,
        supportsGenerator = false,
    ),
    NEW_PASSWORD(
        hintValue = "newPassword",
        fieldKind = AutofillFieldKind.NEW_PASSWORD,
        autofillType = AutofillCompatHelper.AUTOFILL_TYPE_TEXT,
        isSensitive = true,
        supportsGenerator = true,
    ),
    ;

    companion object {
        /** Maps a W13-07 field role to its hint. Total by construction: the vocabulary is closed. */
        fun forFieldKind(kind: AutofillFieldKind): AutofillHint = when (kind) {
            AutofillFieldKind.USERNAME -> USERNAME
            AutofillFieldKind.PASSWORD -> PASSWORD
            AutofillFieldKind.NEW_PASSWORD -> NEW_PASSWORD
        }

        /** Reverse lookup for a platform hint token. Returns `null` for any unknown token. */
        fun fromHintValue(value: String): AutofillHint? =
            entries.firstOrNull { it.hintValue == value }

        /**
         * Maps one GeckoView `ViewStructure` autofill hint token (the strings
         * `Autofill.Session#fillViewStructure` writes via `hintFromBundle`) to a HyperDM hint.
         *
         * GeckoView 161 only emits `emailAddress`, `password`, `url` and `username`; it never
         * emits a new-password hint, so [NEW_PASSWORD] can never be returned from this mapping.
         * `emailAddress` is an account identifier and maps to [USERNAME] (HyperDM's closed
         * vocabulary deliberately keeps the platform's `emailAddress` token out); `url` and any
         * unknown token yield `null`. Matching is exact and case-sensitive, like
         * [fromHintValue].
         */
        fun fromGeckoViewHintToken(token: String): AutofillHint? = when (token) {
            "username", "emailAddress" -> USERNAME
            "password" -> PASSWORD
            else -> null
        }
    }
}

/**
 * Android surfaces whose `importantForAutofill` value the wiring must set
 * (`View.setImportantForAutofill` / `android:importantForAutofill`).
 */
enum class AutofillSurface {
    /** The browser content container (the `GeckoView`). Providers must see its virtual nodes. */
    BROWSER_CONTENT,

    /**
     * HyperDM-owned vault views (unlock / master password, PIN entry, vault editor fields).
     * Third-party providers must never see or fill them, and their descendants must not qualify
     * for autofill either.
     */
    VAULT_PRIVATE,
}

/** Role of a node in the pure virtual view structure HyperDM defines for autofill providers. */
enum class AutofillVirtualRole {
    /** Document root. One per eligible page; carries no hint. */
    DOCUMENT,

    /** One node per detected form, grouping its fields. Carries no hint. */
    FORM,

    /** One node per detected login / password field. Carries the field's [AutofillHint]. */
    FIELD,
}

/**
 * One virtual node of the autofill structure. Pure data; no credential value can be represented.
 *
 * [virtualId] is the structure-wide virtual id (`ViewStructure#setAutofillId(viewId, virtualId)`),
 * stable for a given plan and starting at [AutofillCompatHelper.ROOT_VIRTUAL_ID].
 * [parentVirtualId] is `null` only for the [AutofillVirtualRole.DOCUMENT] root.
 * [depth] is 0 for the document, 1 for a form and 2 for a field.
 * [hint] is non-null only for [AutofillVirtualRole.FIELD].
 * [htmlTag] is a normalised editable tag (`input` / `textarea`) for fields, empty otherwise.
 * [htmlAttributes] holds at most the allowlisted hint tokens (`autocomplete`, `type`).
 *
 * [toString] prints counts and identifiers only: attribute tokens and page content never leak.
 */
data class AutofillVirtualNode(
    val virtualId: Int,
    val parentVirtualId: Int?,
    val depth: Int,
    val role: AutofillVirtualRole,
    val hint: AutofillHint?,
    val htmlTag: String,
    val htmlAttributes: Map<String, String>,
) {
    override fun toString(): String =
        "AutofillVirtualNode(virtualId=$virtualId, parentVirtualId=$parentVirtualId, depth=$depth, " +
            "role=$role, hint=$hint, htmlTag=$htmlTag, htmlAttributes=${htmlAttributes.size})"
}

/**
 * Pure autofill structure for one page, derived from W13-07's origin-checked form detection.
 *
 * [eligible] is `true` only for an `https` [origin]. An ineligible plan has no nodes and no
 * hints, so an insecure page can never surface login suggestions to a provider.
 */
data class AutofillViewStructurePlan(
    val origin: AutofillOrigin,
    val eligible: Boolean,
    val nodes: List<AutofillVirtualNode>,
) {
    /** The document root node, or `null` for an ineligible plan. */
    val root: AutofillVirtualNode? get() = nodes.firstOrNull()

    /** Every node that carries an [AutofillHint], in plan order. */
    val hintedNodes: List<AutofillVirtualNode> get() = nodes.filter { it.hint != null }

    override fun toString(): String =
        "AutofillViewStructurePlan(origin=$origin, eligible=$eligible, nodes=${nodes.size}, " +
            "hinted=${nodes.count { it.hint != null }})"
}

/**
 * Device-side port the Android wiring implements over a real `ViewStructure` / `View`.
 *
 * The helper hands it only virtual ids, roles, platform class names, the closed [AutofillHint]
 * vocabulary and sanitized hint attributes. No credential value, page URL path/query, raw page
 * attribute or page text can cross this boundary.
 */
interface AutofillStructureSession {
    /** Create the virtual node described by [node], using the platform class name [className]. */
    fun openNode(node: AutofillVirtualNode, className: String)

    /** Apply the hint contract for a field node. Called only for nodes with a non-null hint. */
    fun applyHint(virtualId: Int, hint: AutofillHint)

    /** Expose keep-hint HTML tokens for a node. Called only when the map is non-empty. */
    fun applyHtmlAttributes(virtualId: Int, attributes: Map<String, String>)
}

/** Deterministic, pure hint-contract helper. See the file header for scope and invariants. */
object AutofillCompatHelper {
    /** Mirrors `View.AUTOFILL_TYPE_NONE`. */
    const val AUTOFILL_TYPE_NONE: Int = 0

    /** Mirrors `View.AUTOFILL_TYPE_TEXT`. */
    const val AUTOFILL_TYPE_TEXT: Int = 1

    /** Mirrors `View.IMPORTANT_FOR_AUTOFILL_YES`. */
    const val IMPORTANT_FOR_AUTOFILL_YES: Int = 1

    /** Mirrors `View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`. */
    const val IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS: Int = 8

    /** Virtual id of the document root node in every eligible plan. */
    const val ROOT_VIRTUAL_ID: Int = 1

    /** Depth of the deepest node in a plan: document (0) -> form (1) -> field (2). */
    const val MAX_VIRTUAL_DEPTH: Int = 2

    /**
     * Longest HTML hint token forwarded to the framework; anything longer is dropped. 64 chars
     * fits real `autocomplete` values such as `section-blue shipping new-password`.
     */
    const val MAX_ATTRIBUTE_TOKEN_LENGTH: Int = 64

    /**
     * The only HTML attributes that may be exposed to an autofill provider. These are hint
     * tokens (`type="password"`, `autocomplete="new-password"`); page content such as `value`,
     * `name`, `id`, `placeholder` or `aria-label` is never exposed.
     */
    val EXPOSED_HTML_ATTRIBUTES: Set<String> = setOf("autocomplete", "type")

    /** Tag of a form field node when the page tag is unknown or not editable. */
    const val DEFAULT_FIELD_TAG: String = "input"

    /** GeckoView's own editable-node tags (see geckoview `Autofill.Session#fillViewStructure`). */
    val EDITABLE_TAGS: Set<String> = setOf("input", "textarea")

    /** Platform class names GeckoView already uses for its virtual nodes. */
    const val CLASS_NAME_DOCUMENT: String = "android.view.View"
    const val CLASS_NAME_FORM: String = "android.view.ViewGroup"
    const val CLASS_NAME_FIELD: String = "android.widget.EditText"

    /** Platform class name for a virtual node role. */
    fun classNameFor(role: AutofillVirtualRole): String = when (role) {
        AutofillVirtualRole.DOCUMENT -> CLASS_NAME_DOCUMENT
        AutofillVirtualRole.FORM -> CLASS_NAME_FORM
        AutofillVirtualRole.FIELD -> CLASS_NAME_FIELD
    }

    /**
     * `importantForAutofill` value the wiring must set for [surface]:
     * `YES` for the browser content container (so providers see the virtual nodes) and
     * `NO_EXCLUDE_DESCENDANTS` for vault-private views (so a provider can never target the
     * master password / PIN fields or anything below them).
     */
    fun importantForAutofillFor(surface: AutofillSurface): Int = when (surface) {
        AutofillSurface.BROWSER_CONTENT -> IMPORTANT_FOR_AUTOFILL_YES
        AutofillSurface.VAULT_PRIVATE -> IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }

    /** The `autofillHints` list for a single hint, ready for `View.setAutofillHints`. */
    fun androidAutofillHints(hint: AutofillHint): List<String> = listOf(hint.hintValue)

    /**
     * Reduces a page node's attribute map to the allowlisted hint tokens.
     *
     * Keys are matched case-insensitively and emitted lower-case; values are trimmed,
     * lower-cased and accepted only when short and made of letters, digits, spaces or hyphens
     * (the shape of real `type` / `autocomplete` tokens). Everything else - including `value`,
     * `name`, `id`, `placeholder`, `aria-*`, `data-*` - is dropped. Insertion order is fixed
     * (`autocomplete`, then `type`) so the result is deterministic.
     */
    fun sanitizeHtmlAttributes(attributes: Map<String, String>): Map<String, String> {
        if (attributes.isEmpty()) return emptyMap()
        val lowerKeys = HashMap<String, String>(attributes.size)
        for ((key, value) in attributes) {
            val normalized = key.trim().lowercase(Locale.ROOT)
            if (normalized.isNotEmpty() && !lowerKeys.containsKey(normalized)) {
                lowerKeys[normalized] = value
            }
        }
        val sanitized = LinkedHashMap<String, String>()
        for (key in EXPOSED_HTML_ATTRIBUTES.sorted()) {
            val raw = lowerKeys[key] ?: continue
            val token = raw.trim().lowercase(Locale.ROOT)
            if (token.isEmpty() || token.length > MAX_ATTRIBUTE_TOKEN_LENGTH) continue
            if (!token.all { it.isLetterOrDigit() || it == '-' || it == ' ' }) continue
            sanitized[key] = token
        }
        return sanitized
    }

    /**
     * Classifies a field hint from HTML hint attributes alone. This is the framework-side
     * fallback for fields GeckoView exposes before/without a W13-07 detection: the authoritative
     * classification for a HyperDM-detected field remains its W13-07
     * [com.hyperdm.browser.autofill.AutofillFieldKind] via [AutofillHint.forFieldKind].
     *
     * Rules, in order:
     *  1. `autocomplete` wins when present (the author's explicit declaration). Per the HTML
     *     spec the last whitespace-separated token names the field. `current-password` maps to
     *     [AutofillHint.PASSWORD], `new-password` to [AutofillHint.NEW_PASSWORD], `username`
     *     and `email` (account identifiers) to [AutofillHint.USERNAME]. Any other value -
     *     including `off` and non-credential fields - yields `null` and does **not** fall back
     *     to `type`, so an author opt-out is honoured.
     *  2. Otherwise `type="password"` -> [AutofillHint.PASSWORD] and `type="email"` ->
     *     [AutofillHint.USERNAME]. Anything else yields `null`.
     */
    fun classifyHtmlHints(attributes: Map<String, String>): AutofillHint? {
        val sanitized = sanitizeHtmlAttributes(attributes)
        val autocomplete = sanitized["autocomplete"]
        if (autocomplete != null) {
            return when (autocomplete.split(' ').last()) {
                "current-password" -> AutofillHint.PASSWORD
                "new-password" -> AutofillHint.NEW_PASSWORD
                "username", "email" -> AutofillHint.USERNAME
                else -> null
            }
        }
        return when (sanitized["type"]) {
            "password" -> AutofillHint.PASSWORD
            "email" -> AutofillHint.USERNAME
            else -> null
        }
    }

    /**
     * Classifies a hint for a GeckoView virtual node (`Autofill.Node#getTag` plus its attribute
     * map). Only GeckoView's editable node tags (`input`, `textarea`) can carry a hint; every
     * other tag (document root, `form`, `div`, ...) yields `null`.
     */
    fun hintForGeckoViewNode(tag: String, attributes: Map<String, String>): AutofillHint? {
        if (normalizeTag(tag) == null) return null
        return classifyHtmlHints(attributes)
    }

    /**
     * Resolves the hint for one field node, in priority order:
     *
     *  1. [detectedKind] — the W13-07 page-side classification from `autofill.js`. This is the
     *     only source that can yield [AutofillHint.NEW_PASSWORD], because GeckoView never emits
     *     a new-password hint (see the file header). It also covers the two-password-box signup
     *     heuristic that no HTML attribute states explicitly.
     *  2. An explicit `autocomplete` attribute, honouring the author's declaration: on an editable
     *     tag, `new-password` -> [AutofillHint.NEW_PASSWORD], `current-password` ->
     *     [AutofillHint.PASSWORD], `username` / `email` -> [AutofillHint.USERNAME]; any other
     *     token (including `off`) is an opt-out and yields `null` without falling through.
     *  3. [geckoViewHintTokens] — GeckoView's own `Autofill.Node#getHint()` tokens via
     *     [AutofillHint.fromGeckoViewHintToken]. These can only ever produce `username` or
     *     `password`.
     *  4. `type`-only HTML classification (`password` / `email`).
     *
     * Non-editable tags (anything but `input` / `textarea`) always yield `null` unless a W13-07
     * detection exists for the field. No field value, page text or unknown attribute is read.
     */
    fun resolveHintForNode(
        detectedKind: AutofillFieldKind?,
        tag: String,
        attributes: Map<String, String>,
        geckoViewHintTokens: List<String> = emptyList(),
    ): AutofillHint? {
        if (detectedKind != null) return AutofillHint.forFieldKind(detectedKind)
        val editable = normalizeTag(tag) != null
        val sanitized = sanitizeHtmlAttributes(attributes)
        if (sanitized.containsKey("autocomplete")) {
            return if (editable) classifyHtmlHints(attributes) else null
        }
        for (token in geckoViewHintTokens) {
            val hint = AutofillHint.fromGeckoViewHintToken(token)
            if (hint != null) return hint
        }
        return if (editable) classifyHtmlHints(attributes) else null
    }

    /**
     * Builds the pure autofill structure for one page.
     *
     * Origin-strict: a non-`https` [origin] yields an ineligible plan with no nodes and no
     * hints. On an `https` origin the plan is a deterministic document -> form -> field tree in
     * the order of [forms] and their fields, with virtual ids consecutive from
     * [ROOT_VIRTUAL_ID].
     *
     * [fieldAttributes] and [fieldTags] are optional native-side hint inputs keyed by the W13-07
     * opaque field id. Attribute maps pass through [sanitizeHtmlAttributes]; tags are normalised
     * to [DEFAULT_FIELD_TAG] when unknown. Neither map can introduce a value or page text.
     */
    fun buildPlan(
        origin: AutofillOrigin,
        forms: List<AutofillFormDescriptor>,
        fieldAttributes: Map<String, Map<String, String>> = emptyMap(),
        fieldTags: Map<String, String> = emptyMap(),
    ): AutofillViewStructurePlan {
        if (!origin.isSecure) {
            return AutofillViewStructurePlan(origin = origin, eligible = false, nodes = emptyList())
        }
        val nodes = ArrayList<AutofillVirtualNode>()
        var nextVirtualId = ROOT_VIRTUAL_ID
        val rootId = nextVirtualId++
        nodes += AutofillVirtualNode(
            virtualId = rootId,
            parentVirtualId = null,
            depth = 0,
            role = AutofillVirtualRole.DOCUMENT,
            hint = null,
            htmlTag = "",
            htmlAttributes = emptyMap(),
        )
        for (form in forms) {
            val formId = nextVirtualId++
            nodes += AutofillVirtualNode(
                virtualId = formId,
                parentVirtualId = rootId,
                depth = 1,
                role = AutofillVirtualRole.FORM,
                hint = null,
                htmlTag = "form",
                htmlAttributes = emptyMap(),
            )
            for (field in form.fields) {
                val attributes = sanitizeHtmlAttributes(fieldAttributes[field.fieldId].orEmpty())
                nodes += AutofillVirtualNode(
                    virtualId = nextVirtualId++,
                    parentVirtualId = formId,
                    depth = 2,
                    role = AutofillVirtualRole.FIELD,
                    hint = AutofillHint.forFieldKind(field.kind),
                    htmlTag = normalizeTag(fieldTags[field.fieldId].orEmpty()) ?: DEFAULT_FIELD_TAG,
                    htmlAttributes = attributes,
                )
            }
        }
        return AutofillViewStructurePlan(origin = origin, eligible = true, nodes = nodes.toList())
    }

    /**
     * Applies [plan] to the device-side [session] port in a fixed order: every node is opened
     * first (document, forms, fields, in plan order), then hints are applied to hinted field
     * nodes in plan order, then sanitized HTML hint attributes are applied to nodes that have
     * any. An ineligible plan produces no port calls at all.
     */
    fun applyPlan(plan: AutofillViewStructurePlan, session: AutofillStructureSession) {
        if (!plan.eligible) return
        for (node in plan.nodes) {
            session.openNode(node, classNameFor(node.role))
        }
        for (node in plan.nodes) {
            val hint = node.hint ?: continue
            session.applyHint(node.virtualId, hint)
        }
        for (node in plan.nodes) {
            if (node.htmlAttributes.isNotEmpty()) {
                session.applyHtmlAttributes(node.virtualId, node.htmlAttributes)
            }
        }
    }

    /** Normalises a page tag to a GeckoView editable tag, or `null` when it is not editable. */
    private fun normalizeTag(tag: String): String? {
        val normalized = tag.trim().lowercase(Locale.ROOT)
        return if (normalized in EDITABLE_TAGS) normalized else null
    }
}
