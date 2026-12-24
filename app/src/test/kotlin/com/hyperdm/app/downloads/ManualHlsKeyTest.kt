package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ManualHlsKeyTest {
    @Test
    fun `manual key and IV query fields override transported key material`() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (it + 16).toByte() }
        val encodedKey = java.util.Base64.getEncoder().encodeToString(key)
        val encodedIv = java.util.Base64.getEncoder().encodeToString(iv)
        val parsed = parseManualHlsKey(
            "https://cdn.example/media.m3u8?m3u8_key_base64=$encodedKey&m3u8_iv_base64=$encodedIv#r0",
        )
        assertThat(parsed!!.key).isEqualTo(key)
        assertThat(parsed.ivHex).isEqualTo(iv.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun `absent overrides are null and malformed key is rejected`() {
        assertThat(parseManualHlsKey("https://cdn.example/media.m3u8")).isNull()
        assertThat(runCatching {
            parseManualHlsKey("https://cdn.example/media.m3u8?m3u8_key_base64=AA==")
        }.isFailure).isTrue()
    }
}
