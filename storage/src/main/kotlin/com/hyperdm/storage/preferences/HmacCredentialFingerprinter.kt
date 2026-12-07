package com.hyperdm.storage.preferences

import com.hyperdm.core.preferences.CredentialFingerprinter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * HMAC-SHA256 fingerprint of a credential using a per-install marker key. Used to associate test
 * results with an exact draft combination (Base URL + Model ID + credential) without storing the
 * credential itself. The marker key is generated once per install and persisted in DataStore.
 */
class HmacCredentialFingerprinter(
    private val markerKey: suspend () -> ByteArray,
) : CredentialFingerprinter {

    override suspend fun fingerprint(credential: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(markerKey(), "HmacSHA256"))
        return mac.doFinal(credential.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
