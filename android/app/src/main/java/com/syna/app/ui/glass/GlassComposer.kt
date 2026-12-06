package com.syna.app.ui.glass

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.isReducedMotion

/**
 * The composer: a neutral, soft tray, not a glass panel. The three controls —
 * attach, mic/send — are the glass. The tray only expands a few dp on focus,
 * with a spring; the send orb answers with a single coral ring pulse.
 */
@Composable
fun GlassComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    contactName: String = "",
    onAttach: () -> Unit = {},
    onMic: () -> Unit = {},
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val reduced = isReducedMotion()
    val canSend = value.isNotBlank()
    var focused by remember { mutableStateOf(false) }
    val controlScale = glassControlScale()
    val baseHeight = 60.dp * controlScale
    val trayHeight by animateDpAsState(
        targetValue = if (focused) baseHeight + 4.dp else baseHeight,
        animationSpec = if (reduced) {
            tween(120)
        } else {
            spring(dampingRatio = 0.82f, stiffness = 420f)
        },
        label = "composer-height",
    )
    var sendPulse by remember { mutableIntStateOf(0) }
    val focusAmount = animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = tween(220, easing = GlassMotion.ComfortableEase),
        label = "composer-focus-rim",
    )
    val focusRimPhase = rememberInfiniteTransition(label = "composer-focus-sweep")
    val focusRimPosition = focusRimPhase.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(7_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "composer-focus-position",
    )
    val focusRim = Modifier.drawWithContent {
        drawContent()
        val amount = focusAmount.value
        if (amount > 0.01f) {
            val outline = GlassComposerShape.createOutline(size, layoutDirection, this)
            drawOutline(
                outline = outline,
                color = colors.accent.copy(alpha = 0.10f * amount),
                style = Stroke(width = 1.dp.toPx()),
            )
            val inset = 22.dp.toPx()
            val span = (size.width - inset * 2f).coerceAtLeast(1f)
            val rimPosition = if (reduced) 0.5f else focusRimPosition.value
            val centerX = inset + span * (0.15f + 0.70f * rimPosition)
            val half = 24.dp.toPx()
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        colors.accent.copy(alpha = 0.42f * amount),
                        Color.White.copy(alpha = 0.34f * amount),
                        Color.Transparent,
                    ),
                    startX = centerX - half,
                    endX = centerX + half,
                ),
                start = Offset(centerX - half, 0.7.dp.toPx()),
                end = Offset(centerX + half, 0.7.dp.toPx()),
                strokeWidth = 1.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
    val send = {
        if (canSend) {
            onSend()
            sendPulse++
        }
    }

    Row(
            modifier = modifier
                .fillMaxWidth()
                .shadow(
                    elevation = 16.dp,
                    shape = GlassComposerShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.26f else 0.06f),
                    spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.30f else 0.08f),
                )
                .background(colors.surface, GlassComposerShape)
                .border(0.5.dp, colors.hairline, GlassComposerShape)
                .then(focusRim)
                .heightIn(min = trayHeight)
                .padding(horizontal = 6.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp),
        ) {
        GlassIconButton(
            icon = Icons.Rounded.AttachFile,
            contentDescription = "Attach a file",
            onClick = onAttach,
            iconSize = 20.dp,
            tint = if (focused) colors.ink else colors.inkSecondary,
        )
        BasicTextField(
            value = value,
            onValueChange = { if (it.length <= 4_000) onValueChange(it) },
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 44.dp)
                .padding(horizontal = 4.dp, vertical = 12.dp)
                .onFocusChanged { focused = it.isFocused },
            textStyle = type.body.copy(color = colors.ink),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            maxLines = 4,
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = if (contactName.isBlank()) {
                                "Write a message"
                            } else {
                                "Message $contactName"
                            },
                            style = type.body,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
        AnimatedContent(
            targetState = canSend,
            transitionSpec = {
                (fadeIn(tween(150)) + scaleIn(
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
                    initialScale = 0.82f,
                )) togetherWith (
                    fadeOut(tween(110)) + scaleOut(
                        animationSpec = tween(110),
                        targetScale = 0.86f,
                    )
                )
            },
            label = "composer-action",
        ) { sendVisible ->
            if (sendVisible) {
                SendOrb(
                    onClick = send,
                    pulseKey = sendPulse,
                )
            } else {
                GlassIconButton(
                    icon = Icons.Rounded.Mic,
                    contentDescription = "Record a voice note",
                    onClick = onMic,
                    iconSize = 20.dp,
                    tint = if (focused) colors.ink else colors.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun SendOrb(
    onClick: () -> Unit,
    pulseKey: Int,
) {
    val colors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val fillBrush = rememberGlassAccentBrush(accent, colors.isDark)
    val iconTint = glassAccentInk(accent, colors.isDark)
    val scale = glassControlScale()
    val target = 48.dp * scale
    val pulse = remember { Animatable(1f) }
    val reduced = isReducedMotion()
    LaunchedEffect(pulseKey) {
        if (pulseKey > 0 && !reduced) {
            pulse.snapTo(0f)
            pulse.animateTo(
                targetValue = 1f,
                animationSpec = tween(460, easing = GlassMotion.ComfortableEase),
            )
        }
    }

    Box(
        modifier = Modifier.size(target),
        contentAlignment = Alignment.Center,
    ) {
        GlassButton(
            onClick = onClick,
            shape = androidx.compose.foundation.shape.CircleShape,
            minWidth = target,
            minHeight = target,
            tint = colors.accent.copy(alpha = 0.16f),
            fillBrush = fillBrush,
            releaseHaptic = true,
            onClickLabel = "Send message",
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.Send,
                contentDescription = "Send",
                tint = iconTint,
                modifier = Modifier.size(21.dp),
            )
        }
        Canvas(modifier = Modifier.matchParentSize()) {
            if (pulse.value < 1f) {
                val progress = pulse.value
                drawCircle(
                    color = colors.accent.copy(alpha = (1f - progress) * 0.42f),
                    radius = target.toPx() * (0.46f + progress * 0.26f),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
    }
}
