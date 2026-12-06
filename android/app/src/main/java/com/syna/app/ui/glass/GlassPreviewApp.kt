package com.syna.app.ui.glass

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay

/**
 * Entry point for the debug-only Liquid Glass v6 preview.
 *
 * The background is pure by default; only the custom nebula appearances record
 * the aurora field behind the glass. Colour lives on the controls as a flowing
 * rainbow, so the content surfaces stay neutral solids.
 */
@Composable
fun GlassPreviewApp() {
    var appearanceName by rememberSaveable {
        mutableStateOf(GlassAppearance.default.name)
    }
    var accentName by rememberSaveable {
        mutableStateOf(GlassAccent.default.name)
    }
    var tabName by rememberSaveable { mutableStateOf(GlassTab.CHATS.name) }
    var chatOpen by rememberSaveable { mutableStateOf(false) }
    var selectedConversationId by rememberSaveable {
        mutableStateOf(MockConversations.first().id)
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    var showAppearance by rememberSaveable { mutableStateOf(false) }
    var pendingReply by remember { mutableStateOf(false) }

    val appearance = runCatching {
        GlassAppearance.valueOf(appearanceName)
    }.getOrDefault(GlassAppearance.default)
    val accent = runCatching {
        GlassAccent.valueOf(accentName)
    }.getOrDefault(GlassAccent.default)

    val session = remember { GlassPreviewSession() }
    val selectedConversation = MockConversations.firstOrNull {
        it.id == selectedConversationId
    } ?: MockConversations.first()
    val tab = runCatching { GlassTab.valueOf(tabName) }.getOrDefault(GlassTab.CHATS)
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

    LaunchedEffect(selectedConversation.id, pendingReply) {
        if (pendingReply) {
            delay(1_900)
            session.deliverReply(selectedConversation)
            pendingReply = false
        }
    }

    BackHandler(enabled = searchOpen || chatOpen) {
        when {
            searchOpen -> {
                searchOpen = false
                query = ""
            }

            chatOpen -> chatOpen = false
        }
    }

    GlassTheme(appearance = appearance, accent = accent) {
        val colors = LocalGlassColors.current
        val canvasColor = colors.canvas
        val backdropOnDraw: ContentDrawScope.() -> Unit = remember(canvasColor) {
            val block: ContentDrawScope.() -> Unit = {
                drawRect(canvasColor)
                drawContent()
            }
            block
        }
        val fieldBackdrop = rememberLayerBackdrop(onDraw = backdropOnDraw)
        val fieldIntensity = when {
            appearance.isNebula && chatOpen -> 0.120f
            appearance.isNebula -> 0.160f
            else -> 0f
        }

        CompositionLocalProvider(LocalGlassBackdrop provides fieldBackdrop) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(canvasColor),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(fieldBackdrop),
                ) {
                    if (appearance.isNebula) {
                        AuroraField(
                            dark = colors.isDark,
                            intensity = fieldIntensity,
                            readability = if (chatOpen) 1f else 0f,
                            warm = appearance == GlassAppearance.NEBULA_EMBER,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                ) {
                    val destination = if (chatOpen) "chat" else tab.name
                    AnimatedContent(
                        targetState = destination,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            val enter = fadeIn(
                                animationSpec = tween(
                                    durationMillis = GlassMotion.SCREEN_MS,
                                    easing = GlassMotion.ComfortableEase,
                                ),
                            ) + slideInHorizontally(
                                animationSpec = tween(
                                    durationMillis = GlassMotion.SCREEN_MS,
                                    easing = GlassMotion.ComfortableEase,
                                ),
                                initialOffsetX = { width -> width / 18 },
                            )
                            val exit = fadeOut(
                                animationSpec = tween(
                                    durationMillis = GlassMotion.MICRO_MS + 70,
                                    easing = GlassMotion.ExitEase,
                                ),
                            ) + slideOutHorizontally(
                                animationSpec = tween(
                                    durationMillis = GlassMotion.STANDARD_MS,
                                    easing = GlassMotion.ExitEase,
                                ),
                                targetOffsetX = { width -> -width / 24 },
                            )
                            enter togetherWith exit
                        },
                        label = "glass-screen",
                    ) { target ->
                        when (target) {
                            "chat" -> GlassChatScreen(
                                conversation = selectedConversation,
                                session = session,
                                contentBottomPadding = if (imeVisible) 96.dp else 126.dp,
                                onBack = { chatOpen = false },
                            )

                            GlassTab.CONTACTS.name -> GlassContactsScreen(
                                onOpenChat = { conversation ->
                                    selectedConversationId = conversation.id
                                    chatOpen = true
                                },
                            )

                            GlassTab.PROFILE.name -> GlassProfileScreen(
                                onOpenAppearance = { showAppearance = true },
                                onOpenPrivacy = { showPrivacy = true },
                            )

                            else -> GlassChatsScreen(
                                searchOpen = searchOpen,
                                query = query,
                                onOpenSearch = {
                                    searchOpen = true
                                },
                                onCloseSearch = {
                                    searchOpen = false
                                    query = ""
                                },
                                onQueryChange = { query = it },
                                onCompose = {
                                    searchOpen = false
                                    query = ""
                                    tabName = GlassTab.CONTACTS.name
                                },
                                onOpenChat = { conversation ->
                                    selectedConversationId = conversation.id
                                    searchOpen = false
                                    query = ""
                                    chatOpen = true
                                },
                            )
                        }
                    }

                    if (chatOpen) {
                        GlassComposer(
                            value = session.draft(selectedConversation),
                            onValueChange = { session.setDraft(selectedConversation, it) },
                            onSend = {
                                val draft = session.draft(selectedConversation)
                                if (draft.isNotBlank()) {
                                    session.send(selectedConversation, draft)
                                    session.setDraft(selectedConversation, "")
                                    pendingReply = true
                                }
                            },
                            contactName = selectedConversation.name.substringBefore(' '),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = if (imeVisible) 8.dp else 12.dp),
                        )
                    }

                    if (!chatOpen && !imeVisible) {
                        GlassNav(
                            selected = tab,
                            onSelect = { nextTab ->
                                searchOpen = false
                                query = ""
                                tabName = nextTab.name
                            },
                            showUnread = MockConversations.any { it.unread > 0 },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(horizontal = 20.dp)
                                .padding(bottom = 12.dp),
                        )
                    }
                }

                GlassSheet(
                    visible = showPrivacy,
                    onDismissRequest = { showPrivacy = false },
                ) {
                    PrivacySheetContent(onClose = { showPrivacy = false })
                }

                GlassSheet(
                    visible = showAppearance,
                    onDismissRequest = { showAppearance = false },
                ) {
                    AppearanceSheetContent(
                        appearance = appearance,
                        accent = accent,
                        onAppearance = { appearanceName = it.name },
                        onAccent = { accentName = it.name },
                        onClose = { showAppearance = false },
                    )
                }
            }
        }
    }
}
