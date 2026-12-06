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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.kyant.backdrop.Backdrop
import com.syna.app.R

// ---------------------------------------------------------------------------
// Liquid Glass v3 — glass controls over a living light field
//
// The canvas is near-black or pearl grey. A single AGSL aurora field supplies
// all colour and light; the app itself uses one coral accent. Glass is reserved
// for interactive controls, never for rows, bubbles or settings. Space Grotesk
// is used for titles and labels, Instrument Sans for body copy.
// ---------------------------------------------------------------------------

val GlassCoral = Color(0xFFFF6B5F)
val GlassMint = Color(0xFF5EF2C4)
val GlassCyan = Color(0xFF4DE1FF)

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
    val bubbleIncomingEdge: Color,
    val bubbleOutgoingEdge: Color,
    val avatarFill: Color,
    val avatarEdge: Color,
    val onlineRingStart: Color,
    val onlineRingEnd: Color,
    val glassFill: Color,
    val glassFillStrong: Color,
    val glassEdge: Color,
    val glassShadow: Color,
    val sheet: Color,
    val scrim: Color,
)

private val DarkGlassColors = GlassColors(
    isDark = true,
    canvas = Color(0xFF050506),
    surface = Color(0xFF0F0F11),
    surfaceRaised = Color(0xFF161619),
    surfaceSunken = Color(0xFF08080A),
    ink = Color(0xFFF5F5F7),
    inkSecondary = Color(0xFFA2A2AA),
    inkTertiary = Color(0xFF7A7A84),
    hairline = Color.White.copy(alpha = 0.07f),
    accent = GlassCoral,
    onAccent = Color(0xFF1A0705),
    accentSoft = Color(0xFF2A1513),
    bubbleIncoming = Color(0xFF141417),
    bubbleOutgoing = Color(0xFF2A1614),
    bubbleIncomingEdge = Color.White.copy(alpha = 0.055f),
    bubbleOutgoingEdge = GlassCoral.copy(alpha = 0.18f),
    avatarFill = Color(0xFF1B1B1E),
    avatarEdge = Color.White.copy(alpha = 0.08f),
    onlineRingStart = GlassMint,
    onlineRingEnd = GlassCyan,
    glassFill = Color.White.copy(alpha = 0.060f),
    glassFillStrong = Color.White.copy(alpha = 0.100f),
    glassEdge = Color.White.copy(alpha = 0.55f),
    glassShadow = Color.Black.copy(alpha = 0.50f),
    sheet = Color(0xFF121214),
    scrim = Color.Black.copy(alpha = 0.55f),
)

private val LightGlassColors = GlassColors(
    isDark = false,
    canvas = Color(0xFFF7F7F8),
    surface = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFF0F0F2),
    surfaceSunken = Color(0xFFFAFAFB),
    ink = Color(0xFF111113),
    inkSecondary = Color(0xFF5D5D66),
    inkTertiary = Color(0xFF6F6F78),
    hairline = Color(0xFF111113).copy(alpha = 0.08f),
    accent = Color(0xFFD94B3A),
    onAccent = Color.White,
    accentSoft = Color(0xFFFCE7E3),
    bubbleIncoming = Color(0xFFEFEFF2),
    bubbleOutgoing = Color(0xFFFFE7E2),
    bubbleIncomingEdge = Color.Black.copy(alpha = 0.045f),
    bubbleOutgoingEdge = Color(0xFFD94B3A).copy(alpha = 0.14f),
    avatarFill = Color(0xFFECECEF),
    avatarEdge = Color.Black.copy(alpha = 0.07f),
    onlineRingStart = Color(0xFF21B894),
    onlineRingEnd = Color(0xFF1E9FC4),
    glassFill = Color(0xFFDDE3E8).copy(alpha = 0.30f),
    glassFillStrong = Color(0xFFD7DEE5).copy(alpha = 0.46f),
    glassEdge = Color.White.copy(alpha = 0.92f),
    glassShadow = Color.Black.copy(alpha = 0.18f),
    sheet = Color(0xFFFBFBFC),
    scrim = Color.Black.copy(alpha = 0.22f),
)

fun glassColorsFor(dark: Boolean): GlassColors = if (dark) DarkGlassColors else LightGlassColors

val LocalGlassColors = staticCompositionLocalOf { DarkGlassColors }
val LocalGlassType = staticCompositionLocalOf { GlassType() }
val LocalGlassIsDark = staticCompositionLocalOf { true }

/**
 * The one shared, live backdrop. It records the aurora field only, so every
 * glass control refracts light instead of the text underneath it. This also
 * keeps the controls siblings of the recorded layer, never descendants.
 */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** True when the user is running a large font setting; used for layout choices. */
@Composable
fun isLargeGlassFont(threshold: Float = 1.45f): Boolean =
    LocalDensity.current.fontScale >= threshold

/**
 * Screen titles are already large, so they scale to at most 1.5x. Body copy,
 * labels and buttons continue to honour the full system scale (up to 200%).
 */
@Composable
fun glassDisplaySp(base: Float, maxScale: Float = 1.5f): androidx.compose.ui.unit.TextUnit {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(0.01f)
    return (base * minOf(fontScale, maxScale) / fontScale).sp
}

/** Touch targets grow with the font setting, but never below 48dp. */
@Composable
fun glassControlScale(): Float = LocalDensity.current.fontScale.coerceIn(1f, 1.3f)

// ---------------------------------------------------------------------------
// Type: Space Grotesk for titles/labels, Instrument Sans for body.
// ---------------------------------------------------------------------------

val SpaceGrotesk = FontFamily(
    Font(R.font.space_grotesk_regular, FontWeight.Normal),
    Font(R.font.space_grotesk_medium, FontWeight.Medium),
    Font(R.font.space_grotesk_semibold, FontWeight.SemiBold),
    Font(R.font.space_grotesk_bold, FontWeight.Bold),
)

val InstrumentSans = FontFamily(
    Font(R.font.instrument_sans_regular, FontWeight.Normal),
    Font(R.font.instrument_sans_medium, FontWeight.Medium),
    Font(R.font.instrument_sans_semibold, FontWeight.SemiBold),
    Font(R.font.instrument_sans_bold, FontWeight.Bold),
)

@Immutable
data class GlassType(
    val screenTitle: TextStyle = TextStyle(
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.9).sp,
    ),
    val name: TextStyle = TextStyle(
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.5).sp,
    ),
    val heading: TextStyle = TextStyle(
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.3).sp,
    ),
    val title: TextStyle = TextStyle(
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.15).sp,
    ),
    val label: TextStyle = TextStyle(
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 19.sp,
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
        letterSpacing = 0.05.sp,
    ),
    val micro: TextStyle = TextStyle(
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.25.sp,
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
        letterSpacing = 0.15.sp,
    ),
    val button: TextStyle = TextStyle(
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),
    val navLabel: TextStyle = TextStyle(
        fontFamily = SpaceGrotesk,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 12.sp,
        letterSpacing = 0.2.sp,
    ),
)

private val materialTypography = Typography(
    displayLarge = GlassType().screenTitle,
    displayMedium = GlassType().screenTitle,
    displaySmall = GlassType().screenTitle,
    headlineLarge = GlassType().heading,
    headlineMedium = GlassType().heading,
    headlineSmall = GlassType().title,
    titleLarge = GlassType().name,
    titleMedium = GlassType().title,
    titleSmall = GlassType().label,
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
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

val GlassPanelShape = RoundedCornerShape(20.dp)
val GlassLargeShape = RoundedCornerShape(26.dp)
val GlassNavShape = CircleShape
val GlassComposerShape = RoundedCornerShape(28.dp)
val GlassSheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
val GlassBubbleIncomingShape = RoundedCornerShape(
    topStart = 18.dp,
    topEnd = 18.dp,
    bottomEnd = 18.dp,
    bottomStart = 6.dp,
)
val GlassBubbleOutgoingShape = RoundedCornerShape(
    topStart = 18.dp,
    topEnd = 18.dp,
    bottomEnd = 6.dp,
    bottomStart = 18.dp,
)

/**
 * Motion is spring-led but restrained. Floating controls settle with weight;
 * lists and text do not bounce.
 */
object GlassMotion {
    const val MICRO_MS = 120
    const val STANDARD_MS = 240
    const val SCREEN_MS = 320
    const val HALO_MS = 3600

    val ComfortableEase = CubicBezierEasing(0.22f, 0.9f, 0.24f, 1f)
    val ExitEase = CubicBezierEasing(0.4f, 0f, 0.7f, 0.2f)

    val Press = spring<Float>(
        dampingRatio = 0.55f,
        stiffness = 1100f,
        visibilityThreshold = 0.001f,
    )
    val Release = spring<Float>(
        dampingRatio = 0.76f,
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
