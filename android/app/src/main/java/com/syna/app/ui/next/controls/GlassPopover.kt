package com.syna.app.ui.next.controls

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A small anchored popup with no Material DropdownMenu underneath.
 *
 * The provider measures the real anchor and the real popup content, places the
 * popup below the anchor when there is room, and flips above it near the window
 * bottom. A long menu at 200% font therefore stays on screen and scrolls inside
 * the available window height instead of being clipped.
 *
 * When [expanded] turns false the popup is kept alive through a 260ms fade,
 * scale and slide-out; only then is it removed. It is non-focusable and
 * non-clickable during that exit.
 */
@Composable
fun GlassPopover(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    focusable: Boolean = true,
    anchor: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    var anchorBounds by remember { mutableStateOf(Rect.Zero) }
    val density = LocalDensity.current
    val spacing = LocalSynaSpacing.current
    val reduced = LocalSynaReducedMotion.current
    val progress = remember { Animatable(0f) }
    LaunchedEffect(expanded, reduced) {
        if (reduced) {
            progress.snapTo(if (expanded) 1f else 0f)
        } else {
            progress.animateTo(
                targetValue = if (expanded) 1f else 0f,
                animationSpec = tween(
                    durationMillis = SynaMotion.StateMs,
                    easing = if (expanded) SynaMotion.Standard else SynaMotion.Accelerate,
                ),
            )
        }
    }
    val windowInfo = LocalWindowInfo.current
    val windowHeight = with(density) {
        windowInfo.containerSize.height.toDp()
    }
    val popupMaxHeight = (windowHeight - spacing.popoverMargin * 2)
        .coerceAtLeast(160.dp)
    Box(
        modifier = modifier.onGloballyPositioned { coordinates ->
            anchorBounds = coordinates.boundsInWindow()
        },
    ) {
        anchor()
        if (expanded || progress.value > 0f) {
            val provider = remember(density) {
                GlassPopupPositionProvider(
                    gap = with(density) { spacing.popoverGap.roundToPx() },
                    margin = with(density) { spacing.popoverMargin.roundToPx() },
                )
            }
            Popup(
                popupPositionProvider = provider,
                onDismissRequest = { if (expanded) onDismissRequest() },
                properties = PopupProperties(
                    focusable = focusable && expanded,
                    dismissOnBackPress = expanded,
                    dismissOnClickOutside = expanded,
                ),
            ) {
                Box(
                    modifier = Modifier
                        .heightIn(max = popupMaxHeight)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Box(
                        modifier = Modifier.graphicsLayer {
                            alpha = progress.value
                            scaleX = 0.96f + 0.04f * progress.value
                            scaleY = 0.96f + 0.04f * progress.value
                            translationY = with(density) {
                                (8.dp * (1f - progress.value)).toPx()
                            }
                        },
                    ) {
                        content()
                        if (!expanded) {
                            // The fading menu must not accept a tap on the way out.
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .clickable(
                                        indication = null,
                                        interactionSource = null,
                                        onClick = {},
                                    )
                                    .clearAndSetSemantics {},
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Positions a popup below its anchor, or above when the lower edge would leave
 * the window. Horizontal position is clamped into the window with a small
 * margin. All values are pixels; the gap is passed in density-scaled pixels.
 */
class GlassPopupPositionProvider(
    private val gap: Int = 0,
    private val margin: Int = 0,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = (anchorBounds.left)
            .coerceIn(margin, (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin))
        val below = anchorBounds.bottom + gap
        val above = anchorBounds.top - popupContentSize.height - gap
        val y = if (below + popupContentSize.height + margin <= windowSize.height) {
            below
        } else if (above >= margin) {
            above
        } else {
            margin
        }
        return IntOffset(x, y)
    }
}

/** A default popup gap in dp; exported so callers do not guess. */
val GlassPopoverGap = com.syna.app.ui.next.theme.SynaSpacing().popoverGap
