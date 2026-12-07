package com.syna.app.ui.next.screens.appearance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.screens.home.HomeSectionLabel
import com.syna.app.ui.next.screens.home.InlineNotice
import com.syna.app.ui.next.screens.home.InlineNoticeTone
import com.syna.app.ui.next.screens.home.PreviewThemeFrame
import com.syna.app.ui.next.screens.home.ScreenFootnote
import com.syna.app.ui.next.state.home.AppearanceCallbacks
import com.syna.app.ui.next.state.home.AppearanceScreenState
import com.syna.app.ui.next.state.home.HomeFixtures
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme

/**
 * Appearance destination.
 *
 * The screen passes the chosen appearance and accent to its host, which applies
 * `SynaTheme` above the whole screen. In this milestone the preview host is the
 * host; in integration the same state is persisted at application level. The
 * result is genuinely live: every heading, icon, badge, unread pill, control
 * and illustration repaints from the same tokens.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceScreen(
    state: AppearanceScreenState,
    callbacks: AppearanceCallbacks,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val layoutDirection = LocalLayoutDirection.current

    SynaWithViewport(modifier = modifier) { viewport ->
        val columns = if (viewport.isLargeText || viewport.width < 360.dp) 1 else 2
        SynaScaffold(
            header = {
                AppearanceHeader(onDone = callbacks.onDone)
            },
            content = { scaffoldModifier ->
                Box(
                    modifier = scaffoldModifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .widthIn(max = viewport.contentMaxWidth)
                            .fillMaxSize()
                            .imePadding(),
                        contentPadding = PaddingValues(
                            start = viewport.gutter + contentPadding.calculateStartPadding(layoutDirection),
                            end = viewport.gutter + contentPadding.calculateEndPadding(layoutDirection),
                            top = contentPadding.calculateTopPadding() + spacing.sm,
                            bottom = contentPadding.calculateBottomPadding() + spacing.giant,
                        ),
                    ) {
                        item(key = "intro") {
                            Text(
                                text = "The canvas stays quiet. Glass belongs to controls, and the accent " +
                                    "is the only thing allowed to move by default.",
                                style = type.body,
                                color = colors.inkSecondary,
                            )
                        }

                        item(key = "canvas-label") {
                            HomeSectionLabel(
                                text = "Canvas",
                                modifier = Modifier.padding(top = spacing.xl),
                            )
                        }
                        item(key = "canvas-options") {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectableGroup(),
                                maxItemsInEachRow = columns,
                                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                                verticalArrangement = Arrangement.spacedBy(spacing.sm),
                            ) {
                                SynaAppearance.options.forEach { option ->
                                    AppearanceOptionTile(
                                        option = option,
                                        selected = option == state.appearance,
                                        accent = state.accent,
                                        onClick = { callbacks.onAppearanceChange(option) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        item(key = "canvas-note") {
                            Text(
                                text = "Pure Black, Deep Grey and Paper are flat OLED or daylight canvases. " +
                                    "Nebula Ion and Nebula Ember add a still atmospheric field; nothing animates there.",
                                style = type.caption,
                                color = colors.inkTertiary,
                                modifier = Modifier.padding(top = spacing.sm),
                            )
                        }

                        item(key = "accent-label") {
                            HomeSectionLabel(
                                text = "Accent",
                                modifier = Modifier.padding(top = spacing.xl),
                            )
                        }
                        item(key = "accent-options") {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectableGroup(),
                                maxItemsInEachRow = columns,
                                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                                verticalArrangement = Arrangement.spacedBy(spacing.sm),
                            ) {
                                SynaAccent.options.forEach { option ->
                                    AccentOptionTile(
                                        option = option,
                                        selected = option == state.accent,
                                        dark = colors.isDark,
                                        onClick = { callbacks.onAccentChange(option) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        item(key = "accent-note") {
                            Text(
                                text = "Rainbow is a seamless periodic field. Ember, Aurora and Mono are " +
                                    "deliberately still. Text and icons use the same closed palette as the fills.",
                                style = type.caption,
                                color = colors.inkTertiary,
                                modifier = Modifier.padding(top = spacing.sm),
                            )
                        }

                        item(key = "motion-label") {
                            HomeSectionLabel(
                                text = "Motion",
                                modifier = Modifier.padding(top = spacing.xl),
                            )
                        }
                        item(key = "motion-switch") {
                            GlassSwitchRow(
                                label = "Reduce motion",
                                supporting = if (state.systemReducedMotion) {
                                    "The system Reduce Motion setting is on, so the accent is already frozen."
                                } else {
                                    "Freeze the accent, progress and loading motion. Layout changes stay instant."
                                },
                                checked = state.reducedMotion,
                                onCheckedChange = callbacks.onReducedMotionChange,
                                enabled = !state.systemReducedMotion,
                                leadingIcon = Icons.Rounded.Palette,
                            )
                        }
                        if (state.systemReducedMotion) {
                            item(key = "system-motion-note") {
                                InlineNotice(
                                    text = "This device asked every app to reduce motion. The appearance " +
                                        "picker honors that request even when the local switch is off.",
                                    tone = InlineNoticeTone.INFO,
                                )
                            }
                        }

                        item(key = "proof") {
                            ThemeTokenProof(
                                state = state,
                                modifier = Modifier.padding(top = spacing.xl),
                            )
                        }

                        item(key = "actions") {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = spacing.lg),
                                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                                verticalArrangement = Arrangement.spacedBy(spacing.sm),
                            ) {
                                GlassButton(
                                    text = "Reset to defaults",
                                    onClick = callbacks.onReset,
                                    variant = SynaButtonVariant.GHOST,
                                    size = SynaButtonSize.MEDIUM,
                                )
                                GlassButton(
                                    text = "Done",
                                    onClick = callbacks.onDone,
                                    size = SynaButtonSize.MEDIUM,
                                    fullWidth = false,
                                )
                            }
                        }
                        item(key = "footnote") {
                            ScreenFootnote(
                                text = "Applied: ${state.appearance.label} · ${state.accent.label} · " +
                                    if (state.motionFrozen) "motion frozen" else "motion allowed",
                            )
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun AppearanceHeader(
    onDone: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizeTokens = LocalSynaSizes.current
    val largeText = LocalDensity.current.fontScale >= 1.45f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.xl)
            .padding(top = spacing.md, bottom = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        GlassIconButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Close appearance",
            onClick = onDone,
            size = sizeTokens.controlMedium,
            iconSize = sizeTokens.iconMd,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Appearance",
                style = if (largeText) type.heading else type.screenTitle,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Changes apply to this screen immediately",
                style = type.bodySmall,
                color = colors.inkSecondary,
                maxLines = 2,
            )
        }
    }
}

/**
 * Live review host: the state drives the theme above the screen. This is the
 * only place in the milestone where an appearance selection rebuilds the root
 * theme; production will do the same through the application theme state.
 */
@Composable
fun AppearancePreviewHost(
    state: AppearanceScreenState = HomeFixtures.appearanceDefault,
    fontScale: Float? = null,
) {
    var current by remember(state) { mutableStateOf(state) }
    val toast = rememberGlassToastState()
    val callbacks = AppearanceCallbacks(
        onAppearanceChange = { option ->
            current = current.copy(appearance = option)
            toast.show("${option.label} applied")
        },
        onAccentChange = { option ->
            current = current.copy(accent = option)
            toast.show("${option.label} accent applied")
        },
        onReducedMotionChange = { reduced ->
            current = current.copy(reducedMotion = reduced)
            toast.show(if (reduced) "Motion frozen" else "Motion allowed")
        },
        onReset = {
            current = AppearanceScreenState()
            toast.show("Reset to Deep Grey + Rainbow")
        },
        onDone = { toast.show("Appearance saved") },
    )
    val density = LocalDensity.current
    val content: @Composable () -> Unit = {
        SynaTheme(
            appearance = current.appearance,
            accent = current.accent,
            reducedMotion = if (current.reducedMotion) true else null,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AppearanceScreen(state = current, callbacks = callbacks)
                GlassToastHost(
                    state = toast,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .imePadding(),
                )
            }
        }
    }
    if (fontScale == null) {
        content()
    } else {
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, fontScale = fontScale),
            content = content,
        )
    }
}

@Preview(name = "Appearance · 360dp", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun AppearancePreview() {
    AppearancePreviewHost()
}

@Preview(name = "Appearance · paper + ember", widthDp = 412, heightDp = 900, showBackground = true)
@Composable
private fun AppearancePaperPreview() {
    AppearancePreviewHost(state = HomeFixtures.appearancePaper)
}

@Preview(name = "Appearance · nebula + aurora", widthDp = 412, heightDp = 900, showBackground = true)
@Composable
private fun AppearanceNebulaPreview() {
    AppearancePreviewHost(state = HomeFixtures.appearanceNebula)
}

@Preview(name = "Appearance · 320dp · 200% type", widthDp = 320, heightDp = 900, showBackground = true)
@Composable
private fun AppearanceLargeTypePreview() {
    AppearancePreviewHost(fontScale = 2f)
}

@Preview(name = "Appearance · reduced motion", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun AppearanceReducedPreview() {
    AppearancePreviewHost(
        state = HomeFixtures.appearanceDefault.copy(reducedMotion = true),
    )
}
