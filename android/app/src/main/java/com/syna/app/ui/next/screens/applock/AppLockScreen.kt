package com.syna.app.ui.next.screens.applock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.screens.home.PreviewThemeFrame
import com.syna.app.ui.next.screens.home.TokenOrnament
import com.syna.app.ui.next.state.home.AppLockAttempt
import com.syna.app.ui.next.state.home.AppLockCallbacks
import com.syna.app.ui.next.state.home.AppLockMode
import com.syna.app.ui.next.state.home.AppLockPolicy
import com.syna.app.ui.next.state.home.AppLockUiState
import com.syna.app.ui.next.state.home.HomeFixtures
import com.syna.app.ui.next.state.home.evaluateAppLockAttempt
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The app lock.
 *
 * It owns no secret and performs no verification. It renders [AppLockUiState]
 * and emits digest presses, mode switches and biometric requests. The host is
 * responsible for rate limiting and for handing the entered secret to the
 * platform verifier.
 */
@Composable
fun AppLockScreen(
    state: AppLockUiState,
    callbacks: AppLockCallbacks,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val layoutDirection = LocalLayoutDirection.current
    val haptics = rememberSynaHaptics()
    var previousError by remember { mutableStateOf(state.error) }
    var previousLockedOut by remember { mutableStateOf(state.isLockedOut) }
    var previousUnlocked by remember { mutableStateOf(state.unlocked) }
    var previousUnlocking by remember { mutableStateOf(state.unlocking) }

    LaunchedEffect(state.error, state.isLockedOut, state.unlocked, state.unlocking) {
        val lockedOut = state.isLockedOut
        val unlocked = state.unlocked
        val unlocking = state.unlocking
        val failedAttempt = !unlocking && previousUnlocking && state.error != null
        when {
            unlocked && !previousUnlocked -> haptics.confirm()
            lockedOut && !previousLockedOut -> haptics.warn()
            failedAttempt || (state.error != null && state.error != previousError) ->
                haptics.reject()
        }
        previousError = state.error
        previousLockedOut = lockedOut
        previousUnlocked = unlocked
        previousUnlocking = unlocking
    }

    LaunchedEffect(
        state.mode,
        state.entered,
        state.pinLength,
        state.isLockedOut,
        state.unlocking,
        state.unlocked,
    ) {
        if (state.mode == AppLockMode.PIN && state.canSubmitPin) {
            callbacks.onSubmitPin()
        }
    }

    SynaWithViewport(modifier = modifier) { viewport ->
        SynaScaffold(
            content = { scaffoldModifier ->
                Box(
                    modifier = scaffoldModifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .widthIn(max = 430.dp)
                            .fillMaxSize()
                            .imePadding(),
                        contentPadding = PaddingValues(
                            start = viewport.gutter + contentPadding.calculateStartPadding(layoutDirection),
                            end = viewport.gutter + contentPadding.calculateEndPadding(layoutDirection),
                            top = contentPadding.calculateTopPadding() + spacing.xxl,
                            bottom = contentPadding.calculateBottomPadding() + spacing.xxl,
                        ),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (state.unlocked) {
                            item(key = "unlocked") {
                                UnlockedPanel(
                                    state = state,
                                    onContinue = callbacks.onContinue,
                                )
                            }
                        } else {
                            item(key = "emblem") {
                                AppLockEmblem(
                                    modifier = Modifier
                                        .padding(top = spacing.sm)
                                        .size(94.dp),
                                )
                            }
                            item(key = "title") {
                                Text(
                                    text = "Welcome back",
                                    style = type.display,
                                    color = colors.ink,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .padding(top = spacing.lg)
                                        .semantics { heading() },
                                )
                                Text(
                                    text = if (state.displayName.isBlank()) {
                                        "Unlock Syna to continue."
                                    } else {
                                        "${state.displayName}, unlock Syna to continue."
                                    },
                                    style = type.body,
                                    color = colors.inkSecondary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(top = spacing.xs),
                                )
                            }
                            if (state.deviceCredentialOnly) {
                                item(key = "device-unlock") {
                                    GlassButton(
                                        text = if (state.unlocking) {
                                            "Waiting for device unlock…"
                                        } else {
                                            "Unlock with device screen lock"
                                        },
                                        onClick = callbacks.onBiometric,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = spacing.xl),
                                        size = SynaButtonSize.LARGE,
                                        fullWidth = true,
                                        loading = state.unlocking,
                                        leadingIcon = Icons.Rounded.CheckCircle,
                                    )
                                }
                                item(key = "status") {
                                    AppLockStatus(
                                        state = state,
                                        modifier = Modifier.padding(top = spacing.md),
                                    )
                                }
                                item(key = "security-settings") {
                                    GlassButton(
                                        text = "Open device security settings",
                                        onClick = callbacks.onOpenDeviceSecurity,
                                        variant = com.syna.app.ui.next.controls.SynaButtonVariant.GHOST,
                                        size = SynaButtonSize.SMALL,
                                        modifier = Modifier.padding(top = spacing.sm),
                                    )
                                    Text(
                                        text = "App lock can only be turned off after unlocking, " +
                                            "from Settings → Privacy and security. The lock screen " +
                                            "never offers a bypass.",
                                        style = type.caption,
                                        color = colors.inkTertiary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .padding(top = spacing.xs)
                                            .widthIn(max = 340.dp),
                                    )
                                }
                                item(key = "footnote") {
                                    Text(
                                        text = "Android confirms the screen lock already set on this " +
                                            "device. Syna never stores a PIN or passcode in its database.",
                                        style = type.caption,
                                        color = colors.inkTertiary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .padding(top = spacing.xl)
                                            .widthIn(max = 340.dp),
                                    )
                                }
                            } else {
                                item(key = "pin-dots") {
                                    if (state.mode == AppLockMode.PIN) {
                                        PinDots(
                                            state = state,
                                            modifier = Modifier.padding(top = spacing.xl),
                                        )
                                    }
                                }
                                item(key = "status") {
                                    AppLockStatus(
                                        state = state,
                                        modifier = Modifier.padding(top = spacing.md),
                                    )
                                }
                                item(key = "unlock-control") {
                                    if (state.mode == AppLockMode.PIN) {
                                        PinKeypad(
                                            state = state,
                                            callbacks = callbacks,
                                            modifier = Modifier.padding(top = spacing.xl),
                                        )
                                    } else {
                                        PasscodeUnlock(
                                            state = state,
                                            callbacks = callbacks,
                                            modifier = Modifier.padding(top = spacing.xl),
                                        )
                                    }
                                }
                                item(key = "mode") {
                                    AppLockModeSwitch(
                                        state = state,
                                        callbacks = callbacks,
                                        modifier = Modifier.padding(top = spacing.md),
                                    )
                                }
                                item(key = "footnote") {
                                    Text(
                                        text = "The PIN is checked by the platform-backed lock on this " +
                                            "device. Syna never stores it in the message database.",
                                        style = type.caption,
                                        color = colors.inkTertiary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .padding(top = spacing.xl)
                                            .widthIn(max = 340.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun UnlockedPanel(
    state: AppLockUiState,
    onContinue: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TokenOrnament(
            modifier = Modifier
                .padding(top = spacing.lg)
                .size(128.dp),
        )
        androidx.compose.material3.Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = colors.success,
            modifier = Modifier
                .padding(top = spacing.sm)
                .size(sizes.iconLg),
        )
        Text(
            text = "Unlocked",
            style = type.display,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = spacing.md)
                .semantics { heading() },
        )
        Text(
            text = if (state.displayName.isBlank()) {
                "Your identity is ready."
            } else {
                "Your identity is ready, ${state.displayName}."
            },
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.xs),
        )
        GlassButton(
            text = "Continue to Syna",
            onClick = onContinue,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xl),
            size = SynaButtonSize.LARGE,
            fullWidth = true,
        )
    }
}

/**
 * Review host. It demonstrates the state machine with a throwaway expected PIN;
 * this is not a security boundary. The expected PIN lives only in the preview
 * composable, never in production state.
 */
@Composable
fun AppLockPreviewHost(
    state: AppLockUiState = HomeFixtures.appLockDefault,
    appearance: SynaAppearance = SynaAppearance.default,
    accent: SynaAccent = SynaAccent.default,
    reducedMotion: Boolean = false,
    fontScale: Float? = null,
) {
    var current by remember(state) { mutableStateOf(state) }
    val toast = rememberGlassToastState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(current.lockoutSeconds) {
        if (current.lockoutSeconds > 0) {
            delay(1_000)
            current = current.copy(lockoutSeconds = current.lockoutSeconds - 1)
        } else if (current.attemptsLeft == 0) {
            current = current.copy(
                attemptsLeft = AppLockPolicy.MAX_ATTEMPTS,
                error = null,
            )
        }
    }

    fun completeAttempt(attempt: AppLockAttempt) {
        current = when (attempt) {
            AppLockAttempt.Unlocked -> current.copy(
                unlocking = false,
                unlocked = true,
                error = null,
                biometricBusy = false,
            )

            is AppLockAttempt.Wrong -> current.copy(
                unlocking = false,
                entered = "",
                passcode = "",
                attemptsLeft = attempt.attemptsLeft,
                error = "That ${if (current.mode == AppLockMode.PIN) "PIN" else "passcode"} is not correct.",
                biometricBusy = false,
            )

            is AppLockAttempt.LockedOut -> current.copy(
                unlocking = false,
                entered = "",
                passcode = "",
                attemptsLeft = 0,
                lockoutSeconds = attempt.seconds,
                error = "Too many attempts.",
                biometricBusy = false,
            )
        }
    }

    fun submitPin() {
        if (current.unlocking || current.unlocked) return
        val submitted = current.entered
        current = current.copy(unlocking = true)
        scope.launch {
            delay(320)
            completeAttempt(
                evaluateAppLockAttempt(
                    submitted = submitted,
                    expected = "246810",
                    attemptsLeft = current.attemptsLeft,
                ),
            )
        }
    }

    fun submitPasscode() {
        if (current.unlocking || current.unlocked || current.passcode.isBlank()) return
        val submitted = current.passcode
        current = current.copy(unlocking = true)
        scope.launch {
            delay(380)
            completeAttempt(
                evaluateAppLockAttempt(
                    submitted = submitted,
                    expected = "correct horse battery",
                    attemptsLeft = current.attemptsLeft,
                ),
            )
        }
    }

    val callbacks = AppLockCallbacks(
        onDigit = { digit ->
            if (current.canEnterDigits && current.entered.length < current.pinLength) {
                current = current.copy(
                    entered = current.entered + digit,
                    error = null,
                )
            }
        },
        onBackspace = {
            if (current.canEnterDigits) {
                current = current.copy(
                    entered = current.entered.dropLast(1),
                    error = null,
                )
            }
        },
        onSubmitPin = ::submitPin,
        onPasscodeChange = { value ->
            current = current.copy(passcode = value, error = null)
        },
        onTogglePasscodeVisibility = {
            current = current.copy(passcodeVisible = !current.passcodeVisible)
        },
        onUnlockPasscode = ::submitPasscode,
        onBiometric = {
            if (current.effectiveBiometric && !current.biometricBusy) {
                current = current.copy(biometricBusy = true)
                scope.launch {
                    delay(720)
                    current = current.copy(
                        biometricBusy = false,
                        unlocked = true,
                        error = null,
                    )
                }
            }
        },
        onSwitchMode = { mode ->
            current = current.copy(
                mode = mode,
                entered = "",
                passcode = "",
                passcodeVisible = false,
                error = null,
            )
        },
        onLockoutFinished = {
            current = current.copy(
                attemptsLeft = AppLockPolicy.MAX_ATTEMPTS,
                error = null,
            )
        },
        onContinue = { toast.show("Opening Syna") },
    )

    PreviewThemeFrame(
        appearance = appearance,
        accent = accent,
        reducedMotion = reducedMotion,
        fontScale = fontScale,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AppLockScreen(state = current, callbacks = callbacks)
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

@Preview(name = "App lock · PIN", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun AppLockPinPreview() {
    AppLockPreviewHost()
}

@Preview(name = "App lock · wrong PIN", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun AppLockWrongPreview() {
    AppLockPreviewHost(state = HomeFixtures.appLockWrong)
}

@Preview(name = "App lock · lockout", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun AppLockLockedPreview() {
    AppLockPreviewHost(state = HomeFixtures.appLockLocked)
}

@Preview(name = "App lock · passcode", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun AppLockPasscodePreview() {
    AppLockPreviewHost(state = HomeFixtures.appLockPasscode)
}

@Preview(name = "App lock · unlocked", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun AppLockUnlockedPreview() {
    AppLockPreviewHost(state = HomeFixtures.appLockUnlocked)
}

@Preview(name = "App lock · 320dp · 200% type", widthDp = 320, heightDp = 760, showBackground = true)
@Composable
private fun AppLockLargeTypePreview() {
    AppLockPreviewHost(fontScale = 2f)
}

@Preview(name = "App lock · paper", widthDp = 412, heightDp = 860, showBackground = true)
@Composable
private fun AppLockPaperPreview() {
    AppLockPreviewHost(
        appearance = SynaAppearance.PURE_PAPER,
        accent = SynaAccent.EMBER,
    )
}
