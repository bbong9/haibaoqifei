package com.shilapi.xcertplay

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import com.shilapi.xcertplay.host.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AppLocaleTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(LocaleManager::class.java)
    private val removed = listOf("ar", "es", "it", "ja", "ko", "ru", "tr", "uk", "zh-TW")
    private val prefs get() = context.getSharedPreferences("diplay", Context.MODE_PRIVATE)

    @Test fun pickerContainsOnlySystemEnglishAndSimplifiedChinese() {
        assertEquals(listOf(AppLocale.SYSTEM, AppLocale.ENGLISH, AppLocale.SIMPLIFIED_CHINESE), AppLocale.ALL)
        assertEquals(context.getString(R.string.language_system_default), AppLocale.displayName(context, AppLocale.SYSTEM))
        assertEquals("English", AppLocale.displayName(context, AppLocale.ENGLISH))
        assertEquals("简体中文", AppLocale.displayName(context, AppLocale.SIMPLIFIED_CHINESE))
        for (language in removed) assertTrue(language, runCatching { AppLocale.save(context, language) }.isFailure)
    }

    @Test fun pickerAndSystemSettingsShareTheSamePreference() {
        AppLocale.save(context, AppLocale.ENGLISH)
        assertEquals("en", manager.applicationLocales.toLanguageTags())
        manager.applicationLocales = LocaleList.forLanguageTags("zh-CN")
        assertEquals(AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
        assertSame(context, AppLocale.wrap(context))
        AppLocale.save(context, AppLocale.SYSTEM)
        assertTrue(manager.applicationLocales.isEmpty)
        assertEquals(AppLocale.SYSTEM, AppLocale.preference(context))
    }

    @Test fun oldPreferenceMigratesOnceAndCannotOverrideLaterSystemChanges() {
        prefs.edit().putString("app_language", AppLocale.SIMPLIFIED_CHINESE).commit()
        AppLocale.wrap(context)
        assertEquals("zh-CN", manager.applicationLocales.toLanguageTags())
        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        AppLocale.wrap(context)
        assertEquals(AppLocale.SYSTEM, AppLocale.preference(context))
    }

    @Test fun existingSystemChoiceWinsOverLegacyPreference() {
        prefs.edit().putString("app_language", "ar").commit()
        manager.applicationLocales = LocaleList.forLanguageTags("zh-CN")
        AppLocale.wrap(context)
        assertEquals(AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
        assertEquals("zh-CN", manager.applicationLocales.toLanguageTags())
    }

    @Test @Config(sdk = [28, 29, 30, 31, 32])
    fun removedLegacyPreferencesFallBackToSystemOnOlderAndroid() {
        for (language in removed) {
            prefs.edit().putString("app_language", language).commit()
            assertEquals(language, AppLocale.SYSTEM, AppLocale.preference(context))
            assertSame(language, context, AppLocale.wrap(context))
        }
    }

    @Test fun removedLegacyPreferencesDoNotMigrateToAndroid13() {
        for (language in removed) {
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
            prefs.edit().clear().putString("app_language", language).commit()
            AppLocale.wrap(context)
            assertTrue(language, manager.applicationLocales.isEmpty)
            assertEquals(language, AppLocale.SYSTEM, AppLocale.preference(context))
            assertFalse(language, prefs.contains("app_language"))
        }
    }

    @Test fun removedPlatformOverridesAreClearedToFollowTheSystem() {
        for (language in removed + listOf("zh-Hant", "zh-Hant-CN", "zh-HK", "zh-MO")) {
            prefs.edit().clear().commit()
            manager.applicationLocales = LocaleList.forLanguageTags(language)
            assertEquals(language, AppLocale.SYSTEM, AppLocale.preference(context))
            AppLocale.wrap(context)
            assertTrue(language, manager.applicationLocales.isEmpty)
            assertEquals(language, AppLocale.SYSTEM, AppLocale.preference(context))
        }
    }

    @Test fun explicitSimplifiedScriptWinsOverTraditionalRegion() {
        for (tag in listOf("zh-CN", "zh-Hans", "zh-Hans-TW", "zh-Hans-HK", "zh-Hans-MO")) {
            manager.applicationLocales = LocaleList.forLanguageTags(tag)
            assertEquals(tag, AppLocale.SIMPLIFIED_CHINESE, AppLocale.preference(context))
            AppLocale.wrap(context)
            assertEquals(tag, manager.applicationLocales.toLanguageTags())
        }
    }

    @Test @Config(sdk = [28, 32])
    fun olderAndroidWrapsSimplifiedChineseAndReturnsToSystem() {
        val original = context.resources.configuration.locales.toLanguageTags()
        AppLocale.save(context, AppLocale.SIMPLIFIED_CHINESE)
        val wrapped = AppLocale.wrap(context)
        assertEquals(Locale.SIMPLIFIED_CHINESE, wrapped.resources.configuration.locales[0])
        assertEquals("应用语言", wrapped.getString(R.string.language_app_language))
        assertEquals(original, context.resources.configuration.locales.toLanguageTags())
        AppLocale.save(context, AppLocale.SYSTEM)
        assertSame(context, AppLocale.wrap(context))
    }
}
