package com.syna.app.ui.next.screens.group

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.ChatFixtures
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.DeliveryState
import com.syna.app.ui.next.state.chat.GroupActions
import com.syna.app.ui.next.state.chat.MessageContent
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme

@Composable
fun DemoGroupChatScreen(
    initial: com.syna.app.ui.next.state.chat.GroupUiState = ChatFixtures.groupChat(),
) {
    var state by remember { mutableStateOf(initial) }
    val chatActions = ChatActions(
        onDraftChange = { draft ->
            state = state.copy(
                chat = state.chat.copy(composer = state.chat.composer.copy(draft = draft)),
            )
        },
        onSend = { text, reply, _ ->
            if (text.isNotBlank()) {
                val now = System.currentTimeMillis()
                val message = ChatMessageUi(
                    id = "group-local-$now",
                    senderId = state.selfId,
                    senderName = "You",
                    senderInitials = "YO",
                    outgoing = true,
                    timestampMs = now,
                    content = MessageContent.Text(text),
                    delivery = DeliveryState.SENDING,
                )
                state = state.copy(
                    chat = state.chat.copy(
                        messages = state.chat.messages + message,
                        composer = state.chat.composer.copy(draft = "", reply = null),
                    ),
                )
            }
        },
        onToggleReaction = { id, emoji ->
            state = state.copy(
                chat = state.chat.copy(
                    messages = state.chat.messages.map { message ->
                        if (message.id != id) return@map message
                        val existing = message.reactions.firstOrNull { it.emoji == emoji }
                        message.copy(
                            reactions = when {
                                existing == null -> message.reactions +
                                    com.syna.app.ui.next.state.chat.ReactionUi(emoji, 1, true)
                                existing.selfReacted -> message.reactions.filterNot {
                                    it.emoji == emoji
                                }
                                else -> message.reactions.map {
                                    if (it.emoji == emoji) {
                                        it.copy(count = it.count + 1, selfReacted = true)
                                    } else {
                                        it
                                    }
                                }
                            },
                        )
                    },
                ),
            )
        },
        onRevealBurn = {},
    )
    GroupChatScreen(
        state = state,
        actions = GroupActions(chat = chatActions),
    )
}

@Preview(name = "Group info · 412", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun GroupInfoPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        GroupInfoSheet(
            visible = true,
            group = ChatFixtures.groupChat(),
            actions = GroupActions(),
            onDismiss = {},
        )
    }
}

@Preview(name = "Group info · members · 320 · 200%", widthDp = 320, heightDp = 900, fontScale = 2f, showBackground = true)
@Composable
private fun GroupInfoLargePreview() {
    SynaTheme(appearance = SynaAppearance.PURE_PAPER, accent = SynaAccent.EMBER) {
        GroupInfoSheet(
            visible = true,
            group = ChatFixtures.groupChat(),
            actions = GroupActions(),
            onDismiss = {},
        )
    }
}

@Preview(name = "Group info · owner actions · 360", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun GroupInfoOwnerPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.AURORA) {
        GroupInfoSheet(
            visible = true,
            group = ChatFixtures.groupChatAsOwner(),
            actions = GroupActions(),
            onDismiss = {},
        )
    }
}

@Preview(name = "Group events · 320 · 200%", widthDp = 320, heightDp = 900, fontScale = 2f, showBackground = true)
@Composable
private fun GroupEventsPreview() {
    val group = ChatFixtures.groupChat()
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.EMBER) {
        GroupChatScreen(
            state = group.copy(
                chat = group.chat.copy(
                    messages = emptyList(),
                    pinned = null,
                    typing = com.syna.app.ui.next.state.chat.TypingUi(),
                    search = com.syna.app.ui.next.state.chat.ChatSearchUiState(),
                ),
            ),
            actions = GroupActions(),
        )
    }
}

@Preview(name = "Group chat demo · 360", widthDp = 360, heightDp = 860, showBackground = true)
@Composable
private fun GroupDemoPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.AURORA) {
        DemoGroupChatScreen()
    }
}
