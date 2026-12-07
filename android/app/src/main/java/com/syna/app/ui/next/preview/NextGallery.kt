package com.syna.app.ui.next.preview

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.accentSwatchBrush
import com.syna.app.ui.next.controls.GlassActionButton
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.GlassCheckboxRow
import com.syna.app.ui.next.controls.GlassChip
import com.syna.app.ui.next.controls.GlassChipGroup
import com.syna.app.ui.next.controls.GlassChipVariant
import com.syna.app.ui.next.controls.GlassCircularProgress
import com.syna.app.ui.next.controls.GlassCount
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassDivider
import com.syna.app.ui.next.controls.GlassDropdownStrings
import com.syna.app.ui.next.controls.GlassFab
import com.syna.app.ui.next.controls.GlassFilterRow
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.controls.GlassLinearProgress
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassMenu
import com.syna.app.ui.next.controls.GlassMenuItem
import com.syna.app.ui.next.controls.GlassNavBar
import com.syna.app.ui.next.controls.SynaNavItem
import com.syna.app.ui.next.controls.GlassPopover
import com.syna.app.ui.next.controls.GlassProgressRow
import com.syna.app.ui.next.controls.GlassRadioGroup
import com.syna.app.ui.next.controls.GlassSearchField
import com.syna.app.ui.next.controls.GlassSegmentedIndex
import com.syna.app.ui.next.controls.GlassSettingsRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSliderRow
import com.syna.app.ui.next.controls.GlassSwitch
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.controls.GlassTabs
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.GlassTooltip
import com.syna.app.ui.next.controls.GlassTooltipBubble
import com.syna.app.ui.next.controls.GlassUnreadCount
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.glass.SynaPanel
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme

/**
 * The milestone-1 gallery. It is the review surface for the foundation: every
 * control, every state, four accents, light and dark appearances, 200% type,
 * reduced motion, and a 9-second seamless accent loop.
 */
@Composable
fun NextGallery(
    initialAppearanceName: String? = null,
    initialAccentName: String? = null,
    initialFontScale: Float? = null,
    initialReducedMotion: Boolean = false,
) {
    val initialAppearance = SynaAppearance.fromName(initialAppearanceName)
    val initialAccent = SynaAccent.fromName(initialAccentName)
    var appearanceName by rememberSaveable { mutableStateOf(initialAppearance.name) }
    var accentName by rememberSaveable { mutableStateOf(initialAccent.name) }
    var fontOverride by rememberSaveable { mutableStateOf(initialFontScale) }
    var reduceMotion by rememberSaveable { mutableStateOf(initialReducedMotion) }
    val appearance = SynaAppearance.fromName(appearanceName)
    val accent = SynaAccent.fromName(accentName)
    val systemDensity = LocalDensity.current
    val effectiveFontScale = fontOverride ?: systemDensity.fontScale

    CompositionLocalProvider(
        LocalDensity provides Density(
            density = systemDensity.density,
            fontScale = effectiveFontScale,
        ),
    ) {
        SynaTheme(
            appearance = appearance,
            accent = accent,
            reducedMotion = if (reduceMotion) true else null,
        ) {
            GalleryContent(
                appearance = appearance,
                accent = accent,
                fontScaleOverride = fontOverride,
                systemFontScale = systemDensity.fontScale,
                reduceMotionOverride = reduceMotion,
                onAppearance = { appearanceName = it.name },
                onAccent = { accentName = it.name },
                onFontScale = { fontOverride = it },
                onReduceMotion = { reduceMotion = it },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GalleryContent(
    appearance: SynaAppearance,
    accent: SynaAccent,
    fontScaleOverride: Float?,
    systemFontScale: Float,
    reduceMotionOverride: Boolean,
    onAppearance: (SynaAppearance) -> Unit,
    onAccent: (SynaAccent) -> Unit,
    onFontScale: (Float?) -> Unit,
    onReduceMotion: (Boolean) -> Unit,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val toast = rememberGlassToastState()

    var switchNotifications by rememberSaveable { mutableStateOf(true) }
    var switchMotion by rememberSaveable { mutableStateOf(false) }
    var checkOne by rememberSaveable { mutableStateOf(true) }
    var checkTwo by rememberSaveable { mutableStateOf(false) }
    var checkMixed by rememberSaveable { mutableStateOf(false) }
    var radioIndex by rememberSaveable { mutableIntStateOf(1) }
    var slider by rememberSaveable { mutableFloatStateOf(0.62f) }
    var sliderStepped by rememberSaveable { mutableFloatStateOf(0.5f) }
    var segmentIndex by rememberSaveable { mutableIntStateOf(1) }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var navId by rememberSaveable { mutableStateOf("chats") }
    var filters by rememberSaveable { mutableStateOf(listOf(0)) }
    var textName by remember { mutableStateOf("Mira Chen") }
    var textError by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("synasecret") }
    var passwordVisible by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var about by remember { mutableStateOf("Designing a quieter messenger.") }
    var dropdown by remember { mutableStateOf("Aurora") }
    var menuOpen by remember { mutableStateOf(false) }
    var popoverOpen by remember { mutableStateOf(false) }
    var sheetOpen by remember { mutableStateOf(false) }
    var dialogOpen by remember { mutableStateOf(false) }
    var selectedRow by remember { mutableStateOf("mira") }
    var sheetSwitch by remember { mutableStateOf(true) }
    var sheetName by remember { mutableStateOf("Night shift") }

    val navItems = remember {
        listOf(
            SynaNavItem("chats", "Chats", Icons.AutoMirrored.Rounded.Chat),
            SynaNavItem("contacts", "Contacts", Icons.Rounded.Contacts),
            SynaNavItem("you", "You", Icons.Rounded.Person),
        )
    }
    val tabs = remember { listOf("All", "Unread", "Groups", "Archived") }
    val filterLabels = remember { listOf("Everything", "Unread", "Groups", "Muted", "Archived") }
    val filterCounts = remember { listOf(18, 4, 6, 1, 9) }

    Box(modifier = Modifier.fillMaxSize()) {
        SynaWithViewport { viewport ->
            SynaScaffold(
                content = { modifier ->
                    Box(
                        modifier = modifier,
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .widthIn(max = 760.dp)
                                .fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = viewport.gutter,
                                end = viewport.gutter,
                                top = spacing.md,
                                bottom = spacing.giant,
                            ),
                            verticalArrangement = Arrangement.spacedBy(spacing.xxl),
                        ) {
                            item("hero") {
                                GalleryHero(
                                    appearance = appearance,
                                    accent = accent,
                                )
                            }
                            item("theme") {
                                ThemeSection(
                                    appearance = appearance,
                                    accent = accent,
                                    fontScaleOverride = fontScaleOverride,
                                    systemFontScale = systemFontScale,
                                    reduceMotionOverride = reduceMotionOverride,
                                    onAppearance = onAppearance,
                                    onAccent = onAccent,
                                    onFontScale = onFontScale,
                                    onReduceMotion = onReduceMotion,
                                )
                            }
                            item("loop") {
                                AccentLoopSection(
                                    accent = accent,
                                    reduceMotion = LocalSynaReducedMotion.current,
                                )
                            }
                            item("rim") {
                                RimSection(
                                    onFeedback = { toast.show(it, icon = Icons.Rounded.Star) },
                                )
                            }
                            item("buttons") {
                                ButtonsSection(
                                    onFeedback = { toast.show(it, icon = Icons.Rounded.Check) },
                                )
                            }
                            item("selection") {
                                SelectionSection(
                                    switchNotifications = switchNotifications,
                                    onSwitchNotifications = { switchNotifications = it },
                                    switchMotion = switchMotion,
                                    onSwitchMotion = { switchMotion = it },
                                    checkOne = checkOne,
                                    onCheckOne = { checkOne = it },
                                    checkTwo = checkTwo,
                                    onCheckTwo = { checkTwo = it },
                                    checkMixed = checkMixed,
                                    onCheckMixed = { checkMixed = it },
                                    radioIndex = radioIndex,
                                    onRadio = { radioIndex = it },
                                    slider = slider,
                                    onSlider = { slider = it },
                                    sliderStepped = sliderStepped,
                                    onSliderStepped = { sliderStepped = it },
                                )
                            }
                            item("inputs") {
                                InputsSection(
                                    textName = textName,
                                    onTextName = { textName = it },
                                    textError = textError,
                                    onTextError = { textError = it },
                                    password = password,
                                    onPassword = { password = it },
                                    passwordVisible = passwordVisible,
                                    onPasswordVisible = { passwordVisible = it },
                                    search = search,
                                    onSearch = { search = it },
                                    about = about,
                                    onAbout = { about = it },
                                    dropdown = dropdown,
                                    onDropdown = { dropdown = it },
                                )
                            }
                            item("navigation") {
                                NavigationSection(
                                    segmentIndex = segmentIndex,
                                    onSegment = { segmentIndex = it },
                                    tabIndex = tabIndex,
                                    onTab = { tabIndex = it },
                                    tabs = tabs,
                                    filters = filters,
                                    onFilters = { filters = it },
                                    filterLabels = filterLabels,
                                    filterCounts = filterCounts,
                                    navItems = navItems,
                                    navId = navId,
                                    onNav = { navId = it },
                                )
                            }
                            item("chips") {
                                ChipsSection()
                            }
                            item("rows") {
                                RowsSection(
                                    selectedRow = selectedRow,
                                    onSelectedRow = { selectedRow = it },
                                    switchNotifications = switchNotifications,
                                    onSwitchNotifications = { switchNotifications = it },
                                )
                            }
                            item("overlays") {
                                OverlaysSection(
                                    menuOpen = menuOpen,
                                    onMenuOpen = { menuOpen = it },
                                    popoverOpen = popoverOpen,
                                    onPopoverOpen = { popoverOpen = it },
                                    onSheet = { sheetOpen = true },
                                    onDialog = { dialogOpen = true },
                                    onToast = {
                                        toast.show(
                                            message = "Saved to Syna",
                                            icon = Icons.Rounded.Check,
                                            supporting = "Encrypted on this device",
                                        )
                                    },
                                )
                            }
                            item("footer") {
                                GalleryFooter(
                                    appearance = appearance,
                                    accent = accent,
                                    systemFontScale = systemFontScale,
                                    reduceMotion = LocalSynaReducedMotion.current,
                                )
                            }
                        }
                    }
                },
            )
        }

        GlassToastHost(
            state = toast,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding(),
        )

        GlassSheet(
            visible = sheetOpen,
            onDismissRequest = { sheetOpen = false },
            title = "Appearance",
            description = "A sheet built from the new kit. The body scrolls; actions wrap.",
            actions = {
                GlassButton(
                    text = "Cancel",
                    onClick = { sheetOpen = false },
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                )
                GlassActionButton(
                    text = "Save",
                    onClick = {
                        sheetOpen = false
                        toast.show("Appearance saved", icon = Icons.Rounded.Check)
                    },
                )
            },
        ) {
            GlassTextField(
                value = sheetName,
                onValueChange = { sheetName = it },
                label = "Theme name",
                placeholder = "Name this appearance",
                supporting = "Shown in the appearance picker.",
                maxLength = 32,
                showCounter = true,
            )
            Spacer(Modifier.height(spacing.md))
            GlassSwitchRow(
                label = "Reduce motion",
                supporting = "Freezes the accent and loading animations.",
                checked = sheetSwitch,
                onCheckedChange = { sheetSwitch = it },
            )
            Spacer(Modifier.height(spacing.sm))
            Text(
                text = "Every action in this sheet uses the glass kit. No Material sheet action is present.",
                style = LocalSynaTypography.current.bodySmall,
                color = colors.inkSecondary,
            )
        }

        GlassDialog(
            visible = dialogOpen,
            onDismissRequest = { dialogOpen = false },
            title = "Delete this conversation?",
            body = "The local copy and its media cache will be removed. This cannot be undone.",
            icon = Icons.Rounded.Delete,
            actions = {
                GlassButton(
                    text = "Keep",
                    onClick = { dialogOpen = false },
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                )
                GlassActionButton(
                    text = "Delete",
                    destructive = true,
                    onClick = {
                        dialogOpen = false
                        toast.show("Conversation deleted", icon = Icons.Rounded.Delete)
                    },
                )
            },
        )
    }
}

@Composable
private fun GalleryHero(
    appearance: SynaAppearance,
    accent: SynaAccent,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val brush = LocalSynaAccentBrush.current
    val title = buildAnnotatedString {
        withStyle(SpanStyle(color = colors.ink)) { append("Syna ") }
        withStyle(SpanStyle(brush = brush)) { append("Next") }
    }
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = title,
                style = type.hero,
                modifier = Modifier.weight(1f),
            )
            GlassBadge(
                text = "M01",
                tone = GlassBadgeTone.ACCENT,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
        Text(
            text = "Foundation and control gallery",
            style = type.title,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.sm),
        )
        Text(
            text = "A from-scratch control kit for the next Syna UI: one token source, " +
                "static glass rims, a seamless accent field, and layouts that grow with type.",
            style = type.body,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.sm),
        )
        FlowRow(
            modifier = Modifier.padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassBadge(text = "NO IDLE ARCS", tone = GlassBadgeTone.SUCCESS)
            GlassBadge(text = "9s SEAMLESS", tone = GlassBadgeTone.ACCENT)
            GlassBadge(text = "TOKEN ONLY", tone = GlassBadgeTone.NEUTRAL)
        }
        Text(
            text = "${appearance.label} · ${accent.label} · API ${android.os.Build.VERSION.SDK_INT}",
            style = type.mono,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemeSection(
    appearance: SynaAppearance,
    accent: SynaAccent,
    fontScaleOverride: Float?,
    systemFontScale: Float,
    reduceMotionOverride: Boolean,
    onAppearance: (SynaAppearance) -> Unit,
    onAccent: (SynaAccent) -> Unit,
    onFontScale: (Float?) -> Unit,
    onReduceMotion: (Boolean) -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Theme",
        description = "The appearance and accent are tokens. Every chip, glyph, border and fill below resolves from them.",
    ) {
        Text(text = "Surface", style = type.caption, color = colors.inkTertiary)
        GlassChipGroup(modifier = Modifier.padding(top = spacing.xs)) {
            SynaAppearance.options.forEach { option ->
                GlassChip(
                    label = option.label,
                    onClick = { onAppearance(option) },
                    selected = option == appearance,
                )
            }
        }
        Text(
            text = "Accent",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.md),
        )
        GlassChipGroup(modifier = Modifier.padding(top = spacing.xs)) {
            SynaAccent.options.forEach { option ->
                GlassChip(
                    label = option.label,
                    onClick = { onAccent(option) },
                    selected = option == accent,
                    leading = { AccentSwatch(option) },
                )
            }
        }
        GlassDivider(modifier = Modifier.padding(vertical = spacing.md))
        GlassSwitchRow(
            label = "200% type",
            supporting = "Forces a 2.0 font scale. Layouts must grow, not clip.",
            checked = fontScaleOverride != null,
            onCheckedChange = { onFontScale(if (it) 2f else null) },
            leadingIcon = Icons.Rounded.Palette,
        )
        GlassDivider(insetStart = spacing.lg, insetEnd = spacing.lg)
        GlassSwitchRow(
            label = "Reduced motion",
            supporting = "Freezes the accent clock, spinners and section transitions.",
            checked = reduceMotionOverride,
            onCheckedChange = onReduceMotion,
            leadingIcon = Icons.Rounded.Star,
        )
        Text(
            text = "System font scale: $systemFontScale · Effective: ${fontScaleOverride ?: systemFontScale}",
            style = type.mono,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@Composable
private fun AccentSwatch(accent: SynaAccent) {
    val colors = LocalSynaColors.current
    Box(
        modifier = Modifier
            .size(14.dp)
            .clip(CircleShape)
            .background(accentSwatchBrush(accent, colors.isDark)),
    )
}

@Composable
private fun AccentLoopSection(
    accent: SynaAccent,
    reduceMotion: Boolean,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val accentFill = LocalSynaAccentFill.current
    val accentBrush = LocalSynaAccentBrush.current
    val shape = RoundedCornerShape(radii.xl)
    val shaderAvailable = android.os.Build.VERSION.SDK_INT >= 33
    val flowing = accent.flows && !reduceMotion && shaderAvailable
    GallerySection(
        title = "Accent loop",
        description = if (shaderAvailable) {
            "Rainbow uses a periodic AGSL field. The clock is a draw-only uniform; the shader and paint are allocated once."
        } else {
            "This device is below API 33, so the accent uses the closed static tile. The same palette, no shader, no jump."
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 116.dp)
                .synaGlass(
                    shape = shape,
                    tint = colors.transparent,
                    accentFill = accentFill,
                    fillBrush = if (accentFill == null) accentBrush else null,
                    emphasized = true,
                    elevation = 12.dp,
                )
                .synaRim(shape = shape, intensity = 1.1f)
                .padding(spacing.xl),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (flowing) "Seamless spectrum" else "Still spectrum",
                    style = type.title,
                    color = colors.onAccent,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = when {
                        flowing -> "9.0 s cycle · the wrap at t=1 is the same field as t=0"
                        !shaderAvailable -> "Static tile · the palette closes first-to-last"
                        reduceMotion -> "Frozen frame · no phase reset, no hidden movement"
                        else -> "Still accent · the palette is fixed, not reset"
                    },
                    style = type.caption,
                    color = colors.onAccent.copy(alpha = 0.74f),
                    modifier = Modifier.padding(top = spacing.xs),
                )
            }
        }
        FlowRow(
            modifier = Modifier.padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassBadge(
                text = if (shaderAvailable) "AGSL API 33+" else "STATIC FALLBACK",
                tone = if (shaderAvailable) GlassBadgeTone.SUCCESS else GlassBadgeTone.NEUTRAL,
            )
            GlassBadge(
                text = when {
                    !shaderAvailable -> "NO SHADER ON THIS API"
                    reduceMotion -> "REDUCED: FROZEN"
                    flowing -> "DRAW-ONLY TIME"
                    else -> "STATIC ACCENT"
                },
                tone = when {
                    !shaderAvailable -> GlassBadgeTone.NEUTRAL
                    reduceMotion -> GlassBadgeTone.WARNING
                    else -> GlassBadgeTone.ACCENT
                },
            )
        }
        Text(
            text = if (shaderAvailable) {
                "Only the fill reads the clock. Text, icons and badges use the same palette as a closed static brush; " +
                    "there is no per-frame shader, brush or composition allocation."
            } else {
                "There is no clock on this API. The same closed palette is drawn once as a still tile: " +
                    "no shader, no per-frame allocation and no loop jump."
            },
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.md),
        )
    }
}

@Composable
private fun RimSection(
    onFeedback: (String) -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Light, not worms",
        description = "The glass rim is static: a fixed top-left specular and a hairline. A short glint appears only while held.",
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassButton(
                text = "Press and hold",
                onClick = { onFeedback("Static rim, press glint") },
                leadingIcon = Icons.Rounded.PlayArrow,
            )
            GlassIconButton(
                icon = Icons.Rounded.Star,
                contentDescription = "Favourite",
                onClick = { onFeedback("Icon button pressed") },
                selected = true,
                showDot = true,
            )
            GlassFab(
                icon = Icons.Rounded.Add,
                contentDescription = "Compose",
                onClick = { onFeedback("Compose") },
                label = "Compose",
            )
        }
        Text(
            text = "Watch any control for ten seconds without touching it: the rim does not move. " +
                "The accent bar above is the only continuous element on this screen.",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.md),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ButtonsSection(
    onFeedback: (String) -> Unit,
) {
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Buttons",
        description = "Five variants, three sizes, icons on either side, and every interaction state.",
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassButton(
                text = "Primary",
                onClick = { onFeedback("Primary") },
                variant = SynaButtonVariant.PRIMARY,
            )
            GlassButton(
                text = "Secondary",
                onClick = { onFeedback("Secondary") },
                variant = SynaButtonVariant.SECONDARY,
            )
            GlassButton(
                text = "Tonal",
                onClick = { onFeedback("Tonal") },
                variant = SynaButtonVariant.TONAL,
            )
            GlassButton(
                text = "Ghost",
                onClick = { onFeedback("Ghost") },
                variant = SynaButtonVariant.GHOST,
            )
            GlassButton(
                text = "Danger",
                onClick = { onFeedback("Danger") },
                variant = SynaButtonVariant.DANGER,
            )
        }
        FlowRow(
            modifier = Modifier.padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassButton(
                text = "Small",
                onClick = { onFeedback("Small") },
                size = SynaButtonSize.SMALL,
            )
            GlassButton(
                text = "Medium",
                onClick = { onFeedback("Medium") },
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Large",
                onClick = { onFeedback("Large") },
                size = SynaButtonSize.LARGE,
            )
            GlassButton(
                text = "Loading",
                onClick = {},
                loading = true,
            )
            GlassButton(
                text = "Disabled",
                onClick = {},
                enabled = false,
            )
        }
        FlowRow(
            modifier = Modifier.padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassButton(
                text = "Send",
                onClick = { onFeedback("Send") },
                leadingIcon = Icons.AutoMirrored.Rounded.Send,
            )
            GlassButton(
                text = "Continue",
                onClick = { onFeedback("Continue") },
                variant = SynaButtonVariant.SECONDARY,
                trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
            )
            GlassButton(
                text = "Selected",
                onClick = { onFeedback("Selected") },
                variant = SynaButtonVariant.TONAL,
                selected = true,
                leadingIcon = Icons.Rounded.Check,
            )
            GlassButton(
                text = "Hold for menu",
                onClick = { onFeedback("Tapped") },
                onLongClick = { onFeedback("Long press") },
                variant = SynaButtonVariant.GHOST,
            )
        }
        FlowRow(
            modifier = Modifier.padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassIconButton(
                icon = Icons.Rounded.Search,
                contentDescription = "Search",
                onClick = { onFeedback("Search") },
            )
            GlassIconButton(
                icon = Icons.Rounded.Star,
                contentDescription = "Selected",
                onClick = { onFeedback("Selected icon") },
                selected = true,
            )
            GlassIconButton(
                icon = Icons.Rounded.Lock,
                contentDescription = "Accent icon",
                onClick = { onFeedback("Accent icon") },
                tone = SynaIconTone.ACCENT,
            )
            GlassIconButton(
                icon = Icons.Rounded.Info,
                contentDescription = "Loading icon",
                onClick = {},
                loading = true,
            )
            GlassIconButton(
                icon = Icons.Rounded.Visibility,
                contentDescription = "Disabled icon",
                onClick = {},
                enabled = false,
            )
        }
        GlassButton(
            text = "Full-width primary action",
            onClick = { onFeedback("Full width") },
            modifier = Modifier.padding(top = spacing.md),
            fullWidth = true,
            trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
        )
    }
}

@Composable
private fun SelectionSection(
    switchNotifications: Boolean,
    onSwitchNotifications: (Boolean) -> Unit,
    switchMotion: Boolean,
    onSwitchMotion: (Boolean) -> Unit,
    checkOne: Boolean,
    onCheckOne: (Boolean) -> Unit,
    checkTwo: Boolean,
    onCheckTwo: (Boolean) -> Unit,
    checkMixed: Boolean,
    onCheckMixed: (Boolean) -> Unit,
    radioIndex: Int,
    onRadio: (Int) -> Unit,
    slider: Float,
    onSlider: (Float) -> Unit,
    sliderStepped: Float,
    onSliderStepped: (Float) -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Selection",
        description = "Switches, checkboxes, radios and sliders are custom Canvas controls. They never use a Material selection widget.",
    ) {
        GlassSwitchRow(
            label = "Notifications",
            supporting = "Quiet pushes for new messages.",
            checked = switchNotifications,
            onCheckedChange = onSwitchNotifications,
            leadingIcon = Icons.Rounded.Info,
        )
        GlassDivider(insetStart = spacing.lg, insetEnd = spacing.lg)
        GlassSwitchRow(
            label = "Reduce motion",
            supporting = "Freeze decorative motion.",
            checked = switchMotion,
            onCheckedChange = onSwitchMotion,
            leadingIcon = Icons.Rounded.Star,
        )
        GlassDivider(insetStart = spacing.lg, insetEnd = spacing.lg)
        GlassCheckboxRow(
            label = "Read receipts",
            supporting = "Let contacts know when you have read a message.",
            checked = checkOne,
            onCheckedChange = onCheckOne,
        )
        GlassCheckboxRow(
            label = "Typing indicators",
            checked = checkTwo,
            onCheckedChange = onCheckTwo,
        )
        GlassCheckboxRow(
            label = "Mixed state (indeterminate)",
            checked = checkMixed,
            onCheckedChange = onCheckMixed,
            indeterminate = true,
        )
        GlassDivider(insetStart = spacing.lg, insetEnd = spacing.lg)
        Text(
            text = "Delivery",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.xs),
        )
        GlassRadioGroup(
            options = listOf("Balanced", "Fast", "Battery saver"),
            selected = listOf("Balanced", "Fast", "Battery saver")[radioIndex.coerceIn(0, 2)],
            onSelect = { selected ->
                onRadio(listOf("Balanced", "Fast", "Battery saver").indexOf(selected))
            },
            label = { it },
            modifier = Modifier.padding(horizontal = spacing.lg),
        )
        GlassDivider(
            modifier = Modifier.padding(top = spacing.md),
            insetStart = spacing.lg,
            insetEnd = spacing.lg,
        )
        GlassSliderRow(
            label = "Accent brightness",
            value = slider,
            onValueChange = onSlider,
            valueText = "${(slider * 100).toInt()}%",
        )
        GlassSliderRow(
            label = "Message density",
            value = sliderStepped,
            onValueChange = onSliderStepped,
            valueText = "${(sliderStepped * 100).toInt()}%",
            steps = 4,
        )
    }
}

@Composable
private fun InputsSection(
    textName: String,
    onTextName: (String) -> Unit,
    textError: String,
    onTextError: (String) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    passwordVisible: Boolean,
    onPasswordVisible: (Boolean) -> Unit,
    search: String,
    onSearch: (String) -> Unit,
    about: String,
    onAbout: (String) -> Unit,
    dropdown: String,
    onDropdown: (String) -> Unit,
) {
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Inputs",
        description = "BasicTextField with a hand-built decoration box. Focus, error, helper, counter and IME actions are all first-class.",
    ) {
        GlassTextField(
            value = textName,
            onValueChange = onTextName,
            label = "Display name",
            placeholder = "How people see you",
            supporting = "Shown on your profile and in group chats.",
            maxLength = 32,
            showCounter = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        Box(Modifier.height(spacing.md))
        GlassTextField(
            value = textError,
            onValueChange = onTextError,
            label = "Server address",
            placeholder = "relay.example.com",
            supporting = "That address is already paired to another identity.",
            error = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        Box(Modifier.height(spacing.md))
        GlassTextField(
            value = password,
            onValueChange = onPassword,
            label = "Passphrase",
            placeholder = "At least 12 characters",
            leadingIcon = Icons.Rounded.Lock,
            trailingIcon = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
            onTrailingIconClick = { onPasswordVisible(!passwordVisible) },
            visualTransformation = if (passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        Box(Modifier.height(spacing.md))
        GlassTextField(
            value = about,
            onValueChange = onAbout,
            label = "About",
            placeholder = "A sentence about you",
            singleLine = false,
            minLines = 2,
            maxLines = 4,
            supporting = "Multiline fields grow with their content.",
        )
        Box(Modifier.height(spacing.md))
        GlassSearchField(
            value = search,
            onValueChange = onSearch,
            placeholder = "Search conversations",
        )
        Box(Modifier.height(spacing.md))
        GlassDropdownStrings(
            options = listOf("Rainbow", "Ember", "Aurora", "Mono"),
            selected = dropdown,
            onSelect = onDropdown,
            fieldLabel = "Preferred accent",
            leadingIcon = Icons.Rounded.Palette,
        )
    }
}

@Composable
private fun NavigationSection(
    segmentIndex: Int,
    onSegment: (Int) -> Unit,
    tabIndex: Int,
    onTab: (Int) -> Unit,
    tabs: List<String>,
    filters: List<Int>,
    onFilters: (List<Int>) -> Unit,
    filterLabels: List<String>,
    filterCounts: List<Int>,
    navItems: List<SynaNavItem>,
    navId: String,
    onNav: (String) -> Unit,
) {
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Navigation",
        description = "A moving glass lens, a scrollable tab row and filter chips that keep their 48dp targets.",
    ) {
        GlassSegmentedIndex(
            labels = listOf("All", "Unread", "Groups"),
            selectedIndex = segmentIndex.coerceIn(0, 2),
            onSelect = onSegment,
        )
        GlassTabs(
            tabs = tabs,
            selectedIndex = tabIndex,
            onSelect = onTab,
            modifier = Modifier.padding(top = spacing.sm),
        )
        GlassFilterRow(
            labels = filterLabels,
            selected = filters.toSet(),
            counts = filterCounts,
            onToggle = { index ->
                val set = filters.toMutableSet()
                if (!set.add(index)) set.remove(index)
                onFilters(set.sorted())
            },
            modifier = Modifier.padding(top = spacing.sm),
        )
        Text(
            text = "Navigation preview",
            style = LocalSynaTypography.current.caption,
            color = LocalSynaColors.current.inkTertiary,
            modifier = Modifier.padding(top = spacing.md, bottom = spacing.xs),
        )
        GlassNavBar(
            items = navItems,
            selectedId = navId,
            onSelect = { onNav(it.id) },
        )
    }
}

@Composable
private fun ChipsSection() {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Chips, badges & people",
        description = "Every accent mark reads the active accent. The presence ring is static; no avatar pulses.",
    ) {
        GlassChipGroup {
            GlassChip(
                label = "Design",
                selected = true,
                onClick = {},
                variant = GlassChipVariant.FILTER,
            )
            GlassChip(
                label = "Engineering",
                selected = false,
                onClick = {},
            )
            GlassChip(
                label = "Assist",
                selected = false,
                onClick = {},
                variant = GlassChipVariant.ASSIST,
                leadingIcon = Icons.Rounded.Add,
            )
            GlassChip(
                label = "Muted",
                selected = false,
                onClick = {},
                trailingText = "3",
            )
        }
        FlowRow(
            modifier = Modifier.padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassBadge(text = "Neutral", tone = GlassBadgeTone.NEUTRAL)
            GlassBadge(text = "Accent", tone = GlassBadgeTone.ACCENT)
            GlassBadge(text = "Success", tone = GlassBadgeTone.SUCCESS)
            GlassBadge(text = "Warning", tone = GlassBadgeTone.WARNING)
            GlassBadge(text = "Danger", tone = GlassBadgeTone.DANGER)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            GlassAvatar(initials = "MC", online = true)
            GlassAvatar(initials = "TH", selected = true)
            GlassAvatar(initials = "S", size = 52.dp)
            GlassUnreadCount(count = 3)
            GlassUnreadCount(count = 42)
            GlassUnreadCount(count = 120)
            GlassCount(count = 12)
        }
        Column(modifier = Modifier.padding(top = spacing.md)) {
            GlassProgressRow(label = "Media cache", progress = 0.64f)
            androidx.compose.foundation.layout.Spacer(Modifier.height(spacing.sm))
            GlassLinearProgress(progress = null)
            androidx.compose.foundation.layout.Spacer(Modifier.height(spacing.sm))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                GlassCircularProgress(progress = 0.72f, contentDescription = "Uploading")
                GlassCircularProgress(progress = null, contentDescription = "Loading")
            }
            Text(
                text = "Loading is purposeful, respects reduced motion and stays token-tinted.",
                style = type.caption,
                color = colors.inkSecondary,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        Row(
            modifier = Modifier.padding(top = spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassTooltip(
                text = "Tooltips are anchored glass popovers, not Material TooltipBox. They flip above the anchor near the bottom edge.",
            )
            Text(
                text = "Tap the info control for a token-tinted tooltip.",
                style = type.caption,
                color = colors.inkSecondary,
                modifier = Modifier.padding(start = spacing.sm),
            )
        }
    }
}

@Composable
private fun RowsSection(
    selectedRow: String,
    onSelectedRow: (String) -> Unit,
    switchNotifications: Boolean,
    onSwitchNotifications: (Boolean) -> Unit,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Rows & surfaces",
        description = "Content lists are neutral solids. Glass stays on controls, never on a content card.",
    ) {
        SynaPanel {
            GlassListRow(
                title = "Mira Chen",
                subtitle = "The new glass rim is in the build.",
                leading = { GlassAvatar(initials = "MC", online = true) },
                trailing = { GlassUnreadCount(count = 2) },
                selected = selectedRow == "mira",
                onClick = { onSelectedRow("mira") },
            )
            GlassListRow(
                title = "Theo Hart",
                subtitle = "Sent a photo · 09:41",
                leading = { GlassAvatar(initials = "TH") },
                selected = selectedRow == "theo",
                onClick = { onSelectedRow("theo") },
            )
            GlassListRow(
                title = "Design group",
                subtitle = "6 people · Aurora",
                leading = { GlassAvatar(initials = "DG") },
                trailing = { GlassCount(count = 42) },
                selected = selectedRow == "design",
                onClick = { onSelectedRow("design") },
                showDivider = false,
            )
            GlassDivider()
            GlassSwitchRow(
                label = "Notifications",
                supporting = "Quiet pushes, no previews on the lock screen.",
                checked = switchNotifications,
                onCheckedChange = onSwitchNotifications,
                leadingIcon = Icons.Rounded.Settings,
            )
            GlassSettingsRow(
                icon = Icons.AutoMirrored.Rounded.VolumeOff,
                title = "Muted chats",
                subtitle = "3 conversations stay quiet until tomorrow.",
            )
            GlassSettingsRow(
                icon = Icons.Rounded.Lock,
                title = "Privacy",
                subtitle = "Screen lock, read receipts and typing.",
            )
        }
        Text(
            text = "Selected row accent: ${if (selectedRow == "mira") "Mira" else if (selectedRow == "theo") "Theo" else "Design group"}",
            style = LocalSynaTypography.current.bodySmall,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.xs),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverlaysSection(
    menuOpen: Boolean,
    onMenuOpen: (Boolean) -> Unit,
    popoverOpen: Boolean,
    onPopoverOpen: (Boolean) -> Unit,
    onSheet: () -> Unit,
    onDialog: () -> Unit,
    onToast: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GallerySection(
        title = "Overlays",
        description = "Sheets, dialogs, menus, popovers, toasts and tooltips. All custom, all token-tinted.",
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassButton(
                text = "Sheet",
                onClick = onSheet,
                variant = SynaButtonVariant.SECONDARY,
            )
            GlassButton(
                text = "Dialog",
                onClick = onDialog,
                variant = SynaButtonVariant.SECONDARY,
            )
            GlassMenu(
                expanded = menuOpen,
                onDismissRequest = { onMenuOpen(false) },
                items = listOf(
                    GlassMenuItem(
                        label = "Mark as read",
                        icon = Icons.Rounded.MarkEmailRead,
                        onClick = {},
                    ),
                    GlassMenuItem(
                        label = "Mute conversation",
                        icon = Icons.AutoMirrored.Rounded.VolumeOff,
                        onClick = {},
                        trailing = "1d",
                    ),
                    GlassMenuItem(
                        label = "Delete",
                        icon = Icons.Rounded.Delete,
                        destructive = true,
                        onClick = {},
                    ),
                ),
                anchor = {
                    GlassButton(
                        text = "Menu",
                        onClick = { onMenuOpen(!menuOpen) },
                        variant = SynaButtonVariant.SECONDARY,
                        trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                    )
                },
            )
            GlassPopover(
                expanded = popoverOpen,
                onDismissRequest = { onPopoverOpen(false) },
                anchor = {
                    GlassButton(
                        text = "Popover",
                        onClick = { onPopoverOpen(!popoverOpen) },
                        variant = SynaButtonVariant.SECONDARY,
                    )
                },
            ) {
                GlassTooltipBubble(
                    text = "A standalone GlassPopover. It is anchored, dismissible and wraps long text.",
                )
            }
            GlassButton(
                text = "Toast",
                onClick = onToast,
                variant = SynaButtonVariant.TONAL,
                leadingIcon = Icons.Rounded.Check,
            )
        }
        Text(
            text = "Menus and popovers are positioned by GlassPopupPositionProvider: below the anchor when there is room, above when there is not.",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.md),
        )
    }
}

@Composable
private fun GalleryFooter(
    appearance: SynaAppearance,
    accent: SynaAccent,
    systemFontScale: Float,
    reduceMotion: Boolean,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassBadge(text = "FOUNDATION", tone = GlassBadgeTone.ACCENT)
            GlassBadge(text = "MILESTONE 01", tone = GlassBadgeTone.NEUTRAL)
            GlassBadge(
                text = if (reduceMotion) "MOTION FROZEN" else "MOTION ACTIVE",
                tone = if (reduceMotion) GlassBadgeTone.WARNING else GlassBadgeTone.SUCCESS,
            )
        }
        Text(
            text = "This is not the final app. Milestone 1 delivers the token layer, seamless accent, glass material, " +
                "responsive primitives and the full control kit. Home and chat surfaces follow in later milestones.",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.md),
        )
        Text(
            text = "${appearance.label} · ${accent.label} · font ${systemFontScale}x · ${android.os.Build.VERSION.RELEASE}",
            style = type.mono,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@Composable
private fun GallerySection(
    title: String,
    description: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val spacing = LocalSynaSpacing.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = LocalSynaTypography.current.heading,
            color = LocalSynaColors.current.ink,
        )
        Text(
            text = description,
            style = LocalSynaTypography.current.bodySmall,
            color = LocalSynaColors.current.inkSecondary,
            modifier = Modifier.padding(top = 2.dp),
        )
        SynaPanel(
            modifier = Modifier.padding(top = spacing.md),
            contentPadding = PaddingValues(vertical = spacing.sm),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = spacing.md),
                content = content,
            )
        }
    }
}
