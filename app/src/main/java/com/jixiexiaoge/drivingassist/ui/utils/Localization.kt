package com.jixiexiaoge.drivingassist.ui.utils

import com.jixiexiaoge.drivingassist.AppLocale
import java.util.Locale

fun localized(chinese: String, english: String): String =
    if (AppLocale.isEnglish(Locale.getDefault(), AppLocale.preference.value)) english else chinese


