package com.hyperdm.app.features.translate

import com.google.mlkit.nl.translate.TranslateLanguage
import com.hyperdm.browser.translate.TranslationLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure-JVM checks for the ML Kit tag mapping and the engine contract surface. */
class MlKitTranslateEngineTest {

    @Test
    fun everyOnDeviceContractLanguageMapsToAnMlKitLanguage() {
        for (tag in TranslationLanguages.ON_DEVICE) {
            assertNotNull("no ML Kit language for $tag", MlKitTranslateEngine.languageFor(tag))
        }
    }

    @Test
    fun contractLanguageSetMatchesMlKitLanguageSet() {
        val mapped = TranslationLanguages.ON_DEVICE.mapNotNull { MlKitTranslateEngine.languageFor(it) }.toSet()
        assertEquals(TranslateLanguage.getAllLanguages().toSet(), mapped)
        assertEquals(TranslationLanguages.ON_DEVICE.size, mapped.size)
    }

    @Test
    fun hebrewAliasMapsToMlKitHebrew() {
        assertEquals(TranslateLanguage.HEBREW, MlKitTranslateEngine.languageFor("iw"))
        assertEquals("he", MlKitTranslateEngine.languageFor("iw"))
    }

    @Test
    fun unknownOrAutoTagIsRejected() {
        assertNull(MlKitTranslateEngine.languageFor("auto"))
        assertNull(MlKitTranslateEngine.languageFor("xx"))
        assertNull(MlKitTranslateEngine.languageFor(""))
    }

    @Test
    fun engineAdvertisesContractLanguagesAndNoAutoDetect() {
        val engine = MlKitTranslateEngine()
        assertEquals("mlkit-on-device", engine.id)
        assertEquals(TranslationLanguages.ON_DEVICE, engine.supportedLanguages)
        assertEquals(false, engine.supportsAutoDetectSource)
        engine.close()
    }
}
