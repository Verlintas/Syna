package com.syna.app.ui.next.screens.applock

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.state.home.AppLockCallbacks
import com.syna.app.ui.next.state.home.AppLockKeypadRows
import com.syna.app.ui.next.state.home.AppLockMode
import com.syna.app.ui.next.state.home.AppLockUiState
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * A token-drawn lock mark. Nothing here is a hardcoded colour: the ring is the
 * active accent, the body is ink, and the keyhole is the accent again.
 */
@Composable
fun AppLockEmblem(
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val accentBrush = LocalSynaAccentBrush.current
    Canvas(modifier = modifier) {
        val radius = size.minDimension / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(
            color = colors.surfaceRaised,
            radius = radius,
            center = center,
        )
        drawArc(
            brush = accentBrush,
            startAngle = -210f,
            sweepAngle = 132f,
            useCenter = false,
            topLeft = Offset(radius * 0.12f, radius * 0.12f),
            size = Size(radius * 1.76f, radius * 1.76f),
            style = Stroke(
                width = sizes.strokeRim.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            ),
        )
        val bodyWidth = radius * 0.82f
        val bodyHeight = radius * 0.62f
        val bodyTop = center.y - radius * 0.05f
        drawRoundRect(
            color = colors.ink,
            topLeft = Offset(center.x - bodyWidth / 2f, bodyTop),
            size = Size(bodyWidth, bodyHeight),
            cornerRadius = CornerRadius(radius * 0.14f),
        )
        drawArc(
            color = colors.ink,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(
                center.x - bodyWidth * 0.31f,
                bodyTop - bodyWidth * 0.33f,
            ),
            size = Size(bodyWidth * 0.62f, bodyWidth * 0.62f),
            style = Stroke(
                width = sizes.strokeStrong.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            ),
        )
        drawCircle(
            color = colors.accent,
            radius = radius * 0.075f,
            center = Offset(center.x, bodyTop + bodyHeight * 0.44f),
        )
        drawRoundRect(
            color = colors.accent,
            topLeft = Offset(center.x - radius * 0.022f, bodyTop + bodyHeight * 0.44f),
            size = Size(radius * 0.044f, bodyHeight * 0.22f),
            cornerRadius = CornerRadius(radius * 0.02f),
        )
    }
}

/**
 * The dot row. It is not a text field: it has no cursor and no keyboard, just a
 * status with a single spoken description.
 */
@Composable
fun PinDots(
    state: AppLockUiState,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val density = LocalDensity.current
    val shake = remember { Animatable(0f) }
    var previousError by remember { mutableStateOf(state.error) }
    var previousAttempts by remember { mutableStateOf(state.attemptsLeft) }
    var previousLockedOut by remember { mutableStateOf(state.isLockedOut) }
    LaunchedEffect(state.error, state.isLockedOut, state.attemptsLeft, reduced) {
        val lockedOut = state.isLockedOut
        val newFailure = (lockedOut && !previousLockedOut) ||
            (!lockedOut && state.error != null &&
                (state.error != previousError || state.attemptsLeft < previousAttempts))
        previousError = state.error
        previousAttempts = state.attemptsLeft
        previousLockedOut = lockedOut
        if (newFailure && !reduced) {
            shake.snapTo(0f)
            shake.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = 240
                    0f at 0
                    6f at 40
                    -6f at 80
                    6f at 120
                    -6f at 160
                    6f at 200
                    0f at 240
                },
            )
        } else {
            shake.snapTo(0f)
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationX = with(density) { shake.value.dp.toPx() }
            }
            .semantics {
                contentDescription = state.pinSemantics
            },
        horizontalArrangement = Arrangement.spacedBy(spacing.md, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(state.pinLength) { index ->
            val filled = index < state.entered.length
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .clip(CircleShape)
                    .then(
                        if (filled) {
                            Modifier.background(colors.accent)
                        } else {
                            Modifier
                                .background(colors.surfaceRaised)
                                .border(
                                    width = if (index == state.entered.length) {
                                        sizes.strokeFocus
                                    } else {
                                        sizes.strokeHairline
                                    },
                                    color = if (state.showError) colors.danger else colors.hairlineStrong,
                                    shape = CircleShape,
                                )
                        },
                    ),
            )
        }
    }
}

/**
 * Status copy under the dots. Error and lockout announce politely to a screen
 * reader; attempts remain visible instead of being replaced by a generic error.
 */
@Composable
fun AppLockStatus(
    state: AppLockUiState,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                if (state.error != null && !state.isLockedOut) {
                    liveRegion = LiveRegionMode.Polite
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            state.isLockedOut -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Timer,
                        contentDescription = null,
                        tint = colors.danger,
                        modifier = Modifier.size(sizes.iconSm),
                    )
                    Text(
                        text = state.lockoutLabel,
                        style = type.label,
                        color = colors.danger,
                        textAlign = TextAlign.Center,
                    )
                }
                Text(
                    text = "Too many attempts. The keypad unlocks automatically.",
                    style = type.caption,
                    color = colors.inkTertiary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            state.error != null -> {
                Text(
                    text = state.error,
                    style = type.label,
                    color = colors.danger,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = state.attemptsLabel,
                    style = type.caption,
                    color = colors.inkTertiary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            state.unlocking -> {
                Text(
                    text = "Unlocking…",
                    style = type.label,
                    color = colors.accent,
                    textAlign = TextAlign.Center,
                )
            }

            else -> {
                Text(
                    text = if (state.mode == AppLockMode.PIN) {
                        if (state.effectiveBiometric) {
                            "Enter your ${state.pinLength}-digit PIN or use the sensor below."
                        } else {
                            "Enter your ${state.pinLength}-digit PIN."
                        }
                    } else {
                        "Enter your passcode to unlock Syna."
                    },
                    style = type.bodySmall,
                    color = colors.inkSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * The numeric pad. It is four rows of glass keys; the fingerprint sits in the
 * bottom-left cell and backspace in the bottom-right. Each key is at least 48dp
 * and the digit label scales with the system font.
 */
@Composable
fun PinKeypad(
    state: AppLockUiState,
    callbacks: AppLockCallbacks,
    modifier: Modifier = Modifier,
) {
    val sizes = LocalSynaSizes.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        AppLockKeypadRows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row.forEach { key ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = sizes.controlLarge),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (key) {
                            "biometric" -> {
                                if (state.effectiveBiometric) {
                                    GlassIconButton(
                                        icon = Icons.Rounded.Fingerprint,
                                        contentDescription = "Unlock with biometrics",
                                        onClick = callbacks.onBiometric,
                                        size = sizes.controlLarge,
                                        iconSize = sizes.iconLg,
                                        loading = state.biometricBusy,
                                        enabled = !state.isLockedOut && !state.unlocking,
                                    )
                                }
                            }

                            "backspace" -> {
                                GlassIconButton(
                                    icon = Icons.Rounded.Backspace,
                                    contentDescription = "Delete digit",
                                    onClick = callbacks.onBackspace,
                                    size = sizes.controlLarge,
                                    iconSize = sizes.iconMd,
                                    enabled = state.entered.isNotEmpty() && state.canEnterDigits,
                                )
                            }

                            else -> {
                                GlassButton(
                                    text = key,
                                    onClick = { callbacks.onDigit(key) },
                                    modifier = Modifier.fillMaxWidth(),
                                    variant = SynaButtonVariant.GHOST,
                                    size = SynaButtonSize.LARGE,
                                    enabled = state.canEnterDigits,
                                    onClickLabel = "Digit $key",
                                    // Press haptic only: release stays silent so a
                                    // digit produces exactly one tick.
                                    releaseHaptic = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Passcode mode. It uses the same lock status and lockout state as the PIN pad,
 * plus a visibility control and a real IME done action.
 */
@Composable
fun PasscodeUnlock(
    state: AppLockUiState,
    callbacks: AppLockCallbacks,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        GlassTextField(
            value = state.passcode,
            onValueChange = callbacks.onPasscodeChange,
            label = "Passcode",
            placeholder = "Enter your passcode",
            leadingIcon = Icons.Rounded.Lock,
            trailingSlot = {
                GlassIconButton(
                    icon = if (state.passcodeVisible) {
                        Icons.Rounded.VisibilityOff
                    } else {
                        Icons.Rounded.Visibility
                    },
                    contentDescription = if (state.passcodeVisible) {
                        "Hide passcode"
                    } else {
                        "Show passcode"
                    },
                    onClick = callbacks.onTogglePasscodeVisibility,
                    size = LocalSynaSizes.current.fieldActionSize,
                    iconSize = LocalSynaSizes.current.iconSm,
                    enabled = !state.isLockedOut && !state.unlocking,
                )
            },
            supporting = state.error ?: "The passcode is checked on this device.",
            error = state.error != null,
            enabled = !state.isLockedOut && !state.unlocking,
            visualTransformation = if (state.passcodeVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { callbacks.onUnlockPasscode() },
            ),
        )
        GlassButton(
            text = "Unlock",
            onClick = callbacks.onUnlockPasscode,
            modifier = Modifier.fillMaxWidth(),
            size = SynaButtonSize.LARGE,
            fullWidth = true,
            enabled = state.canSubmitPasscode,
            loading = state.unlocking,
            leadingIcon = Icons.Rounded.Lock,
        )
    }
}

/** A small mode switch that does not pretend to be a settings tab row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppLockModeSwitch(
    state: AppLockUiState,
    callbacks: AppLockCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        if (state.biometricAvailable && state.mode == AppLockMode.PASSCODE) {
            GlassButton(
                text = "Use biometrics",
                onClick = callbacks.onBiometric,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Fingerprint,
                enabled = !state.isLockedOut && !state.unlocking,
            )
        }
        Text(
            text = if (state.mode == AppLockMode.PIN) "Prefer a passcode?" else "Prefer a PIN?",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(horizontal = spacing.sm),
        )
        GlassButton(
            text = if (state.mode == AppLockMode.PIN) "Use passcode" else "Use PIN",
            onClick = {
                callbacks.onSwitchMode(
                    if (state.mode == AppLockMode.PIN) AppLockMode.PASSCODE else AppLockMode.PIN,
                )
            },
            variant = SynaButtonVariant.GHOST,
            size = SynaButtonSize.SMALL,
            enabled = !state.unlocking && !state.isLockedOut,
        )
    }
}
