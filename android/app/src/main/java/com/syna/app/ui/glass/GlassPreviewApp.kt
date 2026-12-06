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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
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
 * Entry point for the debug-only Liquid Glass preview.
 *
 * The root records one backdrop of the neutral canvas and the current screen.
 * Every glass control is a sibling above that layer, so the nav, composer,
 * search field, relay status and sheet all refract genuinely live content
 * instead of painting a synthetic reflection.
 */
@Composable
fun GlassPreviewApp() {
    var dark by rememberSaveable { mutableStateOf(true) }
    var tabName by rememberSaveable { mutableStateOf(GlassTab.CHATS.name) }
    var selectedConversationId by rememberSaveable {
        mutableStateOf(MockConversations.first().id)
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    var pendingReply by remember { mutableStateOf(false) }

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

    BackHandler(enabled = searchOpen || (tab == GlassTab.CHAT && !showPrivacy)) {
        when {
            searchOpen -> {
                searchOpen = false
                query = ""
            }

            tab == GlassTab.CHAT -> tabName = GlassTab.CHATS.name
        }
    }

    GlassTheme(dark = dark) {
        val colors = LocalGlassColors.current
        val canvasColor = colors.canvas
        val backdropOnDraw: ContentDrawScope.() -> Unit = remember(canvasColor) {
            val block: ContentDrawScope.() -> Unit = {
                drawRect(canvasColor)
                drawContent()
            }
            block
        }
        val backdrop = rememberLayerBackdrop(onDraw = backdropOnDraw)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(canvasColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(backdrop),
                ) {
                    AuroraBackground(
                        dark = dark,
                        modifier = Modifier.fillMaxSize(),
                    )

                    AnimatedContent(
                        targetState = tab,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            val movingRight = targetState.ordinal > initialState.ordinal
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
                                initialOffsetX = { width ->
                                    if (movingRight) width / 14 else -width / 14
                                },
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
                                targetOffsetX = { width ->
                                    if (movingRight) -width / 24 else width / 24
                                },
                            )
                            enter togetherWith exit
                        },
                        label = "glass-tab",
                    ) { target ->
                        val toggleTheme = { dark = !dark }
                        when (target) {
                            GlassTab.CHATS -> GlassChatsScreen(
                                dark = dark,
                                searchOpen = searchOpen,
                                query = query,
                                onToggleTheme = toggleTheme,
                                onToggleSearch = {
                                    searchOpen = true
                                },
                                onOpenChat = { conversation ->
                                    selectedConversationId = conversation.id
                                    searchOpen = false
                                    query = ""
                                    tabName = GlassTab.CHAT.name
                                },
                            )

                            GlassTab.CHAT -> GlassChatScreen(
                                conversation = selectedConversation,
                                session = session,
                                dark = dark,
                                contentBottomPadding = if (imeVisible) 78.dp else 168.dp,
                                onToggleTheme = toggleTheme,
                                onBack = { tabName = GlassTab.CHATS.name },
                            )

                            GlassTab.PROFILE -> GlassProfileScreen(
                                dark = dark,
                                onToggleTheme = toggleTheme,
                                onOpenPrivacy = { showPrivacy = true },
                            )
                        }
                    }
                }

                if (tab == GlassTab.CHATS && searchOpen) {
                    GlassSearchPill(
                        backdrop = backdrop,
                        query = query,
                        onQueryChange = { query = it },
                        onClose = {
                            searchOpen = false
                            query = ""
                        },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(horizontal = 20.dp)
                            .padding(top = 12.dp),
                    )
                }

                if (tab == GlassTab.PROFILE) {
                    GlassRelayStatus(
                        backdrop = backdrop,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 90.dp),
                    )
                }

                if (tab == GlassTab.CHAT) {
                    GlassComposer(
                        backdrop = backdrop,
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
                            .padding(bottom = if (imeVisible) 8.dp else 90.dp),
                    )
                }

                if (!imeVisible) {
                    GlassNav(
                        backdrop = backdrop,
                        selected = tab,
                        onSelect = { nextTab ->
                            if (nextTab == GlassTab.CHATS) {
                                searchOpen = false
                                query = ""
                            }
                            tabName = nextTab.name
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 12.dp),
                    )
                }

                GlassSheet(
                    visible = showPrivacy,
                    backdrop = backdrop,
                    onDismissRequest = { showPrivacy = false },
                ) {
                    PrivacySheetContent(onClose = { showPrivacy = false })
                }
            }
        }
    }
}
