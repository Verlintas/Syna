package com.syna.app.ui.next.theme

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.syna.app.R

/**
 * The real Syna ring mark, drawn from the shared brand asset.
 *
 * The app's hero use is a mask over the live periodic accent brush, the same
 * construction as the website hero: the shape stays still and only the colour
 * flows. Small empty-state/loading uses ask for [rainbow] = false and receive a
 * monochrome ink mark, which reads as branding rather than decoration.
 */
@Composable
fun SynaLogoMark(
    modifier: Modifier = Modifier,
    rainbow: Boolean = false,
    tint: Color = LocalSynaColors.current.ink,
) {
    val image = ImageBitmap.imageResource(R.drawable.syna_mark)
    val fallback = LocalSynaAccentBrush.current
    val accentFill = LocalSynaAccentFill.current
    Canvas(
        modifier = modifier.graphicsLayer {
            // Keep the DstIn mask inside this draw layer instead of erasing the
            // screen behind the mark.
            compositingStrategy = CompositingStrategy.Offscreen
        },
    ) {
        val destination = IntSize(
            width = size.width.toInt().coerceAtLeast(1),
            height = size.height.toInt().coerceAtLeast(1),
        )
        if (rainbow) {
            if (accentFill != null) {
                accentFill.drawIn(this)
            } else {
                drawRect(brush = fallback)
            }
            drawImage(
                image = image,
                dstOffset = IntOffset.Zero,
                dstSize = destination,
                blendMode = BlendMode.DstIn,
                filterQuality = FilterQuality.High,
            )
        } else {
            drawImage(
                image = image,
                dstOffset = IntOffset.Zero,
                dstSize = destination,
                colorFilter = ColorFilter.tint(tint),
                filterQuality = FilterQuality.High,
            )
        }
    }
}
