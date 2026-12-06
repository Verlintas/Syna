package com.syna.app.ui.glass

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * Entry point for the debug-only Liquid Glass preview. State is deliberately
 * local: dark-first, three tabs, an in-memory message session and no repository
 * or network access.
 */
@Composable
fun GlassPreviewApp() {
    var dark by rememberSaveable { mutableStateOf(true) }
    var tabName by rememberSaveable { mutableStateOf(GlassTab.CHATS.name) }
    var selectedConversationId by rememberSaveable {
        mutableStateOf(MockConversations.first().id)
    }
    val session = remember { GlassPreviewSession() }
    val selectedConversation = MockConversations.firstOrNull {
        it.id == selectedConversationId
    } ?: MockConversations.first()
    val tab = runCatching { GlassTab.valueOf(tabName) }.getOrDefault(GlassTab.CHATS)
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

    GlassTheme(dark = dark) {
        val colors = LocalGlassColors.current
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.canvas),
        ) {
            AuroraBackground(
                dark = dark,
                modifier = Modifier.fillMaxSize(),
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
            ) {
                AnimatedContent(
                    targetState = tab,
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
                            initialOffsetX = { width -> if (movingRight) width / 12 else -width / 12 },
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
                            targetOffsetX = { width -> if (movingRight) -width / 20 else width / 20 },
                        )
                        enter togetherWith exit
                    },
                    label = "glass-tab",
                ) { target ->
                    val toggleTheme = { dark = !dark }
                    when (target) {
                        GlassTab.CHATS -> GlassChatsScreen(
                            dark = dark,
                            onToggleTheme = toggleTheme,
                            onOpenChat = { conversation ->
                                selectedConversationId = conversation.id
                                tabName = GlassTab.CHAT.name
                            },
                        )

                        GlassTab.CHAT -> GlassChatScreen(
                            conversation = selectedConversation,
                            session = session,
                            dark = dark,
                            imeVisible = imeVisible,
                            onToggleTheme = toggleTheme,
                        )

                        GlassTab.PROFILE -> GlassProfileScreen(
                            dark = dark,
                            onToggleTheme = toggleTheme,
                        )
                    }
                }
            }

            // A quiet scrim under the floating nav on the scrollable screens.
            // Chat keeps its composer clear of it; the other screens get a
            // clean canvas shelf so rows do not show through the nav.
            if (tab != GlassTab.CHAT) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(190.dp)
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0f to Color.Transparent,
                                    0.32f to colors.canvas.copy(alpha = 0.60f),
                                    0.42f to colors.canvas,
                                    1f to colors.canvas,
                                ),
                            ),
                        ),
                )
            }

            if (!imeVisible) {
                GlassNav(
                    selected = tab,
                    onSelect = { tabName = it.name },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 13.dp),
                )
            }
        }
    }
}
