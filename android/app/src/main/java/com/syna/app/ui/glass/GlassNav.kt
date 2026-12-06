package com.syna.app.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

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
 * Floating three-item glass navigation. The selected item sits inside a
 * movable lens: a tinted glass capsule that changes colour and glides on a
 * spring instead of snapping between tabs.
 */
@Composable
fun GlassNav(
    selected: GlassTab,
    onSelect: (GlassTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val hideLabels = isLargeGlassFont()
    val navHeight = if (hideLabels) 56.dp else 66.dp
    val accents = remember(colors) {
        listOf(colors.coral, colors.cyan, colors.violet)
    }
    val lensTint by animateColorAsState(
        targetValue = accents[selected.ordinal],
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = 380,
            easing = GlassMotion.ComfortableEase,
        ),
        label = "nav-lens-tint",
    )
    val haptic = rememberGlassHaptic()

    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = CircleShape,
        tint = lensTint,
        secondaryTint = colors.peach,
        intensity = 1.15f,
        refract = false,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(navHeight),
            ) {
                val itemWidth = maxWidth / GlassTab.entries.size
                val offset by animateDpAsState(
                    targetValue = itemWidth * selected.ordinal,
                    animationSpec = GlassMotion.Lens,
                    label = "nav-lens-offset",
                )
                val density = androidx.compose.ui.platform.LocalDensity.current
                val secondary = accents[(selected.ordinal + 1) % accents.size]
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(),
                ) {
                    drawNavBackdrop(
                        colors = colors,
                        tint = lensTint,
                        secondaryTint = secondary,
                    )
                    drawNavLens(
                        left = with(density) { offset.toPx() },
                        itemWidth = with(density) { itemWidth.toPx() },
                        tint = lensTint,
                        secondaryTint = secondary,
                    )
                }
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
}

/**
 * A dense inner layer makes the floating nav readable over chat content and
 * also masks the previous lens position on devices whose compositor keeps
 * translucent canvas layers between frames.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNavBackdrop(
    colors: GlassColors,
    tint: Color,
    secondaryTint: Color,
) {
    val radius = size.height * 0.5f
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = if (colors.isDark) {
                listOf(Color(0xFF111114), Color(0xFF070708))
            } else {
                listOf(Color(0xFFFFFFFF), Color(0xFFF3F1EC))
            },
            startY = 0f,
            endY = size.height,
        ),
        cornerRadius = CornerRadius(radius, radius),
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                tint.copy(alpha = if (colors.isDark) 0.16f else 0.10f),
                secondaryTint.copy(alpha = if (colors.isDark) 0.055f else 0.05f),
                Color.Transparent,
            ),
            start = Offset(0f, 0f),
            end = Offset(size.width, size.height),
        ),
        cornerRadius = CornerRadius(radius, radius),
    )
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.White.copy(alpha = if (colors.isDark) 0.10f else 0.45f),
                Color.Transparent,
                Color.White.copy(alpha = if (colors.isDark) 0.035f else 0.18f),
            ),
        ),
        cornerRadius = CornerRadius(radius, radius),
        style = Stroke(width = 0.7.dp.toPx()),
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNavLens(
    left: Float,
    itemWidth: Float,
    tint: Color,
    secondaryTint: Color,
) {
    val inset = 2.dp.toPx()
    val lensWidth = (itemWidth - inset * 2f).coerceAtLeast(1f)
    val lensHeight = (size.height - inset * 2f).coerceAtLeast(1f)
    val radius = lensHeight * 0.5f
    val topLeft = Offset(left + inset, inset)
    val lensSize = Size(lensWidth, lensHeight)
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                tint.copy(alpha = 0.30f),
                secondaryTint.copy(alpha = 0.15f),
                tint.copy(alpha = 0.22f),
            ),
            start = topLeft,
            end = Offset(topLeft.x + lensWidth, topLeft.y + lensHeight),
        ),
        topLeft = topLeft,
        size = lensSize,
        cornerRadius = CornerRadius(radius, radius),
    )
    drawRoundRect(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.18f),
                Color.Transparent,
            ),
            center = Offset(topLeft.x + lensWidth * 0.28f, topLeft.y + lensHeight * 0.12f),
            radius = lensWidth * 0.75f,
        ),
        topLeft = topLeft,
        size = lensSize,
        cornerRadius = CornerRadius(radius, radius),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color.Transparent,
                Color.Black.copy(alpha = 0.10f),
            ),
            startY = topLeft.y,
            endY = topLeft.y + lensHeight,
        ),
        topLeft = topLeft,
        size = lensSize,
        cornerRadius = CornerRadius(radius, radius),
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.52f),
                tint.copy(alpha = 0.45f),
                Color.White.copy(alpha = 0.10f),
            ),
            start = topLeft,
            end = Offset(topLeft.x + lensWidth, topLeft.y + lensHeight),
        ),
        topLeft = topLeft,
        size = lensSize,
        cornerRadius = CornerRadius(radius, radius),
        style = Stroke(width = 0.9.dp.toPx()),
    )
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
            .padding(vertical = 8.dp),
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
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
