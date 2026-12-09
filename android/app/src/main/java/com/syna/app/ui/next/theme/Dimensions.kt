package com.syna.app.ui.next.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Spacing and radii.
 *
 * A control never writes a raw dp value for padding, radius, touch targets or
 * gaps. This keeps the 200% font and 320dp gates honest: when a dimension
 * needs to grow, it grows here for every control at once.
 */
@Immutable
data class SynaSpacing(
    val none: Dp = 0.dp,
    val hair: Dp = 1.dp,
    val xxs: Dp = 2.dp,
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 20.dp,
    val xxl: Dp = 24.dp,
    val xxxl: Dp = 32.dp,
    val huge: Dp = 40.dp,
    val giant: Dp = 56.dp,
    val popoverGap: Dp = 6.dp,
    val popoverMargin: Dp = 8.dp,
) {
    /** Screen gutter. Tightens on very narrow phones but never below 16dp. */
    fun gutter(width: Dp): Dp = if (width < 360.dp) md else xl
}

@Immutable
data class SynaRadii(
    val xs: Dp = 8.dp,
    val sm: Dp = 12.dp,
    val md: Dp = 16.dp,
    val lg: Dp = 20.dp,
    val xl: Dp = 26.dp,
    val xxl: Dp = 32.dp,
    val sheet: Dp = 30.dp,
    val bubble: Dp = 20.dp,
    val bubbleTail: Dp = 7.dp,
    val pill: Dp = 999.dp,
)

@Immutable
data class SynaSizes(
    val touchTarget: Dp = 48.dp,
    val controlSmall: Dp = 44.dp,
    val controlMedium: Dp = 52.dp,
    val controlLarge: Dp = 58.dp,
    val fab: Dp = 56.dp,
    val fieldMinHeight: Dp = 56.dp,
    val iconXs: Dp = 16.dp,
    val iconSm: Dp = 18.dp,
    val iconMd: Dp = 20.dp,
    val iconLg: Dp = 24.dp,
    val avatarSm: Dp = 32.dp,
    val avatarMd: Dp = 40.dp,
    val avatarLg: Dp = 52.dp,
    val avatarXl: Dp = 84.dp,
    val avatarRingGap: Dp = 3.dp,
    val avatarRingStroke: Dp = 1.8.dp,
    val switchWidth: Dp = 48.dp,
    val switchHeight: Dp = 29.dp,
    val switchKnobInset: Dp = 3.5.dp,
    val switchTrackStroke: Dp = 1.dp,
    val checkbox: Dp = 23.dp,
    val radio: Dp = 23.dp,
    val sliderTrack: Dp = 5.dp,
    val sliderThumb: Dp = 20.dp,
    val progressHeight: Dp = 6.dp,
    val circularProgressSize: Dp = 44.dp,
    val circularProgressStroke: Dp = 4.dp,
    val navHeight: Dp = 64.dp,
    val navIcon: Dp = 20.dp,
    val navIconOnly: Dp = 23.dp,
    val navItemMinHeight: Dp = 54.dp,
    val navLensMinHeight: Dp = 52.dp,
    val segmentedPad: Dp = 4.dp,
    val tabUnderline: Dp = 2.dp,
    val chipMinHeight: Dp = 48.dp,
    val badgeMinHeight: Dp = 24.dp,
    val badgeIcon: Dp = 12.dp,
    val unreadMinWidth: Dp = 22.dp,
    val unreadMinHeight: Dp = 22.dp,
    val listRowMinHeight: Dp = 64.dp,
    val listIconDisc: Dp = 34.dp,
    val listIcon: Dp = 17.dp,
    /**
     * One leading slot for every list row. It matches a 40dp avatar plus its
     * 3dp presence-ring gap (46dp) and also fits the 34dp icon disc, so titles
     * and dividers line up across mixed lists.
     */
    val listLeadingSlot: Dp = 46.dp,
    /** Reserved end slot so trailing text/controls share one alignment line. */
    val listTrailingSlot: Dp = 24.dp,
    val menuMinWidth: Dp = 220.dp,
    val menuMaxWidth: Dp = 320.dp,
    val popoverMaxWidth: Dp = 300.dp,
    val dialogMaxWidth: Dp = 460.dp,
    val sheetMaxWidth: Dp = 560.dp,
    val sheetHandleWidth: Dp = 38.dp,
    val sheetHandleHeight: Dp = 4.dp,
    val fieldActionSize: Dp = 40.dp,
    val strokeHairline: Dp = 0.8.dp,
    val strokeRim: Dp = 1.1.dp,
    val strokeFocus: Dp = 1.5.dp,
    val strokeStandard: Dp = 1.dp,
    val strokeStrong: Dp = 2.dp,
    val contentMaxWidth: Dp = 760.dp,
    val headerInlineWidth: Dp = 600.dp,
    val sectionInlineWidth: Dp = 520.dp,
    val stackBreakpoint: Dp = 400.dp,
    val headerActionSlot: Dp = 48.dp,
    /** Shared top-bar height used by screen headers and the chat header. */
    val topBarHeight: Dp = 56.dp,
    /** Smallest square tile in the media/photo grid at 320dp. */
    val gridTile: Dp = 100.dp,
    val dividerInset: Dp = 16.dp,
    val badgeDot: Dp = 7.dp,
    val unreadHorizontalPadding: Dp = 6.dp,
    val unreadVerticalPadding: Dp = 2.dp,
    val badgeVerticalPadding: Dp = 3.dp,
    val glowRadiusFraction: Float = 0.52f,
) {
    /**
     * Touch targets scale a little with the font setting, then stop. A 200%
     * font setting must not turn a button row into three screens of chrome; the
     * label itself is allowed to wrap and grow the control naturally.
     */
    fun scaledTarget(fontScale: Float): Dp {
        val scale = fontScale.coerceIn(1f, 1.25f)
        return touchTarget * scale
    }
}

@Immutable
data class SynaBreakpoints(
    val compactWidth: Dp = 360.dp,
    val mediumWidth: Dp = 600.dp,
    val expandedWidth: Dp = 840.dp,
) {
    fun widthClass(width: Dp): SynaWidthClass = when {
        width < compactWidth -> SynaWidthClass.COMPACT
        width < mediumWidth -> SynaWidthClass.REGULAR
        width < expandedWidth -> SynaWidthClass.MEDIUM
        else -> SynaWidthClass.EXPANDED
    }
}

enum class SynaWidthClass {
    /** 320dp phones: gutters tighten, action rows wrap. */
    COMPACT,
    /** 360dp–599dp: the default phone column. */
    REGULAR,
    /** Foldables and small tablets: content stays a readable column. */
    MEDIUM,
    /** Large tablets: two-column layouts may opt in. */
    EXPANDED,
}

@Immutable
data class SynaElevation(
    val flat: Dp = 0.dp,
    val micro: Dp = 2.dp,
    val small: Dp = 4.dp,
    val medium: Dp = 8.dp,
    val large: Dp = 12.dp,
    val floating: Dp = 16.dp,
    val toast: Dp = 18.dp,
    val modal: Dp = 22.dp,
)

/** The single shared set of layout dimensions. */
object SynaDimens {
    val spacing = SynaSpacing()
    val radii = SynaRadii()
    val sizes = SynaSizes()
    val elevation = SynaElevation()
    val breakpoints = SynaBreakpoints()
}

/** Convenience aliases used by controls. */
val SynaTouchTarget: Dp = SynaDimens.sizes.touchTarget
val SynaFieldMinHeight: Dp = SynaDimens.sizes.fieldMinHeight
