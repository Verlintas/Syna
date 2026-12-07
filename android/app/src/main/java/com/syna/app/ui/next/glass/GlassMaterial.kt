package com.syna.app.ui.next.glass

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import com.syna.app.ui.next.accent.SynaAccentFill
import com.syna.app.ui.next.accent.drawAccentFill
import com.syna.app.ui.next.theme.LocalSynaBackdrop
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.SynaColors

/**
 * The glass material shared by every interactive control.
 *
 * API 33+: backdrop vibrancy, a small blur and a rounded lens. The lens is
 * static; it does not travel around the edge.
 * API 31–32: vibrancy + blur.
 * API <31, or no recorded backdrop: a translucent solid with a static rim.
 *
 * The control asks for the material; it never constructs a backdrop, blur or
 * colour itself.
 */
@Composable
fun Modifier.synaGlass(
    shape: Shape,
    tint: Color = LocalSynaColors.current.glassFill,
    fillBrush: Brush? = null,
    accentFill: SynaAccentFill? = null,
    emphasized: Boolean = false,
    elevation: Dp = 10.dp,
): Modifier {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val backdrop = LocalSynaBackdrop.current
    val api = Build.VERSION.SDK_INT
    return when {
        backdrop != null && api >= Build.VERSION_CODES.TIRAMISU -> this
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur((if (emphasized) 3.2.dp else 2.4.dp).toPx())
                    lens(
                        refractionHeight = (if (emphasized) 16.dp else 12.dp).toPx(),
                        refractionAmount = (if (emphasized) 28.dp else 20.dp).toPx(),
                        depthEffect = true,
                        chromaticAberration = false,
                    )
                },
                highlight = {
                    Highlight(
                        width = 0.9.dp,
                        blurRadius = 0.45.dp,
                        alpha = if (colors.isDark) 0.72f else 0.94f,
                    )
                },
                shadow = {
                    Shadow(
                        radius = elevation,
                        offset = DpOffset(0.dp, 5.dp),
                        color = colors.glassShadow,
                    )
                },
                onDrawSurface = {
                    drawRect(color = tint)
                    if (accentFill != null) {
                        drawAccentFill(accentFill)
                    } else if (fillBrush != null) {
                        drawRect(brush = fillBrush)
                    }
                },
            )
            .clip(shape)

        backdrop != null && api >= Build.VERSION_CODES.S -> this
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(4.dp.toPx())
                },
                highlight = {
                    Highlight(
                        width = 0.9.dp,
                        blurRadius = 0.45.dp,
                        alpha = if (colors.isDark) 0.64f else 0.90f,
                    )
                },
                shadow = {
                    Shadow(
                        radius = elevation,
                        offset = DpOffset(0.dp, 5.dp),
                        color = colors.glassShadow,
                    )
                },
                onDrawSurface = {
                    drawRect(color = tint)
                    if (accentFill != null) {
                        drawAccentFill(accentFill)
                    } else if (fillBrush != null) {
                        drawRect(brush = fillBrush)
                    }
                },
            )
            .clip(shape)

        else -> this.staticGlass(
            shape = shape,
            colors = colors,
            sizes = sizes,
            tint = tint,
            fillBrush = fillBrush,
            accentFill = accentFill,
            elevation = elevation,
        )
    }
}

private fun Modifier.staticGlass(
    shape: Shape,
    colors: SynaColors,
    sizes: com.syna.app.ui.next.theme.SynaSizes,
    tint: Color,
    fillBrush: Brush?,
    accentFill: SynaAccentFill?,
    elevation: Dp,
): Modifier = this
    .shadow(
        elevation = elevation,
        shape = shape,
        clip = false,
        ambientColor = colors.glassShadow,
        spotColor = colors.glassShadow,
    )
    .drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val clip = Path().apply { addOutline(outline) }
        val base = if (colors.isDark) colors.surface.copy(alpha = 0.94f) else colors.surface.copy(alpha = 0.90f)
        val rim = staticRimBrush(colors, size.width, size.height)
        onDrawBehind {
            drawOutline(outline = outline, color = base)
            drawOutline(outline = outline, color = tint)
            if (accentFill != null) {
                clipPath(clip) { drawAccentFill(accentFill) }
            } else if (fillBrush != null) {
                drawOutline(outline = outline, brush = fillBrush)
            }
            drawOutline(
                outline = outline,
                brush = rim,
                style = Stroke(width = sizes.strokeStandard.toPx()),
            )
        }
    }
    .clip(shape)

/** A still rim: bright at the top-left, absent at the bottom-right. */
internal fun staticRimBrush(
    colors: SynaColors,
    width: Float,
    height: Float,
): Brush = Brush.linearGradient(
    colors = listOf(
        colors.specular.copy(alpha = if (colors.isDark) 0.72f else 0.98f),
        colors.specularSoft,
        colors.transparent,
    ),
    start = Offset.Zero,
    end = Offset(width * 0.62f, height * 0.88f),
)

/**
 * A solid, neutral content surface. Lists, settings groups and sheet bodies use
 * this; glass is reserved for things the user can press.
 */
@Composable
fun SynaPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(LocalSynaRadii.current.lg),
    color: Color = LocalSynaColors.current.surface,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalSynaColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(color)
            .border(0.6.dp, colors.hairline, shape)
            .padding(contentPadding),
        content = content,
    )
}

/**
 * A glass lens with no content. Used by the navigation bar and segmented
 * controls for their moving selection pill.
 */
@Composable
fun SynaGlassLens(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(LocalSynaRadii.current.pill),
    fillBrush: Brush? = null,
    emphasized: Boolean = true,
) {
    Box(
        modifier = modifier
            .synaGlass(
                shape = shape,
                tint = if (fillBrush == null) {
                    LocalSynaColors.current.glassFillStrong
                } else {
                    LocalSynaColors.current.transparent
                },
                fillBrush = fillBrush,
                emphasized = emphasized,
                elevation = 6.dp,
            ),
    )
}
