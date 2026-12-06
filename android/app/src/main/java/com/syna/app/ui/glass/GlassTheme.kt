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
// Liquid Glass v0.2.1 — optical material, neutral canvas
//
// There is exactly one chromatic accent (coral). Everything else is black,
// white or grey. Glass gets its colour from the content behind it, not from
// painted gradients. Instrument Serif is reserved for the Chats masthead;
// Instrument Sans carries every other piece of text.
// ---------------------------------------------------------------------------

val GlassCoral = Color(0xFFFF7A68)

@Immutable
data class GlassColors(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val surfaceSunken: Color,
    val ink: Color,
    val inkSecondary: Color,
    val inkTertiary: Color,
    val hairline: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val bubbleIncoming: Color,
    val bubbleOutgoing: Color,
    val bubbleOutgoingEdge: Color,
    val avatarFill: Color,
    val avatarEdge: Color,
    val glassFill: Color,
    val glassFillStrong: Color,
    val glassSheet: Color,
    val glassEdge: Color,
    val glassShadow: Color,
    val glassLens: Color,
    val glassLensEdge: Color,
    val scrim: Color,
)

private val DarkGlassColors = GlassColors(
    isDark = true,
    canvas = Color(0xFF000000),
    surface = Color(0xFF0C0C0D),
    surfaceRaised = Color(0xFF161617),
    surfaceSunken = Color(0xFF070708),
    ink = Color(0xFFF4F2EE),
    inkSecondary = Color(0xFFA8A49D),
    inkTertiary = Color(0xFF74716B),
    hairline = Color.White.copy(alpha = 0.09f),
    accent = GlassCoral,
    onAccent = Color(0xFF2A0C07),
    accentSoft = Color(0xFF2A1613),
    bubbleIncoming = Color(0xFF151516),
    bubbleOutgoing = Color(0xFF2B1714),
    bubbleOutgoingEdge = GlassCoral.copy(alpha = 0.20f),
    avatarFill = Color(0xFF1D1D1E),
    avatarEdge = Color.White.copy(alpha = 0.10f),
    glassFill = Color.White.copy(alpha = 0.075f),
    glassFillStrong = Color.White.copy(alpha = 0.115f),
    glassSheet = Color(0xFF141414).copy(alpha = 0.72f),
    glassEdge = Color.White.copy(alpha = 0.72f),
    glassShadow = Color.Black.copy(alpha = 0.55f),
    glassLens = Color.White.copy(alpha = 0.085f),
    glassLensEdge = Color.White.copy(alpha = 0.14f),
    scrim = Color.Black.copy(alpha = 0.56f),
)

private val LightGlassColors = GlassColors(
    isDark = false,
    canvas = Color(0xFFFFFFFF),
    surface = Color(0xFFF6F5F2),
    surfaceRaised = Color(0xFFEFEDE9),
    surfaceSunken = Color(0xFFFBFAF8),
    ink = Color(0xFF141311),
    inkSecondary = Color(0xFF5F5B55),
    inkTertiary = Color(0xFF8B867F),
    hairline = Color(0xFF141311).copy(alpha = 0.10f),
    accent = Color(0xFFD94B3A),
    onAccent = Color(0xFFFFFFFF),
    accentSoft = Color(0xFFFBE7E3),
    bubbleIncoming = Color(0xFFF2F0EC),
    bubbleOutgoing = Color(0xFFFFE6E0),
    bubbleOutgoingEdge = Color(0xFFD94B3A).copy(alpha = 0.16f),
    avatarFill = Color(0xFFEAE7E2),
    avatarEdge = Color.Black.copy(alpha = 0.08f),
    glassFill = Color.White.copy(alpha = 0.58f),
    glassFillStrong = Color.White.copy(alpha = 0.70f),
    glassSheet = Color.White.copy(alpha = 0.84f),
    glassEdge = Color.White.copy(alpha = 0.92f),
    glassShadow = Color.Black.copy(alpha = 0.16f),
    glassLens = Color.Black.copy(alpha = 0.055f),
    glassLensEdge = Color.Black.copy(alpha = 0.07f),
    scrim = Color.Black.copy(alpha = 0.26f),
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
 * Display type is already oversized, so it scales to at most 1.35x while body
 * copy continues to honour the full system scale (including 200%).
 */
@Composable
fun glassDisplaySp(base: Float, maxScale: Float = 1.35f): androidx.compose.ui.unit.TextUnit {
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(0.01f)
    return (base * minOf(fontScale, maxScale) / fontScale).sp
}

// ---------------------------------------------------------------------------
// Type: Instrument Serif for the Chats masthead, Instrument Sans everywhere.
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
    val masthead: TextStyle = TextStyle(
        fontFamily = InstrumentSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 54.sp,
        lineHeight = 57.sp,
        letterSpacing = (-1.2).sp,
    ),
    val screenTitle: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 32.sp,
        lineHeight = 37.sp,
        letterSpacing = (-0.7).sp,
    ),
    val name: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 27.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
    ),
    val heading: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    val title: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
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
        letterSpacing = 0.3.sp,
    ),
    val overline: TextStyle = TextStyle(
        fontFamily = InstrumentSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 1.6.sp,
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
        fontSize = 10.5.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.35.sp,
    ),
)

private val materialTypography = Typography(
    displayLarge = GlassType().masthead,
    displayMedium = GlassType().screenTitle,
    displaySmall = GlassType().screenTitle,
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
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

val GlassCardShape = RoundedCornerShape(22.dp)
val GlassLargeShape = RoundedCornerShape(26.dp)
val GlassNavShape = CircleShape
val GlassComposerShape = RoundedCornerShape(28.dp)
val GlassSheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
val GlassBubbleIncomingShape = RoundedCornerShape(
    topStart = 19.dp,
    topEnd = 19.dp,
    bottomEnd = 19.dp,
    bottomStart = 7.dp,
)
val GlassBubbleOutgoingShape = RoundedCornerShape(
    topStart = 19.dp,
    topEnd = 19.dp,
    bottomEnd = 7.dp,
    bottomStart = 19.dp,
)

/**
 * Motion is spring-led but restrained. Floating controls settle with weight;
 * lists and text do not bounce.
 */
object GlassMotion {
    const val MICRO_MS = 120
    const val STANDARD_MS = 240
    const val SCREEN_MS = 320

    val ComfortableEase = CubicBezierEasing(0.22f, 0.9f, 0.24f, 1f)
    val ExitEase = CubicBezierEasing(0.4f, 0f, 0.7f, 0.2f)

    val Press = spring<Float>(
        dampingRatio = 0.52f,
        stiffness = 1100f,
        visibilityThreshold = 0.001f,
    )
    val Release = spring<Float>(
        dampingRatio = 0.72f,
        stiffness = 620f,
        visibilityThreshold = 0.001f,
    )
    val Settle = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 480f,
    )
    val Lens = spring<androidx.compose.ui.unit.Dp>(
        dampingRatio = 0.78f,
        stiffness = 420f,
    )
    val SheetIn = spring<Float>(
        dampingRatio = 0.82f,
        stiffness = 320f,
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
                primary = colors.accent,
                onPrimary = colors.onAccent,
                background = colors.canvas,
                onBackground = colors.ink,
                surface = colors.surface,
                onSurface = colors.ink,
                surfaceVariant = colors.surfaceRaised,
                onSurfaceVariant = colors.inkSecondary,
                outline = colors.hairline,
            )
        } else {
            lightColorScheme(
                primary = colors.accent,
                onPrimary = colors.onAccent,
                background = colors.canvas,
                onBackground = colors.ink,
                surface = colors.surface,
                onSurface = colors.ink,
                surfaceVariant = colors.surfaceRaised,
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
