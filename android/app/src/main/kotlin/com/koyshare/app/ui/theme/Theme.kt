package com.koyshare.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Modern Obsidian + Electric Cyan / Indigo palette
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
    secondary = KoyIndigo,
    onSecondary = Color.White,
    tertiary = KoyOnline,
    background = Color(0xFF0A0F1A),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF121B2D),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF18243A),
    onSurfaceVariant = Color(0xFF94A8C4),
    outline = Color(0xFF23324D),
    error = KoyDanger,
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    secondary = Color(0xFF4F46E5),
    onSecondary = Color.White,
    tertiary = Color(0xFF16A34A),
    background = Color(0xFFF4F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE8F0FA),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626),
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
        content = content,
    )
}
