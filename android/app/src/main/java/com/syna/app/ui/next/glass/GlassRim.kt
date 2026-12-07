package com.syna.app.ui.next.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.SynaAccentFill
import com.syna.app.ui.next.accent.drawAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes

/**
 * The static rim and the only permitted glint.
 *
 * There is no arc animation and no phase at all. A fixed linear highlight sits
 * on the top-left of the outline; a short radial glint appears in the same
 * place while the control is pressed and fades after release. Even if the
 * control is held for a minute, the light does not crawl.
 */
@Composable
fun Modifier.synaRim(
    shape: Shape,
    glow: () -> Float = { 0f },
    intensity: Float = 1f,
): Modifier {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    return this.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val rim = staticRimBrush(colors, size.width, size.height)
        val hairline = colors.hairlineStrong
        val glowRadius = size.minDimension * sizes.glowRadiusFraction
        val glowBrush = Brush.radialGradient(
            colors = listOf(
                colors.specular.copy(alpha = 0.55f),
                colors.specularSoft,
                colors.transparent,
            ),
            center = Offset(size.width * 0.16f, size.height * 0.01f),
            radius = glowRadius.coerceAtLeast(1f),
        )
        onDrawBehind {
            drawOutline(
                outline = outline,
                color = hairline,
                style = Stroke(width = sizes.strokeHairline.toPx()),
            )
            drawOutline(
                outline = outline,
                brush = rim,
                alpha = intensity.coerceIn(0f, 1.5f),
                style = Stroke(width = sizes.strokeRim.toPx()),
            )
            val g = glow().coerceIn(0f, 1f)
            if (g > 0.01f) {
                drawCircle(
                    brush = glowBrush,
                    radius = glowRadius,
                    center = Offset(size.width * 0.16f, size.height * 0.01f),
                    alpha = g * 0.26f,
                )
            }
        }
    }
}

/** A rim overlay for controls that cannot attach a modifier to their own Box. */
@Composable
fun SynaRimOverlay(
    shape: Shape,
    modifier: Modifier = Modifier,
    glow: () -> Float = { 0f },
    intensity: Float = 1f,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .synaRim(shape = shape, glow = glow, intensity = intensity),
    )
}

/** A default pill shape helper, shared by tiny glass marks. */
@Composable
fun synaPillShape() = androidx.compose.foundation.shape.RoundedCornerShape(
    LocalSynaRadii.current.pill,
)


/**
 * A single selected-state pill: one gradient fill and one hairline rim.
 *
 * The moving nav/segment lens must not stack the glass shadow, highlight and
 * rim on top of the rail rim: that reads as two or three concentric capsules.
 * This draws exactly one fill and one outline.
 */
@Composable
fun Modifier.synaAccentLens(
    shape: Shape,
    accentFill: SynaAccentFill?,
    tint: Color,
): Modifier {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    return this
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val clip = Path().apply { addOutline(outline) }
            onDrawBehind {
                clipPath(clip) {
                    if (accentFill != null) {
                        drawAccentFill(accentFill)
                    } else {
                        drawRect(color = tint)
                    }
                }
                drawOutline(
                    outline = outline,
                    color = colors.hairlineStrong,
                    style = Stroke(width = sizes.strokeHairline.toPx()),
                )
            }
        }
        .clip(shape)
}
