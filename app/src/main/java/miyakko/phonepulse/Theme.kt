package miyakko.phonepulse

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class PulsePalette(
    val isDark: Boolean,
    val bg: Color,
    val card: Color,
    val cardMuted: Color,
    val border: Color,
    val ink: Color,
    val secondary: Color,
    val tertiary: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val amber: Color,
    val amberSoft: Color,
    val danger: Color,
    val dangerSoft: Color
)

private val LightPalette = PulsePalette(
    isDark = false,
    bg = Color(0xFFF4F6F8),
    card = Color(0xFFFFFFFF),
    cardMuted = Color(0xFFEEF1F4),
    border = Color(0xFFE3E7EC),
    ink = Color(0xFF111418),
    secondary = Color(0xFF5A6470),
    tertiary = Color(0xFF8B95A1),
    accent = Color(0xFF10B981),
    accentSoft = Color(0x1A10B981),
    onAccent = Color(0xFFFFFFFF),
    amber = Color(0xFFD97706),
    amberSoft = Color(0x1AD97706),
    danger = Color(0xFFDC2626),
    dangerSoft = Color(0x1ADC2626)
)

private val DarkPalette = PulsePalette(
    isDark = true,
    bg = Color(0xFF0A0C0E),
    card = Color(0xFF14181C),
    cardMuted = Color(0xFF1D2228),
    border = Color(0xFF252B33),
    ink = Color(0xFFF3F6F9),
    secondary = Color(0xFF94A0AD),
    tertiary = Color(0xFF64707D),
    accent = Color(0xFF34D399),
    accentSoft = Color(0x2234D399),
    onAccent = Color(0xFF042218),
    amber = Color(0xFFF59E0B),
    amberSoft = Color(0x22F59E0B),
    danger = Color(0xFFF87171),
    dangerSoft = Color(0x22F87171)
)

val LocalPulsePalette = staticCompositionLocalOf { LightPalette }

object PulseType {
    val heroNumber = TextStyle(
        fontSize = 30.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.8).sp,
        fontFeatureSettings = "tnum"
    )
    val metricNumber = TextStyle(
        fontSize = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum"
    )
    val pageTitle = TextStyle(
        fontSize = 26.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp
    )
    val cardTitle = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold
    )
    val body = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp
    )
    val caption = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    )
    val micro = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontFeatureSettings = "tnum"
    )
}

@Composable
fun PhonePulseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val palette = if (darkTheme) DarkPalette else LightPalette
    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.bg,
            onBackground = palette.ink,
            surface = palette.card,
            onSurface = palette.ink,
            surfaceVariant = palette.cardMuted,
            onSurfaceVariant = palette.secondary,
            outline = palette.border,
            error = palette.danger
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.bg,
            onBackground = palette.ink,
            surface = palette.card,
            onSurface = palette.ink,
            surfaceVariant = palette.cardMuted,
            onSurfaceVariant = palette.secondary,
            outline = palette.border,
            error = palette.danger
        )
    }
    CompositionLocalProvider(LocalPulsePalette provides palette) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
