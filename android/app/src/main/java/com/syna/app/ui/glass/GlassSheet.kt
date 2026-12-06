package com.syna.app.ui.glass

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.delay

/**
 * A real glass bottom sheet, composed in the same window as the screen so it
 * can sample the root backdrop. The content behind the sheet stays visible
 * through the lens; the surface tint is raised just enough to keep long
 * security copy readable.
 */
@Composable
fun GlassSheet(
    visible: Boolean,
    backdrop: Backdrop,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalGlassColors.current
    var rendered by remember { mutableStateOf(visible) }
    val scrimAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (visible) 240 else 180, easing = GlassMotion.ComfortableEase),
        label = "sheet-scrim",
    )

    LaunchedEffect(visible) {
        if (visible) {
            rendered = true
        } else if (rendered) {
            delay(300)
            rendered = false
        }
    }

    if (!rendered) return

    BackHandler(enabled = visible, onBack = onDismissRequest)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.scrim.copy(alpha = colors.scrim.alpha * scrimAlpha))
                .semantics { contentDescription = "Dismiss sheet" }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest,
                ),
        )

        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(
                animationSpec = spring(
                    dampingRatio = 0.84f,
                    stiffness = 320f,
                ),
                initialOffsetY = { it },
            ) + fadeIn(tween(180)) + scaleIn(
                animationSpec = spring(dampingRatio = 0.9f, stiffness = 360f),
                initialScale = 0.98f,
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f),
            ),
            exit = slideOutVertically(
                animationSpec = tween(220, easing = GlassMotion.ExitEase),
                targetOffsetY = { it },
            ) + fadeOut(tween(150)),
        ) {
            GlassSurface(
                backdrop = backdrop,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight * 0.92f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                shape = GlassSheetShape,
                surfaceTint = colors.glassSheet,
                contentPadding = PaddingValues(0.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 22.dp)
                        .padding(top = 10.dp, bottom = 22.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(36.dp)
                            .height(4.dp)
                            .background(
                                color = colors.inkTertiary.copy(alpha = 0.40f),
                                shape = RoundedCornerShape(2.dp),
                            ),
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    content()
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }
    }
}
