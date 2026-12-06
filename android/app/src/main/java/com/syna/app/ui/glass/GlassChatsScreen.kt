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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.delay

/**
 * Chats: a neutral list on the canvas, one large Instrument Serif masthead, and
 * no glass conversation cards. The glass search field is a floating control
 * owned by the root so it can refract the live list behind it.
 */
@Composable
fun GlassChatsScreen(
    dark: Boolean,
    searchOpen: Boolean,
    query: String,
    onToggleTheme: () -> Unit,
    onToggleSearch: () -> Unit,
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
    val pinned = filtered.filter { it.pinned }
    val recent = filtered.filterNot { it.pinned }
    val totalUnread = MockConversations.sumOf { it.unread }
    val titleStyle = type.masthead.copy(
        fontSize = glassDisplaySp(54f),
        lineHeight = glassDisplaySp(57f),
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = if (searchOpen) 76.dp else 14.dp,
            bottom = 136.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        if (!searchOpen) {
            item(key = "header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        GlassEyebrow(text = "PRIVATE MESSAGING")
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(
                            text = "Chats",
                            style = titleStyle,
                            color = colors.ink,
                            maxLines = 1,
                        )
                        Text(
                            text = "Wednesday, 6 December · $totalUnread unread",
                            style = type.callout,
                            color = colors.inkTertiary,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Row(
                        modifier = Modifier.padding(top = 1.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NeutralIconButton(
                            icon = Icons.Rounded.Search,
                            contentDescription = "Search conversations",
                            onClick = onToggleSearch,
                        )
                        GlassThemeToggle(dark = dark, onToggle = onToggleTheme)
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item(key = "empty") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceRaised),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SearchOff,
                            contentDescription = null,
                            tint = colors.inkSecondary,
                            modifier = Modifier.size(19.dp),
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
        } else {
            if (pinned.isNotEmpty()) {
                if (query.isBlank()) {
                    item(key = "label-pinned") { GlassSectionLabel("Pinned") }
                }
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
                    .padding(top = 18.dp, bottom = 2.dp),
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
                    text = "Messages are end-to-end encrypted",
                    style = type.caption,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(start = 5.dp),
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
            .glassPress(interaction, pressedScale = 0.986f)
            .clip(RoundedCornerShape(18.dp))
            .background(if (pressed) colors.surfaceRaised else androidx.compose.ui.graphics.Color.Transparent)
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
            .padding(horizontal = 10.dp, vertical = 13.dp),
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
                        tint = colors.inkTertiary,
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
                maxLines = if (isLargeGlassFont()) 3 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Text(
                text = conversation.time,
                style = type.caption,
                color = if (unread) colors.accent else colors.inkTertiary,
                maxLines = 1,
            )
            if (unread) {
                GlassUnreadBadge(count = conversation.unread)
            }
        }
    }
}

/**
 * The floating search control. It is placed by the root outside the content
 * layer so the backdrop records the conversation list behind it.
 */
@Composable
fun GlassSearchPill(
    backdrop: Backdrop,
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
        delay(100)
        focusRequester.requestFocus()
        keyboard?.show()
    }

    GlassSurface(
        backdrop = backdrop,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp),
        shape = CircleShape,
        surfaceTint = colors.glassFillStrong,
        contentPadding = PaddingValues(start = 14.dp, end = 5.dp, top = 4.dp, bottom = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp),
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
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            haptic.tap()
                            if (query.isNotEmpty()) {
                                onQueryChange("")
                            } else {
                                keyboard?.hide()
                                onClose()
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = if (query.isEmpty()) "Close search" else "Clear search",
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}
