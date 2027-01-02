package com.koyshare.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Modern Material 3 Obsidian + Electric Cyan / Indigo palette
val ChatBgDark = Color(0xFF0A0F1A)
val ChatTopPillDark = Color(0xFF101827)
val ChatComposerPillDark = Color(0xFF152033)
val ChatCardDark = Color(0xFF131D30)
val ChatCardBorderDark = Color(0xFF23324D)
val ChatIconBoxDark = Color(0xFF1C2942)
val ChatBubbleInDark = Color(0xFF162236)
val ChatBubbleOutStart = Color(0xFF2563EB)
val ChatBubbleOutEnd = Color(0xFF6366F1)
val ChatMutedDark = Color(0xFF8EA1BC)

val KoyBlue = Color(0xFF38BDF8)
val KoyIndigo = Color(0xFF6366F1)
val KoyCallGreen = Color(0xFF22C55E)
val KoyOnline = Color(0xFF34D399)
val KoyDanger = Color(0xFFFB7185)
val KoyFailedBg = Color(0xFF3B1A26)
val KoyFailedText = Color(0xFFFB7185)
val KoySuccessBg = Color(0xFF133629)
val KoySuccessText = Color(0xFF34D399)
val YouTubeRed = Color(0xFFFF0033)

private val DarkColors = darkColorScheme(
    primary = KoyBlue,
    onPrimary = Color(0xFF061320),
    primaryContainer = Color(0xFF0E3A5C),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = KoyIndigo,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF242B5A),
    onSecondaryContainer = Color(0xFFE0E7FF),
    tertiary = KoyOnline,
    onTertiary = Color(0xFF052E1D),
    background = Color(0xFF0A0F1A),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF121B2D),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF18243A),
    onSurfaceVariant = Color(0xFF94A8C4),
    surfaceContainerLowest = Color(0xFF070B14),
    surfaceContainerLow = Color(0xFF101827),
    surfaceContainer = Color(0xFF131D30),
    surfaceContainerHigh = Color(0xFF18243A),
    surfaceContainerHighest = Color(0xFF1F2E47),
    outline = Color(0xFF2B3D5B),
    outlineVariant = Color(0xFF1E2D45),
    error = KoyDanger,
    onError = Color(0xFF3B0818),
    errorContainer = Color(0xFF451624),
    onErrorContainer = Color(0xFFFFCDD6),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6EEFF),
    onPrimaryContainer = Color(0xFF06324F),
    secondary = Color(0xFF4F46E5),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E7FF),
    onSecondaryContainer = Color(0xFF1E1B4B),
    tertiary = Color(0xFF16A34A),
    onTertiary = Color.White,
    background = Color(0xFFF4F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE8F0FA),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFF1F5F9),
    surfaceContainerHigh = Color(0xFFE8EFF7),
    surfaceContainerHighest = Color(0xFFDFE8F3),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

private val KoyShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val KoyTypography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold),
)

@Composable
fun KoyShareTheme(mode: String = "dark", content: @Composable () -> Unit) {
    val useDark = when (mode) {
        "light" -> false
        "system" -> isSystemInDarkTheme()
        else -> true
    }
    MaterialTheme(
        colorScheme = if (useDark) DarkColors else LightColors,
        shapes = KoyShapes,
        typography = KoyTypography,
        content = content,
    )
}
