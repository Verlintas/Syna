package com.syna.app.ui.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import com.syna.app.ui.isReducedMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A neutral optical field behind the glass: black or white canvas, one very
 * slow low-opacity light, and a fine grain. There is no hue of its own. Any
 * colour the floating glass shows comes from the content it refracts.
 *
 * The drift runs at ~30fps and freezes when system animations are disabled.
 * No RenderEffect or blur is used here.
 */
@Composable
fun AuroraBackground(
    dark: Boolean,
    modifier: Modifier = Modifier,
    intensity: Float = 1f,
) {
    val reducedMotion = isReducedMotion()
    val phase = rememberAuroraPhase(paused = reducedMotion)
    val darkness by animateFloatAsState(
        targetValue = if (dark) 1f else 0f,
        animationSpec = tween(durationMillis = 620, easing = GlassMotion.ComfortableEase),
        label = "neutral-darkness",
    )
    val grainBitmap = remember { buildGrainBitmap() }
    val grainShader = remember(grainBitmap) {
        BitmapShader(grainBitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    val grainPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isDither = true
            style = Paint.Style.FILL
        }
    }
    val grainLightFilter = remember {
        PorterDuffColorFilter(android.graphics.Color.WHITE, PorterDuff.Mode.SRC_IN)
    }
    val grainDarkFilter = remember {
        PorterDuffColorFilter(android.graphics.Color.BLACK, PorterDuff.Mode.SRC_IN)
    }

    Canvas(modifier = modifier) {
        drawNeutralField(
            phase = phase.floatValue,
            darkness = darkness,
            intensity = intensity,
        )
        drawGrain(
            paint = grainPaint,
            shader = grainShader,
            filter = if (darkness > 0.5f) grainLightFilter else grainDarkFilter,
            alpha = (if (darkness > 0.5f) 10f else 7f) * intensity,
        )
    }
}

@Composable
private fun rememberAuroraPhase(paused: Boolean) = remember {
    mutableFloatStateOf(0.17f)
}.also { phase ->
    LaunchedEffect(paused) {
        if (paused) return@LaunchedEffect
        var lastPaintNanos = 0L
        while (true) {
            withInfiniteAnimationFrameNanos { frameNanos ->
                if (frameNanos - lastPaintNanos >= 33_000_000L) {
                    lastPaintNanos = frameNanos
                    phase.floatValue = ((frameNanos / 72_000_000_000.0) % 1.0).toFloat()
                }
            }
        }
    }
}

private fun DrawScope.drawNeutralField(
    phase: Float,
    darkness: Float,
    intensity: Float,
) {
    val lightCanvas = glassColorsFor(false)
    val darkCanvas = glassColorsFor(true)
    val angle = (phase * 2.0 * PI).toFloat()

    drawRect(lerp(lightCanvas.canvas, darkCanvas.canvas, darkness))

    // One soft overhead light. In dark mode it is a low-alpha white; in light
    // mode it is a low-alpha warm grey. It drifts by a few percent so the
    // optical material has something live to refract, without becoming a
    // coloured aurora.
    val glow = lerp(
        Color(0xFF403C37).copy(alpha = 0.030f),
        Color.White.copy(alpha = 0.045f),
        darkness,
    ).let { if (intensity == 1f) it else it.copy(alpha = it.alpha * intensity) }
    val centre = Offset(
        x = size.width * (0.70f + 0.055f * sin(angle)),
        y = size.height * (0.02f + 0.025f * cos(angle * 0.78f + 0.5f)),
    )
    val radius = size.width * (0.96f + 0.04f * sin(angle * 0.66f))
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to glow,
                0.46f to glow.copy(alpha = glow.alpha * 0.42f),
                1f to Color.Transparent,
            ),
            center = centre,
            radius = radius,
        ),
        radius = radius,
        center = centre,
    )

    // A barely visible counter-light at the bottom keeps the nav and composer
    // from sitting on a flat void while staying fully neutral.
    val low = lerp(
        Color(0xFF2D2A27).copy(alpha = 0.018f),
        Color.White.copy(alpha = 0.022f),
        darkness,
    ).let { if (intensity == 1f) it else it.copy(alpha = it.alpha * intensity) }
    val lowCentre = Offset(
        x = size.width * (0.30f + 0.06f * cos(angle * 0.82f + 2.3f)),
        y = size.height * (0.98f + 0.015f * sin(angle * 0.7f)),
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(low, Color.Transparent),
            center = lowCentre,
            radius = size.width * 0.82f,
        ),
        radius = size.width * 0.82f,
        center = lowCentre,
    )
}

private fun DrawScope.drawGrain(
    paint: Paint,
    shader: BitmapShader,
    filter: PorterDuffColorFilter,
    alpha: Float,
) {
    paint.shader = shader
    paint.colorFilter = filter
    paint.alpha = (alpha * 2.55f).toInt().coerceIn(0, 255)
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
    }
}

private fun buildGrainBitmap(size: Int = 224): Bitmap {
    val pixels = IntArray(size * size)
    var seed = 0x5A17C0DEL
    for (index in pixels.indices) {
        seed = seed * 6364136223846793005L + 1442695040888963407L
        val value = ((seed ushr 40) and 0xFF).toInt()
        val alpha = when {
            value < 16 -> (value + 10) * 2
            value < 44 -> value / 2
            else -> 0
        }
        pixels[index] = (alpha shl 24) or 0x00FFFFFF
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}
