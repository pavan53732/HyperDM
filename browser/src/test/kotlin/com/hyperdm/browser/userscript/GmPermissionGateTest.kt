package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptGrantMode
import com.hyperdm.core.userscript.UserscriptHeaderParser
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for [GmPermissionGate]: closed GM API allowlist, `@grant` enforcement,
 * `@connect` network policy, `@resource` gating and the per-script value-store quota.
 */
class GmPermissionGateTest {
    private val gate = GmPermissionGate.DEFAULT

    // ---------------------------------------------------------------------------------------
    // Allowlist
    // ---------------------------------------------------------------------------------------

    @Test
    fun allowlistIsClosedAndExplicit() {
        assertEquals(
            listOf(
                "GM_getValue",
                "GM_setValue",
                "GM_deleteValue",
                "GM_listValues",
                "GM_addStyle",
                "GM_log",
                "GM_info",
                "GM_registerMenuCommand",
                "GM_unregisterMenuCommand",
                "GM_getResourceText",
                "GM_getResourceURL",
                "GM_xmlhttpRequest",
            ),
            GmPermissionGate.allowlistedApiNames,
        )
        assertEquals(12, GmApi.entries.size)

        assertEquals(GmApi.GM_SET_VALUE, GmApi.fromName("GM_setValue"))
        assertEquals(GmApi.GM_XMLHTTP_REQUEST, GmApi.fromName("GM_xmlhttpRequest"))
        assertEquals(GmApi.GM_REGISTER_MENU_COMMAND, GmApi.fromName("GM_registerMenuCommand"))

        // Not on the allowlist: unsupported Tampermonkey APIs, aliases, wrong case, junk.
        assertNull(GmApi.fromName("GM_download"))
        assertNull(GmApi.fromName("GM_notification"))
        assertNull(GmApi.fromName("GM_openInTab"))
        assertNull(GmApi.fromName("GM_setClipboard"))
        assertNull(GmApi.fromName("GM_addElement"))
        assertNull(GmApi.fromName("GM_cookie"))
        assertNull(GmApi.fromName("GM_webRequest"))
        assertNull(GmApi.fromName("GM_addValueChangeListener"))
        assertNull(GmApi.fromName("GM_removeValueChangeListener"))
        assertNull(GmApi.fromName("GM_setValue".replace("_", ".")))
        assertNull(GmApi.fromName("gm_setvalue"))
        assertNull(GmApi.fromName("unsafeWindow"))
        assertNull(GmApi.fromName("window.close"))
        assertNull(GmApi.fromName("none"))
        assertNull(GmApi.fromName(""))
    }

    // ---------------------------------------------------------------------------------------
    // Granted / denied decisions
    // ---------------------------------------------------------------------------------------

    @Test
    fun eachAllowlistedApiIsAllowedWhenDeclared() {
        for (api in GmApi.entries) {
            val header = buildString {
                appendLine("@name Api Test")
                appendLine("@grant ${api.canonicalName}")
                if (api == GmApi.GM_XMLHTTP_REQUEST) {
                    appendLine("@connect example.com")
                }
                if (api.category == GmApiCategory.RESOURCE) {
                    appendLine("@resource data https://example.com/data.txt")
                }
            }
            val manifest = gateManifest(header)
            val call = when (api) {
                GmApi.GM_XMLHTTP_REQUEST -> GmApiCall.network("https://example.com/data.json")
                GmApi.GM_GET_RESOURCE_TEXT, GmApi.GM_GET_RESOURCE_URL -> GmApiCall.resource(api, "data")
                GmApi.GM_SET_VALUE -> GmApiCall.setValue("key", 32)
                else -> GmApiCall.forApi(api)
            }
            val result = gate.authorize(manifest, "script-1", call)
            assertTrue("expected allowed for ${api.canonicalName}", result.isAllowed)
            val allowed = result as GmAuthorizationResult.Allowed
            assertEquals(api, allowed.api)
            assertEquals(api.canonicalName, allowed.apiName)
            assertEquals("script-1", allowed.scriptId)
        }
    }

    @Test
    fun unknownApiIsDeniedNotOnAllowlist() {
        val manifest = gateManifest(
            """
            @name Unknown API
            @grant GM_setValue
            @grant GM_download
            """,
        )
        val result = gate.authorize(manifest, "script-1", GmApiCall.named("GM_download"))
        assertFalse(result.isAllowed)
        val denied = result as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.NOT_ON_ALLOWLIST, denied.reason)
        assertNull(denied.api)
        assertEquals("GM_download", denied.apiName)
        assertFalse(denied.detail.contains("GM_download"))

        // A totally unknown name is denied the same way.
        val junk = gate.authorize(manifest, "script-1", GmApiCall.named("GM_doesNotExist"))
        assertEquals(GmDenialReason.NOT_ON_ALLOWLIST, (junk as GmAuthorizationResult.Denied).reason)
    }

    @Test
    fun grantNoneDeniesEveryAllowlistedApi() {
        val manifest = gateManifest(
            """
            @name Grant None
            @grant none
            """,
        )
        for (api in GmApi.entries) {
            val result = gate.authorize(manifest, "script-1", GmApiCall.forApi(api))
            val denied = result as GmAuthorizationResult.Denied
            assertEquals("expected GRANT_NONE for ${api.canonicalName}", GmDenialReason.GRANT_NONE, denied.reason)
            assertEquals(api, denied.api)
        }
        val capabilities = gate.effectiveCapabilities(manifest, "script-1")
        assertEquals(UserscriptGrantMode.NONE, capabilities.grantMode)
        assertTrue(capabilities.allowedApis.isEmpty())
        assertTrue(capabilities.unsupportedGrants.isEmpty())
        assertTrue(capabilities.injectableApiNames.isEmpty())
        assertFalse(capabilities.hasNetworkAccess)
        assertFalse(capabilities.hasValueStoreAccess)
        assertTrue(gate.injectableApiNames(manifest).isEmpty())
    }

    @Test
    fun missingGrantDirectiveExposesNothing() {
        val manifest = gateManifest(
            """
            @name No Grant
            @match https://example.com/*
            """,
        )
        assertEquals(UserscriptGrantMode.UNSPECIFIED, manifest.grants.mode)
        val result = gate.authorize(manifest, "script-1", GmApiCall.forApi(GmApi.GM_GET_VALUE))
        val denied = result as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.GRANT_UNSPECIFIED, denied.reason)
        assertEquals(GmApi.GM_GET_VALUE, denied.api)

        val capabilities = gate.effectiveCapabilities(manifest, "script-1")
        assertEquals(UserscriptGrantMode.UNSPECIFIED, capabilities.grantMode)
        assertTrue(capabilities.injectableApiNames.isEmpty())
        assertFalse(capabilities.hasValueStoreAccess)
        assertFalse(capabilities.hasNetworkAccess)
    }

    @Test
    fun undeclaredAllowlistedGrantIsDenied() {
        val manifest = gateManifest(
            """
            @name Undeclared
            @grant GM_getValue
            """,
        )
        assertTrue(gate.authorize(manifest, "s", GmApiCall.forApi(GmApi.GM_GET_VALUE)).isAllowed)

        val denied = gate.authorize(manifest, "s", GmApiCall.forApi(GmApi.GM_SET_VALUE))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.GRANT_UNDECLARED, denied.reason)
        assertEquals(GmApi.GM_SET_VALUE, denied.api)
        assertFalse(denied.detail.contains("GM_setValue"))
    }

    @Test
    fun unsupportedDeclaredGrantsAreReportedButNeverAllowed() {
        val manifest = gateManifest(
            """
            @name Unsupported Grants
            @grant GM_setValue
            @grant GM_download
            @grant unsafeWindow
            @grant GM_notification
            """,
        )
        assertEquals(UserscriptGrantMode.NAMED, manifest.grants.mode)

        val capabilities = gate.effectiveCapabilities(manifest, "script-7")
        assertEquals(listOf(GmApi.GM_SET_VALUE), capabilities.allowedApis)
        assertEquals(listOf("GM_download", "unsafeWindow", "GM_notification"), capabilities.unsupportedGrants)
        assertEquals(listOf("GM_setValue"), capabilities.injectableApiNames)
        assertEquals("script-7", capabilities.scriptId)

        for (name in listOf("GM_download", "unsafeWindow", "GM_notification")) {
            val denied = gate.authorize(manifest, "script-7", GmApiCall.named(name))
                as GmAuthorizationResult.Denied
            assertEquals(GmDenialReason.NOT_ON_ALLOWLIST, denied.reason)
        }
        assertTrue(gate.authorize(manifest, "script-7", GmApiCall.forApi(GmApi.GM_SET_VALUE)).isAllowed)
    }

    @Test
    fun grantNamesAreCaseSensitive() {
        val manifest = gateManifest(
            """
            @name Lowercase Grant
            @grant gm_setvalue
            """,
        )
        val capabilities = gate.effectiveCapabilities(manifest, "s")
        assertTrue(capabilities.allowedApis.isEmpty())
        assertEquals(listOf("gm_setvalue"), capabilities.unsupportedGrants)
        assertTrue(capabilities.injectableApiNames.isEmpty())

        val denied = gate.authorize(manifest, "s", GmApiCall.forApi(GmApi.GM_SET_VALUE))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.GRANT_UNDECLARED, denied.reason)
    }

    @Test
    fun injectableApiNamesKeepDeclarationOrderAndAreDeDuplicated() {
        val manifest = gateManifest(
            """
            @name Order
            @grant GM_setValue GM_getValue
            @grant GM_setValue
            @grant GM_info
            """,
        )
        val capabilities = gate.effectiveCapabilities(manifest, "s")
        assertEquals(
            listOf(GmApi.GM_SET_VALUE, GmApi.GM_GET_VALUE, GmApi.GM_INFO),
            capabilities.allowedApis,
        )
        assertEquals(listOf("GM_setValue", "GM_getValue", "GM_info"), capabilities.injectableApiNames)
        assertEquals(listOf("GM_setValue", "GM_getValue", "GM_info"), gate.injectableApiNames(manifest))
    }

    @Test
    fun effectiveCapabilitiesExposeQuotaAndConnectPolicy() {
        val manifest = gateManifest(
            """
            @name Capabilities
            @grant GM_getValue
            @grant GM_xmlhttpRequest
            @connect example.com
            @connect *.example.org
            """,
        )
        val capabilities = gate.effectiveCapabilities(manifest, "s")
        assertEquals(GmStorageQuota(), capabilities.storageQuota)
        assertEquals(listOf("example.com", "*.example.org"), capabilities.connectPolicy.canonicalRules)
        assertTrue(capabilities.connectPolicy.hasEffectiveNetworkAccess)
        assertTrue(capabilities.hasNetworkAccess)
        assertTrue(capabilities.hasValueStoreAccess)
        assertEquals(2, capabilities.allowedApis.size)

        val customQuota = GmStorageQuota(
            maxValueUtf8Bytes = 1024,
            maxTotalUtf8Bytes = 4096,
            maxKeys = 8,
            maxKeyLength = 32,
        )
        val custom = GmPermissionGate(GmGatePolicy(storageQuota = customQuota))
        assertEquals(customQuota, custom.effectiveCapabilities(manifest, "s").storageQuota)
    }

    @Test
    fun networkApiWithoutConnectHostsHasNoEffectiveNetworkAccess() {
        val manifest = gateManifest(
            """
            @name No Connect
            @grant GM_xmlhttpRequest
            """,
        )
        val capabilities = gate.effectiveCapabilities(manifest, "s")
        assertTrue(capabilities.allowedApis.contains(GmApi.GM_XMLHTTP_REQUEST))
        assertFalse(capabilities.connectPolicy.hasEffectiveNetworkAccess)
        assertFalse(capabilities.hasNetworkAccess)

        val denied = gate.authorize(manifest, "s", GmApiCall.network("https://example.com/api"))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_NOT_DECLARED, denied.reason)
    }

    // ---------------------------------------------------------------------------------------
    // @connect policy
    // ---------------------------------------------------------------------------------------

    @Test
    fun networkRequestIsAllowedForDeclaredHost() {
        val manifest = gateManifest(
            """
            @name Connect Allowed
            @grant GM_xmlhttpRequest
            @connect example.com
            """,
        )
        val result = gate.authorize(
            manifest,
            "s",
            GmApiCall.network("https://example.com/api/v1?token=abc123"),
        )
        assertTrue(result.isAllowed)
        val allowed = result as GmAuthorizationResult.Allowed
        assertEquals(GmApi.GM_XMLHTTP_REQUEST, allowed.api)
        assertEquals(GmConnectRule.Host("example.com"), allowed.networkRule)

        // @connect is host-level: any scheme (http/https) and any port on that host matches.
        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("http://example.com/")).isAllowed)
        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("https://example.com:8443/x")).isAllowed)
    }

    @Test
    fun subdomainConnectRuleMatchesDomainAndSubdomainsOnly() {
        val manifest = gateManifest(
            """
            @name Subdomain Connect
            @grant GM_xmlhttpRequest
            @connect *.example.com
            """,
        )
        assertEquals(
            GmConnectRule.Subdomain("example.com"),
            gate.effectiveCapabilities(manifest, "s").connectPolicy.rules.single(),
        )
        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("https://example.com/a")).isAllowed)
        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("https://api.example.com/a")).isAllowed)
        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("https://deep.api.example.com/a")).isAllowed)

        val lookAlike = gate.authorize(manifest, "s", GmApiCall.network("https://badexample.com/a"))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_HOST_NOT_ALLOWED, lookAlike.reason)
        assertFalse(lookAlike.detail.contains("badexample.com"))

        val suffixAttack = gate.authorize(manifest, "s", GmApiCall.network("https://example.com.evil.test/a"))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_HOST_NOT_ALLOWED, suffixAttack.reason)
    }

    @Test
    fun undeclaredConnectHostIsDeniedWithoutEchoingHost() {
        val manifest = gateManifest(
            """
            @name Connect Denied
            @grant GM_xmlhttpRequest
            @connect example.com
            """,
        )
        val result = gate.authorize(
            manifest,
            "s",
            GmApiCall.network("https://secret-host.example/api?key=super-secret-token"),
        )
        val denied = result as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_HOST_NOT_ALLOWED, denied.reason)
        assertFalse(denied.detail.contains("secret-host"))
        assertFalse(denied.detail.contains("super-secret-token"))
        assertFalse(denied.detail.contains("example.com"))
    }

    @Test
    fun networkTargetMustBePlainHttpOrHttpsWithoutCredentials() {
        val manifest = gateManifest(
            """
            @name Bad Targets
            @grant GM_xmlhttpRequest
            @connect example.com
            """,
        )
        val badTargets = listOf(
            "",
            "ftp://example.com/file",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://user:pass@example.com/",
            "https://example.com/has space",
            "https://example.com\\evil",
            "https:///missing-host",
            "https://example.com:99999/",
            "https://example.com:0/",
            "example.com/no-scheme",
        )
        for (target in badTargets) {
            val denied = gate.authorize(manifest, "s", GmApiCall.network(target)) as GmAuthorizationResult.Denied
            assertEquals("target: $target", GmDenialReason.CONNECT_INVALID_TARGET, denied.reason)
            assertFalse(denied.detail.contains("pass"))
        }
    }

    @Test
    fun networkCallWithoutTargetIsInvalid() {
        val manifest = gateManifest(
            """
            @name Missing Target
            @grant GM_xmlhttpRequest
            @connect example.com
            """,
        )
        val denied = gate.authorize(manifest, "s", GmApiCall.named("GM_xmlhttpRequest"))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.INVALID_CALL, denied.reason)
    }

    @Test
    fun wildcardConnectIsRequestedButDeniedByDefaultPolicy() {
        val manifest = gateManifest(
            """
            @name Wildcard Connect
            @grant GM_xmlhttpRequest
            @connect *
            """,
        )
        val connectPolicy = gate.effectiveCapabilities(manifest, "s").connectPolicy
        assertTrue(connectPolicy.wildcardRequested)
        assertFalse(connectPolicy.wildcardPermitted)
        assertEquals(listOf(GmConnectRule.WildcardAll), connectPolicy.rules)
        assertFalse(connectPolicy.hasEffectiveNetworkAccess)
        assertFalse(gate.effectiveCapabilities(manifest, "s").hasNetworkAccess)

        val denied = gate.authorize(manifest, "s", GmApiCall.network("https://anything.example/x"))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_WILDCARD_NOT_PERMITTED, denied.reason)
        assertFalse(denied.detail.contains("anything.example"))
    }

    @Test
    fun wildcardConnectRequiresExplicitPolicyWithWrittenJustification() {
        val manifest = gateManifest(
            """
            @name Wildcard Connect
            @grant GM_xmlhttpRequest
            @connect *
            """,
        )
        // Opt-in without a reason is not enough.
        val noReason = GmGatePolicy(allowWildcardConnect = true)
        assertFalse(noReason.wildcardConnectAllowed)
        val blankReason = GmGatePolicy(allowWildcardConnect = true, wildcardConnectJustification = "   ")
        assertFalse(blankReason.wildcardConnectAllowed)
        assertFalse(GmPermissionGate(noReason).authorize(manifest, "s", GmApiCall.network("https://a.example/")).isAllowed)

        // Opt-in with a written reason permits @connect *.
        val permitted = GmGatePolicy(
            allowWildcardConnect = true,
            wildcardConnectJustification = "Enterprise proxy sync reviewed by privacy team",
        )
        assertTrue(permitted.wildcardConnectAllowed)
        val gateWithWildcard = GmPermissionGate(permitted)
        val capabilities = gateWithWildcard.effectiveCapabilities(manifest, "s")
        assertTrue(capabilities.connectPolicy.wildcardRequested)
        assertTrue(capabilities.connectPolicy.wildcardPermitted)
        assertTrue(capabilities.connectPolicy.hasEffectiveNetworkAccess)
        assertTrue(capabilities.hasNetworkAccess)

        val allowed = gateWithWildcard.authorize(manifest, "s", GmApiCall.network("https://anything.example/x"))
        assertTrue(allowed.isAllowed)
        assertEquals(
            GmConnectRule.WildcardAll,
            (allowed as GmAuthorizationResult.Allowed).networkRule,
        )

        // A script that did not declare @connect * never benefits from the policy.
        val declared = gateManifest(
            """
            @name Explicit Only
            @grant GM_xmlhttpRequest
            @connect example.com
            """,
        )
        val denied = gateWithWildcard.authorize(declared, "s", GmApiCall.network("https://other.example/"))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_HOST_NOT_ALLOWED, denied.reason)
    }

    @Test
    fun connectSelfRequiresMatchingPageOrigin() {
        val manifest = gateManifest(
            """
            @name Connect Self
            @grant GM_xmlhttpRequest
            @connect self
            """,
        )
        assertEquals(
            GmConnectRule.SelfOrigin,
            gate.effectiveCapabilities(manifest, "s").connectPolicy.rules.single(),
        )

        val sameOrigin = gate.authorize(
            manifest,
            "s",
            GmApiCall.network("https://example.com/api", pageUrl = "https://example.com/article"),
        )
        assertTrue(sameOrigin.isAllowed)
        assertEquals(
            GmConnectRule.SelfOrigin,
            (sameOrigin as GmAuthorizationResult.Allowed).networkRule,
        )

        // Missing page origin cannot verify @connect self.
        val unverified = gate.authorize(manifest, "s", GmApiCall.network("https://example.com/api"))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_SELF_UNVERIFIED, unverified.reason)

        // Different origin, different scheme, different port are all denied.
        val otherOrigin = gate.authorize(
            manifest,
            "s",
            GmApiCall.network("https://example.com/api", pageUrl = "https://other.example/page"),
        ) as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_HOST_NOT_ALLOWED, otherOrigin.reason)

        val otherScheme = gate.authorize(
            manifest,
            "s",
            GmApiCall.network("https://example.com/api", pageUrl = "http://example.com/page"),
        ) as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_HOST_NOT_ALLOWED, otherScheme.reason)

        val otherPort = gate.authorize(
            manifest,
            "s",
            GmApiCall.network("https://example.com:8443/api", pageUrl = "https://example.com/page"),
        ) as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_HOST_NOT_ALLOWED, otherPort.reason)
    }

    @Test
    fun malformedConnectEntriesAreIgnoredAndCountedWithoutEcho() {
        val manifest = gateManifest(
            """
            @name Messy Connect
            @grant GM_xmlhttpRequest
            @connect https://example.com/path
            @connect example.org
            @connect example.org:8443
            @connect bad/host
            @connect [2001:db8::1]
            @connect [not-ipv6]
            """,
        )
        val connectPolicy = gate.effectiveCapabilities(manifest, "s").connectPolicy
        assertEquals(
            listOf(
                GmConnectRule.Host("example.org"),
                GmConnectRule.Host("[2001:db8::1]"),
            ),
            connectPolicy.rules,
        )
        assertEquals(4, connectPolicy.invalidEntryCount)

        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("https://example.org/x")).isAllowed)
        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("http://[2001:db8::1]/x")).isAllowed)
        val denied = gate.authorize(manifest, "s", GmApiCall.network("https://example.com/x"))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.CONNECT_HOST_NOT_ALLOWED, denied.reason)
    }

    @Test
    fun connectRulesAccumulateAcrossLinesAndDeduplicate() {
        val manifest = gateManifest(
            """
            @name Multi Connect
            @grant GM_xmlhttpRequest
            @connect example.com
            @connect example.net
            @connect example.com
            """,
        )
        assertEquals(
            listOf("example.com", "example.net"),
            gate.effectiveCapabilities(manifest, "s").connectPolicy.canonicalRules,
        )
        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("https://example.net/x")).isAllowed)
        assertTrue(gate.authorize(manifest, "s", GmApiCall.network("https://example.com/x")).isAllowed)
    }

    @Test
    fun connectPolicyIsNotConsultedForNonNetworkApis() {
        val manifest = gateManifest(
            """
            @name No Network
            @grant GM_getValue
            @connect *
            """,
        )
        assertTrue(gate.authorize(manifest, "s", GmApiCall.forApi(GmApi.GM_GET_VALUE)).isAllowed)
        assertFalse(gate.effectiveCapabilities(manifest, "s").hasNetworkAccess)
    }

    // ---------------------------------------------------------------------------------------
    // @resource gating
    // ---------------------------------------------------------------------------------------

    @Test
    fun resourceApisRequireAnAllowlistedDeclaredResource() {
        val manifest = gateManifest(
            """
            @name Resources
            @grant GM_getResourceText
            @grant GM_getResourceURL
            @resource data https://example.com/data.json
            @resource logo https://example.com/logo.png
            """,
        )
        for (api in listOf(GmApi.GM_GET_RESOURCE_TEXT, GmApi.GM_GET_RESOURCE_URL)) {
            val allowed = gate.authorize(manifest, "s", GmApiCall.resource(api, "data"))
            assertTrue(allowed.isAllowed)
            assertEquals(api, (allowed as GmAuthorizationResult.Allowed).api)
            assertTrue(gate.authorize(manifest, "s", GmApiCall.resource(api, "logo")).isAllowed)

            val undeclared = gate.authorize(manifest, "s", GmApiCall.resource(api, "other"))
                as GmAuthorizationResult.Denied
            assertEquals(GmDenialReason.RESOURCE_NOT_DECLARED, undeclared.reason)
            assertEquals(api, undeclared.api)
            assertFalse(undeclared.detail.contains("other"))

            val missingName = gate.authorize(manifest, "s", GmApiCall.forApi(api))
                as GmAuthorizationResult.Denied
            assertEquals(GmDenialReason.INVALID_CALL, missingName.reason)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Value-store quota
    // ---------------------------------------------------------------------------------------

    @Test
    fun setValueWithinDefaultQuotaIsAllowed() {
        val manifest = gateManifest(
            """
            @name Quota
            @grant GM_setValue
            """,
        )
        assertTrue(gate.authorize(manifest, "s", GmApiCall.setValue("key", 0)).isAllowed)
        assertTrue(gate.authorize(manifest, "s", GmApiCall.setValue("key", 64 * 1024)).isAllowed)
        assertTrue(
            gate.authorize(
                manifest,
                "s",
                GmApiCall.setValue(
                    key = "k",
                    valueUtf8Bytes = 1024,
                    currentStorageBytes = 512L * 1024L - 1024L,
                    currentKeyCount = 255,
                    keyIsNew = true,
                ),
            ).isAllowed,
        )
        // Capability probe without key/size is allowed once GM_setValue is granted.
        assertTrue(gate.authorize(manifest, "s", GmApiCall.forApi(GmApi.GM_SET_VALUE)).isAllowed)
    }

    @Test
    fun setValueOverValueQuotaIsDenied() {
        val manifest = gateManifest(
            """
            @name Quota
            @grant GM_setValue
            """,
        )
        val denied = gate.authorize(manifest, "s", GmApiCall.setValue("key", 64 * 1024 + 1))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.QUOTA_EXCEEDED, denied.reason)
        assertEquals(GmApi.GM_SET_VALUE, denied.api)
        assertFalse(denied.detail.contains("key"))
    }

    @Test
    fun setValueWithOverlongKeyIsDenied() {
        val manifest = gateManifest(
            """
            @name Quota
            @grant GM_setValue
            """,
        )
        val longKey = "k".repeat(129)
        val denied = gate.authorize(manifest, "s", GmApiCall.setValue(longKey, 1))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.QUOTA_EXCEEDED, denied.reason)
        assertFalse(denied.detail.contains(longKey))

        assertTrue(gate.authorize(manifest, "s", GmApiCall.setValue("k".repeat(128), 1)).isAllowed)
    }

    @Test
    fun setValueRespectsKeyCountQuota() {
        val manifest = gateManifest(
            """
            @name Quota
            @grant GM_setValue
            """,
        )
        val fullNewKey = gate.authorize(
            manifest,
            "s",
            GmApiCall.setValue("new", 1, currentKeyCount = 256, keyIsNew = true),
        ) as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.QUOTA_EXCEEDED, fullNewKey.reason)

        // Overwriting an existing key does not need a new slot.
        assertTrue(
            gate.authorize(
                manifest,
                "s",
                GmApiCall.setValue("existing", 1, currentKeyCount = 256, keyIsNew = false),
            ).isAllowed,
        )
    }

    @Test
    fun setValueRespectsTotalStorageQuota() {
        val manifest = gateManifest(
            """
            @name Quota
            @grant GM_setValue
            """,
        )
        val total = 512L * 1024L
        val denied = gate.authorize(
            manifest,
            "s",
            GmApiCall.setValue(
                key = "k",
                valueUtf8Bytes = 1024,
                currentStorageBytes = total - 1023,
                currentKeyCount = 1,
                keyIsNew = false,
            ),
        ) as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.QUOTA_EXCEEDED, denied.reason)

        assertTrue(
            gate.authorize(
                manifest,
                "s",
                GmApiCall.setValue(
                    key = "k",
                    valueUtf8Bytes = 1024,
                    currentStorageBytes = total - 1024,
                    currentKeyCount = 1,
                    keyIsNew = false,
                ),
            ).isAllowed,
        )
    }

    @Test
    fun customStorageQuotaIsEnforcedPerGate() {
        val manifest = gateManifest(
            """
            @name Custom Quota
            @grant GM_setValue
            """,
        )
        val policy = GmGatePolicy(
            storageQuota = GmStorageQuota(
                maxValueUtf8Bytes = 16,
                maxTotalUtf8Bytes = 64,
                maxKeys = 2,
                maxKeyLength = 4,
            ),
        )
        val strict = GmPermissionGate(policy)
        assertTrue(strict.authorize(manifest, "s", GmApiCall.setValue("abcd", 16)).isAllowed)

        assertEquals(
            GmDenialReason.QUOTA_EXCEEDED,
            (strict.authorize(manifest, "s", GmApiCall.setValue("abcd", 17)) as GmAuthorizationResult.Denied).reason,
        )
        assertEquals(
            GmDenialReason.QUOTA_EXCEEDED,
            (strict.authorize(manifest, "s", GmApiCall.setValue("abcde", 1)) as GmAuthorizationResult.Denied).reason,
        )
        assertEquals(
            GmDenialReason.QUOTA_EXCEEDED,
            (strict.authorize(
                manifest,
                "s",
                GmApiCall.setValue("abc", 1, currentKeyCount = 2, keyIsNew = true),
            ) as GmAuthorizationResult.Denied).reason,
        )
        assertEquals(
            GmDenialReason.QUOTA_EXCEEDED,
            (strict.authorize(
                manifest,
                "s",
                GmApiCall.setValue("abc", 1, currentStorageBytes = 64, keyIsNew = false),
            ) as GmAuthorizationResult.Denied).reason,
        )
    }

    @Test
    fun setValueRejectsMalformedDescriptors() {
        val manifest = gateManifest(
            """
            @name Bad Writes
            @grant GM_setValue
            """,
        )
        val badCalls = listOf(
            GmApiCall(apiName = "GM_setValue", valueKey = "key"),
            GmApiCall(apiName = "GM_setValue", valueUtf8Bytes = 10),
            GmApiCall.setValue("", 10),
            GmApiCall.setValue("key", -1),
            GmApiCall.setValue("key", 10, currentStorageBytes = -1L),
            GmApiCall.setValue("key", 10, currentKeyCount = -1),
        )
        for (call in badCalls) {
            val denied = gate.authorize(manifest, "s", call) as GmAuthorizationResult.Denied
            assertEquals(GmDenialReason.INVALID_CALL, denied.reason)
            assertEquals(GmApi.GM_SET_VALUE, denied.api)
        }
    }

    @Test
    fun quotaIsNotConsultedWhenSetValueIsNotGranted() {
        val manifest = gateManifest(
            """
            @name No Set Value
            @grant GM_getValue
            """,
        )
        val denied = gate.authorize(manifest, "s", GmApiCall.setValue("key", 64 * 1024 + 1))
            as GmAuthorizationResult.Denied
        assertEquals(GmDenialReason.GRANT_UNDECLARED, denied.reason)
    }

    // ---------------------------------------------------------------------------------------
    // Misc
    // ---------------------------------------------------------------------------------------

    @Test
    fun deniedResultsCarryScriptAndApiIdentity() {
        val manifest = gateManifest(
            """
            @name Identity
            @grant GM_getValue
            """,
        )
        val denied = gate.authorize(manifest, "script-42", GmApiCall.forApi(GmApi.GM_LOG))
            as GmAuthorizationResult.Denied
        assertEquals("GM_log", denied.apiName)
        assertEquals(GmApi.GM_LOG, denied.api)
        assertEquals("script-42", denied.scriptId)
        assertNotNull(denied.detail)
        assertTrue(denied.detail.isNotBlank())
    }

    @Test
    fun storageQuotaRejectsNegativeLimits() {
        val failures = mutableListOf<String>()
        for (block in listOf<() -> Unit>(
            { GmStorageQuota(maxValueUtf8Bytes = -1) },
            { GmStorageQuota(maxTotalUtf8Bytes = -1L) },
            { GmStorageQuota(maxKeys = -1) },
            { GmStorageQuota(maxKeyLength = -1) },
        )) {
            try {
                block()
            } catch (expected: IllegalArgumentException) {
                failures.add(expected.message.orEmpty())
            }
        }
        assertEquals(4, failures.size)
    }
}

private fun gateManifest(header: String): UserscriptManifest {
    val lines = header.trimIndent().trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
    val source = buildString {
        append("// ==UserScript==\n")
        for (line in lines) {
            append("// ").append(line).append('\n')
        }
        append("// ==/UserScript==\n")
    }
    return when (val result = UserscriptHeaderParser.parse(source)) {
        is UserscriptParseResult.Success -> result.manifest
        is UserscriptParseResult.Failure ->
            error("Test header did not parse: " + result.errors.joinToString { it.code.name })
    }
}
