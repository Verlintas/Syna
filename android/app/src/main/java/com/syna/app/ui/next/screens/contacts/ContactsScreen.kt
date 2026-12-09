package com.syna.app.ui.next.screens.contacts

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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import com.syna.app.ui.next.controls.GlassSearchField
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.screens.home.HomeHairline
import com.syna.app.ui.next.screens.home.HomeSectionLabel
import com.syna.app.ui.next.screens.home.PreviewThemeFrame
import com.syna.app.ui.next.screens.home.ScreenFootnote
import com.syna.app.ui.next.state.home.ContactUi
import com.syna.app.ui.next.state.home.ContactsCallbacks
import com.syna.app.ui.next.state.home.ContactsEmptyReason
import com.syna.app.ui.next.state.home.ContactsScreenState
import com.syna.app.ui.next.state.home.HomeFixtures
import com.syna.app.ui.next.state.home.Presence
import com.syna.app.ui.next.state.home.initialsFor
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance

/**
 * Contacts destination.
 *
 * The screen is intentionally passed a server-scoped list: contacts are not
 * global, and a local nickname never hides which server the identity belongs
 * to. Pending requests are a distinct section with explicit accept/decline.
 */
@Composable
fun ContactsScreen(
    state: ContactsScreenState,
    callbacks: ContactsCallbacks,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    initialAddContactOpen: Boolean = false,
) {
    var addContactOpen by rememberSaveable { mutableStateOf(initialAddContactOpen) }
    LaunchedEffect(initialAddContactOpen) {
        if (initialAddContactOpen) addContactOpen = true
    }
    val layoutDirection = LocalLayoutDirection.current
    val spacing = LocalSynaSpacing.current
    val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.45f

    SynaWithViewport(modifier = modifier) { viewport ->
        SynaScaffold(
            header = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    ContactsHeader(
                        state = state,
                        onAddContact = { addContactOpen = true },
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
                            top = contentPadding.calculateTopPadding() + spacing.sm,
                            bottom = contentPadding.calculateBottomPadding() + spacing.giant + spacing.xxl,
                        ),
                    ) {
                        item(key = "search") {
                            // One add action lives in the header. A second one
                            // beside the search field was a duplicate target and
                            // squeezed the query at 320dp.
                            GlassSearchField(
                                value = state.query,
                                onValueChange = callbacks.onQueryChange,
                                placeholder = if (largeText) "Search" else "Search contacts",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        if (state.requests.isNotEmpty() && state.query.isBlank()) {
                            item(key = "requests-label") {
                                HomeSectionLabel(
                                    text = "Pending requests",
                                    count = state.requests.size,
                                    modifier = Modifier
                                        .padding(top = spacing.md)
                                        .semantics { heading() },
                                )
                            }
                            items(state.requests, key = { "request-${it.id}" }) { request ->
                                ContactRequestRow(
                                    request = request,
                                    onAccept = { callbacks.onAcceptRequest(request.id) },
                                    onDecline = { callbacks.onDeclineRequest(request.id) },
                                )
                            }
                        }

                        when {
                            state.error != null -> item(key = "error") {
                                ContactsEmptyPanel(
                                    reason = ContactsEmptyReason.ERROR,
                                    query = state.query,
                                    onAddContact = { addContactOpen = true },
                                    onShareInvite = callbacks.onShareInvite,
                                    onClearSearch = { callbacks.onQueryChange("") },
                                    onRetry = callbacks.onRetry,
                                    serverName = state.serverName,
                                    avatarPath = state.avatarPath,
                                    modifier = Modifier.padding(top = spacing.xxl),
                                )
                            }

                            state.contacts.isEmpty() -> item(key = "empty") {
                                ContactsEmptyPanel(
                                    reason = ContactsEmptyReason.NO_CONTACTS,
                                    query = state.query,
                                    onAddContact = { addContactOpen = true },
                                    onShareInvite = callbacks.onShareInvite,
                                    onClearSearch = { callbacks.onQueryChange("") },
                                    onRetry = callbacks.onRetry,
                                    serverName = state.serverName,
                                    avatarPath = state.avatarPath,
                                    modifier = Modifier.padding(top = spacing.xxl),
                                )
                            }

                            state.isQueryActive && state.visibleContacts().isEmpty() -> item(key = "no-match") {
                                ContactsEmptyPanel(
                                    reason = ContactsEmptyReason.NO_SEARCH_MATCHES,
                                    query = state.query,
                                    onAddContact = { addContactOpen = true },
                                    onShareInvite = callbacks.onShareInvite,
                                    onClearSearch = { callbacks.onQueryChange("") },
                                    onRetry = callbacks.onRetry,
                                    serverName = state.serverName,
                                    avatarPath = state.avatarPath,
                                    modifier = Modifier.padding(top = spacing.xxl),
                                )
                            }

                            else -> {
                                val sections = state.sections()
                                item(key = "all-label") {
                                    HomeSectionLabel(
                                        text = if (state.isQueryActive) {
                                            "Results"
                                        } else {
                                            "All contacts"
                                        },
                                        count = state.visibleContacts().size,
                                        modifier = Modifier
                                            .padding(top = spacing.md)
                                            .semantics { heading() },
                                    )
                                }
                                sections.forEach { section ->
                                    item(key = "letter-${section.letter}") {
                                        LetterHeader(section.letter)
                                    }
                                    items(section.contacts, key = { "contact-${it.id}" }) { contact ->
                                        ContactRow(
                                            contact = contact,
                                            onClick = { callbacks.onOpenContact(contact.id) },
                                            onMessage = { callbacks.onMessageContact(contact.id) },
                                            showDivider = contact != section.contacts.last(),
                                        )
                                    }
                                }
                                item(key = "footnote") {
                                    ScreenFootnote(
                                        text = "Contacts are server-scoped. Nicknames stay on this device " +
                                            "and are never sent to the relay.",
                                    )
                                }
                            }
                        }
                    }
                }
            },
        )
    }

    AddContactSheet(
        visible = addContactOpen,
        onDismiss = { addContactOpen = false },
        onAddContact = callbacks.onAddContact,
        onScanQr = callbacks.onScanAddContact,
        onShareInvite = callbacks.onShareInvite,
    )
}

@Composable
private fun LetterHeader(letter: String) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = spacing.lg, end = spacing.lg, top = spacing.md, bottom = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        Text(
            text = letter,
            style = type.caption,
            color = colors.accent,
            modifier = Modifier.semantics { heading() },
        )
        HomeHairline(modifier = Modifier.weight(1f))
    }
}

/** Review host for the contacts screens. */
@Composable
fun ContactsPreviewHost(
    state: ContactsScreenState = HomeFixtures.contactsDefault,
    appearance: SynaAppearance = SynaAppearance.default,
    accent: SynaAccent = SynaAccent.default,
    reducedMotion: Boolean = false,
    fontScale: Float? = null,
) {
    var current by remember(state) { mutableStateOf(state) }
    val toast = rememberGlassToastState()
    val callbacks = ContactsCallbacks(
        onQueryChange = { current = current.copy(query = it) },
        onAddContact = { value ->
            toast.show("Looking up contact", supporting = value.take(32))
        },
        onOpenContact = { id ->
            val name = current.contacts.firstOrNull { it.id == id }?.displayName ?: "contact"
            toast.show("Open $name")
        },
        onMessageContact = { id ->
            val name = current.contacts.firstOrNull { it.id == id }?.displayName ?: "contact"
            toast.show("Message $name", supporting = "The chat composer arrives in milestone 3.")
        },
        onAcceptRequest = { id ->
            val request = current.requests.firstOrNull { it.id == id }
            if (request != null) {
                val newContact = ContactUi(
                    id = "accepted-${request.id}",
                    displayName = request.displayName,
                    initials = request.initials.ifBlank { initialsFor(request.displayName) },
                    synaId = "new-${request.id}-identity",
                    presence = Presence.UNKNOWN,
                    verified = request.verified,
                    sharedServerLabel = current.serverName,
                    lastSeenLabel = "Just added",
                )
                current = current.copy(
                    requests = current.requests.filterNot { it.id == id },
                    contacts = current.contacts + newContact,
                )
                toast.show("${request.displayName} added")
            }
        },
        onDeclineRequest = { id ->
            val name = current.requests.firstOrNull { it.id == id }?.displayName
            current = current.copy(requests = current.requests.filterNot { it.id == id })
            if (name != null) toast.show("Request from $name declined")
        },
        onCopyId = { toast.show("Syna ID copied") },
        onShareInvite = { toast.show("Invite ready to share") },
        onRetry = {
            current = HomeFixtures.contactsDefault.copy(query = current.query)
            toast.show("Contacts reloaded")
        },
        onOpenServer = { toast.show("Server settings") },
    )

    PreviewThemeFrame(
        appearance = appearance,
        accent = accent,
        reducedMotion = reducedMotion,
        fontScale = fontScale,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ContactsScreen(state = current, callbacks = callbacks)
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

@Preview(name = "Contacts · 360dp", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun ContactsPreview() {
    ContactsPreviewHost()
}

@Preview(name = "Contacts · 320dp · 200% type", widthDp = 320, heightDp = 760, showBackground = true)
@Composable
private fun ContactsLargeTypePreview() {
    ContactsPreviewHost(fontScale = 2f)
}

@Preview(name = "Contacts · paper", widthDp = 412, heightDp = 860, showBackground = true)
@Composable
private fun ContactsPaperPreview() {
    ContactsPreviewHost(
        appearance = SynaAppearance.PURE_PAPER,
        accent = SynaAccent.EMBER,
    )
}

@Preview(name = "Contacts · empty", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun ContactsEmptyPreview() {
    ContactsPreviewHost(state = HomeFixtures.contactsEmpty)
}

@Preview(name = "Contacts · error", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun ContactsErrorPreview() {
    ContactsPreviewHost(state = HomeFixtures.contactsError)
}

@Preview(name = "Contacts · no search match", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun ContactsNoSearchPreview() {
    ContactsPreviewHost(state = HomeFixtures.contactsSearchEmpty)
}
