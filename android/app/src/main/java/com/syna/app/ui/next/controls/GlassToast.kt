package com.syna.app.ui.next.controls

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion
import kotlinx.coroutines.delay

/** Data carried by one toast. Kept immutable so AnimatedVisibility can hold it. */
data class GlassToastData(
    val message: String,
    val icon: ImageVector? = null,
    val supporting: String? = null,
)

/**
 * A tiny state holder for the custom toast. The host auto-dismisses after
 * [durationMs]; a second show increments the token and restarts the timer.
 */
@Stable
class GlassToastState {
    var visible by mutableStateOf(false)
        private set
    var data by mutableStateOf(GlassToastData(""))
        private set
    var durationMs by mutableIntStateOf(2_600)
        private set
    internal var token by mutableIntStateOf(0)
        private set

    fun show(
        message: String,
        icon: ImageVector? = null,
        supporting: String? = null,
        durationMs: Int = 2_600,
    ) {
        data = GlassToastData(message = message, icon = icon, supporting = supporting)
        this.durationMs = durationMs
        visible = true
        token += 1
    }

    fun dismiss() {
        visible = false
    }
}

@Composable
fun rememberGlassToastState(): GlassToastState = remember { GlassToastState() }

/**
 * The host renders one toast at a time. It is placed by the screen (usually at
 * the bottom), not attached to a Material SnackbarHost. Text wraps; the close
 * action keeps a 48dp target.
 */
@Composable
fun GlassToastHost(
    state: GlassToastState,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.lg)
    val shownToken = state.token
    LaunchedEffect(shownToken) {
        if (state.visible) {
            delay(state.durationMs.toLong())
            if (state.token == shownToken) state.dismiss()
        }
    }
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = state.visible,
            enter = fadeIn(androidx.compose.animation.core.tween(if (reduced) 1 else SynaMotion.ToastMs)) +
                slideInVertically(
                    animationSpec = androidx.compose.animation.core.tween(if (reduced) 1 else SynaMotion.ToastMs),
                    initialOffsetY = { it / 2 },
                ),
            exit = fadeOut(androidx.compose.animation.core.tween(if (reduced) 1 else com.syna.app.ui.next.theme.SynaMotion.ToastMs)) +
                slideOutVertically(
                    animationSpec = androidx.compose.animation.core.tween(if (reduced) 1 else com.syna.app.ui.next.theme.SynaMotion.ToastMs),
                    targetOffsetY = { it / 3 },
                ),
        ) {
            val toastIcon = state.data.icon
            val supporting = state.data.supporting
            Row(
                modifier = Modifier
                    .padding(horizontal = spacing.lg, vertical = spacing.md)
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .synaGlass(
                        shape = shape,
                        tint = colors.sheet.copy(alpha = 0.90f),
                        emphasized = true,
                        elevation = 18.dp,
                    )
                    .synaRim(shape = shape)
                    .padding(horizontal = spacing.lg, vertical = spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                if (toastIcon != null) {
                    Icon(
                        imageVector = toastIcon,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier
                            .padding(end = spacing.sm)
                            .size(19.dp),
                    )
                }
                androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.data.message,
                        style = type.label,
                        color = colors.ink,
                        maxLines = 3,
                    )
                    if (supporting != null) {
                        Text(
                            text = supporting,
                            style = type.caption,
                            color = colors.inkSecondary,
                            maxLines = 3,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                }
                Spacer(Modifier.width(spacing.xs))
                GlassIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Dismiss",
                    onClick = state::dismiss,
                    size = 40.dp,
                    iconSize = 15.dp,
                    tone = SynaIconTone.GLASS,
                )
            }
        }
    }
}
