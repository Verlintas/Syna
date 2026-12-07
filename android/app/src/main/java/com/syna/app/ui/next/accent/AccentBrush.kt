package com.syna.app.ui.next.accent

import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAccentTokens
import com.syna.app.ui.next.theme.SynaMotion
import kotlin.math.floor

/**
 * The accent system has two layers on purpose:
 *
 * 1. A still tiled brush for text, icons, swatches and any surface where the
 *    glyph itself must carry the palette. It is closed (first stop repeated at
 *    the end), so it has no tile seam and never needs a phase.
 * 2. A draw-only animated fill for primary buttons, progress and the loop
 *    proof. API 33+ compiles one `RuntimeShader`; the time uniform is written
 *    in the draw phase. API <33 and reduced motion use the still brush.
 *
 * Compose's `Brush` is sealed in the current toolchain, so the animated fill is
 * a small draw object rather than a custom Brush subclass. This is also the
 * better shape for performance: one shader, one reusable Paint, no per-frame
 * Brush or shader allocation.
 */
@Composable
fun rememberAccentTextBrush(accent: SynaAccent, dark: Boolean): Brush {
    val density = LocalDensity.current
    val tilePx = with(density) { ACCENT_TILE.toPx() }
    return remember(accent, dark, tilePx) {
        staticAccentBrush(accent, dark, tilePx)
    }
}

@Composable
fun rememberSynaAccentFill(
    accent: SynaAccent,
    dark: Boolean,
    animated: Boolean,
    phase: State<Float>,
): SynaAccentFill {
    val density = LocalDensity.current
    val tilePx = with(density) { ACCENT_TILE.toPx() }
    return remember(accent, dark, animated, tilePx) {
        val static = staticAccentBrush(accent, dark, tilePx)
        val useShader = animated && accent.flows && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (useShader) {
            createRuntimeFill(
                stops = SynaAccentTokens.stops(accent, dark),
                tilePx = tilePx,
                phase = phase,
                fallback = static,
            ) ?: SynaAccentFill(static, phase)
        } else {
            SynaAccentFill(static, phase)
        }
    }
}

/**
 * A still brush for static accents and old devices. The stop list is closed by
 * repeating the first colour at the end, so `TileMode.Repeated` has no seam.
 */
fun staticAccentBrush(accent: SynaAccent, dark: Boolean, tilePx: Float): Brush {
    val stops = SynaAccentTokens.tiledStops(accent, dark)
    return Brush.linearGradient(
        colors = stops,
        start = Offset.Zero,
        end = Offset(tilePx.coerceAtLeast(1f), 0f),
        tileMode = TileMode.Repeated,
    )
}

/** A static closed gradient for palette swatches. */
fun accentSwatchBrush(accent: SynaAccent, dark: Boolean): Brush {
    val stops = SynaAccentTokens.tiledStops(accent, dark)
    return Brush.horizontalGradient(stops)
}

/**
 * The draw object behind an accent fill.
 *
 * [shader] is an `android.graphics.Shader` (available since API 1) so this
 * class can be loaded on old devices. The runtime-shader updater is a lambda
 * created only after the API 33 check; it is the only code that touches the
 * newer class.
 */
class SynaAccentFill internal constructor(
    private val fallback: Brush,
    private val phase: State<Float>,
    private val shader: Shader? = null,
    private val update: ((width: Float, height: Float, time: Float) -> Unit)? = null,
) {
    private val paint = Paint()

    fun drawIn(scope: DrawScope, alpha: Float = 1f) {
        val s = shader
        val u = update
        if (s == null || u == null) {
            scope.drawRect(brush = fallback, alpha = alpha)
            return
        }
        val t = phase.value
        val wrapped = t - floor(t)
        u(scope.size.width, scope.size.height, if (wrapped >= 1f) 0f else wrapped)
        paint.shader = s
        paint.alpha = alpha
        paint.isAntiAlias = true
        scope.drawIntoCanvas { canvas ->
            canvas.drawRect(0f, 0f, scope.size.width, scope.size.height, paint)
        }
    }
}

/** Draws an accent fill (or its still fallback) across the current draw scope. */
fun DrawScope.drawAccentFill(fill: SynaAccentFill?, alpha: Float = 1f) {
    if (fill != null) {
        fill.drawIn(this, alpha)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun createRuntimeFill(
    stops: List<Color>,
    tilePx: Float,
    phase: State<Float>,
    fallback: Brush,
): SynaAccentFill? = runCatching {
    val shader = android.graphics.RuntimeShader(accentShaderSource(stops))
    shader.setFloatUniform("uTile", tilePx.coerceAtLeast(1f))
    shader.setFloatUniform("uTime", SynaMotion.AccentFreezePhase)
    SynaAccentFill(
        fallback = fallback,
        phase = phase,
        shader = shader,
        update = { width, height, time ->
            shader.setFloatUniform("uSize", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
            shader.setFloatUniform("uTime", time)
        },
    )
}.getOrNull()

/**
 * Builds portable AGSL for one palette.
 *
 * The field is a diagonal translation of a cyclic palette plus a small,
 * periodic y-wobble. `fract(t)` closes the palette; adding exactly 1.0 to
 * `uTime` translates by one full tile and is visually identical, which is the
 * definition of a seamless loop.
 */
internal fun accentShaderSource(stops: List<Color>): String {
    require(stops.isNotEmpty()) { "Accent shader needs a palette" }
    val declarations = stops.mapIndexed { index, color ->
        "const float3 K$index = float3(${fmt(color.red)}, ${fmt(color.green)}, ${fmt(color.blue)});"
    }.joinToString("\n")
    val chain = buildString {
        appendLine("    float3 c = K0;")
        val n = stops.size
        for (i in 0 until n) {
            val edge0 = i.toFloat() / n
            val edge1 = (i + 1).toFloat() / n
            val target = if (i == n - 1) "K0" else "K${i + 1}"
            appendLine(
                "    c = mix(c, $target, smoothstep(${fmt(edge0)}, ${fmt(edge1)}, t));",
            )
        }
        append("    return c;")
    }
    return """
        |uniform float uTime;
        |uniform float2 uSize;
        |uniform float uTile;
        |
        |$declarations
        |
        |float3 palette(float t) {
        |    t = fract(t);
        |$chain
        |}
        |
        |half4 main(float2 fragCoord) {
        |    float2 p = fragCoord;
        |    float safeH = max(uSize.y, 1.0);
        |    float wobble = 0.035 * sin(6.2831853 * (p.y / safeH + uTime));
        |    float t = (p.x + p.y * 0.18) / max(uTile, 1.0) + uTime + wobble;
        |    float3 col = palette(t);
        |    return half4(half3(col), 1.0);
        |}
    """.trimMargin()
}

private fun fmt(value: Float): String = String.format(java.util.Locale.US, "%.5f", value)

private val ACCENT_TILE = 176.dp
