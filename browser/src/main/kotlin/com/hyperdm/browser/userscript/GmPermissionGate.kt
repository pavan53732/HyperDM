package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptGrantMode
import com.hyperdm.core.userscript.UserscriptLimits
import com.hyperdm.core.userscript.UserscriptManifest

/**
 * Closed allowlist of Greasemonkey/Tampermonkey-compatible GM APIs that HyperDM's userscript
 * engine may expose to an injected script.
 *
 * The allowlist is the complete contract (catalog 2.14.3 / 2.14.12): a script only receives an
 * API when it is both present in this enum **and** declared through `@grant` in its metadata
 * header. Every other name — whether unknown (`GM_doesNotExist`) or a real Tampermonkey API that
 * HyperDM deliberately does not support (`GM_download`, `GM_notification`, `GM_openInTab`,
 * `GM_setClipboard`, `GM_addElement`, `GM_cookie`, `GM_webRequest`,
 * `GM_addValueChangeListener`, `GM_removeValueChangeListener`, `GM_getTab`, `GM_saveTab`,
 * `GM_getTabs`, `unsafeWindow`, `window.close`, and the promise-style `GM.*` aliases such as
 * `GM.setValue`) — is denied with [GmDenialReason.NOT_ON_ALLOWLIST].
 *
 * Categories and rationale:
 * - [GmApiCategory.VALUE_STORE]: per-script isolated key/value storage, bounded by
 *   [GmStorageQuota]. Keys and values never leave the device.
 * - [GmApiCategory.DOM]: `GM_addStyle` injects CSS into the current page only.
 * - [GmApiCategory.DIAGNOSTICS]: `GM_log` writes to the app-side script log (redacted, bounded);
 *   `GM_info` returns script metadata (name/version grants).
 * - [GmApiCategory.MENU]: script menu commands surfaced in the app UI only.
 * - [GmApiCategory.RESOURCE]: `GM_getResourceText` / `GM_getResourceURL` for `@resource` names
 *   declared in the same manifest; any other name is denied.
 * - [GmApiCategory.NETWORK]: `GM_xmlhttpRequest` is the only network-capable API and is denied by
 *   default. It requires an explicit `@connect` host list (see [GmConnectPolicy]); `@connect *`
 *   is only effective when a [GmGatePolicy] enables wildcard-all with an explicit justification.
 */
enum class GmApi(
    /** Exact API name as declared in `@grant` and bridged into the script world. */
    val canonicalName: String,
    val category: GmApiCategory,
) {
    GM_GET_VALUE("GM_getValue", GmApiCategory.VALUE_STORE),
    GM_SET_VALUE("GM_setValue", GmApiCategory.VALUE_STORE),
    GM_DELETE_VALUE("GM_deleteValue", GmApiCategory.VALUE_STORE),
    GM_LIST_VALUES("GM_listValues", GmApiCategory.VALUE_STORE),
    GM_ADD_STYLE("GM_addStyle", GmApiCategory.DOM),
    GM_LOG("GM_log", GmApiCategory.DIAGNOSTICS),
    GM_INFO("GM_info", GmApiCategory.DIAGNOSTICS),
    GM_REGISTER_MENU_COMMAND("GM_registerMenuCommand", GmApiCategory.MENU),
    GM_UNREGISTER_MENU_COMMAND("GM_unregisterMenuCommand", GmApiCategory.MENU),
    GM_GET_RESOURCE_TEXT("GM_getResourceText", GmApiCategory.RESOURCE),
    GM_GET_RESOURCE_URL("GM_getResourceURL", GmApiCategory.RESOURCE),
    GM_XMLHTTP_REQUEST("GM_xmlhttpRequest", GmApiCategory.NETWORK),
    ;

    companion object {
        private val byCanonicalName: Map<String, GmApi> = entries.associateBy { it.canonicalName }

        /**
         * Resolves an exact `@grant` / bridge name to its allowlisted [GmApi], or `null` when
         * the name is not part of the closed allowlist. Matching is case-sensitive because GM
         * API names are case-sensitive in script source.
         */
        fun fromName(name: String): GmApi? = byCanonicalName[name]

        /** Allowlisted canonical names in declaration order; safe for UI and log output. */
        val allowlistedNames: List<String> = entries.map { it.canonicalName }
    }
}

/** Coarse grouping used by the install-review UI and the generated host bridge. */
enum class GmApiCategory {
    VALUE_STORE,
    DOM,
    DIAGNOSTICS,
    MENU,
    RESOURCE,
    NETWORK,
}

/** Per-script storage bounds for the `GM_*Value` APIs. */
data class GmStorageQuota(
    /** Maximum serialized size of a single stored value, in UTF-8 bytes. */
    val maxValueUtf8Bytes: Int = 64 * 1024,
    /** Maximum estimated total stored bytes for one script. */
    val maxTotalUtf8Bytes: Long = 512L * 1024L,
    /** Maximum number of distinct keys stored by one script. */
    val maxKeys: Int = 256,
    /** Maximum length of a single key, in UTF-16 code units. */
    val maxKeyLength: Int = 128,
) {
    init {
        require(maxValueUtf8Bytes >= 0) { "maxValueUtf8Bytes must not be negative" }
        require(maxTotalUtf8Bytes >= 0L) { "maxTotalUtf8Bytes must not be negative" }
        require(maxKeys >= 0) { "maxKeys must not be negative" }
        require(maxKeyLength >= 0) { "maxKeyLength must not be negative" }
    }
}

/**
 * App-level GM gate policy. The defaults are deliberately strict: cross-origin wildcard
 * (`@connect *`) requests are never honoured and per-script storage is bounded.
 *
 * @param storageQuota per-script value-store quota reported in
 *   [GmEffectiveCapabilities.storageQuota] and enforced on [GmApiCall] writes.
 * @param allowWildcardConnect opt-in for `@connect *`. Only effective together with a non-blank
 *   [wildcardConnectJustification] so a policy cannot silently disable the deny-by-default rule.
 * @param wildcardConnectJustification written reason recorded when wildcard-all is permitted.
 */
data class GmGatePolicy(
    val storageQuota: GmStorageQuota = GmStorageQuota(),
    val allowWildcardConnect: Boolean = false,
    val wildcardConnectJustification: String? = null,
) {
    /** True only when wildcard-all connect is explicitly enabled with a written reason. */
    val wildcardConnectAllowed: Boolean
        get() = allowWildcardConnect && !wildcardConnectJustification.isNullOrBlank()

    companion object {
        /** Strict default policy: default quota, wildcard-all denied. */
        val DEFAULT: GmGatePolicy = GmGatePolicy()
    }
}

/**
 * Stable reason codes explaining why a GM API call was denied. None of the accompanying detail
 * strings echo raw URLs, query strings, credentials, or keys.
 */
enum class GmDenialReason {
    /** The API name is not part of HyperDM's closed [GmApi] allowlist. */
    NOT_ON_ALLOWLIST,

    /** The script declared `@grant none`, so no GM API is exposed. */
    GRANT_NONE,

    /** The script has no `@grant` directive at all; least privilege exposes no GM API. */
    GRANT_UNSPECIFIED,

    /** The API is allowlisted but the script did not declare it through `@grant`. */
    GRANT_UNDECLARED,

    /** A call descriptor is missing required fields or carries invalid values. */
    INVALID_CALL,

    /** `GM_xmlhttpRequest` was called but the script declared no `@connect` hosts. */
    CONNECT_NOT_DECLARED,

    /** The request target is not covered by the script's declared `@connect` hosts. */
    CONNECT_HOST_NOT_ALLOWED,

    /** `@connect *` was declared but the gate policy does not permit wildcard-all access. */
    CONNECT_WILDCARD_NOT_PERMITTED,

    /** The request target is missing, malformed, non-http(s), or carries credentials. */
    CONNECT_INVALID_TARGET,

    /** `@connect self` was declared but the current page origin was not supplied to verify it. */
    CONNECT_SELF_UNVERIFIED,

    /** `GM_getResourceText` / `GM_getResourceURL` named a resource not declared via `@resource`. */
    RESOURCE_NOT_DECLARED,

    /** A `GM_setValue` write would exceed the per-script storage quota. */
    QUOTA_EXCEEDED,
}

/**
 * Call-time description of a GM API invocation, passed to [GmPermissionGate.authorize] before the
 * injector exposes or bridges the API.
 *
 * The descriptor carries only the data the gate needs:
 * - [apiName] is the exact API name requested by the script world.
 * - [targetUrl] (and optionally [pageUrl]) are used by `GM_xmlhttpRequest` to evaluate `@connect`.
 * - [resourceName] is used by `GM_getResourceText` / `GM_getResourceURL`.
 * - [valueKey] / [valueUtf8Bytes] / [currentStorageBytes] / [currentKeyCount] / [keyIsNew] are
 *   used by `GM_setValue` to enforce [GmStorageQuota]. A descriptor without key and value size is
 *   a pure capability probe and is allowed once the API is allowlisted and granted.
 *
 * The gate never copies these fields into denial details.
 */
data class GmApiCall(
    val apiName: String,
    val targetUrl: String? = null,
    val pageUrl: String? = null,
    val resourceName: String? = null,
    val valueKey: String? = null,
    val valueUtf8Bytes: Int? = null,
    val currentStorageBytes: Long = 0L,
    val currentKeyCount: Int = 0,
    val keyIsNew: Boolean = true,
) {
    companion object {
        /** Capability probe for an allowlisted API without call-specific data. */
        fun forApi(api: GmApi): GmApiCall = GmApiCall(api.canonicalName)

        /** Capability probe for an arbitrary API name (may be denied by the allowlist). */
        fun named(apiName: String): GmApiCall = GmApiCall(apiName)

        /** `GM_xmlhttpRequest` descriptor; [pageUrl] lets `@connect self` be verified. */
        fun network(url: String, pageUrl: String? = null): GmApiCall = GmApiCall(
            apiName = GmApi.GM_XMLHTTP_REQUEST.canonicalName,
            targetUrl = url,
            pageUrl = pageUrl,
        )

        /** `GM_getResourceText` / `GM_getResourceURL` descriptor for a declared resource name. */
        fun resource(api: GmApi, resourceName: String): GmApiCall = GmApiCall(
            apiName = api.canonicalName,
            resourceName = resourceName,
        )

        /** `GM_setValue` descriptor with the serialized value size and current usage. */
        fun setValue(
            key: String,
            valueUtf8Bytes: Int,
            currentStorageBytes: Long = 0L,
            currentKeyCount: Int = 0,
            keyIsNew: Boolean = true,
        ): GmApiCall = GmApiCall(
            apiName = GmApi.GM_SET_VALUE.canonicalName,
            valueKey = key,
            valueUtf8Bytes = valueUtf8Bytes,
            currentStorageBytes = currentStorageBytes,
            currentKeyCount = currentKeyCount,
            keyIsNew = keyIsNew,
        )
    }
}

/** Typed outcome of [GmPermissionGate.authorize]. */
sealed interface GmAuthorizationResult {
    /** Exact API name from the request descriptor. */
    val apiName: String

    /** Correlation id of the script the injector is serving. */
    val scriptId: String

    val isAllowed: Boolean
        get() = this is Allowed

    /** The call may be bridged into the script world. */
    data class Allowed(
        override val apiName: String,
        /** Resolved allowlisted API. */
        val api: GmApi,
        override val scriptId: String,
        /** Matched `@connect` rule for `GM_xmlhttpRequest`; `null` for other APIs. */
        val networkRule: GmConnectRule? = null,
    ) : GmAuthorizationResult

    /** The call must not be bridged; [detail] is a safe, non-echoing explanation. */
    data class Denied(
        override val apiName: String,
        /** Resolved allowlisted API, or `null` when [GmDenialReason.NOT_ON_ALLOWLIST]. */
        val api: GmApi?,
        override val scriptId: String,
        val reason: GmDenialReason,
        val detail: String,
    ) : GmAuthorizationResult
}

/**
 * One normalised `@connect` rule parsed from the script header.
 *
 * The canonical form is scheme-less and safe to show in the install-review UI:
 * `*` ([WildcardAll]), `self` ([SelfOrigin]), `example.com` ([Host]), `*.example.com`
 * ([Subdomain]).
 */
sealed interface GmConnectRule {
    /** Canonical, scheme-less display/compare form. */
    val canonical: String

    /** `@connect *`: every host. Only effective when policy permits wildcard-all. */
    data object WildcardAll : GmConnectRule {
        override val canonical: String = "*"
    }

    /** `@connect self`: the origin of the page the script runs on. */
    data object SelfOrigin : GmConnectRule {
        override val canonical: String = "self"
    }

    /** Exact host (domain, IPv4, bracketed IPv6 or `localhost`). */
    data class Host(val host: String) : GmConnectRule {
        override val canonical: String = host
    }

    /** `*.domain`: the domain itself and every subdomain. */
    data class Subdomain(val domain: String) : GmConnectRule {
        override val canonical: String = "*.$domain"
    }
}

/** Outcome of evaluating a network target against a [GmConnectPolicy]. */
sealed interface GmConnectDecision {
    /** The target is allowed and matched [rule]. */
    data class Allowed(val rule: GmConnectRule) : GmConnectDecision

    /** The target is denied with a typed [reason] and safe [detail]. */
    data class Denied(val reason: GmDenialReason, val detail: String) : GmConnectDecision
}

/**
 * Normalised `@connect` policy for one script. Cross-origin `GM_xmlhttpRequest` targets are
 * denied by default: no declared `@connect` rule means every request is denied, and a target is
 * only allowed when it matches a declared rule.
 *
 * Parsed rules are de-duplicated in declaration order. Values that are not a supported
 * `@connect` token (exact host, `*.domain`, `localhost`, bracketed IPv6, `self`, `*`) are
 * ignored and counted in [invalidEntryCount]; the raw value is never retained or echoed.
 */
data class GmConnectPolicy(
    /** Normalised rules in declaration order, including a declared [GmConnectRule.WildcardAll]. */
    val rules: List<GmConnectRule> = emptyList(),
    /** True when the script declared `@connect *`, whether or not policy permits it. */
    val wildcardRequested: Boolean = false,
    /** True only when `@connect *` is declared and permitted by the gate policy with a reason. */
    val wildcardPermitted: Boolean = false,
    /** Number of malformed `@connect` tokens that were ignored. */
    val invalidEntryCount: Int = 0,
) {
    /** True when at least one declared rule can result in an allowed request. */
    val hasEffectiveNetworkAccess: Boolean
        get() = rules.any { it != GmConnectRule.WildcardAll || wildcardPermitted }

    /** Canonical rule strings in declaration order. */
    val canonicalRules: List<String>
        get() = rules.map { it.canonical }

    /**
     * Evaluates [targetUrl] (an `http`/`https` URL, no embedded credentials) against the
     * declared rules. [pageUrl], when supplied, is the URL of the page the script is running on
     * and is used only to verify `@connect self`.
     */
    fun evaluate(targetUrl: String, pageUrl: String? = null): GmConnectDecision {
        val target = parseGmNetworkTarget(targetUrl)
            ?: return GmConnectDecision.Denied(
                GmDenialReason.CONNECT_INVALID_TARGET,
                "Network target must be a plain http or https URL without embedded credentials",
            )
        if (rules.isEmpty()) {
            return GmConnectDecision.Denied(
                GmDenialReason.CONNECT_NOT_DECLARED,
                "Script declared no @connect hosts; network requests are denied by default",
            )
        }
        val page = pageUrl?.let { parseGmNetworkTarget(it) }
        var sawUnverifiedSelf = false
        for (rule in rules) {
            when (rule) {
                GmConnectRule.WildcardAll -> if (wildcardPermitted) return GmConnectDecision.Allowed(rule)
                GmConnectRule.SelfOrigin -> {
                    if (page == null) {
                        sawUnverifiedSelf = true
                    } else if (page.scheme == target.scheme && page.host == target.host && page.port == target.port) {
                        return GmConnectDecision.Allowed(rule)
                    }
                }

                is GmConnectRule.Host -> if (target.host == rule.host) return GmConnectDecision.Allowed(rule)
                is GmConnectRule.Subdomain -> if (
                    target.host == rule.domain || target.host.endsWith(".${rule.domain}")
                ) {
                    return GmConnectDecision.Allowed(rule)
                }
            }
        }
        val wildcardDeclared = rules.any { it == GmConnectRule.WildcardAll }
        return when {
            wildcardDeclared && !wildcardPermitted -> GmConnectDecision.Denied(
                GmDenialReason.CONNECT_WILDCARD_NOT_PERMITTED,
                "@connect * is declared but wildcard network access is disabled by policy",
            )

            sawUnverifiedSelf -> GmConnectDecision.Denied(
                GmDenialReason.CONNECT_SELF_UNVERIFIED,
                "@connect self requires the current page origin to verify the request target",
            )

            else -> GmConnectDecision.Denied(
                GmDenialReason.CONNECT_HOST_NOT_ALLOWED,
                "Request target is not covered by the script's declared @connect hosts",
            )
        }
    }

    companion object {
        /** Empty policy: no network access. */
        val NONE: GmConnectPolicy = GmConnectPolicy()

        /**
         * Builds the normalised `@connect` policy for [manifest].
         *
         * W14-01's parser preserves `@connect` lines verbatim in
         * [UserscriptManifest.unknownEntries] (key `connect`, case-insensitive), because
         * `@connect` is not one of its modelled directives. This function folds those lines into
         * the typed gate policy.
         */
        fun from(manifest: UserscriptManifest, policy: GmGatePolicy = GmGatePolicy.DEFAULT): GmConnectPolicy {
            val rules = mutableListOf<GmConnectRule>()
            var invalid = 0
            var wildcardRequested = false
            for (entry in manifest.unknownEntries) {
                if (!entry.key.equals("connect", ignoreCase = true)) continue
                val tokens = entry.value.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
                if (tokens.isEmpty()) {
                    invalid++
                    continue
                }
                for (token in tokens) {
                    val rule = parseConnectRule(token)
                    if (rule == null) {
                        invalid++
                        continue
                    }
                    if (rule == GmConnectRule.WildcardAll) wildcardRequested = true
                    if (rule !in rules) rules.add(rule)
                }
            }
            return GmConnectPolicy(
                rules = rules.toList(),
                wildcardRequested = wildcardRequested,
                wildcardPermitted = wildcardRequested && policy.wildcardConnectAllowed,
                invalidEntryCount = invalid,
            )
        }
    }
}

/**
 * Effective GM capabilities computed for one script. This is the reviewable summary an install
 * or update prompt shows, and the exact set the injector bridges.
 */
data class GmEffectiveCapabilities(
    val scriptId: String,
    /** How the header's `@grant` list resolved (`NONE`, `NAMED` or `UNSPECIFIED`). */
    val grantMode: UserscriptGrantMode,
    /**
     * Allowlisted APIs the script declared via `@grant`, in declaration order without
     * duplicates. Only these names may be bridged into the script world.
     */
    val allowedApis: List<GmApi>,
    /**
     * Grant names declared by the script that HyperDM does not expose (unknown or unsupported
     * GM APIs), in declaration order without duplicates. The gate denies these at call time.
     */
    val unsupportedGrants: List<String>,
    /** Normalised `@connect` policy for `GM_xmlhttpRequest`. */
    val connectPolicy: GmConnectPolicy,
    /** Per-script value-store quota enforced for `GM_setValue`. */
    val storageQuota: GmStorageQuota,
) {
    /** Generated list of API names the injector may expose, in declaration order. */
    val injectableApiNames: List<String>
        get() = allowedApis.map { it.canonicalName }

    /** True when the script may call `GM_xmlhttpRequest` and declares at least one usable host. */
    val hasNetworkAccess: Boolean
        get() = GmApi.GM_XMLHTTP_REQUEST in allowedApis && connectPolicy.hasEffectiveNetworkAccess

    /** True when the script may use the `GM_*Value` store. */
    val hasValueStoreAccess: Boolean
        get() = allowedApis.any { it.category == GmApiCategory.VALUE_STORE }
}

/**
 * Enforced GM (Greasemonkey/Tampermonkey-style) API permission gate for HyperDM's userscript
 * engine.
 *
 * The gate is the single authority the injector consults before exposing or bridging a GM API:
 * 1. [effectiveCapabilities] / [injectableApiNames] compute, for a W14-01
 *    [UserscriptManifest], which allowlisted APIs the script declared, which declared grants are
 *    unsupported, the normalised `@connect` policy and the per-script storage quota.
 * 2. [authorize] is the call-time check: it returns [GmAuthorizationResult.Allowed] only when the
 *    API is on the [GmApi] allowlist, declared via `@grant`, and — for the API-specific rules —
 *    the `@connect` host, resource name or value-store quota is satisfied. Everything else is
 *    [GmAuthorizationResult.Denied] with a stable [GmDenialReason] and a safe detail string that
 *    never echoes raw hosts, URLs, query strings or keys.
 *
 * The gate is pure Kotlin: no Android UI, no WebView/GeckoView dependency, no execution, no
 * logging. It is deterministic and cheap enough to run on every bridge call.
 */
class GmPermissionGate(
    val policy: GmGatePolicy = GmGatePolicy.DEFAULT,
) {
    /**
     * Computes the effective GM capabilities for [manifest].
     *
     * - `@grant none` and a missing `@grant` directive both expose nothing (least privilege).
     * - A declared grant only becomes an allowed API when its exact spelling is on the [GmApi]
     *   allowlist; other declarations are reported in
     *   [GmEffectiveCapabilities.unsupportedGrants].
     * - `@connect` lines are normalised via [GmConnectPolicy.from] under [policy].
     */
    fun effectiveCapabilities(manifest: UserscriptManifest, scriptId: String): GmEffectiveCapabilities {
        val grants = manifest.grants
        val declaredNames = grants.names.distinct()
        val allowed = mutableListOf<GmApi>()
        val unsupported = mutableListOf<String>()
        if (grants.usesGmApis) {
            for (name in declaredNames) {
                val api = GmApi.fromName(name)
                if (api != null) allowed.add(api) else unsupported.add(name)
            }
        }
        return GmEffectiveCapabilities(
            scriptId = scriptId,
            grantMode = grants.mode,
            allowedApis = allowed.toList(),
            unsupportedGrants = unsupported.toList(),
            connectPolicy = GmConnectPolicy.from(manifest, policy),
            storageQuota = policy.storageQuota,
        )
    }

    /**
     * Generated list of GM API names that may be exposed to [manifest], in `@grant` declaration
     * order. Empty for `@grant none`, a missing `@grant`, or when every declared grant is
     * unsupported.
     */
    fun injectableApiNames(manifest: UserscriptManifest): List<String> =
        effectiveCapabilities(manifest, scriptId = "").injectableApiNames

    /**
     * Call-time gate. Must be consulted by the injector before exposing or bridging every GM API
     * call.
     *
     * Check order (first failure wins, so reasons are stable):
     * 1. [GmApi.fromName] allowlist lookup → [GmDenialReason.NOT_ON_ALLOWLIST].
     * 2. `@grant` resolution → [GmDenialReason.GRANT_NONE], [GmDenialReason.GRANT_UNSPECIFIED],
     *    or [GmDenialReason.GRANT_UNDECLARED].
     * 3. API-specific policy:
     *    - `GM_xmlhttpRequest`: `@connect` evaluation ([GmConnectPolicy.evaluate]).
     *    - `GM_getResourceText` / `GM_getResourceURL`: declared `@resource` name required.
     *    - `GM_setValue` with key and value size: [GmStorageQuota] enforced.
     */
    fun authorize(manifest: UserscriptManifest, scriptId: String, call: GmApiCall): GmAuthorizationResult {
        val api = GmApi.fromName(call.apiName)
            ?: return denied(
                call = call,
                scriptId = scriptId,
                api = null,
                reason = GmDenialReason.NOT_ON_ALLOWLIST,
                detail = "API is not part of HyperDM's GM API allowlist",
            )

        val grants = manifest.grants
        when (grants.mode) {
            UserscriptGrantMode.NONE -> return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.GRANT_NONE,
                detail = "@grant none disables every GM API for this script",
            )

            UserscriptGrantMode.UNSPECIFIED -> return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.GRANT_UNSPECIFIED,
                detail = "No @grant directive was declared; GM APIs are not exposed",
            )

            UserscriptGrantMode.NAMED -> if (api.canonicalName !in grants.names) {
                return denied(
                    call = call,
                    scriptId = scriptId,
                    api = api,
                    reason = GmDenialReason.GRANT_UNDECLARED,
                    detail = "API was not declared with @grant for this script",
                )
            }
        }

        return when (api) {
            GmApi.GM_XMLHTTP_REQUEST -> authorizeNetwork(manifest, scriptId, call, api)
            GmApi.GM_GET_RESOURCE_TEXT, GmApi.GM_GET_RESOURCE_URL -> authorizeResource(manifest, scriptId, call, api)
            GmApi.GM_SET_VALUE -> authorizeSetValue(scriptId, call, api)
            else -> GmAuthorizationResult.Allowed(call.apiName, api, scriptId)
        }
    }

    private fun authorizeNetwork(
        manifest: UserscriptManifest,
        scriptId: String,
        call: GmApiCall,
        api: GmApi,
    ): GmAuthorizationResult {
        val targetUrl = call.targetUrl ?: return denied(
            call = call,
            scriptId = scriptId,
            api = api,
            reason = GmDenialReason.INVALID_CALL,
            detail = "GM_xmlhttpRequest requires a target URL",
        )
        val connectPolicy = GmConnectPolicy.from(manifest, policy)
        return when (val decision = connectPolicy.evaluate(targetUrl, call.pageUrl)) {
            is GmConnectDecision.Allowed -> GmAuthorizationResult.Allowed(
                apiName = call.apiName,
                api = api,
                scriptId = scriptId,
                networkRule = decision.rule,
            )

            is GmConnectDecision.Denied -> denied(call, scriptId, api, decision.reason, decision.detail)
        }
    }

    private fun authorizeResource(
        manifest: UserscriptManifest,
        scriptId: String,
        call: GmApiCall,
        api: GmApi,
    ): GmAuthorizationResult {
        val name = call.resourceName ?: return denied(
            call = call,
            scriptId = scriptId,
            api = api,
            reason = GmDenialReason.INVALID_CALL,
            detail = "${api.canonicalName} requires a resource name",
        )
        if (manifest.resources.none { it.name == name }) {
            return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.RESOURCE_NOT_DECLARED,
                detail = "Resource name was not declared with @resource in this script",
            )
        }
        return GmAuthorizationResult.Allowed(call.apiName, api, scriptId)
    }

    private fun authorizeSetValue(
        scriptId: String,
        call: GmApiCall,
        api: GmApi,
    ): GmAuthorizationResult {
        val key = call.valueKey
        val valueBytes = call.valueUtf8Bytes
        if (key == null && valueBytes == null) {
            // Capability probe: the injector is only asking whether GM_setValue may be exposed.
            return GmAuthorizationResult.Allowed(call.apiName, api, scriptId)
        }
        if (key == null || valueBytes == null) {
            return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.INVALID_CALL,
                detail = "GM_setValue writes require both a key and a serialized value size",
            )
        }
        if (key.isEmpty() || valueBytes < 0 || call.currentStorageBytes < 0L || call.currentKeyCount < 0) {
            return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.INVALID_CALL,
                detail = "GM_setValue write has an empty key or a negative size",
            )
        }
        val quota = policy.storageQuota
        if (key.length > quota.maxKeyLength) {
            return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.QUOTA_EXCEEDED,
                detail = "Value key exceeds the ${quota.maxKeyLength}-character storage key limit",
            )
        }
        if (valueBytes > quota.maxValueUtf8Bytes) {
            return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.QUOTA_EXCEEDED,
                detail = "Value exceeds the ${quota.maxValueUtf8Bytes}-byte per-value storage quota",
            )
        }
        if (call.keyIsNew && call.currentKeyCount >= quota.maxKeys) {
            return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.QUOTA_EXCEEDED,
                detail = "Script storage key quota of ${quota.maxKeys} entries is full",
            )
        }
        if (call.currentStorageBytes > quota.maxTotalUtf8Bytes - valueBytes.toLong()) {
            return denied(
                call = call,
                scriptId = scriptId,
                api = api,
                reason = GmDenialReason.QUOTA_EXCEEDED,
                detail = "Write would exceed the ${quota.maxTotalUtf8Bytes}-byte per-script storage quota",
            )
        }
        return GmAuthorizationResult.Allowed(call.apiName, api, scriptId)
    }

    private fun denied(
        call: GmApiCall,
        scriptId: String,
        api: GmApi?,
        reason: GmDenialReason,
        detail: String,
    ): GmAuthorizationResult.Denied = GmAuthorizationResult.Denied(
        apiName = call.apiName,
        api = api,
        scriptId = scriptId,
        reason = reason,
        detail = detail,
    )

    companion object {
        /** Allowlisted canonical API names in declaration order. */
        val allowlistedApiNames: List<String> = GmApi.allowlistedNames

        /** Shared stateless gate using [GmGatePolicy.DEFAULT]. */
        val DEFAULT: GmPermissionGate = GmPermissionGate()
    }
}

// ---------------------------------------------------------------------------------------------
// Internal parsing/matching helpers shared with ScriptPermissionDiff (same package, same file
// boundary). These operate on header metadata only and never echo raw values in errors.
// ---------------------------------------------------------------------------------------------

private val WHITESPACE_REGEX = Regex("\\s+")

/** Parsed `http`/`https` network target used for `@connect` evaluation. */
internal data class GmNetworkTarget(
    val scheme: String,
    val host: String,
    val port: Int,
)

/**
 * Strictly parses a `GM_xmlhttpRequest` target URL into scheme, lowercased host and effective
 * port. Rejects non-http(s) schemes, whitespace/control characters, backslashes, missing or
 * invalid hosts and embedded credentials. Never echoes the raw URL.
 */
internal fun parseGmNetworkTarget(raw: String): GmNetworkTarget? {
    if (raw.isEmpty() || raw.length > UserscriptLimits.MAX_URL_LENGTH) return null
    if (raw.any { it.isWhitespace() || it.isISOControl() || it == '\uFEFF' }) return null
    if ('\\' in raw) return null
    val separator = raw.indexOf("://")
    if (separator <= 0) return null
    val scheme = raw.substring(0, separator).lowercase()
    if (scheme != "http" && scheme != "https") return null
    val rest = raw.substring(separator + 3)
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, authorityEnd)
    if (authority.isEmpty() || '@' in authority) return null

    var host: String
    var portText: String? = null
    if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        if (close <= 1) return null
        host = authority.substring(0, close + 1)
        val after = authority.substring(close + 1)
        if (after.isNotEmpty()) {
            if (!after.startsWith(":") || after.length == 1) return null
            portText = after.substring(1)
        }
    } else {
        val firstColon = authority.indexOf(':')
        if (firstColon >= 0) {
            if (authority.indexOf(':', firstColon + 1) >= 0) return null
            host = authority.substring(0, firstColon)
            portText = authority.substring(firstColon + 1)
        } else {
            host = authority
        }
    }
    host = host.lowercase()
    val hostValid = if (host.startsWith("[")) isValidBracketedIpv6Host(host) else isValidGmHostName(host)
    if (!hostValid) return null

    var port = if (scheme == "https") 443 else 80
    if (portText != null) {
        if (portText.isEmpty() || portText.length > 5 || portText.any { it !in '0'..'9' }) return null
        val parsed = portText.toIntOrNull() ?: return null
        if (parsed !in 1..65535) return null
        port = parsed
    }
    return GmNetworkTarget(scheme, host, port)
}

/**
 * Parses one `@connect` token into a typed rule, or `null` when it is not a supported host
 * token. Accepted forms: `*`, `self`, `localhost`, exact hostnames/IPv4, bracketed IPv6
 * literals, and `*.domain` wildcard subdomains.
 */
internal fun parseConnectRule(raw: String): GmConnectRule? {
    if (raw.isEmpty() || raw.length > MAX_CONNECT_TOKEN_LENGTH) return null
    if (raw.any { it.isWhitespace() || it.isISOControl() || it == '\uFEFF' }) return null
    if (raw.any { it == '/' || it == '?' || it == '#' || it == '@' || it == '\\' }) return null
    val token = raw.lowercase()
    if (token == "*") return GmConnectRule.WildcardAll
    if (token == "self") return GmConnectRule.SelfOrigin
    if (token == "localhost") return GmConnectRule.Host("localhost")
    if (token.startsWith("*.")) {
        val base = token.substring(2)
        return if (isValidGmHostName(base) && !base.startsWith("[")) GmConnectRule.Subdomain(base) else null
    }
    if (token.startsWith("[")) {
        return if (isValidBracketedIpv6Host(token)) GmConnectRule.Host(token) else null
    }
    return if (isValidGmHostName(token)) GmConnectRule.Host(token) else null
}

private const val MAX_CONNECT_TOKEN_LENGTH = 253

/** ASCII hostname check: lowercase DNS labels, no wildcard, no scheme, no port. */
internal fun isValidGmHostName(host: String): Boolean {
    if (host.length !in 1..253) return false
    if ('*' in host || ':' in host || '[' in host || ']' in host) return false
    return host.split('.').all { label ->
        label.isNotEmpty() && label.length <= 63 &&
            label.first() != '-' && label.last() != '-' &&
            label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
    }
}

/** Bracketed IPv6 literal check, e.g. `[2001:db8::1]` (lowercased input). */
internal fun isValidBracketedIpv6Host(host: String): Boolean {
    if (!host.startsWith("[") || !host.endsWith("]")) return false
    val inner = host.substring(1, host.length - 1)
    if (inner.isEmpty() || ':' !in inner) return false
    return inner.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }
}

/** Canonical, compare-stable key for a W14-01 match pattern (scheme, host, port and path). */
internal fun canonicalMatchPattern(pattern: com.hyperdm.core.userscript.UserscriptMatchPattern): String {
    val scheme = when (pattern.scheme) {
        com.hyperdm.core.userscript.UserscriptMatchPattern.Scheme.ANY -> "*"
        com.hyperdm.core.userscript.UserscriptMatchPattern.Scheme.HTTP -> "http"
        com.hyperdm.core.userscript.UserscriptMatchPattern.Scheme.HTTPS -> "https"
    }
    val host = when (pattern.hostKind) {
        com.hyperdm.core.userscript.UserscriptMatchPattern.HostKind.ANY -> "*"
        com.hyperdm.core.userscript.UserscriptMatchPattern.HostKind.EXACT -> pattern.host
        com.hyperdm.core.userscript.UserscriptMatchPattern.HostKind.SUBDOMAIN -> "*.${pattern.host}"
    }
    val port = pattern.port?.let { ":$it" } ?: ""
    return "$scheme://$host$port${pattern.path}"
}

/** Canonical, compare-stable key for a W14-01 `@include` / `@exclude` rule. */
internal fun canonicalIncludeRule(rule: com.hyperdm.core.userscript.UserscriptIncludeRule): String =
    when (rule.kind) {
        com.hyperdm.core.userscript.UserscriptIncludeRule.Kind.GLOB -> rule.raw
        com.hyperdm.core.userscript.UserscriptIncludeRule.Kind.REGEX ->
            "/${rule.regexSource.orEmpty()}/${rule.regexFlags.orEmpty()}"
    }

/**
 * Redacts the query part of a display token (a match pattern or include glob) so no signed
 * query parameters or tokens are shown in a permission diff. The part before the first `?` is
 * preserved verbatim; anything from `?` onwards becomes `?…`. Regex rules are returned as-is
 * because they are script logic, not captured URLs.
 */
internal fun redactPatternForDisplay(canonical: String): String {
    if (canonical.startsWith("/")) return canonical
    val queryIndex = canonical.indexOf('?')
    return if (queryIndex < 0) canonical else canonical.substring(0, queryIndex) + "?…"
}

/**
 * Redacts a URL for display: strips any userinfo and replaces the query and fragment with
 * `?…` / `#…` markers so tokens and signed parameters never appear in a diff or log line.
 * Values that do not parse as a scheme://authority URL are reduced to a fixed placeholder.
 */
internal fun redactUrlForDisplay(raw: String): String {
    val separator = raw.indexOf("://")
    if (separator <= 0) return "[url]"
    val scheme = raw.substring(0, separator).lowercase()
    val rest = raw.substring(separator + 3)
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
    var authority = rest.substring(0, authorityEnd)
    val atIndex = authority.lastIndexOf('@')
    if (atIndex >= 0) authority = authority.substring(atIndex + 1)
    if (authority.isEmpty() || authority.any { it.isWhitespace() || it.isISOControl() }) return "[url]"
    val remainder = rest.substring(authorityEnd)
    val hashIndex = remainder.indexOf('#')
    val beforeFragment = if (hashIndex >= 0) remainder.substring(0, hashIndex) else remainder
    val queryIndex = beforeFragment.indexOf('?')
    val path = if (queryIndex >= 0) beforeFragment.substring(0, queryIndex) else beforeFragment
    return buildString {
        append(scheme)
        append("://")
        append(authority)
        if (path.isNotEmpty()) append(path)
        if (queryIndex >= 0) append("?…")
        if (hashIndex >= 0) append("#…")
    }
}
