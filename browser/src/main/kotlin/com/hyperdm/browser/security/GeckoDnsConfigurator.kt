package com.hyperdm.browser.security

import org.mozilla.geckoview.GeckoRuntimeSettings

/** Applied once, before runtime creation. Gecko exposes DoH (TRR), not DNS-over-TLS. */
object GeckoDnsConfigurator {
    fun apply(builder: GeckoRuntimeSettings.Builder, dns: DnsConfiguration): GeckoRuntimeSettings.Builder = builder.apply {
        if (dns.validate() != DnsValidation.SUPPORTED) return@apply
        val endpoint = dns.endpoint
        if (endpoint == null) {
            trustedRecursiveResolverMode(0)
            trustedRecursiveResolverUri("")
            return@apply
        }
        // Gecko's FIRST mode can use native bootstrap fallback; this is not claim of DoT.
        trustedRecursiveResolverMode(2)
        trustedRecursiveResolverUri(endpoint)
    }
}
