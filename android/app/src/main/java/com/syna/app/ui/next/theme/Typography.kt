package com.syna.app.ui.next.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import com.syna.app.R

/**
 * Type tokens for the new UI.
 *
 * Cal Sans carries display text, Geist carries the interface, and Geist Mono
 * is reserved for Syna IDs, counters and hashes. No screen declares a font
 * size or family directly.
 */
val CalSansFamily: FontFamily = FontFamily(
    Font(R.font.cal_sans, FontWeight.Normal),
)

val GeistFamily: FontFamily = FontFamily(
    Font(R.font.geist_regular, FontWeight.Normal),
    Font(R.font.geist_medium, FontWeight.Medium),
    Font(R.font.geist_semibold, FontWeight.SemiBold),
    Font(R.font.geist_bold, FontWeight.Bold),
)

val GeistMonoFamily: FontFamily = FontFamily(
    Font(R.font.geist_mono_regular, FontWeight.Normal),
    Font(R.font.geist_mono_medium, FontWeight.Medium),
)

@Immutable
data class SynaTypography(
    val hero: TextStyle = TextStyle(
        fontFamily = CalSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 40.sp,
        lineHeight = 43.sp,
        letterSpacing = (-1.1).sp,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None,
        ),
    ),
    val display: TextStyle = TextStyle(
        fontFamily = CalSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.8).sp,
    ),
    val screenTitle: TextStyle = TextStyle(
        fontFamily = CalSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 27.sp,
        lineHeight = 31.sp,
        letterSpacing = (-0.55).sp,
    ),
    val title: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.18).sp,
    ),
    val heading: TextStyle = TextStyle(
        fontFamily = CalSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 22.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.35).sp,
    ),
    val body: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.05).sp,
    ),
    val bodySmall: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    val label: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        letterSpacing = (-0.06).sp,
    ),
    val button: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = (-0.08).sp,
    ),
    val buttonLarge: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.08).sp,
    ),
    val caption: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.05.sp,
    ),
    val micro: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.18.sp,
    ),
    val navLabel: TextStyle = TextStyle(
        fontFamily = GeistFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = (-0.02).sp,
    ),
    val mono: TextStyle = TextStyle(
        fontFamily = GeistMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = (-0.08).sp,
    ),
    val monoStrong: TextStyle = TextStyle(
        fontFamily = GeistMonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
        letterSpacing = (-0.08).sp,
    ),
    val code: TextStyle = TextStyle(
        fontFamily = GeistMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
) {
    /** Ordered large-to-small, useful for previews and token audits. */
    fun scaleSample(): List<TextStyle> = listOf(
        hero,
        display,
        screenTitle,
        heading,
        title,
        body,
        bodySmall,
        label,
        button,
        caption,
        micro,
        mono,
    )
}

/** A heading style whose size is capped when the system font scale is extreme. */
fun TextStyle.cappedHeading(maxScale: Float = 1.35f): TextStyle = copy(
    fontSize = (fontSize.value * maxScale).sp,
)
