package com.hyperdm.browser.security

import org.mozilla.geckoview.GeckoSession

/** Every_ value is built from Gecko's verified security event; missing data stays unavailable. */
data class SessionCertificate(val secure: Boolean, val certificate: CertificateDetails?)

object SessionCertificateReader {
    fun read(security: GeckoSession.ProgressDelegate.SecurityInformation): SessionCertificate {
        if (!security.isSecure) return SessionCertificate(false, null)
        val certificate = security.certificate ?: return SessionCertificate(true, null)
        return runCatching {
            SessionCertificate(true, CertificateFingerprint.details(
                subject = certificate.subjectDN.name,
                issuer = certificate.issuerDN.name,
                der = certificate.encoded,
            ).copy(
                validFromEpochMillis = certificate.notBefore?.time,
                validToEpochMillis = certificate.notAfter?.time,
            ))
        }.getOrElse { SessionCertificate(true, null) }
    }
}
