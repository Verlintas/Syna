package com.syna.app.ui.glass

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.syna.app.R

// ---------------------------------------------------------------------------
// Liquid Glass v0.2 colour language
//
// The canvas is strictly neutral (pure black, pure white, greys). Colour lives
// inside the glass: translucent fills, a five-stop chromatic rim, and soft
// refracted light. Text colours are tuned for WCAG-comfortable contrast on the
// glass fills rather than for decorative effect.
// ---------------------------------------------------------------------------

val GlassCoral = Color(0xFFFF7D6E)
val GlassPeach = Color(0xFFFFB78C)
val GlassMint = Color(0xFF82E8C2)
val GlassCyan = Color(0xFF83DCF5)
val GlassViolet = Color(0xFFB9A2FF)
val GlassRose = Color(0xFFFF9FC1)

@Immutable
data class GlassColors(
    val isDark: Boolean,
    val canvas: Color,
    val canvasVeil: Color,
    val ink: Color,
    val inkSecondary: Color,
    val inkTertiary: Color,
    val glassFillTop: Color,
    val glassFillBottom: Color,
    val glassEdge: Color,
    val hairline: Color,
    val shadow: Color,
    val scrim: Color,
    val sheet: Color,
    val coral: Color,
    val peach: Color,
    val mint: Color,
    val cyan: Color,
    val violet: Color,
    val rose: Color,
    val success: Color,
    val outgoingTop: Color,
    val outgoingBottom: Color,
    val onLuminous: Color,
    val incomingFill: Color,
    val incomingEdge: Color,
)

private val DarkGlassColors = GlassColors(
    isDark = true,
    canvas = Color(0xFF000000),
    canvasVeil = Color(0xFF08080A),
    ink = Color(0xFFF7F4EF),
    inkSecondary = Color(0xFFB9B4AC),
    inkTertiary = Color(0xFF827D75),
    glassFillTop = Color.White.copy(alpha = 0.105f),
    glassFillBottom = Color.White.copy(alpha = 0.034f),
    glassEdge = Color.White.copy(alpha = 0.15f),
    hairline = Color.White.copy(alpha = 0.085f),
    shadow = Color.Black.copy(alpha = 0.62f),
    scrim = Color.Black.copy(alpha = 0.62f),
    sheet = Color(0xFF121214).copy(alpha = 0.97f),
    coral = GlassCoral,
    peach = GlassPeach,
    mint = GlassMint,
    cyan = GlassCyan,
    violet = GlassViolet,
    rose = GlassRose,
    success = Color(0xFF8BE9B5),
    outgoingTop = Color(0xFFFF8A75),
    outgoingBottom = Color(0xFFFFB98F),
    onLuminous = Color(0xFF2A120C),
    incomingFill = Color.White.copy(alpha = 0.072f),
    incomingEdge = Color.White.copy(alpha = 0.12f),
)

private val LightGlassColors = GlassColors(
    isDark = false,
    canvas = Color(0xFFFFFFFF),
    canvasVeil = Color(0xFFF7F6F3),
    ink = Color(0xFF171512),
    inkSecondary = Color(0xFF5E5A53),
    inkTertiary = Color(0xFF858078),
    glassFillTop = Color.White.copy(alpha = 0.78f),
    glassFillBottom = Color.White.copy(alpha = 0.52f),
    glassEdge = Color.White.copy(alpha = 0.92f),
    hairline = Color(0xFF171512).copy(alpha = 0.08f),
    shadow = Color(0xFF2B231A).copy(alpha = 0.18f),
    scrim = Color(0xFF171512).copy(alpha = 0.32f),
    sheet = Color(0xFFFCFBF9).copy(alpha = 0.98f),
    coral = Color(0xFFE96151),
    peach = Color(0xFFF19A61),
    mint = Color(0xFF2FAF83),
    cyan = Color(0xFF2E96BE),
    violet = Color(0xFF8063E4),
    rose = Color(0xFFD95B8E),
    success = Color(0xFF1F7F5A),
    outgoingTop = Color(0xFFFFC1A2),
    outgoingBottom = Color(0xFFFF987F),
    onLuminous = Color(0xFF2A120C),
    incomingFill = Color.White.copy(alpha = 0.66f),
    incomingEdge = Color.White.copy(alpha = 0.9f),
)

fun glassColorsFor(dark: Boolean): GlassColors = if (dark) DarkGlassColors else LightGlassColors

val LocalGlassColors = staticCompositionLocalOf { DarkGlassColors }
val LocalGlassType = staticCompositionLocalOf { GlassType() }
val LocalGlassIsDark = staticCompositionLocalOf { true }

/** True when the user is running a large font setting; used for layout choices. */
@Composable
fun isLargeGlassFont(threshold: Float = 1.45f): Boolean =
    androidx.compose.ui.platform.LocalDensity.current.fontScale >= threshold

/**
 * Display type is already oversized, so it scales to at most 1.4x while body
 * copy continues to honour the full system scale (including 200%).
 */
@Composable
fun glassDisplaySp(base: Float, maxScale: Float = 1.4f): androidx.compose.ui.unit.TextUnit {
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(0.01f)
    return (base * minOf(fontScale, maxScale) / fontScale).sp
}

// ---------------------------------------------------------------------------
// Type: Instrument Serif for display, Instrument Sans for everything else.
// ---------------------------------------------------------------------------

val InstrumentSerif = FontFamily(
    Font(R.font.instrument_serif_regular, FontWeight.Normal, FontStyle.Normal),
    Font(R.font.instrument_serif_italic, FontWeight.Normal, FontStyle.Italic),
)

val InstrumentSans = FontFamily(
    Font(R.font.instrument_sans_regular, FontWeight.Normal),
    Font(R.font.instrument_sans_medium, FontWeight.Medium),
    Font(R.font.instrument_sans_semibold, FontWeight.SemiBold),
    Font(R.font.instrument_sans_bold, FontWeight.Bold),
)

@Immutable
data class GlassType(
    val display: TextStyle = TextStyle(
        fontFamily = InstrumentSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 56.sp,
        lineHeight = 58.sp,
        letterSpacing = (-1.5).sp,
    ),
    val displayMedium: TextStyle = TextStyle(
        fontFamily = InstrumentSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 42.sp,
        lineHeight = 45.sp,
        letterSpacing = (-1).sp,
    ),
    val displaySmall: TextStyle = TextStyle(
        fontFamily = InstrumentSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp,
    ),
    val name: TextStyle = TextStyle(
        fontFamily = InstrumentSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.7).sp,
    ),
    val heading: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.25).sp,
    ),
    val title: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.5.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp,
    ),
    val subtitle: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 19.sp,
    ),
    val body: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    val callout: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    val caption: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.1.sp,
    ),
    val micro: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.4.sp,
    ),
    val overline: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 1.8.sp,
    ),
    val bubble: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.Normal,
        fontSize = 15.5.sp,
        lineHeight = 21.5.sp,
        letterSpacing = 0.02.sp,
    ),
    val bubbleMeta: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.2.sp,
    ),
    val button: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.15.sp,
    ),
    val navLabel: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.45.sp,
    ),
)

private val materialTypography = Typography(
    displayLarge = GlassType().display,
    displayMedium = GlassType().displayMedium,
    displaySmall = GlassType().displaySmall,
    headlineLarge = GlassType().heading,
    headlineMedium = GlassType().heading,
    headlineSmall = GlassType().title,
    titleLarge = GlassType().title,
    titleMedium = GlassType().title,
    titleSmall = GlassType().subtitle,
    bodyLarge = GlassType().body,
    bodyMedium = GlassType().callout,
    bodySmall = GlassType().caption,
    labelLarge = GlassType().button,
    labelMedium = GlassType().caption,
    labelSmall = GlassType().micro,
)

// ---------------------------------------------------------------------------
// Shapes and motion tokens
// ---------------------------------------------------------------------------

val GlassShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(18.dp),
    medium = RoundedCornerShape(24.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

val GlassCardShape = RoundedCornerShape(28.dp)
val GlassLargeShape = RoundedCornerShape(32.dp)
val GlassSmallShape = RoundedCornerShape(22.dp)
val GlassSheetShape = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp)
val GlassPillShape = CircleShape
val GlassBubbleIncomingShape = RoundedCornerShape(
    topStart = 24.dp,
    topEnd = 24.dp,
    bottomEnd = 24.dp,
    bottomStart = 9.dp,
)
val GlassBubbleOutgoingShape = RoundedCornerShape(
    topStart = 24.dp,
    topEnd = 24.dp,
    bottomEnd = 9.dp,
    bottomStart = 24.dp,
)

/**
 * Motion is deliberately spring-led. The numbers are shared so every surface
 * settles with the same weight; retuning the prototype happens here.
 */
object GlassMotion {
    const val MICRO_MS = 120
    const val STANDARD_MS = 240
    const val SCREEN_MS = 340

    val ComfortableEase = CubicBezierEasing(0.22f, 0.9f, 0.24f, 1f)
    val ExitEase = CubicBezierEasing(0.4f, 0f, 0.7f, 0.2f)

    val Press = spring<Float>(
        dampingRatio = 0.5f,
        stiffness = 1100f,
        visibilityThreshold = 0.001f,
    )
    val Release = spring<Float>(
        dampingRatio = 0.68f,
        stiffness = 620f,
        visibilityThreshold = 0.001f,
    )
    val Settle = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 480f,
    )
    val Lens = spring<androidx.compose.ui.unit.Dp>(
        dampingRatio = 0.74f,
        stiffness = 420f,
    )
    val Entry = spring<Float>(
        dampingRatio = 0.86f,
        stiffness = 360f,
    )
    val FadeIn = tween<Float>(STANDARD_MS, easing = ComfortableEase)
    val FadeOut = tween<Float>(MICRO_MS + 60, easing = ExitEase)
    val ScreenIn = tween<Float>(SCREEN_MS, easing = ComfortableEase)
}

// ---------------------------------------------------------------------------
// Root theme
// ---------------------------------------------------------------------------

@Composable
fun GlassTheme(
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = remember(dark) { if (dark) DarkGlassColors else LightGlassColors }
    val type = remember { GlassType() }
    val view = LocalView.current

    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findGlassActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    val materialScheme = remember(colors) {
        if (colors.isDark) {
            darkColorScheme(
                primary = colors.coral,
                onPrimary = colors.onLuminous,
                secondary = colors.cyan,
                background = colors.canvas,
                onBackground = colors.ink,
                surface = colors.sheet,
                onSurface = colors.ink,
                surfaceVariant = colors.canvasVeil,
                onSurfaceVariant = colors.inkSecondary,
                outline = colors.hairline,
            )
        } else {
            lightColorScheme(
                primary = colors.coral,
                onPrimary = colors.onLuminous,
                secondary = colors.cyan,
                background = colors.canvas,
                onBackground = colors.ink,
                surface = colors.sheet,
                onSurface = colors.ink,
                surfaceVariant = colors.canvasVeil,
                onSurfaceVariant = colors.inkSecondary,
                outline = colors.hairline,
            )
        }
    }

    CompositionLocalProvider(
        LocalGlassColors provides colors,
        LocalGlassType provides type,
        LocalGlassIsDark provides dark,
    ) {
        MaterialTheme(
            colorScheme = materialScheme,
            typography = materialTypography,
            shapes = GlassShapes,
            content = content,
        )
    }
}

private tailrec fun Context.findGlassActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findGlassActivity()
    else -> null
}
