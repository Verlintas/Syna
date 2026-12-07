package com.syna.app.ui.next.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.core.view.WindowCompat
import com.kyant.backdrop.Backdrop
import com.syna.app.ui.next.accent.SynaAccentFill
import com.syna.app.ui.next.accent.rememberAccentTextBrush
import com.syna.app.ui.next.accent.rememberSynaAccentFill

/**
 * Composition locals for the new UI. All of them have a usable default so a
 * control or a preview can be rendered in isolation without a fake activity.
 */
val LocalSynaColors = staticCompositionLocalOf { defaultSynaColors() }
val LocalSynaTypography = staticCompositionLocalOf { SynaTypography() }
val LocalSynaSpacing = staticCompositionLocalOf { SynaDimens.spacing }
val LocalSynaRadii = staticCompositionLocalOf { SynaDimens.radii }
val LocalSynaSizes = staticCompositionLocalOf { SynaDimens.sizes }
val LocalSynaElevation = staticCompositionLocalOf { SynaDimens.elevation }
val LocalSynaAppearance = staticCompositionLocalOf { SynaAppearance.default }
val LocalSynaAccent = staticCompositionLocalOf { SynaAccent.default }
val LocalSynaAccentBrush = staticCompositionLocalOf<Brush> {
    SolidColor(defaultSynaColors().accent)
}

/**
 * The animated accent fill. Null is legal outside a theme; controls then paint
 * the still brush so a component preview never crashes.
 */
val LocalSynaAccentFill = staticCompositionLocalOf<SynaAccentFill?> { null }

/** The one shared backdrop recorded by `SynaScaffold`. */
val LocalSynaBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * The root theme.
 *
 * It resolves the neutral appearance and the accent palette together, starts
 * exactly one accent clock when the accent actually flows, and provides the
 * resulting brush. Changing the accent updates solid accent marks through
 * [LocalSynaColors] and gradient marks through [LocalSynaAccentBrush], so no
 * themed element can be left behind on the old coral.
 */
@Composable
fun SynaTheme(
    appearance: SynaAppearance = SynaAppearance.default,
    accent: SynaAccent = SynaAccent.default,
    reducedMotion: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val systemReduced = rememberSynaSystemReducedMotion()
    val reduced = reducedMotion ?: systemReduced
    val colors = remember(appearance, accent) {
        SynaColorTokens.forAppearance(appearance).withAccent(
            SynaAccentTokens.scheme(accent, appearance.isDark),
        )
    }
    val typography = remember { SynaTypography() }
    val animated = accent.flows && !reduced

    val phase: State<Float> = if (animated) {
        val transition = rememberInfiniteTransition(label = "syna-accent")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = SynaMotion.AccentLoopMs,
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "syna-accent-phase",
        )
    } else {
        remember { mutableFloatStateOf(SynaMotion.AccentFreezePhase) }
    }

    val accentBrush = rememberAccentTextBrush(accent = accent, dark = colors.isDark)
    val accentFill = rememberSynaAccentFill(
        accent = accent,
        dark = colors.isDark,
        animated = animated,
        phase = phase,
    )

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findSynaActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !colors.isDark
            controller.isAppearanceLightNavigationBars = !colors.isDark
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    CompositionLocalProvider(
        LocalSynaColors provides colors,
        LocalSynaTypography provides typography,
        LocalSynaSpacing provides SynaDimens.spacing,
        LocalSynaRadii provides SynaDimens.radii,
        LocalSynaSizes provides SynaDimens.sizes,
        LocalSynaElevation provides SynaDimens.elevation,
        LocalSynaAppearance provides appearance,
        LocalSynaAccent provides accent,
        LocalSynaAccentBrush provides accentBrush,
        LocalSynaAccentFill provides accentFill,
        LocalSynaReducedMotion provides reduced,
        content = content,
    )
}

/**
 * A text style that paints the active accent as a gradient. Call this from a
 * small leaf, not from a whole screen, so the brush invalidation stays local.
 */
@Composable
fun SynaTypography.accent(style: TextStyle = button): TextStyle =
    style.copy(brush = LocalSynaAccentBrush.current)

/** True when the active accent is currently allowed to flow. */
@Composable
fun isAccentFlowing(): Boolean =
    LocalSynaAccent.current.flows && !LocalSynaReducedMotion.current

private tailrec fun Context.findSynaActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findSynaActivity()
    else -> null
}
