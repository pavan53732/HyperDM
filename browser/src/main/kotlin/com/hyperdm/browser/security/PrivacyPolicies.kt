package com.hyperdm.browser.security

import java.security.MessageDigest
import java.util.Locale

/** DER bytes supplied by the verified Gecko security event, never reconstructed from a hostname. */
data class CertificateDetails(
    val subject: String,
    val issuer: String,
    val sha1: String,
    val sha256: String,
    val validFromEpochMillis: Long? = null,
    val validToEpochMillis: Long? = null,
)

object CertificateFingerprint {
    fun details(subject: String, issuer: String, der: ByteArray): CertificateDetails {
        require(der.isNotEmpty()) { "Certificate bytes are unavailable" }
        return CertificateDetails(
            subject = subject, issuer = issuer,
            sha1 = digest("SHA-1", der), sha256 = digest("SHA-256", der),
        )
    }

    fun digest(algorithm: String, bytes: ByteArray): String = MessageDigest.getInstance(algorithm)
        .digest(bytes).joinToString(":") { "%02X".format(Locale.US, it.toInt() and 0xff) }
}

/**
 * DNS is a runtime-startup preference: callers must recreate GeckoRuntime before sessions load.
 * DoT is deliberately not accepted as equivalent to a Gecko TRR URI.
 */
data class DnsConfiguration(
    val preset: DnsPreset = DnsPreset.SYSTEM,
    val customEndpoint: String? = null,
) {
    val endpoint: String? get() = when (preset) {
        DnsPreset.SYSTEM, DnsPreset.DOT_UNSUPPORTED, DnsPreset.CUSTOM_DOT_UNSUPPORTED -> null
        DnsPreset.CLOUDFLARE -> "https://cloudflare-dns.com/dns-query"
        DnsPreset.GOOGLE -> "https://dns.google/dns-query"
        DnsPreset.QUAD9 -> "https://dns.quad9.net/dns-query"
        DnsPreset.CUSTOM -> customEndpoint
    }

    fun validate(): DnsValidation {
        if (preset == DnsPreset.DOT_UNSUPPORTED || preset == DnsPreset.CUSTOM_DOT_UNSUPPORTED) {
            return DnsValidation.UNSUPPORTED
        }
        val uri = endpoint ?: return DnsValidation.SUPPORTED
        return try {
            val parsed = java.net.URI(uri)
            if (parsed.scheme == "https" && parsed.host != null && parsed.userInfo == null &&
                parsed.fragment == null && parsed.query == null) DnsValidation.SUPPORTED
            else DnsValidation.INVALID
        } catch (_: IllegalArgumentException) { DnsValidation.INVALID }
    }

    companion object {
        fun parse(preset: String?, endpoint: String?): DnsConfiguration = DnsConfiguration(
            preset = enumValues<DnsPreset>().firstOrNull { it.name == preset } ?: DnsPreset.SYSTEM,
            customEndpoint = endpoint?.takeIf { it.isNotBlank() },
        )
    }
}

enum class DnsPreset {
    SYSTEM, CLOUDFLARE, GOOGLE, QUAD9, CUSTOM, DOT_UNSUPPORTED, CUSTOM_DOT_UNSUPPORTED,
}

enum class DnsValidation { SUPPORTED, INVALID, UNSUPPORTED }

/** Partial execution must not leave a half-configured fake security mode behind. */
interface DnsRuntimeApplier {
    fun apply(endpoint: String?, fallbackToSystem: Boolean): Result<Unit>
}

class DnsSettingController(private val applier: DnsRuntimeApplier) {
    operator fun invoke(configuration: DnsConfiguration): Result<Unit> = try {
        when (configuration.validate()) {
            DnsValidation.INVALID -> Result.failure(IllegalArgumentException("Use an HTTPS DNS name or URL"))
            DnsValidation.UNSUPPORTED -> Result.failure(UnsupportedOperationException("DNS-over-TLS is unavailable in GeckoView"))
            DnsValidation.SUPPORTED -> applier.apply(configuration.endpoint, fallbackToSystem = true)
        }
    } catch (_: IllegalArgumentException) {
        Result.failure(IllegalArgumentException("Invalid DNS endpoint"))
    }
}

/**
 * Decides a permission exactly once. DENY is fail closed; ASK may present a one-time prompt.
 * The resulting callback describes only this response, never persisted grant permission.
 */
data class SitePermissionDefaults(
    val camera: SitePermissionDecision = SitePermissionDecision.ASK,
    val microphone: SitePermissionDecision = SitePermissionDecision.ASK,
    val location: SitePermissionDecision = SitePermissionDecision.ASK,
    val externalApps: SitePermissionDecision = SitePermissionDecision.ASK,
)

enum class SitePermissionDecision { ASK, ALLOW, DENY }

object SitePermissionResolver {
    fun resolve(defaults: SitePermissionDefaults, override: SitePermissionDecision?, kind: SitePermissionKind): SitePermissionDecision {
        val default = when (kind) {
            SitePermissionKind.CAMERA -> defaults.camera
            SitePermissionKind.MICROPHONE -> defaults.microphone
            SitePermissionKind.LOCATION -> defaults.location
            SitePermissionKind.EXTERNAL_APPS -> defaults.externalApps
        }
        // ALLOW is a user's desired policy, never authority to bypass the pending prompt.
        return when (override ?: default) {
            SitePermissionDecision.DENY -> SitePermissionDecision.DENY
            SitePermissionDecision.ASK, SitePermissionDecision.ALLOW -> SitePermissionDecision.ASK
        }
    }

    /** Records a user's explicit choice against a pending request, not the originating URL. */
    fun remember(host: String, kind: SitePermissionKind, decision: SitePermissionDecision): SitePermissionGrant {
        require(host.isNotBlank() && decision != SitePermissionDecision.ASK)
        if (kind in setOf(SitePermissionKind.CAMERA, SitePermissionKind.MICROPHONE, SitePermissionKind.LOCATION)) {
            throw SecurityException("Permission source forbids persistent sensitive grants")
        }
        return SitePermissionGrant(host, kind, decision)
    }
}

enum class SitePermissionKind { CAMERA, MICROPHONE, LOCATION, EXTERNAL_APPS }
data class SitePermissionGrant(val host: String, val kind: SitePermissionKind, val decision: SitePermissionDecision)

/** Per-site address DNS support remains global Gecko runtime policy. */
data class WebRtcPolicy(val globalBlocked: Boolean, val siteBlocked: Boolean) {
    val blocked get() = globalBlocked || siteBlocked
}

data class RuntimePrivacyPreferences(
    val saveData: Boolean = false,
    val blockWebRtc: Boolean = false,
    val clearBrowsingDataOnExit: Boolean = false,
    val dns: DnsConfiguration = DnsConfiguration(),
)
