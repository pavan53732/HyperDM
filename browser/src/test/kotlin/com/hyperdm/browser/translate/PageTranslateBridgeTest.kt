package com.hyperdm.browser.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTranslateBridgeTest {
    private fun translate() = PageTranslateBridge.Translate(
        requestId = "req-1",
        sourceLanguage = TranslationLanguages.AUTO,
        targetLanguage = "en",
    )

    @Test fun `translate message round trips through the codec`() {
        val decoded = PageTranslateBridge.decode(PageTranslateBridge.encode(translate()))
        assertEquals(translate(), decoded)
    }

    @Test fun `apply message round trips and keeps block order`() {
        val message = PageTranslateBridge.Apply(
            requestId = "req-2",
            translations = listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")),
        )
        val decoded = PageTranslateBridge.decode(PageTranslateBridge.encode(message)) as PageTranslateBridge.Apply
        assertEquals(message.requestId, decoded.requestId)
        assertEquals(listOf(PageTextBlock(0, "Hello"), PageTextBlock(1, "World")), decoded.translations)
    }

    @Test fun `restore applied restored blocks and error messages round trip`() {
        val restore = PageTranslateBridge.Restore("req-3")
        assertEquals(restore, PageTranslateBridge.decode(PageTranslateBridge.encode(restore)))

        val blocks = PageTranslateBridge.Blocks(
            requestId = "req-4",
            blocks = listOf(PageTextBlock(0, "Bonjour"), PageTextBlock(7, "Le monde")),
            pageLanguage = "fr",
        )
        assertEquals(blocks, PageTranslateBridge.decode(PageTranslateBridge.encode(blocks)))

        val applied = PageTranslateBridge.Applied("req-5", 12)
        assertEquals(applied, PageTranslateBridge.decode(PageTranslateBridge.encode(applied)))

        val restored = PageTranslateBridge.Restored("req-6", 3)
        assertEquals(restored, PageTranslateBridge.decode(PageTranslateBridge.encode(restored)))

        val error = PageTranslateBridge.Error("req-7", PageTranslateErrorCode.NO_TEXT)
        assertEquals(error, PageTranslateBridge.decode(PageTranslateBridge.encode(error)))
    }

    @Test fun `page language is omitted when auto or unsupported and kept when valid`() {
        val auto = PageTranslateBridge.Blocks("req-8", listOf(PageTextBlock(0, "Hi")), "auto")
        val encodedAuto = PageTranslateBridge.encode(auto)
        assertFalse(encodedAuto.contains("pageLanguage"))
        val decodedAuto = PageTranslateBridge.decode(encodedAuto) as PageTranslateBridge.Blocks
        assertNull(decodedAuto.pageLanguage)

        val unknown = PageTranslateBridge.Blocks("req-9", listOf(PageTextBlock(0, "Hi")), "xx")
        val decodedUnknown = PageTranslateBridge.decode(PageTranslateBridge.encode(unknown)) as PageTranslateBridge.Blocks
        assertNull(decodedUnknown.pageLanguage)

        val french = PageTranslateBridge.Blocks("req-10", listOf(PageTextBlock(0, "Salut")), "fr-FR")
        val decodedFrench = PageTranslateBridge.decode(PageTranslateBridge.encode(french)) as PageTranslateBridge.Blocks
        assertEquals("fr", decodedFrench.pageLanguage)
    }

    @Test fun `regional and legacy language tags normalize to on-device model codes`() {
        assertEquals("zh", TranslationLanguages.normalizeTarget("zh-CN"))
        assertEquals("zh", TranslationLanguages.normalizeTarget("zh-TW"))
        assertEquals("iw", TranslationLanguages.normalizeTarget("he"))
        assertEquals("id", TranslationLanguages.normalizeTarget("in"))
        assertEquals("iw", TranslationLanguages.normalizeSource("he-IL"))
        assertEquals(TranslationLanguages.AUTO, TranslationLanguages.normalizeSource("AUTO"))
        assertNull(TranslationLanguages.normalizeSource("xx"))
        assertNull(TranslationLanguages.normalizeTarget("auto"))
        assertNull(TranslationLanguages.normalizeTarget(""))
        assertNull(TranslationLanguages.normalizeTarget("en; drop table"))
        assertNull(TranslationLanguages.normalizeTarget("https://example.com"))
    }

    @Test fun `decode rejects malformed oversized and unknown messages`() {
        assertNull(PageTranslateBridge.decode(""))
        assertNull(PageTranslateBridge.decode("not json"))
        assertNull(PageTranslateBridge.decode("[]"))
        assertNull(PageTranslateBridge.decode("{\"v\":1}"))
        assertNull(PageTranslateBridge.decode("{\"v\":2,\"type\":\"hyperdm.translate.translate\",\"requestId\":\"r\",\"sourceLanguage\":\"auto\",\"targetLanguage\":\"en\"}"))
        assertNull(PageTranslateBridge.decode("{\"v\":1,\"type\":\"hyperdm.translate.unknown\",\"requestId\":\"r\"}"))
        assertNull(PageTranslateBridge.decode("{\"v\":1,\"type\":\"hyperdm.translate.restore\",\"requestId\":\"has space\"}"))
        assertNull(PageTranslateBridge.decode("{\"v\":1,\"type\":\"hyperdm.translate.restore\",\"requestId\":\"../../etc/passwd\"}"))
        assertNull(PageTranslateBridge.decode("{\"v\":1,\"type\":\"hyperdm.translate.restore\",\"requestId\":\"" + "a".repeat(65) + "\"}"))
        assertNull(PageTranslateBridge.decode("{\"v\":1,\"type\":\"hyperdm.translate.translate\",\"requestId\":\"r\",\"sourceLanguage\":\"auto\",\"targetLanguage\":\"xx\"}"))
        assertNull(PageTranslateBridge.decode("{\"v\":1,\"type\":\"hyperdm.translate.translate\",\"requestId\":\"r\",\"sourceLanguage\":\"fr\",\"targetLanguage\":\"auto\"}"))
        val huge = "{\"v\":1,\"type\":\"hyperdm.translate.restore\",\"requestId\":\"r\",\"pad\":\"" + "x".repeat(PageTranslateBridge.MAX_MESSAGE_CHARS) + "\"}"
        assertNull(PageTranslateBridge.decode(huge))
    }

    @Test fun `encode rejects invalid request ids and unsupported languages`() {
        val badId = runCatching { PageTranslateBridge.encode(PageTranslateBridge.Restore("bad id")) }
        assertTrue(badId.isFailure)
        val badLanguage = runCatching {
            PageTranslateBridge.encode(PageTranslateBridge.Translate("req-1", "auto", "xx"))
        }
        assertTrue(badLanguage.isFailure)
    }

    @Test fun `decode sanitizes unsafe characters and trims block text`() {
        val raw = "{\"v\":1,\"type\":\"hyperdm.translate.blocks\",\"requestId\":\"req-1\",\"blocks\":[" +
            "{\"id\":0,\"text\":\"  Hello\\u0000\\u0007World\\n \"}," +
            "{\"id\":1,\"text\":\"   \"}," +
            "{\"id\":2,\"text\":\"" + "x".repeat(PageTranslateBridge.MAX_BLOCK_CHARS + 1) + "\"}]}"
        val decoded = PageTranslateBridge.decode(raw) as PageTranslateBridge.Blocks
        assertEquals(1, decoded.blocks.size)
        assertEquals(0, decoded.blocks[0].id)
        assertEquals("Hello World", decoded.blocks[0].text)
        assertFalse(decoded.blocks[0].text.contains('\u0000'))
    }

    @Test fun `decode drops duplicate ids and out of range ids and caps block count`() {
        val entries = StringBuilder()
        entries.append("{\"id\":0,\"text\":\"first\"},")
        entries.append("{\"id\":0,\"text\":\"duplicate\"},")
        entries.append("{\"id\":-1,\"text\":\"negative\"},")
        entries.append("{\"id\":1000001,\"text\":\"too large\"},")
        entries.append("{\"id\":1,\"text\":\"second\"}")
        val raw = "{\"v\":1,\"type\":\"hyperdm.translate.blocks\",\"requestId\":\"req-1\",\"blocks\":[$entries]}"
        val decoded = PageTranslateBridge.decode(raw) as PageTranslateBridge.Blocks
        assertEquals(listOf(PageTextBlock(0, "first"), PageTextBlock(1, "second")), decoded.blocks)

        val many = StringBuilder()
        for (index in 0 until PageTranslateBridge.MAX_BLOCKS + 25) {
            if (index > 0) many.append(',')
            many.append("{\"id\":").append(index).append(",\"text\":\"t").append(index).append("\"}")
        }
        val rawMany = "{\"v\":1,\"type\":\"hyperdm.translate.blocks\",\"requestId\":\"req-1\",\"blocks\":[$many]}"
        val decodedMany = PageTranslateBridge.decode(rawMany) as PageTranslateBridge.Blocks
        assertEquals(PageTranslateBridge.MAX_BLOCKS, decodedMany.blocks.size)
    }

    @Test fun `decode drops non object and non textual block entries`() {
        val raw = "{\"v\":1,\"type\":\"hyperdm.translate.blocks\",\"requestId\":\"req-1\",\"blocks\":[" +
            "\"string\",{\"id\":\"0\",\"text\":\"x\"},{\"id\":0},{\"id\":1,\"text\":5},{\"id\":2,\"text\":\"kept\"}]}"
        val decoded = PageTranslateBridge.decode(raw) as PageTranslateBridge.Blocks
        assertEquals(listOf(PageTextBlock(2, "kept")), decoded.blocks)
    }

    @Test fun `error codes map from wire names with unknown fallback`() {
        assertEquals(PageTranslateErrorCode.NO_TEXT, PageTranslateErrorCode.fromWireName("no_text"))
        assertEquals(PageTranslateErrorCode.SCRIPT_ERROR, PageTranslateErrorCode.fromWireName(" SCRIPT_ERROR "))
        assertEquals(PageTranslateErrorCode.UNKNOWN, PageTranslateErrorCode.fromWireName("made_up"))
        assertEquals(PageTranslateErrorCode.UNKNOWN, PageTranslateErrorCode.fromWireName(null))

        val decoded = PageTranslateBridge.decode(
            "{\"v\":1,\"type\":\"hyperdm.translate.error\",\"code\":\"something_else\"}",
        ) as PageTranslateBridge.Error
        assertNull(decoded.requestId)
        assertEquals(PageTranslateErrorCode.UNKNOWN, decoded.code)
    }

    @Test fun `encode escapes quotes backslashes and line separators so text stays one JSON string`() {
        val tricky = "Say \"hi\" \\ back\nslash \u2028 line\u2029 tab\tend"
        val apply = PageTranslateBridge.Apply("req-1", listOf(PageTextBlock(0, tricky)))
        val encoded = PageTranslateBridge.encode(apply)
        assertFalse(encoded.contains("\u2028"))
        assertFalse(encoded.contains("\u2029"))
        val decoded = PageTranslateBridge.decode(encoded) as PageTranslateBridge.Apply
        assertEquals(1, decoded.translations.size)
        assertEquals(tricky, decoded.translations[0].text)
    }

    @Test fun `encode rejects oversized or blank translation text`() {
        val oversized = runCatching {
            PageTranslateBridge.encode(
                PageTranslateBridge.Apply(
                    "req-1",
                    listOf(PageTextBlock(0, "y".repeat(PageTranslateBridge.MAX_TRANSLATED_CHARS + 1))),
                ),
            )
        }
        assertTrue(oversized.isFailure)
        val blank = runCatching {
            PageTranslateBridge.encode(PageTranslateBridge.Apply("req-1", listOf(PageTextBlock(0, "   "))))
        }
        assertTrue(blank.isFailure)
    }

    @Test fun `counts are clamped to the block limit`() {
        val applied = PageTranslateBridge.decode(
            PageTranslateBridge.encode(PageTranslateBridge.Applied("req-1", 999_999)),
        ) as PageTranslateBridge.Applied
        assertEquals(PageTranslateBridge.MAX_BLOCKS, applied.translatedCount)

        val restored = PageTranslateBridge.decode(
            PageTranslateBridge.encode(PageTranslateBridge.Restored("req-2", -5)),
        ) as PageTranslateBridge.Restored
        assertEquals(0, restored.restoredCount)
    }

    @Test fun `stripUnsafeChars keeps valid surrogate pairs and drops lone surrogates`() {
        val pair = "\uD83D\uDE00"
        assertEquals("A$pair B", PageTranslateBridge.stripUnsafeChars("A\u0000$pair\u0007B"))
        assertEquals("AB", PageTranslateBridge.stripUnsafeChars("A\uD83DB"))
        assertEquals("AB\nCD\tEF", PageTranslateBridge.stripUnsafeChars("AB\nCD\tEF"))
    }

    @Test fun `translate message carries version and exact type names used by the page script`() {
        val encoded = PageTranslateBridge.encode(translate())
        assertTrue(encoded.contains("\"v\":1"))
        assertTrue(encoded.contains("\"type\":\"${PageTranslateBridge.TYPE_TRANSLATE}\""))
        assertNotNull(PageTranslateBridge.decode(encoded))
        assertEquals("hyperdm.translate.translate", PageTranslateBridge.TYPE_TRANSLATE)
        assertEquals("hyperdm.translate.apply", PageTranslateBridge.TYPE_APPLY)
        assertEquals("hyperdm.translate.restore", PageTranslateBridge.TYPE_RESTORE)
        assertEquals("hyperdm.translate.blocks", PageTranslateBridge.TYPE_BLOCKS)
        assertEquals("hyperdm.translate.applied", PageTranslateBridge.TYPE_APPLIED)
        assertEquals("hyperdm.translate.restored", PageTranslateBridge.TYPE_RESTORED)
        assertEquals("hyperdm.translate.error", PageTranslateBridge.TYPE_ERROR)
    }
}
