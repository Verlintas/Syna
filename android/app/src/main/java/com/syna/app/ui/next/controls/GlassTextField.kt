package com.syna.app.ui.next.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.synaEnabledAlpha
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * The text input of the new kit.
 *
 * It is a `BasicTextField` with a hand-built decoration box, so no Material
 * TextField, label or supporting-text component participates. The field grows
 * vertically with its content; the minimum height is a comfortable 56dp, not a
 * fixed height that clips at 200% font.
 */
@Composable
fun GlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    onTrailingIconClick: (() -> Unit)? = null,
    trailingActionLabel: String = "Text field action",
    trailingSlot: (@Composable () -> Unit)? = null,
    supporting: String? = null,
    error: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    maxLength: Int? = null,
    showCounter: Boolean = false,
    contentDescription: String? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.md)
    val borderColor by animateColorAsState(
        targetValue = when {
            error -> colors.danger
            focused -> colors.accent
            else -> colors.hairline
        },
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-field-border-color",
    )
    // Focus is carried by the shared 2dp ring; the border only thickens for
    // errors so the two accent strokes cannot stack into a heavy frame.
    val borderWidth by animateDpAsState(
        targetValue = if (error) sizes.strokeFocus else sizes.strokeHairline,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-field-border-width",
    )
    val dimAlpha = synaEnabledAlpha(enabled, disabledAlpha = 0.58f)
    val labelColor by animateColorAsState(
        targetValue = if (enabled) colors.inkSecondary else colors.inkTertiary,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-field-label-color",
    )
    val leadingTint by animateColorAsState(
        targetValue = if (focused && enabled) colors.accent else colors.inkTertiary,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-field-leading-tint",
    )
    val trailingTint by animateColorAsState(
        targetValue = if (focused && enabled) colors.accent else colors.inkTertiary,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-field-trailing-tint",
    )
    val trailingScale by animateFloatAsState(
        targetValue = if (focused && enabled) 1.06f else 1f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "syna-field-trailing-scale",
    )
    val helper = supporting ?: if (error) "Check this value" else null
    // A rejected value announces itself once, on the transition into error.
    // It never repeats while the user keeps typing.
    val haptics = rememberSynaHaptics()
    var wasError by remember { mutableStateOf(error) }
    LaunchedEffect(error) {
        if (error && !wasError) haptics.reject()
        wasError = error
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (label != null) {
            Text(
                text = label,
                style = type.caption,
                color = labelColor,
                modifier = Modifier.padding(start = spacing.xs, bottom = spacing.xs),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = sizes.fieldMinHeight)
                .alpha(dimAlpha)
                .synaGlass(
                    shape = shape,
                    tint = if (error) colors.danger.copy(alpha = 0.06f) else colors.fieldFill,
                    emphasized = focused,
                    elevation = 4.dp,
                )
                .clip(shape)
                .border(
                    width = borderWidth,
                    color = borderColor,
                    shape = shape,
                )
                .synaFocusRing(
                    visible = focused && enabled && !error,
                    shape = shape,
                )
                .padding(horizontal = spacing.md, vertical = spacing.xs),
        ) {
            BasicTextField(
                value = value,
                onValueChange = { next ->
                    val clipped = maxLength?.let { next.take(it) } ?: next
                    onValueChange(clipped)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = sizes.touchTarget)
                    .semantics {
                        contentDescription?.let { this.contentDescription = it }
                        if (error) {
                            stateDescription = helper ?: "Check this value"
                        }
                    },
                enabled = enabled,
                textStyle = type.body.copy(
                    color = if (enabled) colors.ink else colors.inkTertiary,
                ),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                singleLine = singleLine,
                minLines = minLines,
                maxLines = maxLines,
                visualTransformation = visualTransformation,
                interactionSource = interaction,
                decorationBox = { innerTextField ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    ) {
                        if (leadingIcon != null) {
                            Icon(
                                imageVector = leadingIcon,
                                contentDescription = null,
                                tint = leadingTint,
                                modifier = Modifier.size(sizes.iconSm),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = spacing.xs),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (value.isEmpty() && placeholder != null) {
                                Text(
                                    text = placeholder,
                                    style = type.body,
                                    color = colors.inkTertiary,
                                    maxLines = 2,
                                )
                            }
                            innerTextField()
                        }
                        if (trailingSlot != null) {
                            trailingSlot()
                        } else if (trailingIcon != null) {
                            if (onTrailingIconClick != null) {
                                GlassIconButton(
                                    icon = trailingIcon,
                                    contentDescription = trailingActionLabel,
                                    onClick = onTrailingIconClick,
                                    size = sizes.fieldActionSize,
                                    iconSize = sizes.iconSm,
                                    enabled = enabled,
                                )
                            } else {
                                Icon(
                                    imageVector = trailingIcon,
                                    contentDescription = null,
                                    tint = trailingTint,
                                    modifier = Modifier
                                        .size(sizes.iconSm)
                                        .graphicsLayer {
                                            scaleX = trailingScale
                                            scaleY = trailingScale
                                        },
                                )
                            }
                        }
                    }
                },
            )
        }
        val counter = if (showCounter && maxLength != null) {
            "${value.length}/$maxLength"
        } else {
            null
        }
        if (helper != null || counter != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = spacing.xs, end = spacing.xs, top = spacing.xs),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (helper != null) {
                    Text(
                        text = helper,
                        style = type.caption,
                        color = if (error) colors.danger else colors.inkSecondary,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Box(Modifier.weight(1f))
                }
                if (counter != null) {
                    Text(
                        text = counter,
                        style = type.mono,
                        color = colors.inkTertiary,
                        modifier = Modifier.padding(start = spacing.sm),
                    )
                }
            }
        }
    }
}

/**
 * Search field with a leading glyph, a clear action and an optional cancel
 * word. The clear action remains a glass icon button with a 48dp target.
 */
@Composable
fun GlassSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search",
    onSearch: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val sizes = LocalSynaSizes.current
    GlassTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        placeholder = placeholder,
        leadingIcon = Icons.Rounded.Search,
        trailingSlot = if (value.isNotEmpty()) {
            {
                GlassIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Clear search",
                    onClick = { onValueChange("") },
                    size = sizes.fieldActionSize,
                    iconSize = sizes.iconXs,
                    tone = SynaIconTone.GLASS,
                )
            }
        } else {
            null
        },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions.Default.copy(
            imeAction = androidx.compose.ui.text.input.ImeAction.Search,
        ),
        keyboardActions = KeyboardActions(
            onSearch = {
                onSearch?.invoke()
            },
        ),
        contentDescription = placeholder,
    )
}
