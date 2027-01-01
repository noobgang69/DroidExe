package com.droidexe.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidexe.app.model.ThemeMode

// AMOLED Dark Tokens (Default)
val AmoledBlack = Color(0xFF000000)
val AmoledCard = Color(0xFF0D1110)
val AmoledCardElevated = Color(0xFF141B19)
val NeonMint = Color(0xFF42FFB0)
val NeonMintDim = Color(0xFF1E9B68)
val DarkTextPrimary = Color(0xFFECF7F2)
val DarkTextSecondary = Color(0xFF8AA399)
val DarkOutline = Color(0xFF1F2D28)

// Light Tokens
val LightBackground = Color(0xFFF5F8F6)
val LightCard = Color(0xFFFFFFFF)
val LightCardElevated = Color(0xFFEAF2EE)
val DeepMint = Color(0xFF008F65)
val LightTextPrimary = Color(0xFF0A1612)
val LightTextSecondary = Color(0xFF4E665D)
val LightOutline = Color(0xFFD2E0DA)

val AlertCoral = Color(0xFFFF5A5F)
val WarnAmber = Color(0xFFFFB547)

private val DroidExeDarkColorScheme = darkColorScheme(
    primary = NeonMint,
    onPrimary = AmoledBlack,
    primaryContainer = Color(0xFF0E3828),
    onPrimaryContainer = NeonMint,
    secondary = Color(0xFF6CE6FF),
    onSecondary = AmoledBlack,
    background = AmoledBlack,
    onBackground = DarkTextPrimary,
    surface = AmoledBlack,
    onSurface = DarkTextPrimary,
    surfaceVariant = AmoledCard,
    onSurfaceVariant = DarkTextSecondary,
    surfaceContainerLow = AmoledCard,
    surfaceContainer = AmoledCardElevated,
    outline = DarkOutline,
    error = AlertCoral,
    onError = Color.White
)

private val DroidExeLightColorScheme = lightColorScheme(
    primary = DeepMint,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD3F4E7),
    onPrimaryContainer = Color(0xFF003B28),
    secondary = Color(0xFF006D82),
    onSecondary = Color.White,
    background = LightBackground,
    onBackground = LightTextPrimary,
    surface = LightBackground,
    onSurface = LightTextPrimary,
    surfaceVariant = LightCard,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLow = LightCard,
    surfaceContainer = LightCardElevated,
    outline = LightOutline,
    error = Color(0xFFBA1A1A),
    onError = Color.White
)

val DroidExeTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        fontSize = 30.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.4.sp
    )
)

val DroidExeShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp)
)

@Composable
fun DroidExeTheme(
    themeMode: ThemeMode = ThemeMode.DARK_AMOLED,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK_AMOLED -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM_DEFAULT -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (useDark) DroidExeDarkColorScheme else DroidExeLightColorScheme,
        typography = DroidExeTypography,
        shapes = DroidExeShapes,
        content = content
    )
}
