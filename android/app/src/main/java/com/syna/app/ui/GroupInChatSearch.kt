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
import com.syna.app.data.shortSynaId

/** One matching group message with the sender name resolved for display. */
internal data class GroupSearchResult(
    val messageId: String,
    val snippet: String,
    val senderName: String,
    val timestamp: Long,
    val outgoing: Boolean,
)

/**
 * Resolves the sender label shown on a group search result.
 *
 * The local user is named by their profile, contacts use their saved name, and
 * members without a known name fall back to a shortened Syna ID rather than a
 * generic label, so several unknown senders stay distinguishable.
 */
internal fun groupSenderDisplayName(
    senderIdHex: String,
    selfIdHex: String,
    selfName: String,
    contactNameFor: (String) -> String?,
): String {
    if (senderIdHex.equals(selfIdHex, ignoreCase = true)) {
        return selfName.trim().ifBlank { "You" }
    }
    return contactNameFor(senderIdHex)?.trim().orEmpty()
        .ifBlank { shortSynaId(senderIdHex) }
}

/**
 * Filters the decrypted messages already loaded for this group.
 *
 * The shared local-only [searchMessages] path handles text and attachment file
 * names, expiry, snippets, newest-first ordering, and de-duplication. This
 * wrapper attaches the sender label used by the group result list and keeps the
 * same 50-result cap as the rest of in-chat search.
 */
internal fun groupSearchResults(
    messages: List<ChatMessage>,
    query: String,
    senderNameFor: (String) -> String,
    limit: Int = IN_CHAT_SEARCH_LIMIT,
): List<GroupSearchResult> {
    if (normalizeInChatQuery(query).isEmpty()) return emptyList()
    val byId = messages.associateBy { it.id }
    return inChatSearchHits(messages, query, limit).mapNotNull { hit ->
        val message = byId[hit.messageId] ?: return@mapNotNull null
        GroupSearchResult(
            messageId = hit.messageId,
            snippet = hit.snippet,
            senderName = senderNameFor(message.senderIdHex.orEmpty()),
            timestamp = hit.timestamp,
            outgoing = hit.outgoing,
        )
    }
}

/** Text announced through the polite live region as group results change. */
internal fun groupSearchStatus(query: String, resultCount: Int): String = when {
    normalizeInChatQuery(query).isEmpty() -> "Type to search this group."
    resultCount == 0 -> "No results in this group"
    resultCount == 1 -> "1 result"
    else -> "$resultCount results"
}

/**
 * Inline group search surface shown between the group header and message list.
 *
 * Only messages passed by [GroupChatScreen] are searched; there is no relay or
 * server query. The header action toggles this panel, and choosing a result
 * closes it so the matched bubble can be scrolled to and ring-highlighted.
 */
@Composable
internal fun GroupInChatSearchPanel(
    query: String,
    results: List<GroupSearchResult>,
    onQueryChange: (String) -> Unit,
    onSelect: (GroupSearchResult) -> Unit,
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
                    text = "Find in group",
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
                    .a11yLabel("Search messages and files in this group"),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = groupSearchStatus(normalized, results.size),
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
                results.isEmpty() -> {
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
                        items(results, key = { it.messageId }) { result ->
                            GroupSearchResultRow(
                                result = result,
                                onClick = {
                                    focusManager.clearFocus()
                                    onSelect(result)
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
private fun GroupSearchResultRow(
    result: GroupSearchResult,
    onClick: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                onClickLabel = "Show message from ${result.senderName}",
                onClick = onClick,
            )
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = result.snippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = result.senderName,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (result.outgoing) visuals.accent else visuals.mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = " · ${formatMessageStamp(result.timestamp)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                    maxLines = 1,
                )
            }
        }
    }
}
