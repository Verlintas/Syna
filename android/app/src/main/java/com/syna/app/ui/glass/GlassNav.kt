package com.syna.app.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop

enum class GlassTab(
    val label: String,
    val accessibilityLabel: String,
    val icon: ImageVector,
) {
    CHATS("Chats", "Chats", Icons.Rounded.Forum),
    CHAT("Chat", "Open conversation", Icons.Rounded.ChatBubbleOutline),
    PROFILE("You", "Your profile", Icons.Rounded.PersonOutline),
}

/**
 * Floating three-item glass navigation. The bar is real optical glass over the
 * screen; the selected item glides on a spring inside a neutral inner capsule,
 * with one small coral index mark.
 */
@Composable
fun GlassNav(
    backdrop: Backdrop,
    selected: GlassTab,
    onSelect: (GlassTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val hideLabels = isLargeGlassFont()
    val navHeight = if (hideLabels) 56.dp else 64.dp
    val haptic = rememberGlassHaptic()

    GlassSurface(
        backdrop = backdrop,
        modifier = modifier.fillMaxWidth(),
        shape = CircleShape,
        surfaceTint = colors.glassFillStrong,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(navHeight)
                .padding(4.dp),
        ) {
            val itemWidth = maxWidth / GlassTab.entries.size
            val lensOffset by animateDpAsState(
                targetValue = itemWidth * selected.ordinal,
                animationSpec = GlassMotion.Lens,
                label = "nav-lens-offset",
            )

            Box(
                modifier = Modifier
                    .offset(x = lensOffset)
                    .width(itemWidth)
                    .fillMaxHeight()
                    .padding(horizontal = 2.dp, vertical = 2.dp)
                    .clip(CircleShape)
                    .background(colors.glassLens)
                    .border(1.dp, colors.glassLensEdge, CircleShape),
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassTab.entries.forEach { tab ->
                    NavItem(
                        tab = tab,
                        selected = tab == selected,
                        width = itemWidth,
                        hideLabel = hideLabels,
                        onClick = {
                            if (tab != selected) {
                                haptic.tap()
                                onSelect(tab)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun NavItem(
    tab: GlassTab,
    selected: Boolean,
    width: androidx.compose.ui.unit.Dp,
    hideLabel: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalGlassColors.current
    val interaction = remember { MutableInteractionSource() }
    val contentColor by animateColorAsState(
        targetValue = if (selected) colors.ink else colors.inkTertiary,
        animationSpec = androidx.compose.animation.core.tween(GlassMotion.MICRO_MS * 2),
        label = "nav-item-colour",
    )
    val label = if (hideLabel) {
        Modifier.semantics { contentDescription = tab.accessibilityLabel }
    } else {
        Modifier
    }

    Column(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .glassPress(interaction, pressedScale = 0.92f)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .then(label)
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = tab.icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(if (selected) 22.dp else 21.dp),
        )
        if (!hideLabel) {
            Text(
                text = tab.label,
                style = LocalGlassType.current.navLabel,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
            Box(
                modifier = Modifier
                    .padding(top = 3.dp)
                    .size(3.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) colors.accent else androidx.compose.ui.graphics.Color.Transparent,
                    ),
            )
        }
    }
}
