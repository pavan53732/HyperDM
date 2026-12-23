package com.hyperdm.app.features.browseractions

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Outbound translation must never leak credentials or session material to the service. */
@RunWith(RobolectricTestRunner::class)
class TranslateTest {

    private fun sanitize(raw: String): String = Translate.sanitizeForTranslation(Uri.parse(raw))

    @Test
    fun `credentials fragment and sensitive query parameters are removed`() {
        val cleaned = sanitize(
            "https://user:secret@example.com/page?q=video&token=abc&session_id=1" +
                "&utm_source=x&sig=zz&api_key=k#frag",
        )

        assertFalse(cleaned.contains("user"))
        assertFalse(cleaned.contains("secret"))
        assertFalse(cleaned.contains("token"))
        assertFalse(cleaned.contains("session_id"))
        assertFalse(cleaned.contains("sig="))
        assertFalse(cleaned.contains("api_key"))
        assertFalse(cleaned.contains("#frag"))
        // Benign parameters survive so the translated page still resolves.
        assertTrue(cleaned.contains("q=video"))
        assertTrue(cleaned.contains("utm_source=x"))
        assertTrue(cleaned.startsWith("https://example.com/page"))
    }

    @Test
    fun `benign url is unchanged except the fragment`() {
        assertEquals(
            "https://example.com/watch?v=1",
            sanitize("https://example.com/watch?v=1#t=10"),
        )
    }

    @Test
    fun `build intent rejects non-http and hostless input`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertNull(Translate.buildIntent(context, "javascript:alert(1)"))
        assertNull(Translate.buildIntent(context, "https:///no-host"))
        assertNull(Translate.buildIntent(context, "   "))
    }

    @Test
    fun `build intent carries only the sanitized page url`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val intent = Translate.buildIntent(context, "https://example.com/a?token=1&keep=2#x")
        assertNotNull(intent)
        val target = intent!!.data.toString()
        assertFalse(target.contains("token"))
        assertFalse(target.contains("#x"))
        assertTrue(target.contains("keep%3D2") || target.contains("keep=2"))
    }
}
