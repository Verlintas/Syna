package com.syna.app.ui.next.layout

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaBackdrop
import com.syna.app.ui.next.theme.SynaBackground
import com.syna.app.ui.next.theme.SynaBreakpoints
import com.syna.app.ui.next.theme.SynaDimens
import com.syna.app.ui.next.theme.SynaWidthClass

/**
 * Responsive viewport metrics for one screen.
 *
 * Width is measured from the actual constraint, not the device's nominal
 * screen class, so a resized window or a fold behaves correctly. Font scale is
 * included because a 320dp phone at 200% is a different layout problem from a
 * 412dp phone at 100%.
 */
@Immutable
data class SynaViewport(
    val width: Dp,
    val height: Dp,
    val widthClass: SynaWidthClass,
    val fontScale: Float,
    val isLargeText: Boolean,
    val gutter: Dp,
    val contentMaxWidth: Dp,
) {
    fun contentWidthPadding(sideGutter: Dp = gutter): Dp = sideGutter

    val isCompact: Boolean get() = widthClass == SynaWidthClass.COMPACT
    val usesWideRail: Boolean get() = widthClass == SynaWidthClass.EXPANDED
}

@Composable
fun SynaWithViewport(
    modifier: Modifier = Modifier,
    content: @Composable (SynaViewport) -> Unit,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = maxWidth
        val viewport = SynaViewport(
            width = width,
            height = maxHeight,
            widthClass = SynaDimens.breakpoints.widthClass(width),
            fontScale = density.fontScale,
            isLargeText = density.fontScale >= 1.45f,
            gutter = SynaDimens.spacing.gutter(width),
            contentMaxWidth = SynaDimens.sizes.contentMaxWidth,
        )
        content(viewport)
    }
}

/**
 * The new screen frame.
 *
 * The background is recorded into one shared backdrop before the content is
 * composed. Controls are siblings of that recorded layer, never descendants,
 * so a blur never eats the text of the control itself. Safe drawing insets
 * (including the IME) are applied once at the frame; inner screens must not
 * add another status-bar pad.
 */
@Composable
fun SynaScaffold(
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    background: @Composable BoxScope.() -> Unit = { SynaBackground() },
    content: @Composable (Modifier) -> Unit,
) {
    val colors = LocalSynaColors.current
    val onDraw: ContentDrawScope.() -> Unit = remember(colors.canvas) {
        val block: ContentDrawScope.() -> Unit = {
            drawRect(color = colors.canvas)
            drawContent()
        }
        block
    }
    val backdrop = rememberLayerBackdrop(onDraw = onDraw)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.canvas),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(backdrop),
        ) {
            background()
        }

        CompositionLocalProvider(LocalSynaBackdrop provides backdrop) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing),
            ) {
                header?.invoke()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    content(Modifier.fillMaxSize())
                }
                bottomBar?.invoke()
            }
        }
    }
}

/** True when the IME currently covers part of the window. */
@Composable
fun isImeVisible(): Boolean {
    val density = LocalDensity.current
    return WindowInsets.ime.getBottom(density) > 0
}

/** A content column capped to a readable measure on tablets. */
@Composable
fun SynaContentWidth(
    viewport: SynaViewport,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = viewport.contentMaxWidth)
                .fillMaxWidth(),
        ) {
            content()
        }
    }
}

/** Standard horizontal gutter applied inside a screen column. */
fun Modifier.synaGutter(viewport: SynaViewport): Modifier =
    padding(horizontal = viewport.gutter)
