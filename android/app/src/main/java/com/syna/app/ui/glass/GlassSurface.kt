package com.syna.app.ui.glass

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import com.syna.app.ui.isReducedMotion
import kotlin.math.PI
import kotlin.math.sin

/**
 * The shared glass construction used by every interactive control.
 *
 * API 33+: backdrop vibrancy, a small blur and a button-sized rounded lens with
 * depth and slight chromatic dispersion.
 * API 31–32: backdrop vibrancy and blur, no RuntimeShader lens.
 * API <31 or no backdrop: a translucent fill, hairline rim and low shadow.
 *
 * The backdrop records the aurora field only, never the text under a control.
 */
@Composable
internal fun Modifier.glassControlBackground(
    shape: Shape,
    tint: Color = LocalGlassColors.current.glassFillStrong,
    emphasized: Boolean = false,
    brush: Brush? = null,
): Modifier {
    val colors = LocalGlassColors.current
    val backdrop = LocalGlassBackdrop.current
    val api = Build.VERSION.SDK_INT
    return when {
        backdrop != null && api >= Build.VERSION_CODES.TIRAMISU -> drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur((if (emphasized) 3.2.dp else 2.4.dp).toPx())
                lens(
                    refractionHeight = (if (emphasized) 16.dp else 12.dp).toPx(),
                    refractionAmount = (if (emphasized) 27.dp else 20.dp).toPx(),
                    depthEffect = true,
                    chromaticAberration = true,
                )
            },
            highlight = {
                Highlight(
                    width = 0.85.dp,
                    blurRadius = 0.40.dp,
                    alpha = if (colors.isDark) 0.82f else 0.96f,
                )
            },
            shadow = {
                Shadow(
                    radius = 12.dp,
                    offset = DpOffset(0.dp, 5.dp),
                    color = colors.glassShadow,
                )
            },
            onDrawSurface = { if (brush != null) drawRect(brush) else drawRect(tint) },
        )

        backdrop != null && api >= Build.VERSION_CODES.S -> drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(4.dp.toPx())
            },
            highlight = {
                Highlight(
                    width = 0.85.dp,
                    blurRadius = 0.40.dp,
                    alpha = if (colors.isDark) 0.72f else 0.90f,
                )
            },
            shadow = {
                Shadow(
                    radius = 12.dp,
                    offset = DpOffset(0.dp, 5.dp),
                    color = colors.glassShadow,
                )
            },
            onDrawSurface = { if (brush != null) drawRect(brush) else drawRect(tint) },
        )

        else -> staticGlassControl(shape = shape, colors = colors, brush = brush)
    }.clip(shape)
}

/**
 * A slow glint that travels along the top of a glass rim, plus a brighter
 * release glint after a press. It is drawn as arcs, never as a sweep-filled
 * shape, so wide capsules cannot grow a diagonal reflection streak.
 */
@Composable
internal fun GlassSpecularRim(
    shape: Shape,
    modifier: Modifier = Modifier,
    pressAmount: () -> Float = { 0f },
    intensity: Float = 1f,
    releaseKey: Int = 0,
) {
    if (isReducedMotion()) return
    val colors = LocalGlassColors.current
    val transition = rememberInfiniteTransition(label = "glass-specular")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(16_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "specular-phase",
    )
    val release = remember { Animatable(1f) }
    LaunchedEffect(releaseKey) {
        if (releaseKey > 0) {
            release.snapTo(0f)
            release.animateTo(
                targetValue = 1f,
                animationSpec = tween(460, easing = GlassMotion.ComfortableEase),
            )
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val pressed = pressAmount().coerceIn(0f, 1f)
        val boost = intensity * (1f + pressed * 1.7f)
        val baseAlpha = if (colors.isDark) 0.28f else 0.58f
        val inset = 0.6.dp.toPx()
        val arcSize = Size(
            width = (size.width - inset * 2f).coerceAtLeast(1f),
            height = (size.height - inset * 2f).coerceAtLeast(1f),
        )
        val topLeft = Offset(inset, inset)
        val travel = sin(phase.value * 2f * PI.toFloat()) * 18f
        val start = -90f + travel
        val width = 0.9.dp.toPx()

        // A wide, low-alpha under-glint and a narrow bright core.
        drawArc(
            color = Color.White.copy(alpha = (baseAlpha * 0.22f * boost).coerceAtMost(0.35f)),
            startAngle = start - 8f,
            sweepAngle = 40f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = 2.6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
        drawArc(
            color = Color.White.copy(alpha = (baseAlpha * boost).coerceAtMost(0.92f)),
            startAngle = start,
            sweepAngle = 24f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = width, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )

        if (release.value < 1f) {
            val sweep = release.value
            val alpha = (1f - sweep) * 0.62f
            drawArc(
                color = Color.White.copy(alpha = alpha),
                startAngle = -145f + sweep * 110f,
                sweepAngle = 30f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = 1.2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
        }
    }
}

/** The smallest glass surface used by the nav selection; content is added above it. */
@Composable
internal fun GlassLens(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    tint: Color = LocalGlassColors.current.glassFillStrong,
    emphasized: Boolean = false,
) {
    Box(
        modifier = modifier
            .glassControlBackground(shape = shape, tint = tint, emphasized = emphasized)
            .clip(shape),
    ) {
        GlassSpecularRim(shape = shape, modifier = Modifier.matchParentSize(), intensity = 1.2f)
    }
}

/**
 * Interaction-aware glass button. Pressing immediately compresses the control,
 * shifts its tint and strengthens the lens and rim; release springs through a
 * small overshoot and a fast specular sweep. Focus, disabled, loading, selected
 * and dragging states are part of the same model. Haptics fire on press and,
 * where requested, on release; never continuously.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    enabled: Boolean = true,
    selected: Boolean = false,
    loading: Boolean = false,
    dragging: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    releaseHaptic: Boolean = false,
    minWidth: Dp = 48.dp,
    minHeight: Dp = 48.dp,
    tint: Color = LocalGlassColors.current.glassFillStrong,
    fillBrush: Brush? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onClickLabel: String? = null,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalGlassColors.current
    val reduced = isReducedMotion()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = rememberGlassHaptic()
    var focused by remember { mutableStateOf(false) }
    var wasPressed by remember { mutableStateOf(false) }
    var releaseKey by remember { mutableIntStateOf(0) }
    val pressScale = remember { Animatable(1f) }
    val pressGlow = remember { Animatable(0f) }
    val longProgress = remember { Animatable(0f) }
    val inactive = !enabled || loading
    val targetTint by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) colors.glassFillStrong else tint,
        animationSpec = tween(160),
        label = "glass-button-tint",
    )

    LaunchedEffect(pressed, inactive) {
        if (inactive) {
            pressScale.animateTo(1f, tween(110))
            pressGlow.animateTo(0f, tween(110))
            longProgress.snapTo(0f)
            wasPressed = false
            return@LaunchedEffect
        }
        if (pressed) {
            wasPressed = true
            haptic.tick()
            pressScale.animateTo(
                targetValue = if (reduced) 0.985f else 0.955f,
                animationSpec = tween(
                    durationMillis = if (reduced) 90 else 65,
                    easing = LinearEasing,
                ),
            )
            pressGlow.animateTo(1f, tween(70, easing = LinearEasing))
            if (onLongClick != null) {
                longProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(550, easing = LinearEasing),
                )
            }
        } else {
            pressScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = if (reduced) 1f else 0.50f,
                    stiffness = if (reduced) 300f else 700f,
                ),
            )
            pressGlow.animateTo(0f, tween(220, easing = GlassMotion.ComfortableEase))
            longProgress.snapTo(0f)
            if (wasPressed) {
                releaseKey++
                if (releaseHaptic && !reduced) haptic.release()
                wasPressed = false
            }
        }
    }

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.42f)
            .defaultMinSize(minWidth = minWidth, minHeight = minHeight)
            .drawWithContent {
                val scaleValue = pressScale.value
                if (scaleValue == 1f) {
                    drawContent()
                } else {
                    scale(scaleX = scaleValue, scaleY = scaleValue, pivot = center) {
                        this@drawWithContent.drawContent()
                    }
                }
            }
            .glassControlBackground(
                shape = shape,
                tint = targetTint,
                emphasized = pressed || selected || dragging,
                brush = fillBrush,
            )
            .clip(shape)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = !inactive,
                onClickLabel = onClickLabel,
                role = Role.Button,
                onLongClickLabel = onLongClickLabel,
                onLongClick = onLongClick?.let {
                    {
                        haptic.longPress()
                        it()
                    }
                },
                onClick = onClick,
            )
            .onFocusChanged { focused = it.isFocused },
        contentAlignment = contentAlignment,
    ) {
        // Inner shadow / tint shift on press. Drawn below the content.
        Canvas(modifier = Modifier.matchParentSize()) {
            val amount = pressGlow.value
            if (amount > 0.01f) {
                val outline = shape.createOutline(size, layoutDirection, this)
                drawRect(
                    color = Color.Black.copy(
                        alpha = amount * (if (colors.isDark) 0.055f else 0.018f),
                    ),
                )
                drawOutline(
                    outline = outline,
                    color = Color.Black.copy(
                        alpha = amount * (if (colors.isDark) 0.16f else 0.055f),
                    ),
                    style = Stroke(width = 4.dp.toPx()),
                )
            }
        }

        Box(
            modifier = Modifier
                .padding(contentPadding)
                .graphicsLayer { alpha = if (loading) 0.30f else 1f },
            contentAlignment = contentAlignment,
        ) {
            content()
        }

        GlassSpecularRim(
            shape = shape,
            modifier = Modifier.matchParentSize(),
            pressAmount = { pressGlow.value },
            intensity = if (selected) 1.35f else 1f,
            releaseKey = releaseKey,
        )

        if (onLongClick != null) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val progress = longProgress.value
                if (progress > 0.01f) {
                    drawArc(
                        color = colors.accent.copy(alpha = 0.82f),
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = Offset(1.5.dp.toPx(), 1.5.dp.toPx()),
                        size = Size(
                            width = (size.width - 3.dp.toPx()).coerceAtLeast(1f),
                            height = (size.height - 3.dp.toPx()).coerceAtLeast(1f),
                        ),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }
        }

        if (focused) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .border(1.dp, colors.accent.copy(alpha = 0.55f), shape),
            )
        }

        if (loading) {
            ButtonLoadingRing()
        }

        if (dragging) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(colors.accent.copy(alpha = 0.045f)),
            )
        }
    }
}

@Composable
private fun ButtonLoadingRing() {
    val colors = LocalGlassColors.current
    val transition = rememberInfiniteTransition(label = "button-loading")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "button-loading-angle",
    )
    Canvas(modifier = Modifier.fillMaxSize()) {
        val inset = 11.dp.toPx()
        drawArc(
            color = colors.ink.copy(alpha = 0.20f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(
                width = (size.width - inset * 2f).coerceAtLeast(1f),
                height = (size.height - inset * 2f).coerceAtLeast(1f),
            ),
            style = Stroke(width = 1.5.dp.toPx()),
        )
        drawArc(
            color = colors.ink.copy(alpha = 0.92f),
            startAngle = angle,
            sweepAngle = 96f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(
                width = (size.width - inset * 2f).coerceAtLeast(1f),
                height = (size.height - inset * 2f).coerceAtLeast(1f),
            ),
            style = Stroke(width = 1.5.dp.toPx()),
        )
    }
}

/** Circular icon control. Minimum target is 48dp and grows with large fonts. */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 20.dp,
    tint: Color = LocalGlassColors.current.ink,
    fillBrush: Brush? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    loading: Boolean = false,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    releaseHaptic: Boolean = false,
) {
    val scale = glassControlScale()
    val target = (if (size < 48.dp) 48.dp else size) * scale
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.10f else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "icon-swell",
    )
    GlassButton(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        enabled = enabled,
        selected = selected,
        loading = loading,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
        releaseHaptic = releaseHaptic,
        minWidth = target,
        minHeight = target,
        tint = if (selected) {
            LocalGlassColors.current.glassFillStrong
        } else {
            LocalGlassColors.current.glassFill
        },
        fillBrush = fillBrush,
        onClickLabel = onClickLabel,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier
                .size(iconSize * minOf(scale, 1.15f))
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
        )
    }
}

/** Glass capsule with a label, used for sheet/dialog confirmation actions. */
@Composable
fun GlassActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    fillBrush: Brush? = null,
) {
    val colors = LocalGlassColors.current
    val scale = glassControlScale()
    val contentTint = if (fillBrush != null) {
        glassAccentInk(LocalGlassAccent.current, colors.isDark)
    } else {
        colors.ink
    }
    GlassButton(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        enabled = enabled,
        releaseHaptic = true,
        minWidth = 48.dp * scale,
        minHeight = 52.dp * scale,
        tint = colors.glassFillStrong,
        fillBrush = fillBrush,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentTint,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = text,
                style = LocalGlassType.current.button,
                color = contentTint,
                modifier = Modifier.padding(start = if (icon == null) 0.dp else 8.dp),
            )
        }
    }
}

/** Solid, neutral grouped surface. Content and settings never use glass. */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = GlassPanelShape,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalGlassColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(0.5.dp, colors.hairline, shape)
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
            .height(0.5.dp)
            .background(color),
    )
}

/**
 * Neutral monogram with an optional living online halo. The disc stays 48dp in
 * list rows; the ring and its glow live outside it. There is no red status dot
 * and no per-member mini dot.
 */
@Composable
fun GlassAvatar(
    initials: String,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    online: Boolean = false,
    selected: Boolean = false,
    showHalo: Boolean = true,
) {
    val colors = LocalGlassColors.current
    val density = LocalDensity.current
    val halo = if (online && showHalo) 10.dp else 0.dp
    val total = size + halo
    val reduced = isReducedMotion()
    val pulse = if (online && showHalo && !reduced) {
        val transition = rememberInfiniteTransition(label = "online-halo")
        transition.animateFloat(
            initialValue = 0.72f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(GlassMotion.HALO_MS, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "halo-pulse",
        )
    } else {
        null
    }

    Box(
        modifier = modifier.size(total),
        contentAlignment = Alignment.Center,
    ) {
        if (online && showHalo) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val ringRadius = size.toPx() / 2f + 1.5.dp.toPx()
                val pulseAmount = pulse?.value ?: 0.86f
                val sweep = Brush.sweepGradient(
                    colors = listOf(
                        colors.onlineRingStart,
                        colors.onlineRingEnd,
                        colors.onlineRingStart,
                    ),
                )
                rotate(-90f) {
                    // 6dp soft outer glow, then 3dp halo, then the 1.5dp ring.
                    drawCircle(
                        brush = sweep,
                        radius = ringRadius,
                        style = Stroke(width = 6.dp.toPx()),
                        alpha = 0.055f * pulseAmount,
                    )
                    drawCircle(
                        brush = sweep,
                        radius = ringRadius,
                        style = Stroke(width = 3.dp.toPx()),
                        alpha = 0.12f * pulseAmount,
                    )
                    drawCircle(
                        brush = sweep,
                        radius = ringRadius,
                        style = Stroke(width = 1.5.dp.toPx()),
                        alpha = 0.86f + 0.14f * pulseAmount,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(colors.avatarFill)
                .border(
                    width = 0.5.dp,
                    color = if (selected) colors.accent.copy(alpha = 0.65f) else colors.avatarEdge,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 1f),
            ) {
                Text(
                    text = initials,
                    color = colors.ink,
                    fontFamily = Geist,
                    fontSize = (size.value * 0.30f).sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.2.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Tiny mint status point for the relay footer; online avatars use the ring. */
@Composable
fun TinyStatusDot(
    modifier: Modifier = Modifier,
    color: Color = LocalGlassColors.current.onlineRingStart,
) {
    Canvas(modifier = modifier.size(5.dp)) {
        drawCircle(color = color.copy(alpha = 0.90f), radius = size.minDimension / 2f)
    }
}

/**
 * Neutral settings row. No glass, no card, no decorative section label.
 */
@Composable
fun GlassSettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showChevron: Boolean = true,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = rememberGlassHaptic()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .glassPress(interaction, pressedScale = 0.992f)
            .clip(RoundedCornerShape(14.dp))
            .background(if (pressed) colors.ink.copy(alpha = 0.035f) else Color.Transparent)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptic.tap()
                    onClick()
                },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(colors.surfaceRaised)
                .border(0.5.dp, colors.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(17.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = type.label,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = type.callout,
                color = colors.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (showChevron) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

@Composable
fun SecurityCaption(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = colors.inkTertiary,
            modifier = Modifier.size(11.dp),
        )
        Text(
            text = text,
            style = LocalGlassType.current.caption,
            color = colors.inkSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun Modifier.staticGlassControl(
    shape: Shape,
    colors: GlassColors,
    brush: Brush? = null,
): Modifier {
    return this
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val shadowOffset = 3.dp.toPx()
            val wideShadow = 18.dp.toPx()
            val narrowShadow = 8.dp.toPx()
            val rimWidth = 0.8.dp.toPx()
            val fallbackFill = if (colors.isDark) {
                colors.surface.copy(alpha = 0.94f)
            } else {
                Color.White.copy(alpha = 0.94f)
            }
            val rim = Brush.linearGradient(
                colors = listOf(
                    colors.glassEdge.copy(alpha = 0.72f),
                    colors.ink.copy(alpha = 0.04f),
                    colors.glassEdge.copy(alpha = 0.25f),
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height),
            )
            onDrawBehind {
                drawOutline(
                    outline = outline,
                    color = colors.glassShadow.copy(alpha = colors.glassShadow.alpha * 0.42f),
                    style = Stroke(width = narrowShadow),
                )
                drawOutline(
                    outline = outline,
                    color = colors.glassShadow.copy(alpha = colors.glassShadow.alpha * 0.20f),
                    style = Stroke(width = wideShadow),
                )
                if (brush != null) {
                    drawOutline(outline = outline, brush = brush)
                } else {
                    drawOutline(outline = outline, color = fallbackFill)
                }
                drawOutline(
                    outline = outline,
                    brush = rim,
                    style = Stroke(width = rimWidth),
                )
                drawOutline(
                    outline = outline,
                    color = colors.ink.copy(alpha = 0.03f),
                    style = Stroke(width = 0.5.dp.toPx()),
                )
            }
        }
        .clip(shape)
}
