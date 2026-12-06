package com.syna.app.ui.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.core.tween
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
import kotlin.math.max
import kotlin.math.sin

/**
 * The quiet half of Liquid Glass: a fully neutral canvas with a slow, very
 * low-opacity field of ambient colour. It is intentionally not a full-screen
 * translucent page: the centre of the canvas stays black (or white) so text
 * and glass controls lead the composition.
 *
 * Implementation notes
 *  - Three large radial gradients drift on independent sine paths at ~30fps.
 *  - Brushes are the only per-frame allocations; no RenderEffect is involved,
 *    and nothing outside this Canvas is blurred.
 *  - A tiled, pre-generated 224px grain bitmap is drawn in one call.
 *  - When the system animation scale is 0 the drift freezes on a composed frame.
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
        label = "aurora-darkness",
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
    val grainDarkFilter = remember {
        PorterDuffColorFilter(android.graphics.Color.WHITE, PorterDuff.Mode.SRC_IN)
    }
    val grainLightFilter = remember {
        PorterDuffColorFilter(android.graphics.Color.BLACK, PorterDuff.Mode.SRC_IN)
    }

    Canvas(modifier = modifier) {
        val darknessNow = darkness
        val phaseNow = phase.floatValue
        drawAuroraField(
            phase = phaseNow,
            darkness = darknessNow,
            intensity = intensity,
        )
        drawGrain(
            paint = grainPaint,
            shader = grainShader,
            filter = if (darknessNow > 0.5f) grainDarkFilter else grainLightFilter,
            alpha = (if (darknessNow > 0.5f) 19f else 11f) * intensity,
        )
        drawVignette(darknessNow)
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
                // Ambient light does not need 120fps. Throttling to ~30fps keeps
                // the field restful and leaves frame budget for interaction.
                if (frameNanos - lastPaintNanos >= 33_000_000L) {
                    lastPaintNanos = frameNanos
                    phase.floatValue = ((frameNanos / 52_000_000_000.0) % 1.0).toFloat()
                }
            }
        }
    }
}

private fun DrawScope.drawAuroraField(
    phase: Float,
    darkness: Float,
    intensity: Float,
) {
    val light = glassColorsFor(false)
    val dark = glassColorsFor(true)
    val angle = (phase * 2.0 * PI).toFloat()

    drawRect(lerp(light.canvas, dark.canvas, darkness))

    val violet = lerp(
        light.violet.copy(alpha = 0.085f),
        dark.violet.copy(alpha = 0.19f),
        darkness,
    )
    val cyan = lerp(
        light.cyan.copy(alpha = 0.055f),
        dark.cyan.copy(alpha = 0.085f),
        darkness,
    )
    val coral = lerp(
        light.coral.copy(alpha = 0.085f),
        dark.coral.copy(alpha = 0.145f),
        darkness,
    )
    val peach = lerp(
        light.peach.copy(alpha = 0.06f),
        dark.peach.copy(alpha = 0.07f),
        darkness,
    )
    val mint = lerp(
        light.mint.copy(alpha = 0.065f),
        dark.mint.copy(alpha = 0.10f),
        darkness,
    )

    // Crown light, top right: violet into cyan.
    val crownCenter = Offset(
        x = size.width * (0.82f + 0.055f * sin(angle)),
        y = size.height * (0.045f + 0.028f * cos(angle * 0.83f + 0.4f)),
    )
    val crownRadius = size.width * (0.76f + 0.035f * sin(angle * 0.7f))
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to violet,
                0.38f to cyan.copy(alpha = cyan.alpha * 0.7f),
                0.74f to violet.copy(alpha = violet.alpha * 0.22f),
                1f to Color.Transparent,
            ),
            center = crownCenter,
            radius = crownRadius,
        ),
        radius = crownRadius,
        center = crownCenter,
    )

    // Coral/peach dawn at mid-left, mostly behind the conversation deck.
    val dawnCenter = Offset(
        x = size.width * (0.04f + 0.08f * sin(angle + 2.15f)),
        y = size.height * (0.38f + 0.06f * cos(angle * 0.9f + 1.3f)),
    )
    val dawnRadius = size.width * 0.72f
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to coral,
                0.48f to peach.copy(alpha = peach.alpha * 0.72f),
                1f to Color.Transparent,
            ),
            center = dawnCenter,
            radius = dawnRadius,
        ),
        radius = dawnRadius,
        center = dawnCenter,
    )

    // Low mint/cyan tide at the bottom, so the floating nav has depth.
    val tideCenter = Offset(
        x = size.width * (0.52f + 0.15f * sin(angle * 0.8f + 3.55f)),
        y = size.height * (0.92f + 0.035f * cos(angle * 0.72f + 2.2f)),
    )
    val tideRadius = size.width * 0.82f
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to mint,
                0.55f to cyan.copy(alpha = cyan.alpha * 0.55f),
                1f to Color.Transparent,
            ),
            center = tideCenter,
            radius = tideRadius,
        ),
        radius = tideRadius,
        center = tideCenter,
    )

    // Very faint warm side-light keeps the canvas from feeling clinical.
    val sideCenter = Offset(
        x = size.width * (0.96f + 0.035f * sin(angle * 0.6f + 1.7f)),
        y = size.height * (0.7f + 0.04f * cos(angle * 0.7f)),
    )
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0f to peach.copy(alpha = peach.alpha * 0.65f),
                1f to Color.Transparent,
            ),
            center = sideCenter,
            radius = size.width * 0.48f,
        ),
        radius = size.width * 0.48f,
        center = sideCenter,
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

private fun DrawScope.drawVignette(darkness: Float) {
    val vignette = lerp(
        Color(0xFF6B6259).copy(alpha = 0.075f),
        Color.Black.copy(alpha = 0.48f),
        darkness,
    )
    drawRect(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.42f to Color.Transparent,
                0.78f to vignette.copy(alpha = vignette.alpha * 0.55f),
                1f to vignette,
            ),
            center = Offset(size.width * 0.5f, size.height * 0.47f),
            radius = max(size.width, size.height) * 0.76f,
        ),
    )
    if (darkness > 0.01f) {
        drawRect(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to Color.White.copy(alpha = 0.028f * darkness),
                    0.22f to Color.Transparent,
                ),
                endY = size.height * 0.22f,
            ),
        )
    }
}

private fun buildGrainBitmap(size: Int = 224): Bitmap {
    val pixels = IntArray(size * size)
    var seed = 0x5A17C0DEL
    for (index in pixels.indices) {
        seed = seed * 6364136223846793005L + 1442695040888963407L
        val value = ((seed ushr 40) and 0xFF).toInt()
        // Sparse, soft specks. RGB is white; a PorterDuff colour filter tints
        // the bitmap white or black for the active theme.
        val alpha = when {
            value < 22 -> (value + 12) * 3
            value < 58 -> value
            else -> 0
        }
        pixels[index] = (alpha shl 24) or 0x00FFFFFF
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}
