package com.syna.app.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.syna.app.ui.isReducedMotion
import kotlin.math.abs
import kotlin.math.sin

/**
 * Chat: a transparent header that becomes a neutral tint once the thread
 * scrolls, solid neutral/coral bubbles, and a single glass composer overlay.
 * The thread itself never uses glass.
 */
@Composable
fun GlassChatScreen(
    conversation: GlassConversation,
    session: GlassPreviewSession,
    contentBottomPadding: Dp,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val messages = session.messages(conversation)
    val typing = session.isTyping(conversation)
    val listState = rememberLazyListState()
    var initialScrollDone by remember(conversation.id) { mutableStateOf(false) }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val headerHeight = if (isLargeGlassFont()) 84.dp else 58.dp
    val headerBlockHeight = statusBarTop + headerHeight + 20.dp
    val scrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 3
        }
    }
    val headerAlpha by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = tween(180, easing = GlassMotion.ComfortableEase),
        label = "chat-header-tint",
    )

    val typingLabel = if (conversation.isGroup) {
        "${conversation.autoReplySender ?: "Someone"} is typing"
    } else {
        "${conversation.name.substringBefore(' ')} is typing"
    }

    LaunchedEffect(conversation.id, messages.size, typing, contentBottomPadding) {
        val target = (1 + messages.size + if (typing) 1 else 0).coerceAtLeast(0)
        if (initialScrollDone) {
            listState.animateScrollToItem(target)
        } else {
            listState.scrollToItem(target)
            initialScrollDone = true
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = headerBlockHeight + 8.dp,
                bottom = contentBottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(key = "security") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    SecurityCaption(text = "End-to-end encrypted, TLS pinned")
                }
            }
            items(messages, key = { it.id }) { message ->
                MessageEntry {
                    MessageBubble(
                        message = message,
                        conversation = conversation,
                    )
                }
            }
            if (typing) {
                item(key = "typing") {
                    GlassTypingRow(
                        label = typingLabel,
                        modifier = Modifier.padding(top = 3.dp, start = 2.dp),
                    )
                }
            }
        }

        // Neutral header tint appears only after the thread moves. No glass.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(headerBlockHeight)
                .background(colors.canvas.copy(alpha = headerAlpha)),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(colors.hairline.copy(alpha = 0.65f * headerAlpha)),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .heightIn(min = headerHeight)
                .padding(start = 8.dp, end = 12.dp)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back to chats",
                onClick = onBack,
                iconSize = 20.dp,
                onClickLabel = "Back to chats",
            )
            GlassAvatar(
                initials = conversation.initials,
                size = 36.dp,
                online = conversation.online,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.name,
                    style = type.title.copy(
                        fontSize = glassDisplaySp(16f, maxScale = 1.65f),
                        lineHeight = glassDisplaySp(20f, maxScale = 1.65f),
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    ),
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = conversation.presence,
                    style = type.caption,
                    color = if (conversation.online) colors.onlineRingStart else colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            GlassIconButton(
                icon = Icons.Rounded.Call,
                contentDescription = "Call ${conversation.name}",
                onClick = {},
                iconSize = 19.dp,
                onClickLabel = "Call ${conversation.name}",
            )
        }
    }
}

@Composable
private fun MessageEntry(content: @Composable () -> Unit) {
    var entered by remember { mutableStateOf(false) }
    val reduced = isReducedMotion()
    LaunchedEffect(Unit) { entered = true }
    val alpha by animateFloatAsState(
        targetValue = if (entered || reduced) 1f else 0f,
        animationSpec = tween(220, easing = GlassMotion.ComfortableEase),
        label = "message-fade",
    )
    val entryScale by animateFloatAsState(
        targetValue = if (entered || reduced) 1f else 0.975f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 430f),
        label = "message-scale",
    )
    val rise by animateDpAsState(
        targetValue = if (entered || reduced) 0.dp else 6.dp,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 440f),
        label = "message-entry",
    )
    Box(
        modifier = Modifier
            .graphicsLayer {
                this.alpha = alpha
                scaleX = entryScale
                scaleY = entryScale
            }
            .offset { IntOffset(0, rise.roundToPx()) },
    ) {
        content()
    }
}

@Composable
private fun MessageBubble(
    message: GlassMessage,
    conversation: GlassConversation,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val maxBubbleWidth = maxWidth * if (isLargeGlassFont()) 0.92f else 0.78f
        val alignment = if (message.fromMe) Alignment.CenterEnd else Alignment.CenterStart
        val shape = if (message.fromMe) GlassBubbleOutgoingShape else GlassBubbleIncomingShape
        val bubbleFill = if (message.fromMe) colors.bubbleOutgoing else colors.bubbleIncoming
        val bubbleInk = if (message.fromMe) colors.bubbleOutgoingInk else colors.bubbleIncomingInk
        val bubbleMeta = if (message.fromMe) colors.bubbleOutgoingMeta else colors.bubbleIncomingMeta
        Column(
            modifier = Modifier
                .align(alignment)
                .widthIn(max = maxBubbleWidth),
        ) {
            if (!message.fromMe && message.sender != null) {
                Text(
                    text = message.sender,
                    style = type.caption.copy(
                        fontFamily = Geist,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                    ),
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(start = 9.dp, bottom = 3.dp),
                )
            }
            val freshOutgoing = message.fromMe && message.id.contains("-out-")
            val glow = remember { Animatable(0f) }
            LaunchedEffect(freshOutgoing) {
                if (freshOutgoing) {
                    glow.snapTo(1f)
                    glow.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(720, easing = GlassMotion.ComfortableEase),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .drawBehind {
                        val amount = glow.value
                        if (amount > 0.01f) {
                            val spread = 5.dp.toPx()
                            drawRoundRect(
                                color = colors.accent.copy(alpha = amount * 0.22f),
                                topLeft = Offset(-spread, -spread),
                                size = androidx.compose.ui.geometry.Size(
                                    width = size.width + spread * 2f,
                                    height = size.height + spread * 2f,
                                ),
                                cornerRadius = CornerRadius(
                                    x = 22.dp.toPx(),
                                    y = 22.dp.toPx(),
                                ),
                                style = Stroke(width = 7.dp.toPx()),
                            )
                        }
                    }
                    .clip(shape)
                    .background(bubbleFill)
                    .border(
                        width = 0.5.dp,
                        color = if (message.fromMe) {
                            colors.bubbleOutgoingEdge
                        } else {
                            colors.bubbleIncomingEdge
                        },
                        shape = shape,
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                if (message.kind == GlassMessageKind.VOICE) {
                    VoiceContent(
                        message = message,
                        contentColor = bubbleInk,
                        accentColor = if (message.fromMe) {
                            colors.accent
                        } else {
                            colors.onlineRingStart
                        },
                        bubbleMeta = bubbleMeta,
                    )
                } else {
                    Text(
                        text = message.text,
                        style = type.bubble,
                        color = bubbleInk,
                    )
                }
                Spacer(modifier = Modifier.height(3.dp))
                MessageMeta(
                    message = message,
                    contentColor = bubbleMeta,
                    iconColor = if (message.read) colors.accent else bubbleMeta,
                    modifier = Modifier.align(Alignment.End),
                )
            }
        }
    }
}

@Composable
private fun MessageMeta(
    message: GlassMessage,
    contentColor: Color,
    iconColor: Color,
    modifier: Modifier = Modifier,
) {
    val type = LocalGlassType.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message.time,
            style = type.bubbleMeta,
            color = contentColor,
        )
        if (message.fromMe) {
            Icon(
                imageVector = if (message.read) Icons.Rounded.DoneAll else Icons.Rounded.Done,
                contentDescription = if (message.read) "Read" else "Sent",
                tint = iconColor,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(12.dp),
            )
        }
    }
}

@Composable
private fun VoiceContent(
    message: GlassMessage,
    contentColor: Color,
    accentColor: Color,
    bubbleMeta: Color,
) {
    val type = LocalGlassType.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(contentColor.copy(alpha = 0.07f))
                .border(0.5.dp, contentColor.copy(alpha = 0.10f), CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = "Play voice message",
                tint = contentColor,
                modifier = Modifier.size(19.dp),
            )
        }
        Waveform(
            modifier = Modifier
                .width(112.dp)
                .height(22.dp),
            color = accentColor,
            restColor = contentColor.copy(alpha = 0.24f),
        )
        Text(
            text = formatVoiceSeconds(message.voiceSeconds),
            style = type.bubbleMeta,
            color = bubbleMeta,
        )
    }
}

@Composable
private fun Waveform(
    modifier: Modifier,
    color: Color,
    restColor: Color,
) {
    Canvas(modifier = modifier) {
        drawWaveform(color, restColor)
    }
}

private fun DrawScope.drawWaveform(color: Color, restColor: Color) {
    val bars = 23
    val gap = 2.dp.toPx()
    val barWidth = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(1f)
    val radius = barWidth * 0.5f
    val centerY = size.height * 0.5f
    repeat(bars) { index ->
        val envelope = sin((index + 1) / (bars + 1f) * Math.PI).toFloat()
        val flutter = 0.5f + 0.5f * abs(sin(index * 1.7f))
        val height = (size.height * (0.20f + 0.80f * envelope * flutter)).coerceAtLeast(barWidth)
        val x = index * (barWidth + gap)
        drawRoundRect(
            color = if (index < 8) color.copy(alpha = 0.88f) else restColor,
            topLeft = Offset(x, centerY - height * 0.5f),
            size = androidx.compose.ui.geometry.Size(barWidth, height),
            cornerRadius = CornerRadius(radius, radius),
        )
    }
}

private fun formatVoiceSeconds(seconds: Int): String {
    val minutes = seconds / 60
    val remaining = seconds % 60
    return "$minutes:${remaining.toString().padStart(2, '0')}"
}
