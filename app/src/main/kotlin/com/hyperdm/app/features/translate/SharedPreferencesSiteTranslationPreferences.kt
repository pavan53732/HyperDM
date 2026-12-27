package com.hyperdm.app.features.translate

import android.content.Context
import com.hyperdm.browser.translate.AutoTranslateMode
import com.hyperdm.browser.translate.SiteTranslationPreference
import com.hyperdm.browser.translate.SiteTranslationPreferences
import com.hyperdm.browser.translate.TranslationLanguages
import com.hyperdm.browser.translate.TranslationSites
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Persisted [SiteTranslationPreferences] backed by app-private SharedPreferences, keyed by the
 * normalized site host. Only the auto-translate mode and the language pair are stored — never
 * page text, page URLs or any other browsing data.
 */
class SharedPreferencesSiteTranslationPreferences @Inject constructor(
    @ApplicationContext context: Context,
) : SiteTranslationPreferences {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun get(host: String): SiteTranslationPreference {
        val key = TranslationSites.normalizeHost(host) ?: return SiteTranslationPreference.DEFAULT
        val mode = prefs.getString(modeKey(key), null)
            ?.let { stored -> AutoTranslateMode.entries.firstOrNull { it.name == stored } }
            ?: AutoTranslateMode.OFF
        val source = TranslationLanguages.normalizeSource(prefs.getString(sourceKey(key), null))
            ?: TranslationLanguages.AUTO
        val target = TranslationLanguages.normalizeTarget(prefs.getString(targetKey(key), null))
            ?: TranslationLanguages.DEFAULT_TARGET
        return SiteTranslationPreference(mode = mode, sourceLanguage = source, targetLanguage = target)
    }

    override fun set(host: String, preference: SiteTranslationPreference): Boolean {
        val key = TranslationSites.normalizeHost(host) ?: return false
        val source = TranslationLanguages.normalizeSource(preference.sourceLanguage)
            ?: TranslationLanguages.AUTO
        val target = TranslationLanguages.normalizeTarget(preference.targetLanguage)
            ?: TranslationLanguages.DEFAULT_TARGET
        prefs.edit()
            .putString(modeKey(key), preference.mode.name)
            .putString(sourceKey(key), source)
            .putString(targetKey(key), target)
            .apply()
        return true
    }

    override fun remove(host: String): Boolean {
        val key = TranslationSites.normalizeHost(host) ?: return false
        val existed = prefs.contains(modeKey(key)) ||
            prefs.contains(sourceKey(key)) ||
            prefs.contains(targetKey(key))
        if (!existed) return false
        prefs.edit()
            .remove(modeKey(key))
            .remove(sourceKey(key))
            .remove(targetKey(key))
            .apply()
        return true
    }

    private fun modeKey(host: String) = "$host$SUFFIX_MODE"
    private fun sourceKey(host: String) = "$host$SUFFIX_SOURCE"
    private fun targetKey(host: String) = "$host$SUFFIX_TARGET"

    private companion object {
        const val PREFERENCES_NAME = "hyperdm_translate_site_preferences"
        const val SUFFIX_MODE = ".mode"
        const val SUFFIX_SOURCE = ".source"
        const val SUFFIX_TARGET = ".target"
    }
}
