package com.torrkino.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Palette {
    val Background = Color(0xFF0F1115)
    val Surface = Color(0xFF1A1D24)
    val SurfaceFocused = Color(0xFF2A2F3A)
    val Accent = Color(0xFFE53935)
    val Text = Color(0xFFECEFF4)
    val TextDim = Color(0xFF9AA3B2)
    val Good = Color(0xFF43A047)
    val Warn = Color(0xFFFFB300)
    val Bad = Color(0xFFE53935)
    val Chip = Color(0xFF262B35)
    val ChipSelected = Color(0xFF8E2B28)
    /** Контур невыбранного фильтра: видно, что кнопка есть, но она выключена. */
    val Outline = Color(0xFF4A5263)
    /** Метка украинской озвучки: цвета флага. */
    val UkBlue = Color(0xFF1F5FBF)
    val UkYellow = Color(0xFFFFD54F)
}

private val colors = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Color.White,
    background = Palette.Background,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Chip,
    onSurfaceVariant = Palette.TextDim,
    error = Palette.Bad,
)

// Крупный шрифт: на ТВ читают с дивана
private val typography = Typography(
    headlineMedium = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 18.sp),
    bodyMedium = TextStyle(fontSize = 16.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 14.sp),
)

// На телефоне экран близко к глазам — шрифт обычного размера
private val phoneTypography = Typography(
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 15.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp),
    labelSmall = TextStyle(fontSize = 11.sp),
)

@Composable
fun TorrKinoTheme(phone: Boolean = false, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = if (phone) phoneTypography else typography) {
        // Цвет текста по умолчанию — светлый (без этого текст вне Surface получается чёрным)
        CompositionLocalProvider(LocalContentColor provides Palette.Text, content = content)
    }
}
