package com.syna.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.syna.app.R
import com.syna.app.data.AccentTheme
import com.syna.app.data.Appearance
import com.syna.app.data.ChatWallpaper
import com.syna.app.data.PatternStyle
import com.syna.app.data.Settings
import com.syna.app.ui.glass.AuroraField
import com.syna.app.ui.glass.GlassAccent
import com.syna.app.ui.glass.GlassAppearance
import com.syna.app.ui.glass.GlassColors
import com.syna.app.ui.glass.GlassCoral
import com.syna.app.ui.glass.GlassShapes
import com.syna.app.ui.glass.GlassTheme
import com.syna.app.ui.glass.GlassType
import com.syna.app.ui.glass.LocalGlassBackdrop
import com.syna.app.ui.glass.LocalGlassColors
import com.syna.app.ui.glass.glassAccentColors
import com.syna.app.ui.glass.glassAccentInk
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

val BadgeGold = Color(0xFFF0B429)
val BadgeBlue = Color(0xFF5AA9FF)
val DangerRed = Color(0xFFE5645C)

val Manrope = FontFamily(
    Font(R.font.manrope_regular, FontWeight.Normal),
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
    Font(R.font.manrope_extrabold, FontWeight.ExtraBold),
)

/**
 * Production colour tokens now follow the v6 Liquid Glass system. Old screens
 * keep using these names, so the whole app adopts the new palette, type and
 * radii without routing every screen through a rewrite.
 */
data class SynaVisuals(
    val accent: Color,
    val onAccent: Color,
    val accentBrush: Brush,
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val raised: Color,
    val outline: Color,
    val text: Color,
    val mutedText: Color,
    val outgoingBubble: Color,
    val outgoingText: Color,
    val incomingBubble: Color,
    val incomingText: Color,
    val danger: Color,
)

private val DefaultAccentBrush = Brush.linearGradient(
    listOf(
        Color(0xFF4DE1FF),
        Color(0xFF7C5CFF),
        Color(0xFFC44BFF),
        Color(0xFFFF4F9A),
        Color(0xFFFF6B5F),
        Color(0xFFFFD08A),
        Color(0xFF7DF9D2),
        Color(0xFF4DE1FF),
    ),
)

val LocalSynaVisuals = staticCompositionLocalOf {
    SynaVisuals(
        accent = GlassCoral,
        onAccent = Color(0xFF111214),
        accentBrush = DefaultAccentBrush,
        dark = true,
        background = Color(0xFF151518),
        surface = Color(0xFF1B1C20),
        raised = Color(0xFF23242A),
        outline = Color.White.copy(alpha = 0.12f),
        text = Color(0xFFF5F5F7),
        mutedText = Color(0xFFF5F5F7).copy(alpha = 0.68f),
        outgoingBubble = Color(0xFFF1EDE4),
        outgoingText = Color(0xFF111214),
        incomingBubble = Color(0xFF17181B),
        incomingText = Color(0xFFF5F5F7),
        danger = Color(0xFFFF827A),
    )
}

// ---------------------------------------------------------------------------
// Settings -> v6 appearance mapping
// ---------------------------------------------------------------------------

fun Appearance.toGlassAppearance(systemDark: Boolean = false): GlassAppearance = when (this) {
    Appearance.SYSTEM -> if (systemDark) GlassAppearance.DEEP_GREY else GlassAppearance.PURE_PAPER
    Appearance.GRAPHITE -> GlassAppearance.DEEP_GREY
    Appearance.PURE_BLACK -> GlassAppearance.PURE_BLACK
    Appearance.PAPER_WHITE -> GlassAppearance.PURE_PAPER
    Appearance.NEBULA_ION -> GlassAppearance.NEBULA_ION
    Appearance.NEBULA_EMBER -> GlassAppearance.NEBULA_EMBER
}

fun GlassAppearance.toAppearance(): Appearance = when (this) {
    GlassAppearance.PURE_BLACK -> Appearance.PURE_BLACK
    GlassAppearance.DEEP_GREY -> Appearance.GRAPHITE
    GlassAppearance.PURE_PAPER -> Appearance.PAPER_WHITE
    GlassAppearance.NEBULA_ION -> Appearance.NEBULA_ION
    GlassAppearance.NEBULA_EMBER -> Appearance.NEBULA_EMBER
}

fun AccentTheme.toGlassAccent(): GlassAccent = when (this) {
    AccentTheme.RAINBOW -> GlassAccent.RAINBOW
    AccentTheme.MONO -> GlassAccent.MONO
    AccentTheme.TEAL, AccentTheme.INDIGO -> GlassAccent.AURORA
    AccentTheme.CORAL, AccentTheme.AMBER -> GlassAccent.EMBER
}

fun GlassAccent.toAccentTheme(): AccentTheme = when (this) {
    GlassAccent.RAINBOW -> AccentTheme.RAINBOW
    GlassAccent.EMBER -> AccentTheme.CORAL
    GlassAccent.AURORA -> AccentTheme.INDIGO
    GlassAccent.MONO -> AccentTheme.MONO
}

private fun synaVisualsFor(colors: GlassColors, accentBrush: Brush): SynaVisuals {
    val onAccent = glassAccentInk(GlassAccent.RAINBOW, colors.isDark)
    return SynaVisuals(
        accent = GlassCoral,
        onAccent = onAccent,
        accentBrush = accentBrush,
        dark = colors.isDark,
        background = colors.canvas,
        surface = colors.surface,
        raised = colors.surfaceRaised,
        outline = if (colors.isDark) {
            Color.White.copy(alpha = 0.12f)
        } else {
            Color.Black.copy(alpha = 0.10f)
        },
        text = colors.ink,
        mutedText = colors.inkSecondary,
        outgoingBubble = colors.bubbleOutgoing,
        outgoingText = colors.bubbleOutgoingInk,
        incomingBubble = colors.bubbleIncoming,
        incomingText = colors.bubbleIncomingInk,
        danger = if (colors.isDark) Color(0xFFFF827A) else Color(0xFFC33F38),
    )
}

@Composable
fun SynaTheme(settings: Settings, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val glassAppearance = settings.appearance.toGlassAppearance(systemDark)
    val glassAccent = settings.accent.toGlassAccent()

    GlassTheme(appearance = glassAppearance, accent = glassAccent) {
        val colors = LocalGlassColors.current
        val accentBrush = remember(glassAccent, colors.isDark) {
            Brush.linearGradient(glassAccentColors(glassAccent, colors.isDark))
        }
        val visuals = remember(colors, accentBrush) {
            synaVisualsFor(colors, accentBrush)
        }
        val primaryInk = glassAccentInk(glassAccent, colors.isDark)
        val scheme = if (colors.isDark) {
            darkColorScheme(
                primary = colors.accent,
                onPrimary = primaryInk,
                primaryContainer = colors.accent.copy(alpha = 0.18f)
                    .compositeOver(colors.surfaceRaised),
                onPrimaryContainer = colors.ink,
                secondary = colors.accent,
                onSecondary = primaryInk,
                background = colors.canvas,
                onBackground = colors.ink,
                surface = colors.surface,
                onSurface = colors.ink,
                surfaceVariant = colors.surfaceRaised,
                onSurfaceVariant = colors.inkSecondary,
                surfaceContainer = colors.surface,
                surfaceContainerHigh = colors.surfaceRaised,
                outline = visuals.outline,
                outlineVariant = visuals.outline.copy(alpha = 0.55f),
                error = DangerRed,
                onError = Color.White,
            )
        } else {
            lightColorScheme(
                primary = colors.accent,
                onPrimary = primaryInk,
                primaryContainer = colors.accent.copy(alpha = 0.13f)
                    .compositeOver(colors.surface),
                onPrimaryContainer = colors.ink,
                secondary = colors.accent,
                onSecondary = primaryInk,
                background = colors.canvas,
                onBackground = colors.ink,
                surface = colors.surface,
                onSurface = colors.ink,
                surfaceVariant = colors.surfaceRaised,
                onSurfaceVariant = colors.inkSecondary,
                surfaceContainer = colors.surface,
                surfaceContainerHigh = colors.surfaceRaised,
                outline = visuals.outline,
                outlineVariant = visuals.outline.copy(alpha = 0.55f),
                error = DangerRed,
                onError = Color.White,
            )
        }
        val density = LocalDensity.current
        val scale = settings.uiScale.coerceIn(0.8f, 1.3f)
        val scaledDensity = remember(density, scale) {
            Density(density.density * scale, density.fontScale)
        }
        CompositionLocalProvider(
            LocalDensity provides scaledDensity,
            LocalSynaVisuals provides visuals,
        ) {
            MaterialTheme(
                colorScheme = scheme,
                typography = SynaV6Typography,
                shapes = GlassShapes,
            ) {
                val canvasColor = colors.canvas
                val backdropOnDraw: ContentDrawScope.() -> Unit = remember(canvasColor) {
                    val block: ContentDrawScope.() -> Unit = {
                        drawRect(canvasColor)
                        drawContent()
                    }
                    block
                }
                val backdrop = rememberLayerBackdrop(onDraw = backdropOnDraw)
                CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(canvasColor),
                    ) {
                        // Only the canvas (and, for custom appearances, the
                        // nebula) is recorded for the glass controls. Content
                        // is drawn above it and never sampled.
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .layerBackdrop(backdrop),
                        ) {
                            if (glassAppearance.isNebula) {
                                AuroraField(
                                    dark = colors.isDark,
                                    intensity = 0.150f,
                                    readability = 0.15f,
                                    warm = glassAppearance == GlassAppearance.NEBULA_EMBER,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        Box(modifier = Modifier.fillMaxSize()) {
                            content()
                        }
                    }
                }
            }
        }
    }
}

private val SynaV6Type = GlassType()

private val SynaV6Typography = Typography(
    displayLarge = SynaV6Type.screenTitle,
    displayMedium = SynaV6Type.screenTitle,
    displaySmall = SynaV6Type.screenTitle,
    headlineLarge = SynaV6Type.screenTitle,
    headlineMedium = SynaV6Type.heading,
    headlineSmall = SynaV6Type.name,
    titleLarge = SynaV6Type.title.copy(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = SynaV6Type.title.copy(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = SynaV6Type.title,
    bodyLarge = SynaV6Type.body.copy(fontSize = 15.5.sp, lineHeight = 22.sp),
    bodyMedium = SynaV6Type.callout.copy(fontSize = 13.5.sp, lineHeight = 19.sp),
    bodySmall = SynaV6Type.subtitle.copy(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = SynaV6Type.button,
    labelMedium = SynaV6Type.value,
    labelSmall = SynaV6Type.caption,
)

@Composable
fun SynaBackdrop(
    pattern: PatternStyle,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // v6 appearances are pure canvases. The legacy pattern layer is kept in
    // Settings for migration compatibility but is intentionally neutralised.
    // The root SynaTheme owns the canvas and any custom nebula field, so this
    // wrapper must stay transparent and let that layer show through.
    Box(modifier = modifier.fillMaxSize()) {
        content()
    }
}

@Composable
fun PatternBackdrop(
    pattern: PatternStyle,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onBackground,
    alphaScale: Float = 1f,
) {
    if (pattern == PatternStyle.NONE) return
    Canvas(modifier = modifier.fillMaxSize()) {
        when (pattern) {
            PatternStyle.DOTS -> {
                val step = 28.dp.toPx()
                val radius = 0.9.dp.toPx()
                var y = step / 2
                while (y < size.height) {
                    var x = step / 2
                    while (x < size.width) {
                        drawCircle(tint.copy(alpha = 0.05f * alphaScale), radius, Offset(x, y))
                        x += step
                    }
                    y += step
                }
            }
            PatternStyle.GRID -> {
                val step = 28.dp.toPx()
                val stroke = 0.65.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    drawLine(tint.copy(alpha = 0.045f * alphaScale), Offset(x, 0f), Offset(x, size.height), stroke)
                    x += step
                }
                var y = 0f
                while (y < size.height) {
                    drawLine(tint.copy(alpha = 0.045f * alphaScale), Offset(0f, y), Offset(size.width, y), stroke)
                    y += step
                }
            }
            PatternStyle.CONTOUR -> {
                val stroke = 0.9.dp.toPx()
                val step = 42.dp.toPx()
                var index = -2
                while (index < 14) {
                    val path = Path()
                    val base = index * step
                    path.moveTo(-20f, base)
                    var x = -20f
                    while (x < size.width + 40f) {
                        val y = base + kotlin.math.sin((x / size.width) * 3.2f * Math.PI.toFloat()) * 16.dp.toPx()
                        path.lineTo(x, y)
                        x += 12f
                    }
                    drawPath(path, tint.copy(alpha = 0.05f * alphaScale), style = Stroke(width = stroke))
                    index += 1
                }
            }
            PatternStyle.NONE -> Unit
        }
    }
}

@Composable
fun WallpaperBackground(
    wallpaper: ChatWallpaper,
    modifier: Modifier = Modifier,
    customPath: String? = null,
    content: @Composable () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val dark = visuals.dark
    val path = customPath?.takeIf { it.isNotBlank() }
    if (path != null) {
        val bitmap = androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(
            initialValue = null,
            path,
        ) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                decodeSampledBitmap(path, 1600, 1600)?.asImageBitmap()
            }
        }
        Box(modifier = modifier.background(visuals.background)) {
            if (bitmap.value != null) {
                Image(
                    bitmap = bitmap.value!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = if (dark) 0.35f else 0.18f)),
                )
            }
            content()
        }
        return
    }
    if (wallpaper == ChatWallpaper.NONE) {
        Box(modifier = modifier) {
            content()
        }
        return
    }
    val colors = wallpaperColors(wallpaper, dark)
    Box(modifier = modifier.background(Brush.verticalGradient(colors))) {
        content()
    }
}

fun wallpaperColors(wallpaper: ChatWallpaper, dark: Boolean): List<Color> = when (wallpaper) {
    ChatWallpaper.NONE -> if (dark) {
        listOf(Color(0xFF151518), Color(0xFF151518))
    } else {
        listOf(Color(0xFFF4F4F5), Color(0xFFF4F4F5))
    }
    ChatWallpaper.WARM -> if (dark) {
        listOf(Color(0xFF191310), Color(0xFF211711))
    } else {
        listOf(Color(0xFFF6EADF), Color(0xFFEEDCCB))
    }
    ChatWallpaper.COOL -> if (dark) {
        listOf(Color(0xFF0D151A), Color(0xFF12222A))
    } else {
        listOf(Color(0xFFE7F0F3), Color(0xFFD8E7EC))
    }
    ChatWallpaper.SAGE -> if (dark) {
        listOf(Color(0xFF101710), Color(0xFF172319))
    } else {
        listOf(Color(0xFFE9F0E3), Color(0xFFD9E5D1))
    }
    ChatWallpaper.MIDNIGHT -> listOf(Color(0xFF121722), Color(0xFF0B0F16))
}

private val avatarGradients = listOf(
    listOf(Color(0xFFE86A5E), Color(0xFFF0A064)),
    listOf(Color(0xFF18A597), Color(0xFF61CFA5)),
    listOf(Color(0xFF6777F2), Color(0xFF9D8CF2)),
    listOf(Color(0xFFD69A38), Color(0xFFE8C46A)),
    listOf(Color(0xFF9A6ED6), Color(0xFFD67FB4)),
    listOf(Color(0xFF3C9D5D), Color(0xFF7CC98B)),
    listOf(Color(0xFFD26A8B), Color(0xFFE8A27F)),
    listOf(Color(0xFF4C8FBF), Color(0xFF78C1D6)),
)

fun gradientForSeed(seed: String): List<Color> {
    val hash = seed.fold(0) { acc, char -> (acc * 31 + char.code) and 0x7fffffff }
    return avatarGradients[(hash % avatarGradients.size).absoluteValue]
}

fun colorForName(seed: String): Color = gradientForSeed(seed).first()

fun scalePreviewLabel(scale: Float): String = "${(scale * 100).roundToInt()}%"
