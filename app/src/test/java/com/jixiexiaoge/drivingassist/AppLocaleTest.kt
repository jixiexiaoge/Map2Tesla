package com.jixiexiaoge.drivingassist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AppLocaleTest {

    @Test
    fun isEnglish_returnsTrueForEnglishLocales() {
        // Given / When / Then
        assertTrue(AppLocale.isEnglish(Locale.ENGLISH))
        assertTrue(AppLocale.isEnglish(Locale.US))
        assertTrue(AppLocale.isEnglish(Locale.UK))
    }

    @Test
    fun isEnglish_defaultsToChineseForChineseAndOtherLocales() {
        // Given / When / Then
        assertFalse(AppLocale.isEnglish(Locale.SIMPLIFIED_CHINESE))
        assertFalse(AppLocale.isEnglish(Locale.TRADITIONAL_CHINESE))
        assertFalse(AppLocale.isEnglish(Locale.JAPANESE))
        assertFalse(AppLocale.isEnglish(Locale.FRENCH))
        assertFalse(AppLocale.isEnglish(null))
    }

    @Test
    fun pick_returnsMatchingLanguageText() {
        // Given / When / Then
        assertEquals("特投屏", AppLocale.pick(false, "特投屏", "Map2Tesla"))
        assertEquals("Map2Tesla", AppLocale.pick(true, "特投屏", "Map2Tesla"))
    }

    @Test
    fun isEnglish_respectsManualLanguagePreferenceOverride() {
        // Given / When / Then
        assertFalse(AppLocale.isEnglish(Locale.US, LanguagePreference.ZH))
        assertTrue(AppLocale.isEnglish(Locale.SIMPLIFIED_CHINESE, LanguagePreference.EN))
        assertTrue(AppLocale.isEnglish(Locale.US, LanguagePreference.SYSTEM))
        assertFalse(AppLocale.isEnglish(Locale.JAPANESE, LanguagePreference.SYSTEM))
    }

    @Test
    fun fromStorageKey_defaultsToSystemForUnknownValues() {
        // Given / When / Then
        assertEquals(LanguagePreference.ZH, LanguagePreference.fromStorageKey("zh"))
        assertEquals(LanguagePreference.EN, LanguagePreference.fromStorageKey("EN"))
        assertEquals(LanguagePreference.SYSTEM, LanguagePreference.fromStorageKey("unknown"))
        assertEquals(LanguagePreference.SYSTEM, LanguagePreference.fromStorageKey(null))
    }
}
