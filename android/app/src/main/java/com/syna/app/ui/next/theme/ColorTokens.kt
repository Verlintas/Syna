package com.syna.app.ui.next.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * Every colour a new UI surface can use, resolved for one appearance and one
 * accent. Controls receive this object through `LocalSynaColors`; they never
 * construct a `Color` themselves.
 *
 * Accent fields are filled by [SynaAccentColors]. The separation matters: a
 * background appearance must not smuggle a coral/pink accent into the kit, and
 * an accent switch must be able to update every accent field in one copy.
 */
@Immutable
data class SynaColors(
    val appearance: SynaAppearance,
    val isDark: Boolean,

    // Canvas and neutral content surfaces.
    val canvas: Color,
    val canvasTop: Color,
    val canvasBottom: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val surfaceSunken: Color,
    val sheet: Color,
    val scrim: Color,
    /** Content drawn on top of [scrim] (media play buttons, duration pills). */
    val onScrim: Color,

    // Type and iconography.
    val ink: Color,
    val inkSecondary: Color,
    val inkTertiary: Color,
    val hairline: Color,
    val hairlineStrong: Color,

    // Glass material.
    val glassFill: Color,
    val glassFillStrong: Color,
    val glassEdge: Color,
    val glassShadow: Color,
    val specular: Color,
    val specularSoft: Color,
    val fieldFill: Color,

    // Semantic tones. Kept here so a control never invents a red.
    val danger: Color,
    val onDanger: Color,
    val success: Color,
    val warning: Color,

    // Presence and people.
    val onlineStart: Color,
    val onlineEnd: Color,
    val avatarFill: Color,
    val avatarEdge: Color,

    // Message surfaces are reserved for the screen milestones, but belong to
    // the same single token source.
    val bubbleIncoming: Color,
    val bubbleOutgoing: Color,
    val bubbleIncomingInk: Color,
    val bubbleOutgoingInk: Color,
    val bubbleIncomingEdge: Color,
    val bubbleOutgoingEdge: Color,

    // Accent, resolved from the active accent palette.
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val accentStops: List<Color>,
    val unreadStops: List<Color>,
    val unreadInk: Color,

    // A token rather than `Color.Transparent` at every call site.
    val transparent: Color,
)

/**
 * The palette-only half of an accent. The shader consumes [stops]; solid icons
 * and small marks consume [primary]. Both come from the same palette so a
 * rainbow icon and a rainbow fill can never disagree.
 */
@Immutable
data class SynaAccentColors(
    val accent: SynaAccent,
    val stops: List<Color>,
    val primary: Color,
    val secondary: Color,
    val onAccent: Color,
    val unreadStops: List<Color>,
    val unreadInk: Color,
)

/**
 * Neutral appearance palettes.
 *
 * Literal colours are legal in this file only. This is the one palette source
 * the token audit allows; every other package reads [SynaColors].
 */
internal object SynaColorTokens {
    private val InkDark = Color(0xFFF4F5F7)
    private val InkLight = Color(0xFF111214)
    private val DangerDark = Color(0xFFFF6B6B)
    private val DangerLight = Color(0xFFC62A32)
    private val SuccessDark = Color(0xFF58E0AD)
    private val SuccessLight = Color(0xFF0B7A57)
    private val WarningDark = Color(0xFFFFC15C)
    private val WarningLight = Color(0xFF9A6300)

    fun forAppearance(appearance: SynaAppearance): SynaColors = when (appearance) {
        SynaAppearance.PURE_BLACK -> darkBase(
            appearance = appearance,
            canvas = Color(0xFF050506),
            canvasTop = Color(0xFF0A0A0C),
            canvasBottom = Color(0xFF020203),
            surface = Color(0xFF101114),
            surfaceRaised = Color(0xFF191A1F),
            surfaceSunken = Color(0xFF070709),
            sheet = Color(0xFF121317),
            avatarFill = Color(0xFF1D1E23),
        )

        SynaAppearance.DEEP_GREY -> darkBase(
            appearance = appearance,
            canvas = Color(0xFF0E0F12),
            canvasTop = Color(0xFF16181D),
            canvasBottom = Color(0xFF090A0C),
            surface = Color(0xFF17191E),
            surfaceRaised = Color(0xFF20232A),
            surfaceSunken = Color(0xFF0A0B0D),
            sheet = Color(0xFF16181D),
            avatarFill = Color(0xFF25272E),
        )

        SynaAppearance.PURE_PAPER -> lightBase(
            appearance = appearance,
            canvas = Color(0xFFF4F3F0),
            canvasTop = Color(0xFFFCFBF8),
            canvasBottom = Color(0xFFE9E7E2),
            surface = Color(0xFFFFFFFF),
            surfaceRaised = Color(0xFFFAF9F6),
            surfaceSunken = Color(0xFFECEAE5),
            sheet = Color(0xFFFFFFFF),
            avatarFill = Color(0xFFE8E6E1),
        )

        SynaAppearance.NEBULA_ION -> darkBase(
            appearance = appearance,
            canvas = Color(0xFF06070A),
            canvasTop = Color(0xFF0B1022),
            canvasBottom = Color(0xFF040508),
            surface = Color(0xFF10121A),
            surfaceRaised = Color(0xFF1A1D28),
            surfaceSunken = Color(0xFF08090D),
            sheet = Color(0xFF11131B),
            avatarFill = Color(0xFF202434),
        )

        SynaAppearance.NEBULA_EMBER -> darkBase(
            appearance = appearance,
            canvas = Color(0xFF090605),
            canvasTop = Color(0xFF1D100B),
            canvasBottom = Color(0xFF050303),
            surface = Color(0xFF171210),
            surfaceRaised = Color(0xFF231B17),
            surfaceSunken = Color(0xFF0B0807),
            sheet = Color(0xFF181310),
            avatarFill = Color(0xFF2B211C),
        )
    }

    private fun darkBase(
        appearance: SynaAppearance,
        canvas: Color,
        canvasTop: Color,
        canvasBottom: Color,
        surface: Color,
        surfaceRaised: Color,
        surfaceSunken: Color,
        sheet: Color,
        avatarFill: Color,
    ): SynaColors = SynaColors(
        appearance = appearance,
        isDark = true,
        canvas = canvas,
        canvasTop = canvasTop,
        canvasBottom = canvasBottom,
        surface = surface,
        surfaceRaised = surfaceRaised,
        surfaceSunken = surfaceSunken,
        sheet = sheet,
        scrim = Color(0xFF000000).copy(alpha = 0.62f),
        onScrim = Color(0xFFF7F7F8),
        ink = InkDark,
        inkSecondary = InkDark.copy(alpha = 0.68f),
        inkTertiary = InkDark.copy(alpha = 0.44f),
        hairline = Color(0xFFFFFFFF).copy(alpha = 0.075f),
        hairlineStrong = Color(0xFFFFFFFF).copy(alpha = 0.14f),
        glassFill = Color(0xFFFFFFFF).copy(alpha = 0.060f),
        glassFillStrong = Color(0xFFFFFFFF).copy(alpha = 0.095f),
        glassEdge = Color(0xFFFFFFFF).copy(alpha = 0.38f),
        glassShadow = Color(0xFF000000).copy(alpha = 0.48f),
        specular = Color(0xFFFFFFFF).copy(alpha = 0.78f),
        specularSoft = Color(0xFFFFFFFF).copy(alpha = 0.20f),
        fieldFill = Color(0xFFFFFFFF).copy(alpha = 0.035f),
        danger = DangerDark,
        onDanger = Color(0xFF210607),
        success = SuccessDark,
        warning = WarningDark,
        onlineStart = Color(0xFF6EF2C0),
        onlineEnd = Color(0xFF4DE1FF),
        avatarFill = avatarFill,
        avatarEdge = Color(0xFFFFFFFF).copy(alpha = 0.09f),
        bubbleIncoming = Color(0xFF17191E),
        bubbleOutgoing = Color(0xFFF0EDE7),
        bubbleIncomingInk = InkDark,
        bubbleOutgoingInk = Color(0xFF111214),
        bubbleIncomingEdge = Color(0xFFFFFFFF).copy(alpha = 0.07f),
        bubbleOutgoingEdge = Color(0xFF000000).copy(alpha = 0.05f),
        accent = Color.Transparent,
        onAccent = Color.Transparent,
        accentSoft = Color.Transparent,
        accentStops = emptyList(),
        unreadStops = emptyList(),
        unreadInk = InkDark,
        transparent = Color.Transparent,
    )

    private fun lightBase(
        appearance: SynaAppearance,
        canvas: Color,
        canvasTop: Color,
        canvasBottom: Color,
        surface: Color,
        surfaceRaised: Color,
        surfaceSunken: Color,
        sheet: Color,
        avatarFill: Color,
    ): SynaColors = SynaColors(
        appearance = appearance,
        isDark = false,
        canvas = canvas,
        canvasTop = canvasTop,
        canvasBottom = canvasBottom,
        surface = surface,
        surfaceRaised = surfaceRaised,
        surfaceSunken = surfaceSunken,
        sheet = sheet,
        scrim = Color(0xFF111214).copy(alpha = 0.24f),
        // A scrim over media is dark in every appearance, so its content is
        // always light. Using `ink` here made white play glyphs invisible on a
        // light scrim in Paper.
        onScrim = Color(0xFFF7F7F8),
        ink = InkLight,
        inkSecondary = InkLight.copy(alpha = 0.66f),
        inkTertiary = InkLight.copy(alpha = 0.44f),
        hairline = Color(0xFF111214).copy(alpha = 0.075f),
        hairlineStrong = Color(0xFF111214).copy(alpha = 0.15f),
        glassFill = Color(0xFFFFFFFF).copy(alpha = 0.44f),
        glassFillStrong = Color(0xFFFFFFFF).copy(alpha = 0.68f),
        glassEdge = Color(0xFFFFFFFF).copy(alpha = 0.94f),
        glassShadow = Color(0xFF111214).copy(alpha = 0.16f),
        specular = Color(0xFFFFFFFF).copy(alpha = 0.98f),
        specularSoft = Color(0xFF111214).copy(alpha = 0.06f),
        fieldFill = Color(0xFFFFFFFF).copy(alpha = 0.50f),
        danger = DangerLight,
        onDanger = Color(0xFFFFFFFF),
        success = SuccessLight,
        warning = WarningLight,
        onlineStart = Color(0xFF0B9A74),
        onlineEnd = Color(0xFF087CA3),
        avatarFill = avatarFill,
        avatarEdge = Color(0xFF111214).copy(alpha = 0.08f),
        bubbleIncoming = Color(0xFFFFFFFF),
        bubbleOutgoing = Color(0xFF111214),
        bubbleIncomingInk = InkLight,
        bubbleOutgoingInk = Color(0xFFF7F7F8),
        bubbleIncomingEdge = Color(0xFF111214).copy(alpha = 0.06f),
        bubbleOutgoingEdge = Color(0xFFFFFFFF).copy(alpha = 0.06f),
        accent = Color.Transparent,
        onAccent = Color.Transparent,
        accentSoft = Color.Transparent,
        accentStops = emptyList(),
        unreadStops = emptyList(),
        unreadInk = InkLight,
        transparent = Color.Transparent,
    )
}

/**
 * Bind an accent palette to an appearance. This is the only place accent
 * colours touch the neutral scheme.
 */
internal fun SynaColors.withAccent(accent: SynaAccentColors): SynaColors {
    val tonalSoft = accent.primary.copy(alpha = if (isDark) 0.17f else 0.12f)
    return copy(
        accent = accent.primary,
        onAccent = accent.onAccent,
        accentSoft = tonalSoft,
        accentStops = accent.stops,
        unreadStops = accent.unreadStops,
        unreadInk = accent.unreadInk,
    )
}

/**
 * A resolved neutral base with the default accent. Composition local defaults
 * use this so a component can be previewed without a surrounding theme.
 */
internal fun defaultSynaColors(): SynaColors =
    SynaColorTokens.forAppearance(SynaAppearance.default)
        .withAccent(SynaAccentTokens.scheme(SynaAccent.default, dark = true))

/** A readable secondary tint of the active accent for quiet marks. */
internal fun SynaColors.accentMuted(alpha: Float = 0.58f): Color = accent.copy(alpha = alpha)

/** A tonal surface derived from accent + neutral surface. */
internal fun SynaColors.tintedSurface(strength: Float): Color =
    lerp(surface, accent, strength.coerceIn(0f, 1f))
