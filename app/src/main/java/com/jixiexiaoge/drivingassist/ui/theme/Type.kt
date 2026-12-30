package com.jixiexiaoge.drivingassist.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Optional device fonts only. Android supplies the system fallback for missing families and glyphs.
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val interfaceFonts = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).flatMap { weight ->
        listOf("SF Pro Text", "PingFang SC", "sans-serif").map { name ->
            Font(DeviceFontFamilyName(name), weight = weight)
        }
    },
)

private fun type(size: Int, leading: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = interfaceFonts,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = leading.sp,
    letterSpacing = 0.sp,
)

val Typography = Typography(
    displayLarge = type(34, 41, FontWeight.Bold),
    displayMedium = type(28, 34, FontWeight.Bold),
    displaySmall = type(24, 30, FontWeight.SemiBold),
    headlineLarge = type(28, 34, FontWeight.Bold),
    headlineMedium = type(22, 28, FontWeight.SemiBold),
    headlineSmall = type(20, 26, FontWeight.SemiBold),
    titleLarge = type(20, 26, FontWeight.SemiBold),
    titleMedium = type(17, 22, FontWeight.SemiBold),
    titleSmall = type(15, 20, FontWeight.SemiBold),
    bodyLarge = type(17, 22),
    bodyMedium = type(15, 20),
    bodySmall = type(13, 18),
    labelLarge = type(15, 20, FontWeight.SemiBold),
    labelMedium = type(13, 18, FontWeight.Medium),
    labelSmall = type(12, 16, FontWeight.Medium),
)