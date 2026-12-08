package com.syna.app.ui.next.screens.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassNavBar
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.SynaNavItem
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.layout.SynaFloatingDock
import com.syna.app.ui.next.screens.appearance.AppearanceScreen
import com.syna.app.ui.next.screens.chats.ChatsScreen
import com.syna.app.ui.next.screens.contacts.ContactsScreen
import com.syna.app.ui.next.screens.profile.ProfileScreen
import com.syna.app.ui.next.screens.search.SearchScreen
import com.syna.app.ui.next.state.home.AppearanceCallbacks
import com.syna.app.ui.next.state.home.AppearanceScreenState
import com.syna.app.ui.next.state.home.ChatFilter
import com.syna.app.ui.next.state.home.ChatRowAction
import com.syna.app.ui.next.state.home.ChatsCallbacks
import com.syna.app.ui.next.state.home.ChatsScreenState
import com.syna.app.ui.next.state.home.ContactUi
import com.syna.app.ui.next.state.home.ContactsCallbacks
import com.syna.app.ui.next.state.home.ContactsScreenState
import com.syna.app.ui.next.state.home.HomeDestination
import com.syna.app.ui.next.state.home.HomeFixtures
import com.syna.app.ui.next.state.home.HomeShellCallbacks
import com.syna.app.ui.next.state.home.Presence
import com.syna.app.ui.next.state.home.ProfileCallbacks
import com.syna.app.ui.next.state.home.ProfilePhotoAction
import com.syna.app.ui.next.state.home.ProfileScreenState
import com.syna.app.ui.next.state.home.SearchCallbacks
import com.syna.app.ui.next.state.home.SearchScreenState
import com.syna.app.ui.next.state.home.SearchStatus
import com.syna.app.ui.next.state.home.initialsFor
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.SynaMotion
import com.syna.app.ui.next.theme.SynaTheme

/**
 * The milestone-2 home shell.
 *
 * Chats, Contacts and You share one bottom navigation and one set of state
 * objects. Search and Appearance are full-screen overlays, not tabs. Everything
 * is driven by hoisted state and callbacks; the shell itself has no repository
 * access and no hidden business rules.
 */
@Composable
fun NextHomeScreen(
    destination: HomeDestination,
    searchOpen: Boolean,
    appearanceOpen: Boolean,
    chats: ChatsScreenState,
    contacts: ContactsScreenState,
    profile: ProfileScreenState,
    search: SearchScreenState,
    appearance: AppearanceScreenState,
    callbacks: HomeShellCallbacks,
    modifier: Modifier = Modifier,
    contactsAddContactOpen: Boolean = false,
    profileAvatarBusy: Boolean = false,
) {
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val reducedMotion = LocalSynaReducedMotion.current
    val overlayOpen = searchOpen || appearanceOpen
    val contentPadding = PaddingValues(bottom = spacing.md)
    val tabRise = with(LocalDensity.current) { 4.dp.roundToPx() }
    val navItems = remember {
        listOf(
            SynaNavItem("chats", "Chats", Icons.AutoMirrored.Rounded.Chat),
            SynaNavItem("contacts", "Contacts", Icons.Rounded.Contacts),
            SynaNavItem("you", "You", Icons.Rounded.Person),
        )
    }

    BackHandler(enabled = overlayOpen) {
        if (appearanceOpen) callbacks.onCloseAppearance() else callbacks.onCloseSearch()
    }
    BackHandler(enabled = !overlayOpen && destination != HomeDestination.CHATS) {
        callbacks.onDestinationChange(HomeDestination.CHATS)
    }

    val chatsWithShell = callbacks.chats.copy(
        onOpenSearch = {
            callbacks.chats.onOpenSearch()
            callbacks.onOpenSearch()
        },
    )
    val profileWithShell = callbacks.profile.copy(
        onOpenAppearance = {
            callbacks.profile.onOpenAppearance()
            callbacks.onOpenAppearance()
        },
    )
    val searchWithShell = callbacks.search.copy(
        onClose = {
            callbacks.search.onClose()
            callbacks.onCloseSearch()
        },
    )
    val appearanceWithShell = callbacks.appearance.copy(
        onDone = {
            callbacks.appearance.onDone()
            callbacks.onCloseAppearance()
        },
    )

    Box(modifier = modifier.fillMaxSize()) {
        when {
            searchOpen -> SearchScreen(
                state = search,
                callbacks = searchWithShell,
            )

            appearanceOpen -> AppearanceScreen(
                state = appearance,
                callbacks = appearanceWithShell,
            )

            else -> {
                Column(modifier = Modifier.fillMaxSize()) {
                AnimatedContent(
                    targetState = destination,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    transitionSpec = {
                        if (reducedMotion) {
                            fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                        } else {
                            (
                                fadeIn(tween(SynaMotion.StateMs)) +
                                    slideInVertically(tween(SynaMotion.StateMs)) { tabRise }
                                ) togetherWith fadeOut(tween(SynaMotion.StateMs))
                        }
                    },
                    label = "home-destination",
                ) { current ->
                    when (current) {
                        HomeDestination.CHATS -> ChatsScreen(
                            state = chats,
                            callbacks = chatsWithShell,
                            contentPadding = contentPadding,
                        )

                        HomeDestination.CONTACTS -> ContactsScreen(
                            state = contacts,
                            callbacks = callbacks.contacts,
                            contentPadding = contentPadding,
                            initialAddContactOpen = contactsAddContactOpen,
                        )

                        HomeDestination.YOU -> ProfileScreen(
                            state = profile,
                            callbacks = profileWithShell,
                            contentPadding = contentPadding,
                            avatarBusy = profileAvatarBusy,
                        )
                    }
                }
                SynaFloatingDock(
                    modifier = Modifier.navigationBarsPadding(),
                ) {
                    GlassNavBar(
                        items = navItems,
                        selectedId = destination.id,
                        onSelect = { item ->
                            val target = HomeDestination.entries.firstOrNull { it.id == item.id }
                            if (target != null) callbacks.onDestinationChange(target)
                        },
                    )
                }
                }
            }
        }
    }
}

/**
 * Full interactive review host. It holds all destination states, including a
 * live appearance selection at the theme root, so the reviewer can move between
 * tabs, search, and theme changes exactly as integration will.
 */
@Composable
fun NextHomePreviewHost(
    initialDestination: HomeDestination = HomeDestination.CHATS,
    initialSearchOpen: Boolean = false,
    initialAppearanceOpen: Boolean = false,
    fontScale: Float? = null,
) {
    var destination by rememberSaveable { mutableStateOf(initialDestination) }
    var searchOpen by rememberSaveable { mutableStateOf(initialSearchOpen) }
    var appearanceOpen by rememberSaveable { mutableStateOf(initialAppearanceOpen) }
    var chats by remember { mutableStateOf(HomeFixtures.chatsDefault) }
    var contacts by remember { mutableStateOf(HomeFixtures.contactsDefault) }
    var profile by remember { mutableStateOf(HomeFixtures.profileDefault) }
    var search by remember { mutableStateOf(HomeFixtures.searchResults) }
    var appearance by remember { mutableStateOf(HomeFixtures.appearanceDefault) }
    val toast = rememberGlassToastState()

    fun applySearchQuery(query: String) {
        val trimmed = query.trim()
        val fixtures = HomeFixtures.searchResults
        search = when {
            trimmed.isEmpty() -> search.copy(
                query = query,
                status = SearchStatus.IDLE,
                people = HomeFixtures.searchIdle.people,
                messages = emptyList(),
                files = emptyList(),
            )

            trimmed.equals("zephyr", ignoreCase = true) -> search.copy(
                query = query,
                status = SearchStatus.EMPTY,
                people = emptyList(),
                messages = emptyList(),
                files = emptyList(),
            )

            else -> search.copy(
                query = query,
                status = SearchStatus.RESULTS,
                people = fixtures.people,
                messages = fixtures.messages,
                files = fixtures.files,
            )
        }
    }

    fun applyChatAction(chatId: String, action: ChatRowAction) {
        chats = when (action) {
            ChatRowAction.PIN -> chats.copy(chats = chats.chats.map { if (it.id == chatId) it.copy(pinned = true) else it })
            ChatRowAction.UNPIN -> chats.copy(chats = chats.chats.map { if (it.id == chatId) it.copy(pinned = false) else it })
            ChatRowAction.MUTE -> chats.copy(chats = chats.chats.map { if (it.id == chatId) it.copy(muted = true) else it })
            ChatRowAction.UNMUTE -> chats.copy(chats = chats.chats.map { if (it.id == chatId) it.copy(muted = false) else it })
            ChatRowAction.MARK_READ -> chats.copy(chats = chats.chats.map { if (it.id == chatId) it.copy(unreadCount = 0) else it })
            ChatRowAction.ARCHIVE -> chats.copy(
                chats = chats.chats.map { if (it.id == chatId) it.copy(archived = true, pinned = false) else it },
            )
            ChatRowAction.UNARCHIVE -> chats.copy(chats = chats.chats.map { if (it.id == chatId) it.copy(archived = false) else it })
            ChatRowAction.DELETE -> chats.copy(chats = chats.chats.filterNot { it.id == chatId })
        }
        toast.show("Conversation updated")
    }

    val chatsCallbacks = ChatsCallbacks(
        onQueryChange = { chats = chats.copy(query = it) },
        onFilterChange = { chats = chats.copy(filter = it) },
        onServerSelect = { serverId ->
            val server = chats.allServers.firstOrNull { it.id == serverId }
            if (server != null) {
                chats = chats.copy(
                    server = server,
                    chats = HomeFixtures.chatsFor(server).chats,
                    filter = ChatFilter.ALL,
                    query = "",
                    showArchived = false,
                )
                toast.show("Switched to ${server.name}")
            }
        },
        onOpenChat = { id -> toast.show("Open ${chats.chats.firstOrNull { it.id == id }?.title ?: "conversation"}") },
        onOpenArchived = { id -> toast.show("Open archived ${chats.chats.firstOrNull { it.id == id }?.title ?: "conversation"}") },
        onNewChat = { toast.show("New direct message") },
        onNewGroup = { toast.show("New group") },
        onAddContact = {
            destination = HomeDestination.CONTACTS
            toast.show("Add a contact")
        },
        onRetry = {
            chats = HomeFixtures.chatsFor(chats.server).copy(query = chats.query, filter = chats.filter)
            toast.show("Conversations reloaded")
        },
        onMarkAllRead = {
            chats = chats.copy(
                chats = chats.chats.map { it.copy(unreadCount = 0) },
                server = chats.server.copy(unread = 0),
            )
            toast.show("All conversations marked read")
        },
        onToggleArchived = { chats = chats.copy(showArchived = !chats.showArchived) },
        onChatAction = ::applyChatAction,
        onOpenSettings = { toast.show("Settings") },
        onOpenServerSettings = { toast.show("Server settings") },
    )

    val contactsCallbacks = ContactsCallbacks(
        onQueryChange = { contacts = contacts.copy(query = it) },
        onAddContact = { toast.show("Looking up contact") },
        onOpenContact = { toast.show("Open contact") },
        onMessageContact = { toast.show("Message contact") },
        onAcceptRequest = { id ->
            val request = contacts.requests.firstOrNull { it.id == id }
            if (request != null) {
                contacts = contacts.copy(
                    requests = contacts.requests.filterNot { it.id == id },
                    contacts = contacts.contacts + ContactUi(
                        id = "accepted-$id",
                        displayName = request.displayName,
                        initials = request.initials.ifBlank { initialsFor(request.displayName) },
                        synaId = "new-$id-identity",
                        presence = Presence.UNKNOWN,
                        verified = request.verified,
                        sharedServerLabel = contacts.serverName,
                        lastSeenLabel = "Just added",
                    ),
                )
                toast.show("${request.displayName} added")
            }
        },
        onDeclineRequest = { id ->
            contacts = contacts.copy(requests = contacts.requests.filterNot { it.id == id })
            toast.show("Request declined")
        },
        onCopyId = { toast.show("Syna ID copied") },
        onShareInvite = { toast.show("Invite ready to share") },
        onRetry = {
            contacts = HomeFixtures.contactsDefault.copy(query = contacts.query)
            toast.show("Contacts reloaded")
        },
        onOpenServer = { toast.show("Server settings") },
    )

    val profileCallbacks = ProfileCallbacks(
        onCopyId = { toast.show("Syna ID copied") },
        onShareQr = { toast.show("Contact code shared") },
        onEditName = { name ->
            profile = profile.copy(identity = profile.identity.copy(displayName = name))
            toast.show("Display name updated")
        },
        onEditPhoto = { action ->
            when (action) {
                ProfilePhotoAction.CHOOSE_FROM_LIBRARY -> toast.show("Photo picker opens here")
                ProfilePhotoAction.TAKE_PHOTO -> toast.show("Camera opens here")
                ProfilePhotoAction.REMOVE_PHOTO -> {
                    profile = profile.copy(identity = profile.identity.copy(photoAvailable = false))
                    toast.show("Photo removed")
                }
            }
        },
        onOpenServer = { toast.show("Server settings") },
        onOpenSetting = { toast.show("Open ${it.name.lowercase()}") },
        onRetry = {
            profile = HomeFixtures.profileDefault
            toast.show("Profile reloaded")
        },
        onSignOut = { toast.show("Sign out") },
    )

    val searchCallbacks = SearchCallbacks(
        onQueryChange = ::applySearchQuery,
        onScopeChange = { search = search.copy(scope = it) },
        onRetry = {
            search = search.copy(
                status = SearchStatus.RESULTS,
                people = HomeFixtures.searchResults.people,
                messages = HomeFixtures.searchResults.messages,
                files = HomeFixtures.searchResults.files,
                error = null,
            )
            toast.show("Search index reloaded")
        },
        onOpenPerson = { toast.show("Open person") },
        onOpenMessage = { toast.show("Open message") },
        onOpenFile = { toast.show("Open file") },
        onRecentClick = ::applySearchQuery,
        onClearRecent = { search = search.copy(recentQueries = emptyList()) },
        onClose = {},
    )

    val appearanceCallbacks = AppearanceCallbacks(
        onAppearanceChange = { option ->
            appearance = appearance.copy(appearance = option)
        },
        onAccentChange = { option ->
            appearance = appearance.copy(accent = option)
        },
        onInterfaceScaleChange = { scale ->
            appearance = appearance.copy(interfaceScale = scale)
        },
        onReducedMotionChange = { reduced ->
            appearance = appearance.copy(reducedMotion = reduced)
        },
        onReset = {
            appearance = AppearanceScreenState()
            toast.show("Appearance reset")
        },
        onDone = {},
    )

    val shellCallbacks = HomeShellCallbacks(
        onDestinationChange = { destination = it },
        onOpenSearch = {
            if (chats.query.isNotBlank()) {
                applySearchQuery(chats.query)
            }
            searchOpen = true
            toast.show("Search")
        },
        onCloseSearch = { searchOpen = false },
        onOpenAppearance = { appearanceOpen = true },
        onCloseAppearance = { appearanceOpen = false },
        chats = chatsCallbacks,
        contacts = contactsCallbacks,
        profile = profileCallbacks,
        search = searchCallbacks,
        appearance = appearanceCallbacks,
    )

    val density = LocalDensity.current
    val content: @Composable () -> Unit = {
        SynaTheme(
            appearance = appearance.appearance,
            accent = appearance.accent,
            reducedMotion = if (appearance.reducedMotion) true else null,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                NextHomeScreen(
                    destination = destination,
                    searchOpen = searchOpen,
                    appearanceOpen = appearanceOpen,
                    chats = chats,
                    contacts = contacts,
                    profile = profile,
                    search = search,
                    appearance = appearance,
                    callbacks = shellCallbacks,
                )
                GlassToastHost(
                    state = toast,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(
                            bottom = LocalSynaSizes.current.navHeight +
                                LocalSynaSpacing.current.xxl,
                        ),
                )
            }
        }
    }
    if (fontScale == null) {
        content()
    } else {
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, fontScale = fontScale),
            content = content,
        )
    }
}

@Preview(name = "Home · chats + dock", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun HomeChatsPreview() {
    NextHomePreviewHost()
}

@Preview(name = "Home · contacts", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun HomeContactsPreview() {
    NextHomePreviewHost(initialDestination = HomeDestination.CONTACTS)
}

@Preview(name = "Home · you", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun HomeProfilePreview() {
    NextHomePreviewHost(initialDestination = HomeDestination.YOU)
}

@Preview(name = "Home · search overlay", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun HomeSearchPreview() {
    NextHomePreviewHost(initialSearchOpen = true)
}

@Preview(name = "Home · appearance overlay", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun HomeAppearancePreview() {
    NextHomePreviewHost(initialAppearanceOpen = true)
}

@Preview(name = "Home · 320dp · 200% chats", widthDp = 320, heightDp = 800, showBackground = true)
@Composable
private fun HomeCompactLargeTypePreview() {
    NextHomePreviewHost(fontScale = 2f)
}
