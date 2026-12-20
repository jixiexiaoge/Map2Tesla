package com.jixiexiaoge.drivingassist

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class LanguagePreference(val storageKey: String) {
    SYSTEM("system"),
    ZH("zh"),
    EN("en"),
    ;

    companion object {
        fun fromStorageKey(key: String?): LanguagePreference {
            return entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: SYSTEM
        }
    }
}

object AppLocale {
    private const val PREFS_NAME = "map2tesla_prefs"
    private const val KEY_LANGUAGE = "language_preference"

    private val _preference = MutableStateFlow(LanguagePreference.SYSTEM)
    val preference: StateFlow<LanguagePreference> = _preference.asStateFlow()

    @Volatile
    private var loaded = false

    fun load(context: Context): LanguagePreference {
        if (!loaded) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _preference.value = LanguagePreference.fromStorageKey(prefs.getString(KEY_LANGUAGE, null))
            loaded = true
        }
        return _preference.value
    }

    fun setPreference(context: Context, pref: LanguagePreference) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_LANGUAGE, pref.storageKey).apply()
        loaded = true
        _preference.value = pref
    }

    fun isEnglish(locale: Locale?, pref: LanguagePreference = LanguagePreference.SYSTEM): Boolean {
        return when (pref) {
            LanguagePreference.ZH -> false
            LanguagePreference.EN -> true
            LanguagePreference.SYSTEM -> locale?.language.equals("en", ignoreCase = true)
        }
    }

    fun isEnglish(context: Context): Boolean {
        val pref = load(context)
        val locales = context.resources.configuration.locales
        val primary = if (!locales.isEmpty) locales[0] else Locale.getDefault()
        return isEnglish(primary, pref)
    }

    fun pick(isEn: Boolean, zh: String, en: String): String = if (isEn) en else zh
}

@Composable
internal fun rememberIsEnglish(): Boolean {
    val context = LocalContext.current
    LaunchedEffect(context) {
        AppLocale.load(context)
    }
    val pref by AppLocale.preference.collectAsState()
    val configuration = LocalConfiguration.current
    val locales = configuration.locales
    val primary = if (!locales.isEmpty) locales[0] else Locale.getDefault()
    return AppLocale.isEnglish(primary, pref)
}

@Composable
internal fun tr(zh: String, en: String): String {
    return AppLocale.pick(rememberIsEnglish(), zh, en)
}
