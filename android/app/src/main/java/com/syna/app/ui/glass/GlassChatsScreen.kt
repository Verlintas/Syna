package com.syna.app.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Chats: a flat, content-first list on the pure canvas. Twenty-dp margins,
 * 76dp minimum rows, 48dp monogram avatars and a pastel rainbow unread pill.
 * Search is a neutral glass control; compose carries the flowing accent.
 */
@Composable
fun GlassChatsScreen(
    searchOpen: Boolean,
    query: String,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onQueryChange: (String) -> Unit,
    onCompose: () -> Unit,
    onOpenChat: (GlassConversation) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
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
    val titleStyle = type.screenTitle.copy(
        fontSize = glassDisplaySp(32f),
        lineHeight = glassDisplaySp(36f),
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = 18.dp,
            bottom = 200.dp,
        ),
    ) {
        item(key = "header") {
            if (searchOpen) {
                SearchHeader(
                    query = query,
                    onQueryChange = onQueryChange,
                    onClose = onCloseSearch,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Chats",
                        style = titleStyle,
                        color = colors.ink,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    GlassIconButton(
                        icon = Icons.Rounded.Search,
                        contentDescription = "Search conversations",
                        onClick = onOpenSearch,
                        iconSize = 19.dp,
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    ComposeButton(onClick = onCompose)
                }
            }
        }

        if (filtered.isEmpty()) {
            item(key = "empty") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SearchOff,
                        contentDescription = null,
                        tint = colors.inkTertiary,
                        modifier = Modifier.size(20.dp),
                    )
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
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { conversation ->
                ConversationRow(
                    conversation = conversation,
                    onClick = { onOpenChat(conversation) },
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
    val pressed by interaction.collectIsPressedAsState()
    val haptic = rememberGlassHaptic()
    val unread = conversation.unread > 0

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .glassPress(interaction, pressedScale = 0.988f)
            .clip(RoundedCornerShape(16.dp))
            .background(if (pressed) colors.ink.copy(alpha = 0.04f) else androidx.compose.ui.graphics.Color.Transparent)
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
            .semantics(mergeDescendants = true) {
                if (unread) {
                    stateDescription = "${conversation.unread} unread"
                }
            }
            .padding(horizontal = 0.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GlassAvatar(
            initials = conversation.initials,
            size = 48.dp,
            online = conversation.online,
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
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
                        tint = colors.accent,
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
                text = conversation.preview,
                style = type.callout,
                color = if (unread) colors.inkSecondary else colors.inkTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = conversation.time,
                style = type.caption,
                color = colors.inkTertiary,
                maxLines = 1,
            )
            if (unread) {
                UnreadPill(count = conversation.unread)
            }
        }
    }
}

@Composable
private fun ComposeButton(onClick: () -> Unit) {
    val colors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val brush = rememberGlassAccentBrush(accent, colors.isDark)
    GlassIconButton(
        icon = Icons.Rounded.AddComment,
        contentDescription = "New message",
        onClick = onClick,
        iconSize = 19.dp,
        tint = glassAccentInk(accent, colors.isDark),
        fillBrush = brush,
        onClickLabel = "New message",
    )
}

@Composable
private fun UnreadPill(count: Int) {
    val colors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val brush = rememberGlassUnreadBrush(accent, colors.isDark)
    Box(
        modifier = Modifier
            .heightIn(min = 18.dp)
            .widthIn(min = 18.dp)
            .clip(CircleShape)
            .background(brush)
            .padding(horizontal = 5.dp, vertical = 1.dp)
            .semantics { stateDescription = "$count unread" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = count.toString(),
            style = LocalGlassType.current.bubbleMeta.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = glassUnreadInk(accent, colors.isDark),
            maxLines = 1,
        )
    }
}

@Composable
private fun SearchHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val haptic = rememberGlassHaptic()

    LaunchedEffect(Unit) {
        delay(80)
        focusRequester.requestFocus()
        keyboard?.show()
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.surfaceRaised)
                .padding(horizontal = 13.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(18.dp),
            )
            BasicTextField(
                value = query,
                onValueChange = { onQueryChange(it.take(80)) },
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                singleLine = true,
                textStyle = type.body.copy(color = colors.ink),
                cursorBrush = SolidColor(colors.accent),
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
        }
        GlassIconButton(
            icon = Icons.Rounded.Close,
            contentDescription = if (query.isEmpty()) "Close search" else "Clear search",
            onClick = {
                if (query.isNotEmpty()) {
                    haptic.tap()
                    onQueryChange("")
                } else {
                    keyboard?.hide()
                    onClose()
                }
            },
            iconSize = 18.dp,
        )
    }
}
