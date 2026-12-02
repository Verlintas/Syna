package com.syna.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.syna.app.R
import com.syna.app.data.AccentTheme
import com.syna.app.data.Appearance
import com.syna.app.data.ChatWallpaper
import com.syna.app.data.PatternStyle
import com.syna.app.data.Settings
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

data class SynaVisuals(
    val accent: Color,
    val onAccent: Color,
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

val LocalSynaVisuals = staticCompositionLocalOf {
    SynaVisuals(
        accent = Color(0xFFD9544B),
        onAccent = Color.White,
        dark = false,
        background = Color(0xFFF4F1EB),
        surface = Color(0xFFFCFAF6),
        raised = Color(0xFFEDE8E0),
        outline = Color(0xFFDDD5CA),
        text = Color(0xFF1A1815),
        mutedText = Color(0xFF756F67),
        outgoingBubble = Color(0xFFF8DCD7),
        outgoingText = Color(0xFF1A1815),
        incomingBubble = Color.White,
        incomingText = Color(0xFF1A1815),
        danger = DangerRed,
    )
}

private fun accentFor(theme: AccentTheme, dark: Boolean): Color = when (theme) {
    AccentTheme.CORAL -> if (dark) Color(0xFFFF7B6F) else Color(0xFFD9544B)
    AccentTheme.TEAL -> if (dark) Color(0xFF2FD3C6) else Color(0xFF0B8F88)
    AccentTheme.INDIGO -> if (dark) Color(0xFF93A0FF) else Color(0xFF4E5FE8)
    AccentTheme.AMBER -> if (dark) Color(0xFFF2BE4A) else Color(0xFFA96F08)
}

private fun onAccentFor(theme: AccentTheme, dark: Boolean): Color = when {
    dark && theme == AccentTheme.INDIGO -> Color(0xFF0D1020)
    dark -> Color(0xFF171210)
    else -> Color.White
}

private data class Surfaces(
    val background: Color,
    val surface: Color,
    val raised: Color,
    val outline: Color,
    val text: Color,
    val muted: Color,
)

private fun isDark(appearance: Appearance, systemDark: Boolean): Boolean = when (appearance) {
    Appearance.SYSTEM -> systemDark
    Appearance.GRAPHITE, Appearance.PURE_BLACK -> true
    Appearance.PAPER_WHITE -> false
}

private fun surfacesFor(appearance: Appearance, systemDark: Boolean): Surfaces = when {
    appearance == Appearance.PURE_BLACK -> Surfaces(
        background = Color(0xFF000000),
        surface = Color(0xFF0B0B0D),
        raised = Color(0xFF151517),
        outline = Color(0xFF262629),
        text = Color(0xFFF4F1ED),
        muted = Color(0xFF8C8883),
    )
    appearance == Appearance.GRAPHITE -> Surfaces(
        background = Color(0xFF0D0E11),
        surface = Color(0xFF16181C),
        raised = Color(0xFF1F2228),
        outline = Color(0xFF2C3038),
        text = Color(0xFFF2EFEA),
        muted = Color(0xFF928D86),
    )
    isDark(appearance, systemDark) -> Surfaces(
        background = Color(0xFF0A0A0C),
        surface = Color(0xFF131316),
        raised = Color(0xFF1B1B1F),
        outline = Color(0xFF26262B),
        text = Color(0xFFF3F0EB),
        muted = Color(0xFF8F8A84),
    )
    appearance == Appearance.PAPER_WHITE -> Surfaces(
        background = Color(0xFFFAF7F1),
        surface = Color(0xFFFFFEFB),
        raised = Color(0xFFF0EAE0),
        outline = Color(0xFFE1D8CC),
        text = Color(0xFF191713),
        muted = Color(0xFF726B63),
    )
    else -> Surfaces(
        background = Color(0xFFF4F1EB),
        surface = Color(0xFFFCFAF6),
        raised = Color(0xFFEDE8E0),
        outline = Color(0xFFDDD5CA),
        text = Color(0xFF1A1815),
        muted = Color(0xFF726B63),
    )
}

@Composable
fun SynaTheme(settings: Settings, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val appearance = settings.appearance
    val dark = isDark(appearance, systemDark)
    val surfaces = surfacesFor(appearance, systemDark)
    val accent = accentFor(settings.accent, dark)
    val onAccent = onAccentFor(settings.accent, dark)
    val outgoingBubble = if (dark) {
        accent.copy(alpha = 0.22f).compositeOver(surfaces.raised)
    } else {
        accent.copy(alpha = 0.14f).compositeOver(surfaces.surface)
    }
    val scheme = if (dark) {
        darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.18f),
            onPrimaryContainer = surfaces.text,
            secondary = accent,
            onSecondary = onAccent,
            background = surfaces.background,
            onBackground = surfaces.text,
            surface = surfaces.surface,
            onSurface = surfaces.text,
            surfaceVariant = surfaces.raised,
            onSurfaceVariant = surfaces.muted,
            surfaceContainer = surfaces.surface,
            surfaceContainerHigh = surfaces.raised,
            outline = surfaces.outline,
            outlineVariant = surfaces.outline.copy(alpha = 0.55f),
            error = DangerRed,
            onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.13f),
            onPrimaryContainer = surfaces.text,
            secondary = accent,
            onSecondary = onAccent,
            background = surfaces.background,
            onBackground = surfaces.text,
            surface = surfaces.surface,
            onSurface = surfaces.text,
            surfaceVariant = surfaces.raised,
            onSurfaceVariant = surfaces.muted,
            surfaceContainer = surfaces.surface,
            surfaceContainerHigh = surfaces.raised,
            outline = surfaces.outline,
            outlineVariant = surfaces.outline.copy(alpha = 0.55f),
            error = DangerRed,
            onError = Color.White,
        )
    }
    val visuals = SynaVisuals(
        accent = accent,
        onAccent = onAccent,
        dark = dark,
        background = surfaces.background,
        surface = surfaces.surface,
        raised = surfaces.raised,
        outline = surfaces.outline,
        text = surfaces.text,
        mutedText = surfaces.muted,
        outgoingBubble = outgoingBubble,
        outgoingText = surfaces.text,
        incomingBubble = if (dark) surfaces.raised else Color.White,
        incomingText = surfaces.text,
        danger = if (dark) Color(0xFFFF827A) else Color(0xFFC33F38),
    )
    val density = LocalDensity.current
    val scale = settings.uiScale.coerceIn(0.8f, 1.3f)
    val scaledDensity = Density(density.density * scale, density.fontScale)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalSynaVisuals provides visuals,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = SynaTypography,
            shapes = SynaShapes,
            content = content,
        )
    }
}

private val SynaTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 38.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.9).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.Bold,
        fontSize = 31.sp,
        lineHeight = 37.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = Manrope,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.7.sp,
    ),
)

private val SynaShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(30.dp),
)

@Composable
fun SynaBackdrop(
    pattern: PatternStyle,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(visuals.background),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val glow = Brush.radialGradient(
                colors = listOf(
                    visuals.accent.copy(alpha = if (visuals.dark) 0.10f else 0.08f),
                    Color.Transparent,
                ),
                center = Offset(size.width * 0.82f, size.height * 0.02f),
                radius = size.width * 1.05f,
            )
            drawRect(glow)
        }
        PatternBackdrop(
            pattern = pattern,
            tint = if (visuals.dark) Color.White else Color.Black,
            alphaScale = if (visuals.dark) 0.75f else 0.9f,
        )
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
    val dark = LocalSynaVisuals.current.dark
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
        Box(modifier = modifier.background(LocalSynaVisuals.current.background)) {
            if (bitmap.value != null) {
                androidx.compose.foundation.Image(
                    bitmap = bitmap.value!!,
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (dark) 0.35f else 0.18f)))
            }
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
        listOf(Color(0xFF0A0A0C), Color(0xFF0A0A0C))
    } else {
        listOf(Color(0xFFF4F1EB), Color(0xFFF4F1EB))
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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
