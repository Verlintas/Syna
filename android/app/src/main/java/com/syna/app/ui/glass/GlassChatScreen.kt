package com.syna.app.ui.glass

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * Chat: one high-contrast one-to-one thread (or a group thread when opened
 * from the list), with a glass contact header, warm luminous outgoing bubbles,
 * neutral incoming glass, read receipts and an animated typing pill.
 */
@Composable
fun GlassChatScreen(
    conversation: GlassConversation,
    session: GlassPreviewSession,
    dark: Boolean,
    imeVisible: Boolean,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val messages = session.messages(conversation)
    val typing = session.isTyping(conversation)
    val draft = session.draft(conversation)
    val listState = rememberLazyListState()
    var pendingReply by remember(conversation.id) { mutableStateOf(false) }
    var initialScrollDone by remember(conversation.id) { mutableStateOf(false) }

    val tint = when (conversation.id) {
        "mira" -> colors.coral
        "atlas" -> colors.violet
        "elias" -> colors.mint
        "sunday" -> colors.peach
        else -> colors.violet
    }
    val typingLabel = if (conversation.isGroup) {
        "${conversation.autoReplySender ?: "Someone"} is typing"
    } else {
        "${conversation.name.substringBefore(' ')} is typing"
    }

    LaunchedEffect(conversation.id, pendingReply) {
        if (pendingReply) {
            delay(1_900)
            session.deliverReply(conversation)
            pendingReply = false
        }
    }

    LaunchedEffect(conversation.id, messages.size, typing, imeVisible) {
        val target = (1 + messages.size + if (typing) 1 else 0).coerceAtLeast(0)
        if (initialScrollDone) {
            listState.animateScrollToItem(target)
        } else {
            listState.scrollToItem(target)
            initialScrollDone = true
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassSurface(
                modifier = Modifier.weight(1f),
                shape = GlassLargeShape,
                tint = tint,
                secondaryTint = colors.cyan,
                intensity = 1.1f,
                refract = true,
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    GlassAvatar(
                        initials = conversation.initials,
                        colors = conversation.avatarColors,
                        size = 42.dp,
                        online = conversation.online,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = conversation.name,
                            style = type.title,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier.padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            GlassPresenceDot(
                                color = if (conversation.online) colors.mint else colors.inkTertiary,
                            )
                            Text(
                                text = conversation.presence,
                                style = type.caption,
                                color = if (conversation.online) colors.mint else colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (conversation.isGroup) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "End-to-end encrypted group",
                            tint = colors.inkTertiary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
            GlassThemeToggle(dark = dark, onToggle = onToggleTheme)
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
            item(key = "security") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, bottom = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    GlassSecurityPill(text = "End-to-end encrypted · TLS pinned")
                }
            }
            item(key = "day") {
                Text(
                    text = "TODAY",
                    style = type.overline,
                    color = colors.inkTertiary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 3.dp),
                )
            }
            items(messages, key = { it.id }) { message ->
                MessageEntry {
                    MessageBubble(
                        message = message,
                        conversation = conversation,
                        tint = tint,
                    )
                }
            }
            if (typing) {
                item(key = "typing") {
                    GlassTypingRow(
                        label = typingLabel,
                        initials = conversation.initials,
                        avatarColors = conversation.avatarColors,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
        }
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(22.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                colors.canvas.copy(alpha = 0.88f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp),
        ) {
            GlassComposer(
                value = draft,
                onValueChange = { session.setDraft(conversation, it) },
                onSend = {
                    if (draft.isNotBlank()) {
                        session.send(conversation, draft)
                        session.setDraft(conversation, "")
                        pendingReply = true
                    }
                },
                contactName = conversation.name.substringBefore(' '),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = colors.inkTertiary,
                    modifier = Modifier.size(11.dp),
                )
                Text(
                    text = if (conversation.isGroup) {
                        "Only members of this group can read this"
                    } else {
                        "Only you and ${conversation.name.substringBefore(' ')} can read this"
                    },
                    style = type.caption,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(start = 5.dp),
                )
            }
            Spacer(modifier = Modifier.height(if (imeVisible) 10.dp else 136.dp))
        }
    }
}

@Composable
private fun MessageEntry(content: @Composable () -> Unit) {
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val rise by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (entered) 0.dp else 7.dp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 0.84f,
            stiffness = 420f,
        ),
        label = "message-entry",
    )
    Box(
        modifier = Modifier.offset {
            androidx.compose.ui.unit.IntOffset(0, rise.roundToPx())
        },
    ) {
        content()
    }
}

@Composable
private fun MessageBubble(
    message: GlassMessage,
    conversation: GlassConversation,
    tint: Color,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val maxBubbleWidth = maxWidth * if (isLargeGlassFont()) 0.92f else 0.79f
        val alignment = if (message.fromMe) Alignment.CenterEnd else Alignment.CenterStart
        Column(
            modifier = Modifier
                .align(alignment)
                .widthIn(max = maxBubbleWidth),
        ) {
            if (!message.fromMe && message.sender != null) {
                Text(
                    text = message.sender,
                    style = type.caption,
                    color = tint,
                    modifier = Modifier.padding(start = 9.dp, bottom = 3.dp),
                )
            }
            if (message.fromMe) {
                LuminousGlassSurface(
                    shape = GlassBubbleOutgoingShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Column {
                        if (message.kind == GlassMessageKind.VOICE) {
                            VoiceContent(
                                message = message,
                                contentColor = colors.onLuminous,
                                accentColor = colors.onLuminous,
                            )
                        } else {
                            Text(
                                text = message.text,
                                style = type.bubble,
                                color = colors.onLuminous,
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        MessageMeta(
                            message = message,
                            contentColor = colors.onLuminous.copy(alpha = 0.62f),
                            iconColor = colors.onLuminous.copy(alpha = 0.72f),
                            modifier = Modifier.align(Alignment.End),
                        )
                    }
                }
            } else {
                GlassSurface(
                    shape = GlassBubbleIncomingShape,
                    tint = tint,
                    secondaryTint = colors.cyan,
                    intensity = 0.85f,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Column {
                        if (message.kind == GlassMessageKind.VOICE) {
                            VoiceContent(
                                message = message,
                                contentColor = colors.ink,
                                accentColor = tint,
                            )
                        } else {
                            Text(
                                text = message.text,
                                style = type.bubble,
                                color = colors.ink,
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        MessageMeta(
                            message = message,
                            contentColor = colors.inkTertiary,
                            iconColor = colors.inkTertiary,
                            modifier = Modifier.align(Alignment.End),
                        )
                    }
                }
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
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(colors.ink.copy(alpha = 0.08f))
                .border(0.8.dp, colors.ink.copy(alpha = 0.12f), CircleShape)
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
        )
        Text(
            text = formatVoiceSeconds(message.voiceSeconds),
            style = type.bubbleMeta,
            color = contentColor.copy(alpha = 0.8f),
        )
    }
}

@Composable
private fun Waveform(
    modifier: Modifier,
    color: Color,
) {
    Canvas(modifier = modifier) {
        drawWaveform(color)
    }
}

private fun DrawScope.drawWaveform(color: Color) {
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
            color = color.copy(alpha = if (index < 8) 0.85f else 0.45f),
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
