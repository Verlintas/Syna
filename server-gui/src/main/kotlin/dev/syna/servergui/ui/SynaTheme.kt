package dev.syna.servergui.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape

/**
 * Warm near-black surfaces with Coral, Gold, and Blue accents.
 *
 * Small-text contrast on Surface (#1B1715) / Background (#12100F), WCAG 2.x:
 * Text 15.3:1 / 16.3:1, Muted 6.5:1 / 6.9:1, Faint 5.2:1 / 5.5:1 (4.7:1 on raised
 * surfaces). Faint stays below Muted so metadata remains quieter while still passing AA.
 */
object SynaColors {
    val Background = Color(0xFF12100F)
    val BackgroundDeep = Color(0xFF0E0C0B)
    val Surface = Color(0xFF1B1715)
    val SurfaceRaised = Color(0xFF241F1C)
    val Border = Color(0xFF342C28)
    val BorderStrong = Color(0xFF463B35)
    val Text = Color(0xFFF3EDE7)
    val Muted = Color(0xFFA69A91)
    val Faint = Color(0xFF95887F)
    val Coral = Color(0xFFE8665B)
    val CoralBright = Color(0xFFFF7B6F)
    val OnCoral = Color(0xFF1B0D0B)
    val Gold = Color(0xFFF0B429)
    val Blue = Color(0xFF5AA9FF)
    /** Keyboard focus ring: 7.25:1 on Surface and 7.73:1 on Background (AA non-text). */
    val FocusRing = Color(0xFF5AA9FF)
    val Green = Color(0xFF69CFA0)
    val Danger = Color(0xFFFF6B62)
}

private val SynaColorScheme = darkColorScheme(
    primary = SynaColors.Coral,
    onPrimary = SynaColors.OnCoral,
    primaryContainer = Color(0xFF3A1E1A),
    onPrimaryContainer = Color(0xFFFFDAD4),
    secondary = SynaColors.Gold,
    onSecondary = Color(0xFF211600),
    tertiary = SynaColors.Blue,
    onTertiary = Color(0xFF071827),
    background = SynaColors.Background,
    onBackground = SynaColors.Text,
    surface = SynaColors.Surface,
    onSurface = SynaColors.Text,
    surfaceVariant = SynaColors.SurfaceRaised,
    onSurfaceVariant = SynaColors.Muted,
    surfaceContainer = SynaColors.Surface,
    surfaceContainerHigh = SynaColors.SurfaceRaised,
    surfaceContainerLow = SynaColors.Background,
    outline = SynaColors.Border,
    outlineVariant = SynaColors.Border.copy(alpha = 0.6f),
    error = SynaColors.Danger,
    onError = Color(0xFF2B0D0B),
    scrim = Color.Black,
)

private val SynaTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.ExtraBold, fontSize = 46.sp, lineHeight = 52.sp, letterSpacing = (-1.2).sp),
    displayMedium = TextStyle(fontWeight = FontWeight.ExtraBold, fontSize = 38.sp, lineHeight = 45.sp, letterSpacing = (-0.8).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 37.sp, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 31.sp, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 27.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 21.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 10.sp, lineHeight = 14.sp, letterSpacing = 1.1.sp),
)

private val SynaShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

@Composable
fun SynaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SynaColorScheme,
        typography = SynaTypography,
        shapes = SynaShapes,
        content = content,
    )
}
