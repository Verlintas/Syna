package com.syna.app.ui.glass

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
// Liquid Glass v6 — pure backgrounds, flowing rainbow controls
//
// The canvas is a flat, quiet colour. Colour comes from the theme accent on
// interactive controls: a rainbow gradient by default, never a wash behind
// content. The Ion and Ember nebulas remain explicit custom appearances.
// Cal Sans is used for titles, Geist for UI text, Geist Mono only for Syna IDs.
// ---------------------------------------------------------------------------

val GlassCoral = Color(0xFFFF6B5F)
val GlassMint = Color(0xFF7DF9D2)
val GlassCyan = Color(0xFF4DE1FF)

enum class GlassAppearance(
    val label: String,
    val isCustom: Boolean = false,
    val isLight: Boolean = false,
) {
    PURE_BLACK("Pure Black"),
    DEEP_GREY("Deep Grey"),
    PURE_PAPER("Pure Paper", isLight = true),
    NEBULA_ION("Nebula Ion", isCustom = true),
    NEBULA_EMBER("Nebula Ember", isCustom = true),
    ;

    val isNebula: Boolean get() = this == NEBULA_ION || this == NEBULA_EMBER

    companion object {
        val default: GlassAppearance = DEEP_GREY
        val pureOptions: List<GlassAppearance> = listOf(PURE_BLACK, DEEP_GREY, PURE_PAPER)
        val customOptions: List<GlassAppearance> = listOf(NEBULA_ION, NEBULA_EMBER)
    }
}

enum class GlassAccent(val label: String) {
    RAINBOW("Rainbow"),
    EMBER("Ember"),
    AURORA("Aurora"),
    MONO("Mono"),
    ;

    companion object {
        val default: GlassAccent = RAINBOW
        val options: List<GlassAccent> = entries
    }
}

@Immutable
data class GlassColors(
    val isDark: Boolean,
    val appearance: GlassAppearance,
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
    val bubbleIncomingInk: Color,
    val bubbleOutgoingInk: Color,
    val bubbleIncomingMeta: Color,
    val bubbleOutgoingMeta: Color,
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

private fun darkGlassColors(
    appearance: GlassAppearance,
    canvas: Color,
    surface: Color,
    raised: Color,
    sunken: Color,
): GlassColors {
    val ink = Color(0xFFF5F5F7)
    return GlassColors(
        isDark = true,
        appearance = appearance,
        canvas = canvas,
        surface = surface,
        surfaceRaised = raised,
        surfaceSunken = sunken,
        ink = ink,
        inkSecondary = ink.copy(alpha = 0.68f),
        inkTertiary = ink.copy(alpha = 0.46f),
        hairline = Color.White.copy(alpha = 0.07f),
        accent = GlassCoral,
        onAccent = Color(0xFF1A0705),
        accentSoft = Color(0xFF2A1513),
        bubbleIncoming = Color(0xFF17181B),
        bubbleOutgoing = Color(0xFFF1EDE4),
        bubbleIncomingInk = Color(0xFFF5F5F7),
        bubbleOutgoingInk = Color(0xFF111214),
        bubbleIncomingMeta = Color.White.copy(alpha = 0.42f),
        bubbleOutgoingMeta = Color(0xFF111214).copy(alpha = 0.46f),
        bubbleIncomingEdge = Color.White.copy(alpha = 0.065f),
        bubbleOutgoingEdge = Color.Black.copy(alpha = 0.05f),
        avatarFill = raised,
        avatarEdge = Color.White.copy(alpha = 0.08f),
        onlineRingStart = GlassMint,
        onlineRingEnd = GlassCyan,
        glassFill = Color.White.copy(alpha = 0.060f),
        glassFillStrong = Color.White.copy(alpha = 0.095f),
        glassEdge = Color.White.copy(alpha = 0.55f),
        glassShadow = Color.Black.copy(alpha = 0.50f),
        sheet = surface,
        scrim = Color.Black.copy(alpha = 0.55f),
    )
}

private val DeepGreyColors = darkGlassColors(
    appearance = GlassAppearance.DEEP_GREY,
    canvas = Color(0xFF151518),
    surface = Color(0xFF1B1C20),
    raised = Color(0xFF23242A),
    sunken = Color(0xFF101114),
)

private val PureBlackColors = darkGlassColors(
    appearance = GlassAppearance.PURE_BLACK,
    canvas = Color(0xFF050506),
    surface = Color(0xFF121316),
    raised = Color(0xFF1A1B1F),
    sunken = Color(0xFF08080A),
)

private val NebulaIonColors = darkGlassColors(
    appearance = GlassAppearance.NEBULA_ION,
    canvas = Color(0xFF050506),
    surface = Color(0xFF121316),
    raised = Color(0xFF1A1B1F),
    sunken = Color(0xFF08080A),
)

private val NebulaEmberColors = darkGlassColors(
    appearance = GlassAppearance.NEBULA_EMBER,
    canvas = Color(0xFF060505),
    surface = Color(0xFF121316),
    raised = Color(0xFF1A1B1F),
    sunken = Color(0xFF08080A),
)

private val PurePaperColors = GlassColors(
    isDark = false,
    appearance = GlassAppearance.PURE_PAPER,
    canvas = Color(0xFFF4F4F5),
    surface = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFF7F7F8),
    surfaceSunken = Color(0xFFEFEFF2),
    ink = Color(0xFF0B0B0C),
    inkSecondary = Color(0xFF0B0B0C).copy(alpha = 0.66f),
    inkTertiary = Color(0xFF0B0B0C).copy(alpha = 0.48f),
    hairline = Color.Black.copy(alpha = 0.07f),
    accent = GlassCoral,
    onAccent = Color.White,
    accentSoft = Color(0xFFFCE7E3),
    bubbleIncoming = Color(0xFFFFFFFF),
    bubbleOutgoing = Color(0xFF111214),
    bubbleIncomingInk = Color(0xFF111214),
    bubbleOutgoingInk = Color(0xFFF7F7F8),
    bubbleIncomingMeta = Color(0xFF111214).copy(alpha = 0.42f),
    bubbleOutgoingMeta = Color.White.copy(alpha = 0.50f),
    bubbleIncomingEdge = Color.Black.copy(alpha = 0.06f),
    bubbleOutgoingEdge = Color.White.copy(alpha = 0.06f),
    avatarFill = Color(0xFFECECEF),
    avatarEdge = Color.Black.copy(alpha = 0.07f),
    onlineRingStart = Color(0xFF17B394),
    onlineRingEnd = Color(0xFF0B96BF),
    glassFill = Color.White.copy(alpha = 0.42f),
    glassFillStrong = Color.White.copy(alpha = 0.62f),
    glassEdge = Color.White.copy(alpha = 0.95f),
    glassShadow = Color.Black.copy(alpha = 0.18f),
    sheet = Color(0xFFFFFFFF),
    scrim = Color.Black.copy(alpha = 0.22f),
)

fun glassColorsFor(appearance: GlassAppearance): GlassColors = when (appearance) {
    GlassAppearance.PURE_BLACK -> PureBlackColors
    GlassAppearance.DEEP_GREY -> DeepGreyColors
    GlassAppearance.PURE_PAPER -> PurePaperColors
    GlassAppearance.NEBULA_ION -> NebulaIonColors
    GlassAppearance.NEBULA_EMBER -> NebulaEmberColors
}

val LocalGlassColors = staticCompositionLocalOf { DeepGreyColors }
val LocalGlassType = staticCompositionLocalOf { GlassType() }
val LocalGlassIsDark = staticCompositionLocalOf { true }
val LocalGlassAppearance = staticCompositionLocalOf { GlassAppearance.DEEP_GREY }
val LocalGlassAccent = staticCompositionLocalOf { GlassAccent.RAINBOW }

/**
 * The one shared, live backdrop. It records the canvas and, for the custom
 * nebula appearances only, the aurora field. Every glass control refracts that
 * layer instead of the text underneath it. This also keeps the controls
 * siblings of the recorded layer, never descendants.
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
// Type: Cal Sans for display, Geist for UI text, Geist Mono for Syna IDs.
// ---------------------------------------------------------------------------

val CalSans = FontFamily(
    Font(R.font.cal_sans, FontWeight.Normal),
)

val Geist = FontFamily(
    Font(R.font.geist_regular, FontWeight.Normal),
    Font(R.font.geist_medium, FontWeight.Medium),
    Font(R.font.geist_semibold, FontWeight.SemiBold),
    Font(R.font.geist_bold, FontWeight.Bold),
)

val GeistMono = FontFamily(
    Font(R.font.geist_mono_regular, FontWeight.Normal),
    Font(R.font.geist_mono_medium, FontWeight.Medium),
)

@Immutable
data class GlassType(
    val screenTitle: TextStyle = TextStyle(
        fontFamily = CalSans,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.8).sp,
    ),
    val name: TextStyle = TextStyle(
        fontFamily = CalSans,
        fontWeight = FontWeight.Normal,
        fontSize = 23.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.5).sp,
    ),
    val heading: TextStyle = TextStyle(
        fontFamily = CalSans,
        fontWeight = FontWeight.Normal,
        fontSize = 26.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.52).sp,
    ),
    val title: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 15.5.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.12).sp,
    ),
    val label: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 15.5.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.12).sp,
    ),
    val subtitle: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    val body: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    val callout: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    val value: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    val caption: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    ),
    val micro: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.1.sp,
    ),
    val bubble: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.09).sp,
    ),
    val bubbleMeta: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 13.sp,
    ),
    val mono: TextStyle = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = (-0.1).sp,
    ),
    val button: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = (-0.1).sp,
    ),
    val navLabel: TextStyle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 15.sp,
        letterSpacing = (-0.05).sp,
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
    topStart = 20.dp,
    topEnd = 20.dp,
    bottomEnd = 20.dp,
    bottomStart = 7.dp,
)
val GlassBubbleOutgoingShape = RoundedCornerShape(
    topStart = 20.dp,
    topEnd = 20.dp,
    bottomEnd = 7.dp,
    bottomStart = 20.dp,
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
    const val ACCENT_MS = 7000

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
    appearance: GlassAppearance = GlassAppearance.default,
    accent: GlassAccent = GlassAccent.default,
    content: @Composable () -> Unit,
) {
    val colors = remember(appearance) { glassColorsFor(appearance) }
    val type = remember { GlassType() }
    val dark = colors.isDark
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
        LocalGlassAppearance provides appearance,
        LocalGlassAccent provides accent,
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
