package com.homesyncer.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Bg = Color(0xFF141310)
val Card = Color(0xFF1C1A16)
val CardElevated = Color(0xFF221F1B)
val Border = Color(0xFF2C2823)
val Accent = Color(0xFFE3863F)
val AccentDark = Color(0xFF23160B)
val TextPrimary = Color(0xFFF3EEE5)
val TextSecondary = Color(0xFF9C958A)
val Muted = Color(0xFF7A746B)
val Good = Color(0xFF6FAE7A)
val Warn = Color(0xFFE3B25F)
val Bad = Color(0xFFD9776A)

private val HomeSyncerColors = darkColorScheme(
    primary = Accent,
    onPrimary = AccentDark,
    primaryContainer = Accent,
    onPrimaryContainer = AccentDark,
    secondary = Good,
    onSecondary = Color(0xFF0C1A0F),
    background = Bg,
    onBackground = TextPrimary,
    surface = Card,
    onSurface = TextPrimary,
    surfaceVariant = Card,
    onSurfaceVariant = TextSecondary,
    outline = Border,
    error = Bad,
    onError = Color.White
)

private val HomeSyncerTypography = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp
    )
)

@Composable
fun HomeSyncerTheme(content: @Composable () -> Unit) {
    // The app is always dark to match its warm charcoal design.
    @Suppress("UNUSED_VARIABLE")
    val ignoredSystemSetting = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = HomeSyncerColors,
        typography = HomeSyncerTypography,
        content = content
    )
}
