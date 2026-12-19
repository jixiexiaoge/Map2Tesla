package com.jixiexiaoge.drivingassist.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Minimalist light palette inspired by DD-Remote
val MinimalCanvas = Color(0xFFF5F6F8)
val MinimalCard = Color(0xFFFFFFFF)
val MinimalCardBorder = Color(0x14101828)
val MinimalContainer = Color(0xFFF0F2F5)
val MinimalInk = Color(0xFF16181D)
val MinimalSecondaryInk = Color(0xFF68707E)
val MinimalAccent = Color(0xFF2563EB)
val MinimalSuccess = Color(0xFF22A06B)
val MinimalWarning = Color(0xFFD98218)
val MinimalError = Color(0xFFE0484D)

private val AppColorScheme = lightColorScheme(
    primary                = MinimalAccent,
    onPrimary              = Color.White,
    primaryContainer       = Color(0xFFDBEAFE),
    onPrimaryContainer     = Color(0xFF1E3A8A),

    secondary              = MinimalSuccess,
    onSecondary            = Color.White,
    secondaryContainer     = Color(0xFFD1FAE5),
    onSecondaryContainer   = Color(0xFF065F46),

    tertiary               = Color(0xFF0EA5E9),
    onTertiary             = Color.White,

    background             = MinimalCanvas,
    onBackground           = MinimalInk,

    surface                = MinimalCard,
    onSurface              = MinimalInk,
    surfaceVariant         = MinimalContainer,
    onSurfaceVariant       = MinimalSecondaryInk,

    outline                = MinimalCardBorder,
    outlineVariant         = Color(0x1F101828),

    error                  = MinimalError,
    onError                = Color.White,
    errorContainer         = Color(0xFFFEE2E2),
    onErrorContainer       = Color(0xFF991B1B),
)

// ============================================
// Design Tokens — Spacing & Radius
// ============================================
data class AppSpacing(
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 32.dp,
)

data class AppRadius(
    val sm: Dp = 10.dp,
    val md: Dp = 14.dp,
    val lg: Dp = 18.dp,
)

val LocalAppSpacing = staticCompositionLocalOf { AppSpacing() }
val LocalAppRadius = staticCompositionLocalOf { AppRadius() }

@Composable
fun NavipilotTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AppColorScheme,
        typography  = Typography,
        content     = content
    )
}
