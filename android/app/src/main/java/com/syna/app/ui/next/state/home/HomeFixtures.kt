package com.syna.app.ui.next.state.home

import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance

/**
 * Review fixtures.
 *
 * The sample data is intentionally awkward: long names, four-digit unread
 * counts, muted and pinned rows, offline people, an empty server, a failed
 * search and a locked-out device. Every screen preview is built from this one
 * object, so a layout regression shows up under the same pressure in every
 * destination.
 */
object HomeFixtures {
    val quietHouse = ServerUi(
        id = "quiet-house",
        name = "Quiet House",
        url = "https://relay.quiethouse.network",
        roleLabel = "Owner",
        unread = 148,
        active = true,
        health = ServerHealth.HEALTHY,
        fingerprintShort = "A11C…09EF",
    )

    val northwind = ServerUi(
        id = "northwind",
        name = "Northwind Archive",
        url = "https://archive.northwind.example:8443",
        roleLabel = "Member",
        unread = 4,
        health = ServerHealth.SYNCING,
        fingerprintShort = "43B0…7D12",
    )

    val fieldNotes = ServerUi(
        id = "field-notes",
        name = "Field Notes Cooperative & Temporary Shelter Network",
        url = "https://field-notes.syna.local:9443",
        roleLabel = "Member",
        unread = 0,
        health = ServerHealth.OFFLINE,
        fingerprintShort = "9F2E…C410",
    )

    val servers = listOf(quietHouse, northwind, fieldNotes)

    val chats: List<ChatSummary> = listOf(
        ChatSummary(
            id = "mira",
            serverId = quietHouse.id,
            title = "Mira Chen",
            initials = "MC",
            preview = "The rim is finally still. Sending the new screenshots after lunch.",
            timeLabel = "09:41",
            presence = Presence.ONLINE,
            unreadCount = 3,
            pinned = true,
            verified = true,
        ),
        ChatSummary(
            id = "design-group",
            serverId = quietHouse.id,
            title = "Design room — glass, type, and the long list of open decisions",
            initials = "DR",
            preview = "Theo: The 200% font pass is done. Two rows still clip at 320dp.",
            timeLabel = "09:18",
            kind = ChatKind.GROUP,
            unreadCount = 12,
            pinned = true,
            memberCount = 6,
            lastSenderName = "Theo Hart",
        ),
        ChatSummary(
            id = "theo",
            serverId = quietHouse.id,
            title = "Theo Hart",
            initials = "TH",
            preview = "Voice note · 0:18",
            timeLabel = "08:57",
            presence = Presence.ONLINE,
            verified = true,
            hasAttachment = true,
        ),
        ChatSummary(
            id = "neighborhood",
            serverId = quietHouse.id,
            title = "Neighborhood Emergency Preparedness & Mutual Aid Coordination",
            initials = "NE",
            preview = "Rosa: Water delivery moved to the east entrance. Please bring the blue crates if you can.",
            timeLabel = "08:32",
            kind = ChatKind.GROUP,
            unreadCount = 128,
            muted = true,
            memberCount = 42,
            lastSenderName = "Rosa Delgado",
        ),
        ChatSummary(
            id = "safiya",
            serverId = quietHouse.id,
            title = "Safiya al-Rashid",
            initials = "SR",
            preview = "I can take the Friday shift if you still need cover.",
            timeLabel = "Yesterday",
            presence = Presence.AWAY,
            unreadCount = 1,
            verified = true,
        ),
        ChatSummary(
            id = "mum",
            serverId = quietHouse.id,
            title = "Mum",
            initials = "M",
            preview = "Call me when you can. Nothing urgent.",
            timeLabel = "Yesterday",
            presence = Presence.ONLINE,
            unreadCount = 2,
        ),
        ChatSummary(
            id = "ben",
            serverId = quietHouse.id,
            title = "Ben Okafor",
            initials = "BO",
            preview = "You: Sent the address. See you at seven.",
            timeLabel = "Tue",
            presence = Presence.OFFLINE,
            muted = true,
            sentBySelf = true,
        ),
        ChatSummary(
            id = "priya",
            serverId = quietHouse.id,
            title = "Priya N.",
            initials = "PN",
            preview = "Draft: About the server migration —",
            timeLabel = "Mon",
            draft = true,
            presence = Presence.OFFLINE,
        ),
        ChatSummary(
            id = "announcements",
            serverId = quietHouse.id,
            title = "Quiet House announcements",
            initials = "QH",
            preview = "Server maintenance tonight at 23:00 UTC. Expect a short reconnect.",
            timeLabel = "Sun",
            kind = ChatKind.GROUP,
            unreadCount = 5,
            muted = true,
            memberCount = 148,
            lastSenderName = "Ada",
        ),
        ChatSummary(
            id = "book-club",
            serverId = quietHouse.id,
            title = "Book club (2019 archive)",
            initials = "BC",
            preview = "Ada: Chapter nine is the one with the lighthouse.",
            timeLabel = "Mar 4",
            kind = ChatKind.GROUP,
            archived = true,
            memberCount = 8,
            lastSenderName = "Ada",
        ),
        ChatSummary(
            id = "jonas",
            serverId = quietHouse.id,
            title = "Jonas Weber",
            initials = "JW",
            preview = "Thanks for the introduction.",
            timeLabel = "Feb 18",
            archived = true,
            presence = Presence.OFFLINE,
        ),
    )

    val chatsEmptyServer = chats.take(0)

    /**
     * A second server's conversations. The fixed list stays separate from the
     * Quiet House list so switching servers shows genuinely different content
     * instead of re-labelling the same rows.
     */
    val northwindChats: List<ChatSummary> = listOf(
        ChatSummary(
            id = "northwind-ops",
            serverId = northwind.id,
            title = "Northwind archive working group",
            initials = "NA",
            preview = "Yuki: The 1998 box is scanned. I left the index in the shared folder.",
            timeLabel = "10:12",
            kind = ChatKind.GROUP,
            unreadCount = 3,
            memberCount = 9,
            lastSenderName = "Yuki Tanaka",
        ),
        ChatSummary(
            id = "northwind-yuki",
            serverId = northwind.id,
            title = "Yuki Tanaka",
            initials = "YT",
            preview = "The scanner is free after four if you want the next box.",
            timeLabel = "09:05",
            presence = Presence.ONLINE,
            unreadCount = 1,
            verified = true,
        ),
        ChatSummary(
            id = "northwind-cleo",
            serverId = northwind.id,
            title = "Cleo Martins",
            initials = "CM",
            preview = "You: I will bring the labels tomorrow.",
            timeLabel = "Mon",
            presence = Presence.AWAY,
            sentBySelf = true,
        ),
    )

    val chatsError = ChatsScreenState(
        server = northwind,
        servers = servers,
        chats = emptyList(),
        error = "This server did not answer. Check the address or try again.",
    )

    val chatsDefault = ChatsScreenState(
        server = quietHouse,
        servers = servers,
        chats = chats,
    )

    val chatsUnread = chatsDefault.copy(filter = ChatFilter.UNREAD)

    val chatsSearchEmpty = chatsDefault.copy(query = "zephyr")

    val chatsArchivedOpen = chatsDefault.copy(showArchived = true)

    val contacts: List<ContactUi> = listOf(
        ContactUi(
            id = "ada",
            displayName = "Ada Okonkwo",
            initials = "AO",
            synaId = "9a3c2f71-88ad-4b10-9d0e-0f1b2c3d4e5f",
            presence = Presence.ONLINE,
            verified = true,
            nickname = "Ada from the server",
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Active now",
        ),
        ContactUi(
            id = "alexandria",
            displayName = "Alexandria Montgomery-Wren",
            initials = "AM",
            synaId = "4b7e1c90-1122-43aa-bcde-5566778899aa",
            presence = Presence.AWAY,
            verified = true,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Away for 20 minutes",
        ),
        ContactUi(
            id = "ben",
            displayName = "Ben Okafor",
            initials = "BO",
            synaId = "b1c2d3e4-5f60-4718-9a2b-3c4d5e6f7a8b",
            presence = Presence.OFFLINE,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Last seen Tuesday",
        ),
        ContactUi(
            id = "cleo",
            displayName = "Cleo Martins",
            initials = "CM",
            synaId = "c0ffee12-3456-4789-abcd-ef0123456789",
            presence = Presence.ONLINE,
            sharedServerLabel = "Northwind Archive",
            lastSeenLabel = "Active now",
        ),
        ContactUi(
            id = "dara",
            displayName = "Dara Singh",
            initials = "DS",
            synaId = "d4a4a4a4-1111-4222-8333-444455556666",
            presence = Presence.UNKNOWN,
            sharedServerLabel = "Field Notes",
        ),
        ContactUi(
            id = "imani",
            displayName = "Imani Brooks",
            initials = "IB",
            synaId = "1ba9c8d7-e6f5-4432-a1b0-c9d8e7f6a5b4",
            presence = Presence.ONLINE,
            verified = true,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Active now",
        ),
        ContactUi(
            id = "jonas",
            displayName = "Jonas Weber",
            initials = "JW",
            synaId = "77aa66bb-55cc-4dd4-9ee6-11ff22aa33bb",
            presence = Presence.OFFLINE,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Last seen in February",
        ),
        ContactUi(
            id = "mira",
            displayName = "Mira Chen",
            initials = "MC",
            synaId = "7f3a91c2-d84b-4e10-9c51-2ab3f4d01c92",
            presence = Presence.ONLINE,
            verified = true,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Active now",
        ),
        ContactUi(
            id = "noor",
            displayName = "Noor Haddad",
            initials = "NH",
            synaId = "00aa11bb-22cc-4dd5-8ee6-33ff44aa55bb",
            presence = Presence.AWAY,
            sharedServerLabel = "Northwind Archive",
            lastSeenLabel = "Away",
        ),
        ContactUi(
            id = "priya",
            displayName = "Priya Nair",
            initials = "PN",
            synaId = "aabbccdd-eeff-4011-8223-445566778899",
            presence = Presence.OFFLINE,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Last seen Monday",
        ),
        ContactUi(
            id = "rosa",
            displayName = "Rosa Delgado",
            initials = "RD",
            synaId = "12345678-90ab-4cde-8f01-234567890abc",
            presence = Presence.ONLINE,
            verified = true,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Active now",
        ),
        ContactUi(
            id = "safiya",
            displayName = "Safiya al-Rashid",
            initials = "SR",
            synaId = "fedcba98-7654-4321-8fed-cba987654321",
            presence = Presence.AWAY,
            verified = true,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Away",
        ),
        ContactUi(
            id = "theo",
            displayName = "Theo Hart",
            initials = "TH",
            synaId = "13579bdf-2468-4ace-9bdf-13579bdf2468",
            presence = Presence.ONLINE,
            verified = true,
            sharedServerLabel = "Quiet House",
            lastSeenLabel = "Active now",
        ),
        ContactUi(
            id = "yuki",
            displayName = "Yuki Tanaka",
            initials = "YT",
            synaId = "24680ace-1357-49bd-8ace-24680ace1357",
            presence = Presence.OFFLINE,
            sharedServerLabel = "Northwind Archive",
            lastSeenLabel = "Last seen yesterday",
        ),
    )

    val requests: List<ContactRequestUi> = listOf(
        ContactRequestUi(
            id = "req-lena",
            displayName = "Lena Fischer",
            initials = "LF",
            note = "We met at the Thursday server clinic. Ada said to say hello.",
            receivedLabel = "2h ago",
            verified = true,
        ),
        ContactRequestUi(
            id = "req-marcus",
            displayName = "Marcus Bell",
            initials = "MB",
            note = "I moved into the building last week and someone shared my Syna ID.",
            receivedLabel = "Yesterday",
        ),
    )

    val contactsDefault = ContactsScreenState(
        serverName = quietHouse.name,
        contacts = contacts,
        requests = requests,
    )

    val contactsEmpty = ContactsScreenState(
        serverName = "Field Notes",
        contacts = emptyList(),
        requests = emptyList(),
    )

    val contactsSearchEmpty = contactsDefault.copy(query = "zephyr")

    val contactsError = ContactsScreenState(
        serverName = quietHouse.name,
        contacts = emptyList(),
        requests = emptyList(),
        error = "The contact list could not be decrypted. Try again.",
    )

    val identity = ProfileIdentityUi(
        displayName = "Alexandria Montgomery-Wren",
        initials = "AM",
        synaIdHuman = "7f3a91c2-d84b-4e10-9c51-2ab3f4d01c92",
        bio = "Building quiet tools for loud rooms. Usually on a bicycle.",
        verified = true,
        joinedLabel = "On this server since 2024",
        photoAvailable = false,
        securityLabel = "This identity is backed only by this device.",
    )

    val profileServers: List<ProfileServerUi> = listOf(
        ProfileServerUi(
            id = quietHouse.id,
            name = quietHouse.name,
            url = quietHouse.url,
            roleLabel = "Owner",
            memberCount = 148,
            health = ServerHealth.HEALTHY,
            fingerprintShort = "A11C…09EF",
            active = true,
        ),
        ProfileServerUi(
            id = northwind.id,
            name = northwind.name,
            url = northwind.url,
            roleLabel = "Member",
            memberCount = 36,
            health = ServerHealth.SYNCING,
            fingerprintShort = "43B0…7D12",
        ),
        ProfileServerUi(
            id = fieldNotes.id,
            name = "Field Notes",
            url = fieldNotes.url,
            roleLabel = "Member",
            memberCount = 12,
            health = ServerHealth.OFFLINE,
            fingerprintShort = "9F2E…C410",
        ),
    )

    val settingGroups: List<ProfileSettingGroupUi> = listOf(
        ProfileSettingGroupUi(
            title = "Application",
            rows = listOf(
                ProfileSettingRowUi(
                    setting = ProfileSetting.APPEARANCE,
                    label = "Appearance",
                    supporting = "Canvas, accent and motion",
                    valueLabel = "Deep Grey · Rainbow",
                    accentLeading = true,
                ),
                ProfileSettingRowUi(
                    setting = ProfileSetting.NOTIFICATIONS,
                    label = "Notifications",
                    supporting = "Quiet pushes, no message previews",
                    valueLabel = "On",
                ),
                ProfileSettingRowUi(
                    setting = ProfileSetting.PRIVACY,
                    label = "Privacy",
                    supporting = "Read receipts and typing",
                    valueLabel = "2 on",
                ),
                ProfileSettingRowUi(
                    setting = ProfileSetting.APP_LOCK,
                    label = "App lock",
                    supporting = "Require the device screen lock",
                    badge = "On",
                ),
            ),
        ),
        ProfileSettingGroupUi(
            title = "Local data",
            rows = listOf(
                ProfileSettingRowUi(
                    setting = ProfileSetting.DEVICES,
                    label = "Devices",
                    supporting = "Linked devices and sessions",
                    valueLabel = "2",
                ),
                ProfileSettingRowUi(
                    setting = ProfileSetting.STORAGE,
                    label = "Storage",
                    supporting = "Messages, media and the local database",
                    valueLabel = "1.8 GB",
                ),
                ProfileSettingRowUi(
                    setting = ProfileSetting.SERVER,
                    label = "Server",
                    supporting = "Identity, roles and server profile",
                    valueLabel = "Quiet House",
                ),
            ),
        ),
        ProfileSettingGroupUi(
            title = "About",
            rows = listOf(
                ProfileSettingRowUi(
                    setting = ProfileSetting.ABOUT,
                    label = "About Syna",
                    supporting = "Version, licence and diagnostics",
                    valueLabel = "0.2.0-next",
                ),
            ),
        ),
    )

    val profileDefault = ProfileScreenState(
        identity = identity,
        servers = profileServers,
        activeServerId = quietHouse.id,
        settingGroups = settingGroups,
        appVersion = "0.2.0-next · milestone 2",
    )

    val profileError = ProfileScreenState(
        identity = identity,
        servers = emptyList(),
        settingGroups = emptyList(),
        error = "The active identity is locked. Unlock the app to read it.",
    )

    val searchPeople: List<SearchPersonUi> = listOf(
        SearchPersonUi(
            id = "mira",
            displayName = "Mira Chen",
            initials = "MC",
            synaId = "7f3a91c2-d84b-4e10-9c51-2ab3f4d01c92",
            presence = Presence.ONLINE,
            sharedServerLabel = "Quiet House",
            verified = true,
        ),
        SearchPersonUi(
            id = "mira-b",
            displayName = "Mirabell Anders",
            initials = "MA",
            synaId = "a0b1c2d3-e4f5-4678-9abc-def012345678",
            presence = Presence.OFFLINE,
            sharedServerLabel = "Northwind Archive",
        ),
    )

    val searchMessages: List<SearchMessageUi> = listOf(
        SearchMessageUi(
            id = "msg-1",
            chatId = "mira",
            chatTitle = "Mira Chen",
            initials = "MC",
            snippet = "The new rim is static now. I checked the 10-second capture twice.",
            timeLabel = "09:41",
        ),
        SearchMessageUi(
            id = "msg-2",
            chatId = "design-group",
            chatTitle = "Design room",
            initials = "DR",
            snippet = "Theo: The rim is still at rest, but the pressed glint is a little too bright.",
            timeLabel = "09:18",
            group = true,
            senderName = "Theo Hart",
        ),
        SearchMessageUi(
            id = "msg-3",
            chatId = "neighborhood",
            chatTitle = "Neighborhood coordination",
            initials = "NE",
            snippet = "Rosa: There is a crack in the east rim of the water crate. Use the blue ones.",
            timeLabel = "08:32",
            group = true,
            senderName = "Rosa Delgado",
        ),
        SearchMessageUi(
            id = "msg-4",
            chatId = "mum",
            chatTitle = "Mum",
            initials = "M",
            snippet = "I found the old photos. The kitchen still has that green rim around the window.",
            timeLabel = "Yesterday",
            outgoing = true,
        ),
    )

    val searchFiles: List<SearchFileUi> = listOf(
        SearchFileUi(
            id = "file-1",
            chatId = "design-group",
            name = "rim-static-320dp-200pct.png",
            chatTitle = "Design room",
            meta = "PNG · 2.4 MB",
            timeLabel = "09:04",
            kind = SearchFileKind.IMAGE,
        ),
        SearchFileUi(
            id = "file-2",
            chatId = "neighborhood",
            name = "water-delivery-east-rim.pdf",
            chatTitle = "Neighborhood coordination",
            meta = "PDF · 8 pages · 640 KB",
            timeLabel = "Yesterday",
            kind = SearchFileKind.DOCUMENT,
        ),
        SearchFileUi(
            id = "file-3",
            chatId = "mira",
            name = "quiet-house-invite.zip",
            chatTitle = "Mira Chen",
            meta = "Archive · 14 MB",
            timeLabel = "Monday",
            kind = SearchFileKind.ARCHIVE,
        ),
        SearchFileUi(
            id = "file-4",
            chatId = "theo",
            name = "voice-note-rim-check.m4a",
            chatTitle = "Theo Hart",
            meta = "Audio · 0:18",
            timeLabel = "08:57",
            kind = SearchFileKind.AUDIO,
        ),
    )

    val recentSearches = listOf("rim", "water delivery", "Alexandria", "server migration")

    val searchResults = SearchScreenState(
        serverName = quietHouse.name,
        query = "rim",
        status = SearchStatus.RESULTS,
        people = searchPeople,
        messages = searchMessages,
        files = searchFiles,
        recentQueries = recentSearches,
    )

    val searchIdle = SearchScreenState(
        serverName = quietHouse.name,
        recentQueries = recentSearches,
        people = searchPeople.take(2),
    )

    val searchEmpty = SearchScreenState(
        serverName = quietHouse.name,
        query = "zephyr",
        status = SearchStatus.EMPTY,
    )

    val searchError = SearchScreenState(
        serverName = quietHouse.name,
        query = "rim",
        status = SearchStatus.ERROR,
        error = "The search index is unavailable while the server reconnects.",
    )

    val appearanceDefault = AppearanceScreenState(
        appearance = SynaAppearance.DEEP_GREY,
        accent = SynaAccent.RAINBOW,
        reducedMotion = false,
        systemReducedMotion = false,
    )

    val appearancePaper = AppearanceScreenState(
        appearance = SynaAppearance.PURE_PAPER,
        accent = SynaAccent.EMBER,
        reducedMotion = false,
    )

    val appearanceNebula = AppearanceScreenState(
        appearance = SynaAppearance.NEBULA_ION,
        accent = SynaAccent.AURORA,
        reducedMotion = false,
    )

    val onboardingWelcome = OnboardingFormState()

    val onboardingIdentity = OnboardingFormState(
        step = OnboardingStep.IDENTITY,
        identityName = "Alexandria Montgomery-Wren",
    )

    val onboardingIdentityError = onboardingIdentity.copy(
        identityName = "",
        showErrors = true,
    )

    val pairingPreview = PairingPreviewUi(
        serverName = "Quiet House",
        serverUrl = "https://relay.quiethouse.network",
        serverIdShort = "8E4A…21C0",
        fingerprint = "a11c4b92f0d34e6a8b7c5d2e1f90ab34cd56ef7890123456789abcdef0123456",
        trust = PairingTrust.PINNED,
        setupRequired = true,
        claimed = false,
        roleLabel = "Owner",
    )

    val onboardingPairing = OnboardingFormState(
        step = OnboardingStep.PAIRING,
        identityName = "Alexandria Montgomery-Wren",
        identityCreated = true,
        serverUrl = "https://relay.quiethouse.network",
        pairingCode = "setup-7f3a91c2",
        fingerprint = pairingPreview.fingerprint,
        mode = PairingMode.OWNER_SETUP,
    )

    val onboardingPairingUnknown = onboardingPairing.copy(
        fingerprint = "",
        acceptUnknownServer = false,
    )

    val onboardingReview = onboardingPairing.copy(
        step = OnboardingStep.REVIEW,
        preview = pairingPreview,
        acceptUnknownServer = true,
    )

    val onboardingError = OnboardingFormState(
        step = OnboardingStep.PAIRING,
        identityName = "Alexandria Montgomery-Wren",
        identityCreated = true,
        serverUrl = "https://relay.quiethouse.network",
        pairingCode = "setup-expired",
        mode = PairingMode.OWNER_SETUP,
        showErrors = true,
        failure = OnboardingFailureUi(
            kind = OnboardingFailureKind.NETWORK,
            title = "The server did not answer",
            body = "The address resolved, but the relay closed the connection before it sent a signed greeting. " +
                "Check that the server is awake and that the fingerprint still matches.",
            retryable = true,
            retryLabel = "Check again",
        ),
    )

    val appLockDefault = AppLockUiState(
        mode = AppLockMode.PIN,
        displayName = "Alexandria",
        pinLength = 6,
        attemptsLeft = 5,
        biometricAvailable = true,
    )

    val appLockWrong = appLockDefault.copy(
        entered = "246801",
        error = "That PIN is not correct.",
        attemptsLeft = 3,
    )

    val appLockLocked = appLockDefault.copy(
        entered = "",
        error = "Too many attempts.",
        attemptsLeft = 0,
        lockoutSeconds = 27,
    )

    val appLockPasscode = appLockDefault.copy(
        mode = AppLockMode.PASSCODE,
        passcode = "correct horse battery",
        passcodeVisible = false,
    )

    val appLockUnlocked = appLockDefault.copy(unlocked = true)

    fun chatsFor(server: ServerUi): ChatsScreenState = ChatsScreenState(
        server = server,
        servers = servers,
        chats = when (server.id) {
            quietHouse.id -> chats
            northwind.id -> northwindChats
            else -> emptyList()
        },
        loading = false,
    )

    fun emptyChats(server: ServerUi = quietHouse): ChatsScreenState = ChatsScreenState(
        server = server,
        servers = servers,
        chats = emptyList(),
    )
}
