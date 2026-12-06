package com.syna.app.ui.glass

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text

/**
 * The signature Liquid Glass panel.
 *
 * It layers, in order:
 *  1. a neutral translucent fill,
 *  2. a diagonal full-spectrum wash,
 *  3. a radial tint bloom and, opt-in on API 31+, a genuinely blurred
 *     refraction bloom (a cached decorative layer, never the content),
 *  4. a sweep-gradient chromatic rim with a white specular cap,
 *  5. a soft coloured halo that lifts it off the neutral canvas.
 *
 * Below API 31 the refraction layer simply does not render; the panel still
 * reads as glass through its translucent fill, rim and specular edge.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = GlassCardShape,
    tint: Color = LocalGlassColors.current.coral,
    secondaryTint: Color = LocalGlassColors.current.cyan,
    intensity: Float = 1f,
    refract: Boolean = false,
    elevated: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalGlassColors.current
    Box(
        modifier = modifier
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                onDrawBehind {
                    if (elevated) {
                        drawGlassHalo(
                            outline = outline,
                            colors = colors,
                            tint = tint,
                            secondaryTint = secondaryTint,
                        )
                    }
                }
            }
            .clip(shape)
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                onDrawBehind {
                    drawGlassChrome(
                        outline = outline,
                        colors = colors,
                        tint = tint,
                        secondaryTint = secondaryTint,
                        intensity = intensity,
                        luminous = null,
                    )
                }
            },
    ) {
        if (refract && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            RefractionBloom(
                tint = tint,
                secondaryTint = secondaryTint,
                intensity = intensity,
                modifier = Modifier
                    .matchParentSize()
                    .blur(24.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded),
            )
        }
        Box(modifier = Modifier.padding(contentPadding)) {
            content()
        }
    }
}

/** Convenience wrapper for vertical content panels. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = GlassCardShape,
    tint: Color = LocalGlassColors.current.coral,
    secondaryTint: Color = LocalGlassColors.current.cyan,
    contentPadding: PaddingValues = PaddingValues(20.dp),
    refract: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        tint = tint,
        secondaryTint = secondaryTint,
        refract = refract,
        contentPadding = contentPadding,
    ) {
        Column(content = content)
    }
}

/**
 * A saturated warm glass used for the outgoing conversation side and primary
 * actions. The fill stays translucent enough to catch the ambient field, but
 * opaque enough to keep ink at a comfortable contrast ratio.
 */
@Composable
fun LuminousGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = GlassBubbleOutgoingShape,
    luminousColors: List<Color> = listOf(
        LocalGlassColors.current.outgoingTop,
        LocalGlassColors.current.outgoingBottom,
    ),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalGlassColors.current
    val outlineShape = shape
    Box(
        modifier = modifier
            .drawWithCache {
                val outline = outlineShape.createOutline(size, layoutDirection, this)
                onDrawBehind {
                    drawGlassHalo(
                        outline = outline,
                        colors = colors,
                        tint = colors.coral,
                        secondaryTint = colors.peach,
                        warm = true,
                    )
                }
            }
            .clip(outlineShape)
            .drawWithCache {
                val outline = outlineShape.createOutline(size, layoutDirection, this)
                onDrawBehind {
                    drawGlassChrome(
                        outline = outline,
                        colors = colors,
                        tint = colors.coral,
                        secondaryTint = colors.peach,
                        intensity = 1f,
                        luminous = luminousColors,
                    )
                }
            },
    ) {
        Box(modifier = Modifier.padding(contentPadding)) {
            content()
        }
    }
}

@Composable
private fun RefractionBloom(
    tint: Color,
    secondaryTint: Color,
    intensity: Float,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    Canvas(modifier = modifier.fillMaxSize()) {
        val alpha = if (colors.isDark) 0.30f else 0.22f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    tint.copy(alpha = alpha * intensity),
                    tint.copy(alpha = alpha * 0.28f * intensity),
                    Color.Transparent,
                ),
                center = Offset(size.width * 0.18f, size.height * 0.05f),
                radius = size.maxDimension * 0.62f,
            ),
            radius = size.maxDimension * 0.62f,
            center = Offset(size.width * 0.18f, size.height * 0.05f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    secondaryTint.copy(alpha = alpha * 0.62f * intensity),
                    Color.Transparent,
                ),
                center = Offset(size.width * 0.94f, size.height * 0.92f),
                radius = size.maxDimension * 0.5f,
            ),
            radius = size.maxDimension * 0.5f,
            center = Offset(size.width * 0.94f, size.height * 0.92f),
        )
    }
}

/**
 * A soft coloured halo drawn as a handful of wide outline strokes rather than
 * a platform elevation layer. It gives the glass weight without compositing
 * the panel into an offscreen shadow layer, which stays stable behind the
 * translucent fill on every API level we ship.
 */
private fun DrawScope.drawGlassHalo(
    outline: androidx.compose.ui.graphics.Outline,
    colors: GlassColors,
    tint: Color,
    secondaryTint: Color,
    warm: Boolean = false,
) {
    val baseTint = if (warm) colors.coral else tint
    val secondary = if (warm) colors.peach else secondaryTint
    if (!colors.isDark) {
        // Layered, very low-alpha rings read as a soft cool shadow on white
        // without forcing the panel through a platform elevation layer.
        val shadowOffset = 1.6.dp.toPx()
        withTransform({ translate(0f, shadowOffset) }) {
            val widths = listOf(26f, 20f, 15f, 11f, 7f, 4f)
            val alphas = listOf(0.020f, 0.026f, 0.034f, 0.044f, 0.058f, 0.075f)
            val widthsPx = widths.map { this@drawGlassHalo.run { it.dp.toPx() } }
            widthsPx.forEachIndexed { index, widthPx ->
                drawOutline(
                    outline = outline,
                    color = Color(0xFF4A423A).copy(alpha = alphas[index]),
                    style = Stroke(width = widthPx),
                )
            }
        }
        drawOutline(
            outline = outline,
            color = baseTint.copy(alpha = 0.035f),
            style = Stroke(width = 10.dp.toPx()),
        )
        return
    }
    val widths = listOf(24f, 18f, 13f, 8f, 4f)
    val alphas = listOf(0.020f, 0.030f, 0.040f, 0.055f, 0.075f)
    widths.forEachIndexed { index, widthDp ->
        drawOutline(
            outline = outline,
            color = if (index % 2 == 0) baseTint else secondary,
            style = Stroke(width = widthDp.dp.toPx()),
            alpha = alphas[index],
        )
    }
}

private fun DrawScope.drawGlassChrome(
    outline: androidx.compose.ui.graphics.Outline,
    colors: GlassColors,
    tint: Color,
    secondaryTint: Color,
    intensity: Float,
    luminous: List<Color>?,
) {
    if (luminous != null) {
        drawRect(
            brush = Brush.linearGradient(
                colors = luminous.map { it.copy(alpha = if (colors.isDark) 0.94f else 0.96f) },
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height),
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.34f),
                    Color.White.copy(alpha = 0.05f),
                    Color.Transparent,
                ),
                center = Offset(size.width * 0.18f, -size.height * 0.12f),
                radius = size.maxDimension * 0.92f,
            ),
        )
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    colors.peach.copy(alpha = 0.16f * intensity),
                    Color.Transparent,
                    colors.coral.copy(alpha = 0.20f * intensity),
                ),
            ),
        )
    } else {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(colors.glassFillTop, colors.glassFillBottom),
            ),
        )
        drawRect(
            brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to tint.copy(alpha = (if (colors.isDark) 0.15f else 0.11f) * intensity),
                    0.44f to tint.copy(alpha = 0.025f * intensity),
                    0.72f to secondaryTint.copy(alpha = 0.04f * intensity),
                    1f to secondaryTint.copy(alpha = 0.10f * intensity),
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height),
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    tint.copy(alpha = (if (colors.isDark) 0.25f else 0.20f) * intensity),
                    tint.copy(alpha = 0.04f * intensity),
                    Color.Transparent,
                ),
                center = Offset(size.width * 0.12f, -size.height * 0.05f),
                radius = size.maxDimension * 0.88f,
            ),
        )
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.Transparent,
                    Color.Transparent,
                    if (colors.isDark) {
                        Color.Black.copy(alpha = 0.07f)
                    } else {
                        Color(0xFF5A4D42).copy(alpha = 0.035f)
                    },
                ),
            ),
        )
    }

    val rimWidth = 1.1.dp.toPx()
    val rimColors = listOf(
        colors.glassEdge.copy(alpha = 0.92f),
        tint.copy(alpha = 0.66f),
        colors.peach.copy(alpha = 0.35f),
        colors.glassEdge.copy(alpha = 0.20f),
        colors.cyan.copy(alpha = 0.32f),
        secondaryTint.copy(alpha = 0.46f),
        colors.violet.copy(alpha = 0.34f),
        colors.glassEdge.copy(alpha = 0.92f),
    )
    drawOutline(
        outline = outline,
        brush = Brush.sweepGradient(
            colors = rimColors,
            center = Offset(size.width * 0.5f, size.height * 0.5f),
        ),
        style = Stroke(width = rimWidth),
    )
    drawOutline(
        outline = outline,
        brush = Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = if (luminous == null) 0.55f else 0.82f),
                0.42f to Color.White.copy(alpha = if (luminous == null) 0.06f else 0.20f),
                0.7f to Color.Transparent,
            ),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.8f, size.height),
        ),
        style = Stroke(width = 0.7.dp.toPx()),
    )

    // Specular cap: a short, soft light streak on the top edge. It reads as
    // curvature without becoming a generic gradient outline.
    if (size.width > 36.dp.toPx()) {
        val specularWidth = size.width * 0.46f
        drawRoundRect(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Transparent,
                    Color.White.copy(alpha = if (luminous == null) 0.30f else 0.52f),
                    Color.Transparent,
                ),
                startX = (size.width - specularWidth) * 0.5f,
                endX = (size.width + specularWidth) * 0.5f,
            ),
            topLeft = Offset((size.width - specularWidth) * 0.5f, 0.6.dp.toPx()),
            size = Size(specularWidth, 1.dp.toPx()),
            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
        )
    }

    // A tiny diagonal caustic near the top-left corner catches the eye without
    // looking like a stock gradient button.
    if (size.width > 64.dp.toPx() && size.height > 64.dp.toPx()) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.10f),
                    Color.Transparent,
                ),
                center = Offset(size.width * 0.18f, size.height * 0.18f),
                radius = size.minDimension * 0.22f,
            ),
            radius = size.minDimension * 0.22f,
            center = Offset(size.width * 0.18f, size.height * 0.18f),
        )
    }
}

@Composable
fun GlassDivider(
    modifier: Modifier = Modifier,
    color: Color = LocalGlassColors.current.hairline,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, color, color.copy(alpha = 0.35f), Color.Transparent),
                ),
            ),
    )
}

/**
 * Gradient identity disc. Typography inside the avatar is pinned to a 1x font
 * scale: the accessible contact name is always rendered next to it, so the
 * initials must not grow and clip.
 */
@Composable
fun GlassAvatar(
    initials: String,
    colors: List<Color>,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    online: Boolean = false,
    selected: Boolean = false,
) {
    val glass = LocalGlassColors.current
    val density = LocalDensity.current
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = this.size.minDimension * 0.5f
            val safeColors = colors.ifEmpty { listOf(glass.coral, glass.peach) }
            drawCircle(
                brush = Brush.linearGradient(
                    colors = safeColors,
                    start = Offset(0f, 0f),
                    end = Offset(this.size.width, this.size.height),
                ),
                radius = radius,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.38f),
                        Color.White.copy(alpha = 0.06f),
                        Color.Transparent,
                    ),
                    center = Offset(this.size.width * 0.28f, this.size.height * 0.12f),
                    radius = this.size.width * 0.8f,
                ),
                radius = radius,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.18f)),
                    center = Offset(this.size.width * 0.6f, this.size.height * 0.6f),
                    radius = this.size.width * 0.7f,
                ),
                radius = radius,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.55f),
                radius = radius - 0.7.dp.toPx(),
                style = Stroke(width = 1.dp.toPx()),
            )
            if (selected) {
                drawCircle(
                    color = glass.coral.copy(alpha = 0.9f),
                    radius = radius + 2.2.dp.toPx(),
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }
        }
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, fontScale = 1f),
        ) {
            Text(
                text = initials,
                color = Color.White,
                fontSize = (size.value * 0.31f).sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.3.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
        if (online) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.30f)
                    .clip(CircleShape)
                    .background(glass.canvas),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(size * 0.195f)) {
                    drawCircle(color = glass.mint)
                    drawCircle(
                        color = Color.White.copy(alpha = 0.38f),
                        radius = this.size.minDimension * 0.18f,
                        center = Offset(this.size.width * 0.34f, this.size.height * 0.28f),
                    )
                }
            }
        }
    }
}
