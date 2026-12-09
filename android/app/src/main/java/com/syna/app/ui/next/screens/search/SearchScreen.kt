package com.syna.app.ui.next.screens.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassCircularProgress
import com.syna.app.ui.next.controls.GlassSearchField
import com.syna.app.ui.next.controls.GlassSegmentedControl
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.screens.home.HomeSectionLabel
import com.syna.app.ui.next.screens.home.PreviewThemeFrame
import com.syna.app.ui.next.screens.home.ScreenFootnote
import com.syna.app.ui.next.state.home.HomeFixtures
import com.syna.app.ui.next.state.home.SearchCallbacks
import com.syna.app.ui.next.state.home.SearchScreenState
import com.syna.app.ui.next.state.home.SearchScope
import com.syna.app.ui.next.state.home.SearchStatus
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance

/**
 * Search destination.
 *
 * Ready, loading, results, empty and error are explicit states. The result
 * sections are driven by the same scope control the user sees, so "People"
 * cannot secretly include message hits.
 */
@Composable
fun SearchScreen(
    state: SearchScreenState,
    callbacks: SearchCallbacks,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val layoutDirection = LocalLayoutDirection.current
    val spacing = LocalSynaSpacing.current
    val colors = LocalSynaColors.current

    SynaWithViewport(modifier = modifier) { viewport ->
        SynaScaffold(
            header = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    SearchHeader(
                        serverName = state.serverName,
                        avatarPath = state.avatarPath,
                        onClose = callbacks.onClose,
                        modifier = Modifier.widthIn(max = viewport.contentMaxWidth),
                        gutter = viewport.gutter,
                    )
                }
            },
            content = { scaffoldModifier ->
                Box(
                    modifier = scaffoldModifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .widthIn(max = viewport.contentMaxWidth)
                            .fillMaxSize()
                            .imePadding(),
                        contentPadding = PaddingValues(
                            start = viewport.gutter + contentPadding.calculateStartPadding(layoutDirection),
                            end = viewport.gutter + contentPadding.calculateEndPadding(layoutDirection),
                            top = contentPadding.calculateTopPadding() + spacing.xs,
                            bottom = contentPadding.calculateBottomPadding() + spacing.giant,
                        ),
                    ) {
                        item(key = "field") {
                            GlassSearchField(
                                value = state.query,
                                onValueChange = callbacks.onQueryChange,
                                placeholder = "People, messages and files",
                                onSearch = {},
                            )
                        }
                        item(key = "scope") {
                            GlassSegmentedControl(
                                options = SearchScope.entries,
                                selected = state.scope,
                                onSelect = callbacks.onScopeChange,
                                label = { it.label },
                                modifier = Modifier.padding(top = spacing.sm),
                            )
                        }

                        when (state.status) {
                            SearchStatus.IDLE -> item(key = "ready") {
                                SearchReadyContent(
                                    state = state,
                                    onRecentClick = callbacks.onRecentClick,
                                    onClearRecent = callbacks.onClearRecent,
                                    onOpenPerson = callbacks.onOpenPerson,
                                )
                            }

                            SearchStatus.LOADING -> item(key = "loading") {
                                SearchLoading()
                            }

                            SearchStatus.RESULTS -> {
                                item(key = "result-summary") {
                                    Text(
                                        text = if (state.visibleCount() == 1) {
                                            "1 result for “${state.query.trim()}”"
                                        } else {
                                            "${state.visibleCount()} results for “${state.query.trim()}”"
                                        },
                                        style = LocalSynaTypography.current.bodySmall,
                                        color = colors.inkSecondary,
                                        modifier = Modifier.padding(top = spacing.md, start = spacing.lg),
                                    )
                                }
                                val sections = state.sections()
                                sections.forEach { section ->
                                    item(key = "header-${section.scope.name}") {
                                        HomeSectionLabel(
                                            text = section.title,
                                            count = section.count,
                                            modifier = Modifier
                                                .padding(top = spacing.md)
                                                .semantics { heading() },
                                        )
                                    }
                                    when (section.scope) {
                                        SearchScope.PEOPLE -> state.people.forEachIndexed { index, person ->
                                            item(key = "person-${person.id}") {
                                                PersonResultRow(
                                                    person = person,
                                                    onClick = { callbacks.onOpenPerson(person.id) },
                                                    showDivider = index != state.people.lastIndex,
                                                )
                                            }
                                        }

                                        SearchScope.MESSAGES -> state.messages.forEachIndexed { index, message ->
                                            item(key = "message-${message.id}") {
                                                MessageResultRow(
                                                    message = message,
                                                    query = state.query,
                                                    onClick = { callbacks.onOpenMessage(message.id) },
                                                    avatarPath = state.people
                                                        .firstOrNull { person ->
                                                            if (message.group) {
                                                                message.senderName != null &&
                                                                    person.displayName == message.senderName
                                                            } else {
                                                                person.id == message.chatId
                                                            }
                                                        }
                                                        ?.avatarPath,
                                                    showDivider = index != state.messages.lastIndex,
                                                )
                                            }
                                        }

                                        SearchScope.FILES -> state.files.forEachIndexed { index, file ->
                                            item(key = "file-${file.id}") {
                                                FileResultRow(
                                                    file = file,
                                                    onClick = { callbacks.onOpenFile(file.id) },
                                                    showDivider = index != state.files.lastIndex,
                                                )
                                            }
                                        }

                                        SearchScope.ALL -> Unit
                                    }
                                }
                                if (state.selectedSectionEmpty()) {
                                    item(key = "scope-empty") {
                                        SearchMessagePanel(
                                            title = if (state.scope == SearchScope.ALL) {
                                                "No results"
                                            } else {
                                                "No ${state.scope.label.lowercase()} results"
                                            },
                                            body = state.emptyMessage,
                                            error = false,
                                            onRetry = callbacks.onRetry,
                                            onClearQuery = { callbacks.onQueryChange("") },
                                            serverName = state.serverName,
                                            avatarPath = state.avatarPath,
                                            modifier = Modifier.padding(top = spacing.xl),
                                        )
                                    }
                                }
                                item(key = "footnote") {
                                    ScreenFootnote(
                                        text = "Results are ranked locally. Media content is searched by " +
                                            "file name, not by image or audio recognition.",
                                    )
                                }
                            }

                            SearchStatus.EMPTY -> item(key = "empty") {
                                SearchMessagePanel(
                                    title = "No results",
                                    body = state.emptyMessage,
                                    error = false,
                                    onRetry = callbacks.onRetry,
                                    onClearQuery = { callbacks.onQueryChange("") },
                                    serverName = state.serverName,
                                    avatarPath = state.avatarPath,
                                    modifier = Modifier.padding(top = spacing.xl),
                                )
                            }

                            SearchStatus.ERROR -> item(key = "error") {
                                SearchMessagePanel(
                                    title = "Search is unavailable",
                                    body = state.error ?: "The search index could not be reached.",
                                    error = true,
                                    onRetry = callbacks.onRetry,
                                    onClearQuery = { callbacks.onQueryChange("") },
                                    serverName = state.serverName,
                                    avatarPath = state.avatarPath,
                                    modifier = Modifier.padding(top = spacing.xl),
                                )
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun SearchLoading() {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg, vertical = spacing.xxl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        GlassCircularProgress(
            progress = null,
            size = 30.dp,
            strokeWidth = 2.dp,
            contentDescription = "Searching",
        )
        Column {
            Text(
                text = "Searching this server",
                style = type.label,
                color = colors.ink,
            )
            Text(
                text = "People, message text and file names are checked locally.",
                style = type.bodySmall,
                color = colors.inkSecondary,
            )
        }
    }
}

@Composable
fun SearchPreviewHost(
    state: SearchScreenState = HomeFixtures.searchResults,
    appearance: SynaAppearance = SynaAppearance.default,
    accent: SynaAccent = SynaAccent.default,
    reducedMotion: Boolean = false,
    fontScale: Float? = null,
) {
    var current by remember(state) { mutableStateOf(state) }
    val toast = rememberGlassToastState()
    val fixtures = HomeFixtures.searchResults

    fun applyQuery(query: String) {
        val trimmed = query.trim()
        current = when {
            trimmed.isEmpty() -> current.copy(
                query = query,
                status = SearchStatus.IDLE,
                people = HomeFixtures.searchIdle.people,
                messages = emptyList(),
                files = emptyList(),
            )

            trimmed.equals("zephyr", ignoreCase = true) -> current.copy(
                query = query,
                status = SearchStatus.EMPTY,
                people = emptyList(),
                messages = emptyList(),
                files = emptyList(),
            )

            trimmed.length < 2 -> current.copy(
                query = query,
                status = SearchStatus.IDLE,
                people = emptyList(),
                messages = emptyList(),
                files = emptyList(),
            )

            else -> current.copy(
                query = query,
                status = SearchStatus.RESULTS,
                people = fixtures.people,
                messages = fixtures.messages,
                files = fixtures.files,
            )
        }
    }

    val callbacks = SearchCallbacks(
        onQueryChange = ::applyQuery,
        onScopeChange = { scope -> current = current.copy(scope = scope) },
        onRetry = {
            current = current.copy(
                status = SearchStatus.RESULTS,
                people = fixtures.people,
                messages = fixtures.messages,
                files = fixtures.files,
                error = null,
            )
            toast.show("Search index reloaded")
        },
        onOpenPerson = { id ->
            val person = current.people.firstOrNull { it.id == id }?.displayName ?: "person"
            toast.show("Open $person")
        },
        onOpenMessage = { id ->
            val chat = current.messages.firstOrNull { it.id == id }?.chatTitle ?: "message"
            toast.show("Open message", supporting = chat)
        },
        onOpenFile = { id ->
            val file = current.files.firstOrNull { it.id == id }?.name ?: "file"
            toast.show("Open file", supporting = file)
        },
        onRecentClick = ::applyQuery,
        onClearRecent = {
            current = current.copy(recentQueries = emptyList())
            toast.show("Recent searches cleared")
        },
        onClose = { toast.show("Search closed") },
    )

    PreviewThemeFrame(
        appearance = appearance,
        accent = accent,
        reducedMotion = reducedMotion,
        fontScale = fontScale,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            SearchScreen(state = current, callbacks = callbacks)
            GlassToastHost(
                state = toast,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding(),
            )
        }
    }
}

@Preview(name = "Search · results", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun SearchResultsPreview() {
    SearchPreviewHost()
}

@Preview(name = "Search · ready", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun SearchReadyPreview() {
    SearchPreviewHost(state = HomeFixtures.searchIdle)
}

@Preview(name = "Search · empty", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun SearchEmptyPreview() {
    SearchPreviewHost(state = HomeFixtures.searchEmpty)
}

@Preview(name = "Search · error", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun SearchErrorPreview() {
    SearchPreviewHost(state = HomeFixtures.searchError)
}

@Preview(name = "Search · 320dp · 200% type", widthDp = 320, heightDp = 760, showBackground = true)
@Composable
private fun SearchLargeTypePreview() {
    SearchPreviewHost(fontScale = 2f)
}

@Preview(name = "Search · paper", widthDp = 412, heightDp = 860, showBackground = true)
@Composable
private fun SearchPaperPreview() {
    SearchPreviewHost(
        appearance = SynaAppearance.PURE_PAPER,
        accent = SynaAccent.EMBER,
    )
}
