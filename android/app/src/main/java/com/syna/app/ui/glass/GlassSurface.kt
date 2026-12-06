package com.syna.app.ui.glass

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

/**
 * The real optical glass surface.
 *
 * API 33+: the content behind the surface is recorded by a [Backdrop], then
 * vibrancy, blur and a rounded-rect lens (with depth and slight dispersion)
 * are applied. A default specular highlight and soft shadow sit on top.
 *
 * API 31–32: the same real backdrop with vibrancy and blur, no lens shader.
 *
 * API <31: a static translucent fill, a hairline specular rim and a painted
 * shadow. Nothing in the fallback touches RenderEffect or RuntimeShader, so it
 * cannot crash on old devices.
 */
@Composable
fun GlassSurface(
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    shape: Shape = GlassCardShape,
    surfaceTint: Color = LocalGlassColors.current.glassFill,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalGlassColors.current
    val api = Build.VERSION.SDK_INT
    val canUseBackdrop = backdrop != null && api >= Build.VERSION_CODES.S

    val chrome = if (canUseBackdrop) {
        modifier.drawBackdrop(
            backdrop = backdrop!!,
            shape = { shape },
            effects = {
                vibrancy()
                blur(5.dp.toPx())
                if (api >= Build.VERSION_CODES.TIRAMISU) {
                    lens(
                        refractionHeight = 12.dp.toPx(),
                        refractionAmount = 28.dp.toPx(),
                        depthEffect = true,
                        chromaticAberration = true,
                    )
                }
            },
            highlight = {
                Highlight(
                    width = 0.9.dp,
                    blurRadius = 0.45.dp,
                    alpha = if (colors.isDark) 0.78f else 0.94f,
                )
            },
            shadow = {
                Shadow(
                    radius = 20.dp,
                    offset = DpOffset(0.dp, 8.dp),
                    color = colors.glassShadow,
                )
            },
            onDrawSurface = { drawRect(surfaceTint) },
        )
    } else {
        modifier.staticGlass(shape = shape, colors = colors)
    }

    Box(modifier = chrome) {
        Box(modifier = Modifier.padding(contentPadding)) {
            content()
        }
    }
}

/**
 * Fallback material for API <31 and for any call site without a recorded
 * backdrop. It is deliberately quiet: fill, one hairline rim, a low shadow.
 */
private fun Modifier.staticGlass(
    shape: Shape,
    colors: GlassColors,
): Modifier {
    return this
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val shadowOffset = 4.dp.toPx()
            val wideShadow = 26.dp.toPx()
            val narrowShadow = 12.dp.toPx()
            val rimWidth = 0.9.dp.toPx()
            // There is no blur on this path, so keep the fill nearly opaque.
            // A low-alpha fill would let sharp list text show through the nav.
            val fallbackFill = if (colors.isDark) {
                colors.surface.copy(alpha = 0.96f)
            } else {
                Color.White.copy(alpha = 0.96f)
            }
            val rim = Brush.linearGradient(
                colors = listOf(
                    colors.glassEdge.copy(alpha = 0.85f),
                    colors.glassEdge.copy(alpha = 0.08f),
                    colors.glassEdge.copy(alpha = 0.30f),
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height),
            )
            onDrawBehind {
                withTransform({ translate(0f, shadowOffset) }) {
                    drawOutline(
                        outline = outline,
                        color = colors.glassShadow.copy(alpha = colors.glassShadow.alpha * 0.55f),
                        style = Stroke(width = narrowShadow),
                    )
                    drawOutline(
                        outline = outline,
                        color = colors.glassShadow.copy(alpha = colors.glassShadow.alpha * 0.28f),
                        style = Stroke(width = wideShadow),
                    )
                }
                drawOutline(outline = outline, color = fallbackFill)
                drawOutline(
                    outline = outline,
                    brush = rim,
                    style = Stroke(width = rimWidth),
                )
            }
        }
        .clip(shape)
}

@Composable
fun NeutralCard(
    modifier: Modifier = Modifier,
    shape: Shape = GlassCardShape,
    contentPadding: PaddingValues = PaddingValues(6.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalGlassColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.hairline, shape)
            .padding(contentPadding),
        content = content,
    )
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
            .background(color),
    )
}

/**
 * Neutral identity disc. Monograms are typographic, not rainbow gradients:
 * the only colour in the list should come from content or one coral cue.
 */
@Composable
fun GlassAvatar(
    initials: String,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    online: Boolean = false,
    selected: Boolean = false,
) {
    val glass = LocalGlassColors.current
    val density = LocalDensity.current
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(glass.avatarFill)
                .border(1.dp, if (selected) glass.accent.copy(alpha = 0.7f) else glass.avatarEdge, CircleShape),
        )
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, fontScale = 1f),
        ) {
            Text(
                text = initials,
                color = glass.ink,
                fontFamily = InstrumentSans,
                fontSize = (size.value * 0.30f).sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
        if (online) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.27f)
                    .clip(CircleShape)
                    .background(glass.canvas),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(size * 0.16f)
                        .clip(CircleShape)
                        .background(glass.accent),
                )
            }
        }
    }
}
