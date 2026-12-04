package com.syna.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageSearchHit
import com.syna.app.data.searchMessages

/** Matches the global search cap and keeps the inline panel responsive. */
internal const val IN_CHAT_SEARCH_LIMIT = 50

/** Long enough for a file name, short enough to keep filtering instant. */
internal const val IN_CHAT_SEARCH_QUERY_MAX = 200

/**
 * Trims the raw query so leading/trailing whitespace never becomes part of the
 * match, then bounds it to [IN_CHAT_SEARCH_QUERY_MAX]. Inner spacing is
 * preserved because attachment file names may use it.
 */
internal fun normalizeInChatQuery(raw: String): String =
    raw.trim().take(IN_CHAT_SEARCH_QUERY_MAX)

/**
 * Filters the decrypted messages already loaded for this conversation.
 *
 * The existing local-only [searchMessages] helper handles text and attachment
 * file names, expiry, snippets, newest-first ordering, and de-duplication.
 * This wrapper normalizes the query and enforces the in-chat display cap.
 */
internal fun inChatSearchHits(
    messages: List<ChatMessage>,
    query: String,
    limit: Int = IN_CHAT_SEARCH_LIMIT,
): List<MessageSearchHit> {
    val normalized = normalizeInChatQuery(query)
    if (normalized.isEmpty()) return emptyList()
    return searchMessages(
        messages = messages,
        query = normalized,
        limit = limit.coerceIn(0, IN_CHAT_SEARCH_LIMIT),
    )
}

/** Text announced through the polite live region as results change. */
internal fun inChatSearchStatus(query: String, resultCount: Int): String = when {
    normalizeInChatQuery(query).isEmpty() -> "Type to search this chat."
    resultCount == 0 -> "No results"
    resultCount == 1 -> "1 result"
    else -> "$resultCount results"
}

/**
 * Inline search surface shown between the chat header and the message list.
 *
 * It deliberately searches only the messages passed by [ChatScreen]; no relay
 * or server call is involved. The header search action toggles this panel, and
 * selecting a result closes it and lets the chat scroll to and briefly
 * highlight the matched bubble.
 */
@Composable
internal fun InChatSearchPanel(
    query: String,
    hits: List<MessageSearchHit>,
    onQueryChange: (String) -> Unit,
    onSelect: (MessageSearchHit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val normalized = normalizeInChatQuery(query)
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = visuals.surface.copy(alpha = 0.98f),
        border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = visuals.mutedText,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Find in chat",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .headingSemantics(),
                )
            }
            TextField(
                value = query,
                onValueChange = { onQueryChange(it.take(IN_CHAT_SEARCH_QUERY_MAX)) },
                placeholder = {
                    Text(
                        text = "Search messages and files",
                        style = MaterialTheme.typography.bodyMedium,
                        color = visuals.mutedText.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        tint = visuals.mutedText,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        HeaderIconButton(
                            icon = Icons.Outlined.Close,
                            contentDescription = "Clear search",
                            onClick = {
                                onQueryChange("")
                                runCatching { focusRequester.requestFocus() }
                            },
                        )
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { focusManager.clearFocus() },
                ),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = visuals.raised,
                    unfocusedContainerColor = visuals.raised,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = visuals.accent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .a11yLabel("Search messages and files in this chat"),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = inChatSearchStatus(normalized, hits.size),
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
                modifier = if (normalized.isEmpty()) {
                    Modifier
                } else {
                    Modifier.politeLiveRegion()
                },
            )
            when {
                normalized.isEmpty() -> {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Only messages and attachment names already loaded on this " +
                            "device are searched.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                }
                hits.isEmpty() -> {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Try another word or an attachment file name.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                }
                else -> {
                    Text(
                        text = "Newest first · up to $IN_CHAT_SEARCH_LIMIT results",
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.mutedText,
                    )
                    Spacer(Modifier.height(2.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        items(hits, key = { it.messageId }) { hit ->
                            InChatSearchResultRow(
                                hit = hit,
                                onClick = {
                                    focusManager.clearFocus()
                                    onSelect(hit)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InChatSearchResultRow(
    hit: MessageSearchHit,
    onClick: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                onClickLabel = "Show message in chat",
                onClick = onClick,
            )
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = hit.snippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (hit.outgoing) "You" else "Them",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hit.outgoing) visuals.accent else visuals.mutedText,
                )
                Text(
                    text = " · ${formatMessageStamp(hit.timestamp)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                )
            }
        }
    }
}
