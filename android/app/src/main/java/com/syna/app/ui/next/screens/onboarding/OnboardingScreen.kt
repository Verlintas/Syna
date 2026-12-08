package com.syna.app.ui.next.screens.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.screens.home.PreviewThemeFrame
import com.syna.app.ui.next.state.home.HomeFixtures
import com.syna.app.ui.next.state.home.OnboardingCallbacks
import com.syna.app.ui.next.state.home.OnboardingFormState
import com.syna.app.ui.next.state.home.OnboardingStep
import com.syna.app.ui.next.state.home.PairingMode
import com.syna.app.ui.next.state.home.PairingPreviewUi
import com.syna.app.ui.next.state.home.PairingTrust
import com.syna.app.ui.next.state.home.normalizedServerUrl
import com.syna.app.ui.next.state.home.normalizeFingerprint
import com.syna.app.ui.next.state.home.serverHostLabel
import com.syna.app.ui.next.state.home.shortFingerprint
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.SynaMotion
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Onboarding destination.
 *
 * The step content scrolls; no action bar is pinned over fields. On a wide
 * window an editorial aside shows the same three steps, while the form remains
 * a single readable column. At 320dp/200% every field and CTA stays reachable.
 */
@Composable
fun OnboardingScreen(
    state: OnboardingFormState,
    callbacks: OnboardingCallbacks,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val layoutDirection = LocalLayoutDirection.current

    SynaWithViewport(modifier = modifier) { viewport ->
        val wide = viewport.width >= 600.dp
        SynaScaffold(
            header = {
                OnboardingTopBar(
                    state = state,
                    onBack = callbacks.onBack,
                )
            },
            content = { scaffoldModifier ->
                Row(modifier = scaffoldModifier.fillMaxSize()) {
                    if (wide) {
                        OnboardingAside(
                            state = state,
                            modifier = Modifier
                                .weight(0.4f)
                                .fillMaxHeight(),
                        )
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(colors.hairline),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(if (wide) 0.6f else 1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .widthIn(max = 620.dp)
                                .fillMaxSize()
                                .imePadding(),
                            contentPadding = PaddingValues(
                                start = viewport.gutter + contentPadding.calculateStartPadding(layoutDirection),
                                end = viewport.gutter + contentPadding.calculateEndPadding(layoutDirection),
                                top = contentPadding.calculateTopPadding() + spacing.lg,
                                bottom = contentPadding.calculateBottomPadding() + spacing.giant,
                            ),
                        ) {
                            item(key = "body") {
                                if (state.failure != null) {
                                    OnboardingFailurePanel(
                                        failure = state.failure,
                                        onRetry = callbacks.onRetry,
                                        onDismiss = callbacks.onDismissFailure,
                                    )
                                } else {
                                    val reduced = LocalSynaReducedMotion.current
                                    AnimatedContent(
                                        targetState = state.step,
                                        transitionSpec = {
                                            if (reduced) {
                                                fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                                            } else {
                                                (
                                                    fadeIn(tween(SynaMotion.StateMs)) +
                                                        slideInHorizontally(
                                                            tween(SynaMotion.StateMs),
                                                        ) { it / 10 }
                                                    ) togetherWith (
                                                    fadeOut(tween(SynaMotion.StateMs)) +
                                                        slideOutHorizontally(
                                                            tween(SynaMotion.StateMs),
                                                        ) { -it / 14 }
                                                    )
                                            }
                                        },
                                        label = "onboarding-step",
                                    ) { step ->
                                        OnboardingStepBody(
                                            state = state.copy(step = step),
                                            callbacks = callbacks,
                                        )
                                    }
                                }
                            }
                            item(key = "footnote") {
                                Text(
                                    text = "Syna is open source. The server address, fingerprint and " +
                                        "identity binding are visible in Diagnostics after pairing.",
                                    style = LocalSynaTypography.current.caption,
                                    color = colors.inkTertiary,
                                    modifier = Modifier.padding(top = spacing.xl),
                                )
                            }
                        }
                    }
                }
            },
        )
    }
}

/**
 * Review host for the complete onboarding flow.
 *
 * It is a genuine state machine: identity -> pairing -> preview -> review ->
 * connected, including failure and retry. No secret is stored here; the host
 * only demonstrates the transitions the real verifier will drive.
 */
@Composable
fun OnboardingPreviewHost(
    state: OnboardingFormState = HomeFixtures.onboardingWelcome,
    appearance: SynaAppearance = SynaAppearance.default,
    accent: SynaAccent = SynaAccent.default,
    reducedMotion: Boolean = false,
    fontScale: Float? = null,
) {
    var current by remember(state) { mutableStateOf(state) }
    val toast = rememberGlassToastState()
    val scope = rememberCoroutineScope()

    fun requestPreview() {
        if (!current.canPreview) {
            current = current.copy(showErrors = true)
            return
        }
        current = current.copy(previewing = true, preview = null, failure = null, showErrors = false)
        val captured = current
        scope.launch {
            delay(650)
            val typedFingerprint = normalizeFingerprint(captured.fingerprint)
            val preview = PairingPreviewUi(
                serverName = serverHostLabel(captured.serverUrl).ifBlank { "New server" },
                serverUrl = normalizedServerUrl(captured.serverUrl),
                serverIdShort = "8E4A…21C0",
                fingerprint = typedFingerprint,
                trust = if (typedFingerprint.isBlank()) PairingTrust.UNKNOWN else PairingTrust.PINNED,
                setupRequired = captured.mode == PairingMode.OWNER_SETUP,
                claimed = captured.mode == PairingMode.INVITE,
                roleLabel = if (captured.mode == PairingMode.OWNER_SETUP) "Owner" else "Member",
            )
            current = current.copy(
                previewing = false,
                preview = preview,
                failure = null,
            )
            toast.show(
                if (preview.trust == PairingTrust.PINNED) "Server checked · pin recorded" else "Server checked",
                supporting = preview.serverName,
            )
        }
    }

    val callbacks = OnboardingCallbacks(
        onBegin = {
            current = current.copy(step = OnboardingStep.IDENTITY)
        },
        onBack = {
            if (!current.previewing && !current.connecting && !current.connected) {
                current = when (current.step) {
                    OnboardingStep.WELCOME -> current
                    OnboardingStep.IDENTITY -> current.copy(step = OnboardingStep.WELCOME, failure = null)
                    OnboardingStep.PAIRING -> current.copy(step = OnboardingStep.IDENTITY, failure = null)
                    OnboardingStep.REVIEW -> current.copy(
                        step = OnboardingStep.PAIRING,
                        failure = null,
                    )
                }
            }
        },
        onNameChange = { name ->
            current = current.copy(identityName = name.take(50))
        },
        onContinueIdentity = {
            when {
                !current.canContinueIdentity -> current = current.copy(showErrors = true)
                else -> current = current.copy(
                    identityCreated = true,
                    showErrors = false,
                    step = OnboardingStep.PAIRING,
                )
            }
        },
        onServerUrlChange = { value ->
            current = current.copy(
                serverUrl = value,
                preview = null,
                failure = null,
            )
        },
        onPairingCodeChange = { value ->
            current = current.copy(
                pairingCode = value,
                preview = null,
                failure = null,
            )
        },
        onFingerprintChange = { value ->
            current = current.copy(
                fingerprint = value,
                preview = null,
                failure = null,
            )
        },
        onModeChange = { mode ->
            current = current.copy(
                mode = mode,
                preview = null,
                failure = null,
            )
        },
        onAcceptUnknownChange = { accepted ->
            current = current.copy(acceptUnknownServer = accepted)
        },
        onPreviewServer = ::requestPreview,
        onContinueToReview = {
            if (current.canReview) {
                current = current.copy(
                    step = OnboardingStep.REVIEW,
                    showErrors = false,
                )
            }
        },
        onConnect = {
            when {
                !current.canConnect -> current = current.copy(showErrors = true)
                else -> {
                    current = current.copy(connecting = true, showErrors = false)
                    scope.launch {
                        delay(900)
                        current = current.copy(
                            connecting = false,
                            connected = true,
                        )
                    }
                }
            }
        },
        onRetry = {
            if (current.failure != null) {
                current = current.copy(failure = null)
                if (current.step == OnboardingStep.PAIRING) requestPreview()
            }
        },
        onDismissFailure = {
            current = current.copy(
                failure = null,
                preview = null,
                step = if (current.step == OnboardingStep.REVIEW) {
                    OnboardingStep.PAIRING
                } else {
                    current.step
                },
            )
        },
        onCopyFingerprint = {
            toast.show("Fingerprint copied", supporting = shortFingerprint(current.reviewFingerprint))
        },
        onFinish = { toast.show("Welcome to Syna") },
    )

    PreviewThemeFrame(
        appearance = appearance,
        accent = accent,
        reducedMotion = reducedMotion,
        fontScale = fontScale,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            OnboardingScreen(state = current, callbacks = callbacks)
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

@Preview(name = "Onboarding · welcome", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun OnboardingWelcomePreview() {
    OnboardingPreviewHost()
}

@Preview(name = "Onboarding · 320dp · 200% identity", widthDp = 320, heightDp = 800, showBackground = true)
@Composable
private fun OnboardingIdentityLargeTypePreview() {
    OnboardingPreviewHost(
        state = HomeFixtures.onboardingIdentity,
        fontScale = 2f,
    )
}

@Preview(name = "Onboarding · pairing", widthDp = 360, heightDp = 1000, showBackground = true)
@Composable
private fun OnboardingPairingPreview() {
    OnboardingPreviewHost(state = HomeFixtures.onboardingPairing)
}

@Preview(name = "Onboarding · review", widthDp = 360, heightDp = 1000, showBackground = true)
@Composable
private fun OnboardingReviewPreview() {
    OnboardingPreviewHost(state = HomeFixtures.onboardingReview)
}

@Preview(name = "Onboarding · error", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun OnboardingErrorPreview() {
    OnboardingPreviewHost(state = HomeFixtures.onboardingError)
}

@Preview(name = "Onboarding · wide", widthDp = 720, heightDp = 900, showBackground = true)
@Composable
private fun OnboardingWidePreview() {
    OnboardingPreviewHost()
}

@Preview(name = "Onboarding · paper", widthDp = 412, heightDp = 900, showBackground = true)
@Composable
private fun OnboardingPaperPreview() {
    OnboardingPreviewHost(
        appearance = SynaAppearance.PURE_PAPER,
        accent = SynaAccent.EMBER,
    )
}
