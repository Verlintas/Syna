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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.syna.app.ui.isReducedMotion
import kotlinx.coroutines.delay

/**
 * A neutral bottom sheet. Large surfaces are not glass in v3; the sheet is a
 * quiet solid surface whose close and confirm buttons carry the glass. The
 * spring materialisation and scrim are unchanged.
 */
@Composable
fun GlassSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalGlassColors.current
    val reduced = isReducedMotion()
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
            enter = if (reduced) {
                fadeIn(tween(140, easing = GlassMotion.ComfortableEase))
            } else {
                slideInVertically(
                    animationSpec = spring(
                        dampingRatio = 0.84f,
                        stiffness = 320f,
                    ),
                    initialOffsetY = { it },
                ) + fadeIn(tween(180)) + scaleIn(
                    animationSpec = spring(dampingRatio = 0.9f, stiffness = 360f),
                    initialScale = 0.98f,
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f),
                )
            },
            exit = if (reduced) {
                fadeOut(tween(120))
            } else {
                slideOutVertically(
                    animationSpec = tween(220, easing = GlassMotion.ExitEase),
                    targetOffsetY = { it },
                ) + fadeOut(tween(150))
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight * 0.92f)
                    .clip(GlassSheetShape)
                    .background(colors.sheet.copy(alpha = 0.985f))
                    .border(0.5.dp, colors.hairline, GlassSheetShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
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
                            color = colors.inkTertiary.copy(alpha = 0.35f),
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
