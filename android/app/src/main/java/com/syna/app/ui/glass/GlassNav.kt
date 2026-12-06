package com.syna.app.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.syna.app.ui.isReducedMotion

enum class GlassTab(
    val label: String,
    val accessibilityLabel: String,
    val icon: ImageVector,
) {
    CHATS("Chats", "Chats", Icons.Rounded.Forum),
    CONTACTS("Contacts", "Contacts", Icons.Rounded.Group),
    PROFILE("You", "Your profile", Icons.Rounded.PersonOutline),
    ;

    companion object {
        val navEntries: List<GlassTab> = listOf(CHATS, CONTACTS, PROFILE)
    }
}

/**
 * A neutral floating navigation bar with three destinations. Only the
 * selected item is glass: the bar itself stays quiet so the controls remain
 * the optical hero, not a glass panel.
 */
@Composable
fun GlassNav(
    selected: GlassTab,
    onSelect: (GlassTab) -> Unit,
    modifier: Modifier = Modifier,
    showUnread: Boolean = false,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val hideLabels = isLargeGlassFont()
    val navHeight = if (hideLabels) 56.dp * minOf(glassControlScale(), 1.25f) else 64.dp
    val reduced = isReducedMotion()
    val entries = GlassTab.navEntries
    val selectedIndex = entries.indexOf(selected).coerceAtLeast(0)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = 18.dp,
                shape = CircleShape,
                clip = false,
                ambientColor = if (colors.isDark) Color.Black.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.08f),
                spotColor = if (colors.isDark) Color.Black.copy(alpha = 0.36f) else Color.Black.copy(alpha = 0.10f),
            )
            .clip(CircleShape)
            .background(colors.surface.copy(alpha = 0.94f))
            .border(0.5.dp, colors.hairline, CircleShape),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(navHeight)
                .padding(6.dp),
        ) {
            val itemWidth = maxWidth / entries.size
            val lensOffset by animateDpAsState(
                targetValue = itemWidth * selectedIndex,
                animationSpec = if (reduced) tween(140) else GlassMotion.Lens,
                label = "nav-lens-offset",
            )

            val trailOffset = animateDpAsState(
                targetValue = lensOffset,
                animationSpec = if (reduced) {
                    tween(160)
                } else {
                    spring(dampingRatio = 0.70f, stiffness = 150f)
                },
                label = "nav-light-trail",
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trailCenter = Offset(
                    x = trailOffset.value.toPx() + itemWidth.toPx() / 2f,
                    y = size.height / 2f,
                )
                val trailRadius = itemWidth.toPx() * 0.62f
                val trailColor = if (colors.isDark) {
                    Color.White.copy(alpha = 0.055f)
                } else {
                    colors.ink.copy(alpha = 0.035f)
                }
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(trailColor, Color.Transparent),
                        center = trailCenter,
                        radius = trailRadius,
                    ),
                    radius = trailRadius,
                    center = trailCenter,
                )
            }

            GlassLens(
                modifier = Modifier
                    .offset { IntOffset(lensOffset.roundToPx(), 0) }
                    .width(itemWidth)
                    .fillMaxHeight()
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                shape = CircleShape,
                emphasized = true,
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                entries.forEach { tab ->
                    NavItem(
                        tab = tab,
                        selected = tab == selected,
                        width = itemWidth,
                        hideLabel = hideLabels,
                        showUnread = tab == GlassTab.CHATS && showUnread,
                        onClick = {
                            if (tab != selected) {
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
    showUnread: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = rememberGlassHaptic()
    LaunchedEffect(pressed) {
        if (pressed) haptic.tick()
    }
    val contentColor by animateColorAsState(
        targetValue = if (selected) colors.ink else colors.inkTertiary,
        animationSpec = tween(GlassMotion.MICRO_MS * 2),
        label = "nav-item-colour",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.12f else 1f,
        animationSpec = if (isReducedMotion()) {
            tween(120)
        } else {
            spring(dampingRatio = 0.58f, stiffness = 520f)
        },
        label = "nav-icon-swell",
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
            .glassPress(interaction, pressedScale = 0.93f)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .then(label)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                imageVector = tab.icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier
                    .size(if (selected) 20.dp else 19.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
            )
            if (showUnread) {
                val accent = LocalGlassAccent.current
                val unreadBrush = rememberGlassUnreadBrush(accent, colors.isDark)
                Box(
                    modifier = Modifier
                        .offset(x = 4.dp, y = (-2).dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(unreadBrush)
                        .border(0.5.dp, colors.canvas.copy(alpha = 0.55f), CircleShape),
                )
            }
        }
        if (!hideLabel) {
            Text(
                text = tab.label,
                style = type.navLabel,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}
