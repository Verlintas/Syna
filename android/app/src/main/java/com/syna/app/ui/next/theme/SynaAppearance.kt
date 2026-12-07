package com.syna.app.ui.next.theme

/**
 * The visual surface a screen is painted on.
 *
 * These are not themes in the Material sense. They describe only the quiet
 * canvas and the neutral content palette. Colour, motion and type are separate
 * token families, so an appearance can change without recreating the controls.
 */
enum class SynaAppearance(
    val label: String,
    val description: String,
    val isDark: Boolean,
    val isNebula: Boolean = false,
) {
    PURE_BLACK(
        label = "Pure Black",
        description = "A flat OLED canvas with no field behind content.",
        isDark = true,
    ),
    DEEP_GREY(
        label = "Deep Grey",
        description = "Graphite surfaces with a soft readable lift.",
        isDark = true,
    ),
    PURE_PAPER(
        label = "Paper",
        description = "A warm daylight canvas for bright rooms.",
        isDark = false,
    ),
    NEBULA_ION(
        label = "Nebula Ion",
        description = "A still, cool atmospheric field behind glass only.",
        isDark = true,
        isNebula = true,
    ),
    NEBULA_EMBER(
        label = "Nebula Ember",
        description = "A still, warm atmospheric field behind glass only.",
        isDark = true,
        isNebula = true,
    ),
    ;

    companion object {
        val default: SynaAppearance = DEEP_GREY

        val pureOptions: List<SynaAppearance> = listOf(PURE_BLACK, DEEP_GREY, PURE_PAPER)
        val nebulaOptions: List<SynaAppearance> = listOf(NEBULA_ION, NEBULA_EMBER)
        val options: List<SynaAppearance> = pureOptions + nebulaOptions

        fun fromName(name: String?): SynaAppearance =
            options.firstOrNull { it.name == name } ?: default
    }
}

/**
 * The active accent. It is a palette, not a single hard-coded coral.
 *
 * Rainbow is the only palette that flows. The other three are deliberately
 * still so a screen never carries more than one moving decorative element.
 */
enum class SynaAccent(
    val label: String,
    val description: String,
    val flows: Boolean,
) {
    RAINBOW(
        label = "Rainbow",
        description = "A seamless full-spectrum loop.",
        flows = true,
    ),
    EMBER(
        label = "Ember",
        description = "Coral, amber and a low sunset gold.",
        flows = false,
    ),
    AURORA(
        label = "Aurora",
        description = "Mint, ice blue and violet.",
        flows = false,
    ),
    MONO(
        label = "Mono",
        description = "A quiet ink-to-silver range.",
        flows = false,
    ),
    ;

    companion object {
        val default: SynaAccent = RAINBOW
        val options: List<SynaAccent> = entries

        fun fromName(name: String?): SynaAccent =
            options.firstOrNull { it.name == name } ?: default
    }
}

/**
 * A small, explicit description of what an appearance is allowed to draw.
 *
 * It keeps decorative fields out of the default canvas: only an appearance
 * whose [isNebula] flag is true may paint more than a flat colour and a gentle
 * static lift. No appearance paints anything that moves.
 */
val SynaAppearance.allowsNebulaField: Boolean
    get() = isNebula
