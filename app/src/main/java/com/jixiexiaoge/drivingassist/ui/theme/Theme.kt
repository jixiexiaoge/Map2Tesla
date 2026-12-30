package com.jixiexiaoge.drivingassist.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val MinimalCanvas = Color(0xFFF2F2F7)
val MinimalCard = Color(0xFFFFFFFF)
val MinimalCardBorder = Color(0x263C3C43)
val MinimalContainer = Color(0xFFEFEFF4)
val MinimalInk = Color(0xFF1C1C1E)
val MinimalSecondaryInk = Color(0xFF606066)
val SystemBlue = Color(0xFF007AFF)
val MinimalAccent = Color(0xFF005EC7)
val MinimalSuccess = Color(0xFF157447)
val MinimalWarning = Color(0xFF955000)
val MinimalError = Color(0xFFBD2520)

internal val PageInset = 16.dp
internal val SectionGap = 16.dp
internal val ItemGap = 8.dp
internal val CardElevation = 1.dp
internal val Hairline = 0.5.dp
internal val TouchTarget = 44.dp

private val AppColorScheme = lightColorScheme(
    primary                = MinimalAccent,
    onPrimary              = Color.White,
    primaryContainer       = Color(0xFFE5F1FF),
    onPrimaryContainer     = MinimalAccent,

    secondary              = MinimalAccent,
    onSecondary            = Color.White,
    secondaryContainer     = MinimalContainer,
    onSecondaryContainer   = MinimalInk,

    tertiary               = SystemBlue,
    onTertiary             = Color.White,

    background             = MinimalCanvas,
    onBackground           = MinimalInk,

    surface                = MinimalCard,
    surfaceTint            = Color.Transparent,
    surfaceContainer       = MinimalCard,
    surfaceContainerHigh   = MinimalCard,
    surfaceContainerHighest = MinimalContainer,
    onSurface              = MinimalInk,
    surfaceVariant         = MinimalContainer,
    onSurfaceVariant       = MinimalSecondaryInk,

    outline                = Color(0xFF98989D),
    outlineVariant         = MinimalCardBorder,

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
    val sm: Dp = 12.dp,
    val md: Dp = 16.dp,
    val lg: Dp = 20.dp,
)

val LocalAppSpacing = staticCompositionLocalOf { AppSpacing() }
val LocalAppRadius = staticCompositionLocalOf { AppRadius() }

private val ControlShapes = Shapes(
    small = AppShapes.Sm,
    medium = AppShapes.Md,
    large = AppShapes.Lg,
    extraLarge = AppShapes.Lg,
)

@Composable
fun NavipilotTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AppColorScheme,
        shapes = ControlShapes,
        typography  = Typography,
        content     = content
    )
}
