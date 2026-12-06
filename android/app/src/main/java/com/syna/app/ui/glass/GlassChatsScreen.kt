package com.syna.app.ui.glass

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Chats: editorial serif title, a quiet search reveal, then five glass
 * conversation rows. The ambient field remains visible between cards, not
 * behind a full-screen translucent sheet.
 */
@Composable
fun GlassChatsScreen(
    dark: Boolean,
    onToggleTheme: () -> Unit,
    onOpenChat: (GlassConversation) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            delay(140)
            focusRequester.requestFocus()
        } else {
            keyboard?.hide()
        }
    }

    val filtered = remember(query) {
        if (query.isBlank()) {
            MockConversations
        } else {
            MockConversations.filter {
                it.name.contains(query, ignoreCase = true) ||
                    it.preview.contains(query, ignoreCase = true)
            }
        }
    }
    val pinned = filtered.filter { it.pinned }
    val recent = filtered.filterNot { it.pinned }
    val totalUnread = MockConversations.sumOf { it.unread }
    val titleStyle = type.display.copy(
        fontSize = glassDisplaySp(56f),
        lineHeight = glassDisplaySp(59f),
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 132.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        GlassEyebrow(text = "SYNA / PRIVATE MESSAGING")
                        Spacer(modifier = Modifier.size(9.dp))
                        Text(
                            text = "Chats",
                            style = titleStyle,
                            color = colors.ink,
                            maxLines = 1,
                        )
                        Spacer(modifier = Modifier.size(3.dp))
                        Text(
                            text = "Wednesday, 6 December · $totalUnread unread",
                            style = type.callout,
                            color = colors.inkTertiary,
                        )
                    }
                    Row(
                        modifier = Modifier.padding(top = 1.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        GlassIconButton(
                            icon = if (searchOpen) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = if (searchOpen) "Close search" else "Search conversations",
                            onClick = {
                                searchOpen = !searchOpen
                                if (!searchOpen) query = ""
                            },
                            tint = colors.cyan,
                            selected = searchOpen,
                        )
                        GlassThemeToggle(dark = dark, onToggle = onToggleTheme)
                    }
                }
                AnimatedVisibility(
                    visible = searchOpen,
                    enter = expandVertically(animationSpec = androidx.compose.animation.core.tween(GlassMotion.STANDARD_MS, easing = GlassMotion.ComfortableEase)) +
                        fadeIn(animationSpec = androidx.compose.animation.core.tween(GlassMotion.STANDARD_MS)),
                    exit = shrinkVertically(animationSpec = androidx.compose.animation.core.tween(180, easing = GlassMotion.ExitEase)) +
                        fadeOut(animationSpec = androidx.compose.animation.core.tween(120)),
                ) {
                    GlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp),
                        shape = CircleShape,
                        tint = colors.cyan,
                        secondaryTint = colors.violet,
                        contentPadding = PaddingValues(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 46.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = colors.inkTertiary,
                                modifier = Modifier.size(18.dp),
                            )
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it.take(80) },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(focusRequester),
                                singleLine = true,
                                textStyle = type.body.copy(color = colors.ink),
                                cursorBrush = SolidColor(colors.coral),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                                decorationBox = { inner ->
                                    Box(contentAlignment = Alignment.CenterStart) {
                                        if (query.isEmpty()) {
                                            Text(
                                                text = "Search conversations",
                                                style = type.body,
                                                color = colors.inkTertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        inner()
                                    }
                                },
                            )
                            val haptic = rememberGlassHaptic()
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        role = Role.Button,
                                        onClick = {
                                            haptic.tap()
                                            query = ""
                                            searchOpen = false
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Close search",
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.size(4.dp))
            }
        }

        if (filtered.isEmpty()) {
            item(key = "empty") {
                GlassCard(
                    tint = colors.cyan,
                    contentPadding = PaddingValues(22.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .background(
                                    color = colors.ink.copy(alpha = 0.06f),
                                    shape = CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SearchOff,
                                contentDescription = null,
                                tint = colors.inkSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Column {
                            Text(
                                text = "No conversations found",
                                style = type.title,
                                color = colors.ink,
                            )
                            Text(
                                text = "Try a name or a word from a preview.",
                                style = type.callout,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                    }
                }
            }
        } else {
            if (query.isBlank() && pinned.isNotEmpty()) {
                item(key = "label-pinned") { GlassSectionLabel("Pinned") }
                items(pinned, key = { "pinned-${it.id}" }) { conversation ->
                    ConversationRow(
                        conversation = conversation,
                        onClick = { onOpenChat(conversation) },
                    )
                }
            }
            if (recent.isNotEmpty()) {
                if (query.isBlank()) {
                    item(key = "label-recent") { GlassSectionLabel("Recent") }
                }
                items(recent, key = { it.id }) { conversation ->
                    ConversationRow(
                        conversation = conversation,
                        onClick = { onOpenChat(conversation) },
                    )
                }
            }
        }

        item(key = "encryption") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = colors.inkTertiary,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "Messages are end-to-end encrypted",
                    style = type.caption,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun ConversationRow(
    conversation: GlassConversation,
    onClick: () -> Unit,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val interaction = remember(conversation.id) { MutableInteractionSource() }
    val haptic = rememberGlassHaptic()
    val tint = when (conversation.id) {
        "mira" -> colors.coral
        "atlas" -> colors.violet
        "elias" -> colors.mint
        "sunday" -> colors.peach
        else -> colors.violet
    }
    val unread = conversation.unread > 0

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glassPress(interaction, pressedScale = 0.982f),
    ) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            tint = tint,
            secondaryTint = colors.cyan,
            intensity = if (unread) 1.22f else 0.92f,
            contentPadding = PaddingValues(0.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Open conversation with ${conversation.name}",
                        onClick = {
                            haptic.tap()
                            onClick()
                        },
                    )
                    .semantics(mergeDescendants = true) {}
                    .padding(horizontal = 13.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GlassAvatar(
                    initials = conversation.initials,
                    colors = conversation.avatarColors,
                    size = 50.dp,
                    online = conversation.online,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = conversation.name,
                                style = type.title,
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (conversation.pinned) {
                                Icon(
                                    imageVector = Icons.Rounded.PushPin,
                                    contentDescription = "Pinned",
                                    tint = colors.coral.copy(alpha = 0.9f),
                                    modifier = Modifier
                                        .padding(start = 5.dp)
                                        .size(12.dp),
                                )
                            }
                            if (conversation.muted) {
                                Icon(
                                    imageVector = Icons.Rounded.NotificationsOff,
                                    contentDescription = "Muted",
                                    tint = colors.inkTertiary,
                                    modifier = Modifier
                                        .padding(start = 5.dp)
                                        .size(12.dp),
                                )
                            }
                        }
                        Text(
                            text = conversation.time,
                            style = type.caption,
                            color = if (unread) colors.coral else colors.inkTertiary,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            Text(
                                text = conversation.preview,
                                style = type.callout,
                                color = if (unread) colors.inkSecondary else colors.inkTertiary,
                                // Wrap rather than ellipsize: this keeps every mock
                                // preview readable and avoids a text-overflow paint
                                // glitch seen with the Instrument Sans build on API 35.
                                maxLines = if (isLargeGlassFont()) 3 else 2,
                            )
                        }
                        if (unread) {
                            Spacer(modifier = Modifier.size(8.dp))
                            GlassUnreadBadge(count = conversation.unread)
                        }
                    }
                }
            }
        }
    }
}
