package com.syna.app.ui.glass

import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.syna.app.ui.isReducedMotion
import kotlin.math.cos
import kotlin.math.sin

/**
 * The single living light field behind the app.
 *
 * API 33+ renders one AGSL RuntimeShader pass: 40 soft additive metaballs with
 * slow upward drift and domain warp, a halation pass, a procedural sparkle and
 * fine grain. The shader is rasterised into a smaller layer and scaled up, so
 * the full-screen field costs roughly a third of the pixels.
 *
 * API <33 uses the same palette as a static/crossfaded multi-gradient field in
 * one Canvas. It never touches RuntimeShader, so it cannot crash on old devices.
 *
 * The field is the only decorative motion in the app. It pauses when the
 * process is not resumed, freezes when system animations are disabled, and is
 * dimmed through the reading band of the chat screen.
 */
@Composable
fun AuroraField(
    dark: Boolean,
    intensity: Float,
    readability: Float,
    modifier: Modifier = Modifier,
    warm: Boolean = false,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ShaderAuroraField(
            dark = dark,
            intensity = intensity,
            readability = readability,
            warm = warm,
            modifier = modifier,
        )
    } else {
        GradientAuroraField(
            dark = dark,
            intensity = intensity,
            readability = readability,
            warm = warm,
            modifier = modifier,
        )
    }
}

/**
 * 1.0 = no readability dimming; 1.0 is used on Chats and Profile. Chat lowers
 * the field through the middle of the screen while keeping the edges alive.
 */
@Composable
private fun rememberFieldClock(paused: Boolean): State<Float> {
    val phase = remember { mutableFloatStateOf(18.4f) }
    val lifecycle = LocalLifecycleOwner.current
    var resumed by remember {
        mutableStateOf(lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                Lifecycle.Event.ON_STOP -> resumed = false
                else -> Unit
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(paused, resumed) {
        if (paused || !resumed) return@LaunchedEffect
        var lastPaintNanos = 0L
        while (true) {
            withInfiniteAnimationFrameNanos { frameNanos ->
                // 30fps cap: the field is intentionally slower than the UI.
                if (lastPaintNanos == 0L || frameNanos - lastPaintNanos >= 33_000_000L) {
                    lastPaintNanos = frameNanos
                    phase.floatValue = ((frameNanos / 1_000_000_000.0) % 1_000.0).toFloat()
                }
            }
        }
    }

    return phase
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun ShaderAuroraField(
    dark: Boolean,
    intensity: Float,
    readability: Float,
    warm: Boolean,
    modifier: Modifier,
) {
    val shader = remember {
        runCatching { RuntimeShader(AURORA_AGSL) }
            .onFailure { Log.w("SynaAurora", "AGSL field unavailable; using gradients", it) }
            .getOrNull()
    }
    if (shader == null) {
        GradientAuroraField(
            dark = dark,
            intensity = intensity,
            readability = readability,
            warm = warm,
            modifier = modifier,
        )
        return
    }
    val brush = remember(shader) { ShaderBrush(shader) }
    val phase by rememberFieldClock(paused = isReducedMotion())
    val darkFloat = if (dark) 1f else 0f
    val warmFloat = if (warm) 1f else 0f

    LowResolutionLayer(modifier = modifier) {
        val width = size.width.coerceAtLeast(1f)
        val height = size.height.coerceAtLeast(1f)
        shader.setFloatUniform("uResolution", width, height)
        shader.setFloatUniform("uTime", phase)
        shader.setFloatUniform("uDark", darkFloat)
        shader.setFloatUniform("uIntensity", intensity)
        shader.setFloatUniform("uReadability", readability)
        shader.setFloatUniform("uWarm", warmFloat)
        drawRect(brush)
    }
}

@Composable
private fun GradientAuroraField(
    dark: Boolean,
    intensity: Float,
    readability: Float,
    warm: Boolean,
    modifier: Modifier,
) {
    val phase by rememberFieldClock(paused = isReducedMotion())
    val base = if (warm) Color(0xFF060505) else glassColorsFor(GlassAppearance.PURE_BLACK).canvas
    val palette = if (warm) {
        listOf(
            Color(0xFFFF9D4D),
            Color(0xFFFF6B5F),
            Color(0xFFFF4F9A),
            Color(0xFFC44BFF),
            Color(0xFF7DF9D2),
            Color(0xFFFF9D4D),
        )
    } else {
        listOf(
            Color(0xFF4DE1FF),
            Color(0xFF5EF2C4),
            Color(0xFF8B5CF6),
            Color(0xFFE85BFF),
            Color(0xFFFF6B5F),
            Color(0xFF4DE1FF),
        )
    }
    val alpha = (if (dark) {
        0.10f + intensity * 0.55f
    } else {
        0.045f + intensity * 0.45f
    }) * (if (warm) 0.62f else 1f)

    LowResolutionLayer(modifier = modifier) {
        drawRect(base)
        val width = size.width.coerceAtLeast(1f)
        val height = size.height.coerceAtLeast(1f)
        palette.forEachIndexed { index, color ->
            val angle = phase * 0.045f + index * 1.7f
            val cx = width * (0.16f + 0.68f * ((index * 0.37f + 0.12f) % 1f))
            val cy = height * (0.10f + 0.78f * ((index * 0.53f + 0.21f) % 1f))
            val driftX = width * 0.10f * sin(angle)
            val driftY = height * 0.08f * cos(angle * 0.83f + index)
            val radius = width * (0.52f + 0.12f * sin(angle * 0.6f + index))
            val pulse = 0.72f + 0.28f * sin(angle * 0.9f + index * 2.0f)
            val readMask = if (readability > 0.01f) {
                val dx = (cx + driftX) / width - 0.5f
                val dy = (cy + driftY) / height - 0.5f
                val edge = (kotlin.math.sqrt((dx * dx + dy * dy).toDouble()).toFloat())
                    .coerceIn(0f, 1f)
                0.42f + 0.58f * edge
            } else {
                1f
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        color.copy(alpha = alpha * pulse * readMask),
                        color.copy(alpha = alpha * 0.32f * pulse * readMask),
                        Color.Transparent,
                    ),
                    center = Offset(cx + driftX, cy + driftY),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(cx + driftX, cy + driftY),
            )
        }
        // A few small high points keep the fallback from reading as three soft
        // gradients. These are composited in one Canvas, not as views.
        palette.take(4).forEachIndexed { index, color ->
            val angle = phase * 0.11f + index * 2.1f
            val cx = width * (0.12f + 0.76f * ((index * 0.29f + 0.41f) % 1f))
            val cy = height * (0.18f + 0.66f * ((index * 0.47f + 0.13f) % 1f))
            val radius = width * (0.10f + 0.025f * sin(angle))
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        color.copy(alpha = alpha * 0.90f),
                        Color.Transparent,
                    ),
                    center = Offset(
                        cx + width * 0.04f * sin(angle),
                        cy + height * 0.03f * cos(angle),
                    ),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(
                    cx + width * 0.04f * sin(angle),
                    cy + height * 0.03f * cos(angle),
                ),
            )
        }
    }
}

/**
 * Rasterise the field at ~38% linear resolution, then let the GPU scale the
 * layer up. One field pass, fewer pixels; the blurry result is exactly what a
 * soft light field wants.
 */
@Composable
private fun LowResolutionLayer(
    modifier: Modifier,
    scale: Float = 0.38f,
    onDraw: DrawScope.() -> Unit,
) {
    BoxWithConstraints(modifier = modifier) {
        val width = maxWidth * scale
        val height = maxHeight * scale
        Canvas(
            modifier = Modifier
                .size(width = width, height = height)
                .graphicsLayer {
                    scaleX = 1f / scale
                    scaleY = 1f / scale
                    transformOrigin = TransformOrigin(0f, 0f)
                    clip = false
                },
            onDraw = onDraw,
        )
    }
}

private val AURORA_AGSL = """
uniform float2 uResolution;
uniform float uTime;
uniform float uDark;
uniform float uIntensity;
uniform float uReadability;
uniform float uWarm;

float hash21(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float2 hash22(float2 p) {
    float n = hash21(p);
    return float2(n, hash21(p + n + 19.19));
}

float3 palette(float t) {
    float3 cyan = mix(float3(0.302, 0.882, 1.0), float3(1.0, 0.710, 0.340), uWarm);
    float3 mint = mix(float3(0.369, 0.949, 0.769), float3(0.490, 0.976, 0.824), uWarm);
    float3 violet = mix(float3(0.545, 0.361, 0.965), float3(0.780, 0.360, 1.0), uWarm);
    float3 magenta = mix(float3(0.910, 0.357, 1.0), float3(1.0, 0.340, 0.600), uWarm);
    float3 coral = mix(float3(1.0, 0.420, 0.373), float3(1.0, 0.620, 0.300), uWarm);
    float x = fract(t) * 5.0;
    if (x < 1.0) return mix(cyan, mint, smoothstep(0.0, 1.0, x));
    if (x < 2.0) return mix(mint, violet, smoothstep(0.0, 1.0, x - 1.0));
    if (x < 3.0) return mix(violet, magenta, smoothstep(0.0, 1.0, x - 2.0));
    if (x < 4.0) return mix(magenta, coral, smoothstep(0.0, 1.0, x - 3.0));
    return mix(coral, cyan, smoothstep(0.0, 1.0, x - 4.0));
}

half4 main(float2 fragCoord) {
    float2 res = max(uResolution, float2(1.0, 1.0));
    float2 uv = fragCoord / res;
    float aspect = res.x / res.y;
    float2 p = (uv - 0.5) * float2(aspect, 1.0);
    float t = uTime;

    // Two-octave domain warp keeps the drift organic without texture lookups.
    float2 warp = float2(
        sin(p.y * 3.1 + t * 0.09) + 0.45 * sin(p.y * 7.3 - t * 0.05),
        cos(p.x * 2.7 - t * 0.08) + 0.45 * cos(p.x * 6.1 + t * 0.06)
    );
    float2 q = p + warp * 0.055;

    float3 acc = float3(0.0);
    for (int i = 0; i < 40; i++) {
        float fi = float(i);
        float2 seed = hash22(float2(fi * 1.37, fi * 0.73 + 4.2));
        float speed = 0.014 + 0.030 * seed.y;
        float lane = -1.25 + 2.5 * seed.x;
        float2 pos = float2(
            lane + 0.12 * sin(t * 0.05 + fi * 1.7),
            fract(seed.y - t * speed + 0.42) * 2.7 - 1.35
        );
        pos += 0.10 * float2(
            sin(q.y * 2.3 + t * 0.07 + fi * 0.9),
            cos(q.x * 1.9 - t * 0.06 + fi * 0.7)
        );
        float radius = 0.16 + 0.22 * hash21(float2(fi * 2.1, seed.x));
        float d = length(q - pos);
        float falloff = max(0.0, 1.0 - d / radius);
        falloff = falloff * falloff * (3.0 - 2.0 * falloff);
        float weight = 0.35 + 0.65 * seed.x;
        acc += palette(seed.x * 0.9 + fi * 0.031 + t * 0.006) * falloff * weight;
    }

    // Halation: a soft bloom, not a rainbow fill.
    float3 field = acc;
    field += field * field * 0.45;
    field = field / (1.0 + field * 0.65);
    float glow = dot(field, float3(0.32, 0.44, 0.24));
    field += glow * mix(float3(0.35, 0.60, 1.0), float3(1.0, 0.45, 0.25), uWarm) * 0.10;

    // A sparse procedural sparkle adds depth without another loop or texture.
    float2 grid = uv * float2(24.0, 42.0);
    float2 cell = floor(grid);
    float2 local = fract(grid) - 0.5;
    float sparkleHash = hash21(cell + 7.3);
    float sparkle = smoothstep(0.075, 0.0, length(local)) *
        step(0.88, sparkleHash) *
        (0.45 + 0.55 * sin(t * 1.4 + sparkleHash * 31.0));
    field += palette(sparkleHash) * sparkle * 0.55;

    float fieldLum = dot(field, float3(0.32, 0.50, 0.18));
    float cap = mix(0.085, 0.22, uDark);
    float tintAlpha = clamp(fieldLum * uIntensity * 2.2, 0.0, cap);
    tintAlpha *= mix(1.0, 0.58, uWarm);
    float3 tint = field / max(fieldLum, 0.0001);
    float3 base = mix(float3(0.969, 0.969, 0.973), float3(0.020, 0.020, 0.024), uDark);
    base = mix(base, float3(0.024, 0.016, 0.014), uWarm);
    float3 color = mix(base, tint, tintAlpha);

    // Keep the chat reading band quiet while leaving the edges and the
    // composer area luminous.
    float edge = smoothstep(0.10, 0.72, length((uv - 0.5) * float2(0.92, 1.22)));
    float mask = mix(1.0, mix(0.30, 1.0, edge), uReadability);
    color = base + (color - base) * mask;

    // Fine grain at a level that survives video compression but not the eye.
    float grain = hash21(fragCoord + float2(t * 9.0, t * 5.0)) - 0.5;
    color += grain * (0.004 + 0.003 * uDark);

    return half4(color, 1.0);
}
"""
