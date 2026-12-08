package com.syna.app.ui.next.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope



/**
 * The canvas behind every new screen.
 *
 * A pure appearance is exactly that: a flat colour, a barely-there vertical
 * lift, and no decoration. A nebula appearance is the only one allowed to paint
 * a field, and that field is static. Nothing here animates, so the only moving
 * thing on a resting screen is the accent the user has chosen.
 */
@Composable
fun SynaBackground(
    modifier: Modifier = Modifier,
    colors: SynaColors = LocalSynaColors.current,
    appearance: SynaAppearance = colors.appearance,
) {
    val canvas by animateColorAsState(
        targetValue = colors.canvas,
        animationSpec = tween(SynaMotion.ScreenMs),
        label = "syna-canvas",
    )
    val canvasTop by animateColorAsState(
        targetValue = colors.canvasTop,
        animationSpec = tween(SynaMotion.ScreenMs),
        label = "syna-canvas-top",
    )
    val canvasBottom by animateColorAsState(
        targetValue = colors.canvasBottom,
        animationSpec = tween(SynaMotion.ScreenMs),
        label = "syna-canvas-bottom",
    )
    val animated = colors.copy(
        canvas = canvas,
        canvasTop = canvasTop,
        canvasBottom = canvasBottom,
    )
    Canvas(modifier = modifier.fillMaxSize()) {
        drawSynaCanvas(colors = animated, appearance = appearance)
    }
}

/**
 * Draws the canvas into an arbitrary draw scope. The scaffold calls this from
 * the recorded backdrop layer as well as from the visible background, so a
 * blurred control refracts the same pixels the user sees.
 */
fun DrawScope.drawSynaCanvas(
    colors: SynaColors,
    appearance: SynaAppearance,
) {
    drawRect(color = colors.canvas)
    if (size.width <= 0f || size.height <= 0f) return

    val vertical = Brush.verticalGradient(
        colors = listOf(colors.canvasTop, colors.canvas, colors.canvasBottom),
        startY = 0f,
        endY = size.height,
    )
    drawRect(brush = vertical)

    if (!appearance.allowsNebulaField) {
        drawQuietVignette(colors)
        return
    }

    drawNebulaField(colors = colors, appearance = appearance)
    drawQuietVignette(colors)
}

private fun DrawScope.drawNebulaField(colors: SynaColors, appearance: SynaAppearance) {
    val warm = appearance == SynaAppearance.NEBULA_EMBER
    val key = if (warm) colors.onlineStart else colors.accentStops.getOrNull(1) ?: colors.accent
    val counter = if (warm) colors.warning else colors.onlineEnd
    val topLeft = Brush.radialGradient(
        colors = listOf(
            key.copy(alpha = if (colors.isDark) 0.13f else 0.09f),
            colors.transparent,
        ),
        center = Offset(size.width * 0.18f, size.height * 0.08f),
        radius = size.maxDimension * 0.64f,
    )
    val lowerRight = Brush.radialGradient(
        colors = listOf(
            counter.copy(alpha = if (colors.isDark) 0.07f else 0.05f),
            colors.transparent,
        ),
        center = Offset(size.width * 0.92f, size.height * 0.72f),
        radius = size.maxDimension * 0.52f,
    )
    val deep = Brush.radialGradient(
        colors = listOf(
            colors.canvasTop.copy(alpha = 0.42f),
            colors.transparent,
        ),
        center = Offset(size.width * 0.55f, size.height * 0.42f),
        radius = size.maxDimension * 0.70f,
    )
    drawRect(brush = topLeft)
    drawRect(brush = lowerRight)
    drawRect(brush = deep)
}

/**
 * A static corner darkening. On light paper it is almost invisible; on dark
 * glass it gives the canvas just enough depth that a blurred control has
 * something to lift from.
 */
private fun DrawScope.drawQuietVignette(colors: SynaColors) {
    val alpha = if (colors.isDark) 0.22f else 0.035f
    val edge = colors.canvasBottom.copy(alpha = alpha)
    val vignette = Brush.radialGradient(
        colors = listOf(colors.transparent, edge),
        center = Offset(size.width * 0.5f, size.height * 0.38f),
        radius = size.maxDimension * 0.92f,
    )
    drawRect(brush = vignette)
}

/** A decorative-only ratio used by the gallery to explain the field budget. */
internal fun nebulaFieldAreaFraction(): Float = 0.64f

/** Size helper kept here so preview code does not invent a literal canvas size. */
internal fun backgroundDrawSize(width: Float, height: Float): Size =
    Size(width.coerceAtLeast(1f), height.coerceAtLeast(1f))
