package com.syna.app.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * Contacts: a clean people list over the pure canvas. The add control is the
 * only glass on the screen; rows and the search field stay solid and quiet.
 */
@Composable
fun GlassContactsScreen(
    onOpenChat: (GlassConversation) -> Unit,
    onAddContact: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    var query by rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    val filtered = remember(query) {
        if (query.isBlank()) {
            MockConversations
        } else {
            MockConversations.filter { conversation ->
                conversation.name.contains(query, ignoreCase = true) ||
                    contactHandle(conversation).contains(query, ignoreCase = true)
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
        item(key = "contacts-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Contacts",
                    style = titleStyle,
                    color = colors.ink,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                GlassIconButton(
                    icon = Icons.Rounded.PersonAdd,
                    contentDescription = "Add contact",
                    onClick = onAddContact,
                    iconSize = 20.dp,
                    onClickLabel = "Add contact",
                )
            }
        }

        item(key = "contacts-search") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .clip(RoundedCornerShape(23.dp))
                    .background(colors.surfaceRaised)
                    .border(0.5.dp, colors.hairline, RoundedCornerShape(23.dp))
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = colors.inkTertiary,
                    modifier = Modifier.size(17.dp),
                )
                BasicTextField(
                    value = query,
                    onValueChange = { query = it.take(80) },
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 12.dp),
                    singleLine = true,
                    textStyle = type.body.copy(color = colors.ink),
                    cursorBrush = SolidColor(colors.accent),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "Search people",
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
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (filtered.isEmpty()) {
            item(key = "contacts-empty") {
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
                            text = "No contacts found",
                            style = type.title,
                            color = colors.ink,
                        )
                        Text(
                            text = "Try a name or a Syna ID.",
                            style = type.callout,
                            color = colors.inkSecondary,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { conversation ->
                ContactRow(
                    conversation = conversation,
                    onClick = { onOpenChat(conversation) },
                )
            }
        }
    }
}

@Composable
private fun ContactRow(
    conversation: GlassConversation,
    onClick: () -> Unit,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val interaction = remember(conversation.id) { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = rememberGlassHaptic()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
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
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GlassAvatar(
            initials = conversation.initials,
            size = 44.dp,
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
            Text(
                text = contactHandle(conversation),
                style = type.mono,
                color = colors.inkTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = colors.inkTertiary,
            modifier = Modifier.size(16.dp),
        )
    }
}

private fun contactHandle(conversation: GlassConversation): String =
    "syna.id/" + conversation.name.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), ".")
