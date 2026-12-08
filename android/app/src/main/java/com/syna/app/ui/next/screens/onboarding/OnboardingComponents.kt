package com.syna.app.ui.next.screens.onboarding

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.accent.drawAccentFill
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.screens.home.InlineNotice
import com.syna.app.ui.next.screens.home.InlineNoticeTone
import com.syna.app.ui.next.screens.home.TokenOrnament
import com.syna.app.ui.next.state.home.OnboardingFailureKind
import com.syna.app.ui.next.state.home.OnboardingFailureUi
import com.syna.app.ui.next.state.home.OnboardingFormState
import com.syna.app.ui.next.state.home.OnboardingStep
import com.syna.app.ui.next.state.home.PairingTrust
import com.syna.app.ui.next.state.home.formatFingerprint
import com.syna.app.ui.next.theme.LocalSynaAccentBrush
import com.syna.app.ui.next.theme.LocalSynaAccentFill
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.SynaMotion
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * The compact header. It grows with type, never fixes a toolbar height, and
 * keeps the wordmark neutral: onboarding may not colour a word in a heading.
 */
@Composable
fun OnboardingTopBar(
    state: OnboardingFormState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val largeText = LocalDensity.current.fontScale >= 1.45f
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.xl)
            .padding(top = spacing.sm, bottom = spacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            if (state.canGoBack) {
                GlassIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    onClick = onBack,
                    size = sizes.controlMedium,
                    iconSize = sizes.iconMd,
                )
            } else {
                Box(modifier = Modifier.size(sizes.controlMedium))
            }
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Syna",
                    style = if (largeText) type.title else type.heading,
                    color = colors.ink,
                )
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(colors.accent),
                )
            }
            Text(
                text = if (largeText) "${state.progressIndex + 1}/4" else state.progressLabel,
                style = type.mono,
                color = colors.inkTertiary,
                maxLines = 1,
            )
        }
        OnboardingProgressBars(
            currentIndex = state.progressIndex,
            modifier = Modifier.padding(top = spacing.xs),
        )
    }
}

@Composable
fun OnboardingProgressBars(
    currentIndex: Int,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val radii = LocalSynaRadii.current
    val accentBrush = LocalSynaAccentBrush.current
    val accentFill = LocalSynaAccentFill.current
    val reduced = LocalSynaReducedMotion.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = "Onboarding progress, step ${currentIndex + 1} of 4"
            },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        repeat(4) { index ->
            val fillProgress by animateFloatAsState(
                targetValue = if (index <= currentIndex) 1f else 0f,
                animationSpec = tween(if (reduced) 1 else SynaMotion.StateMs),
                label = "onboarding-progress-$index",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(radii.pill))
                    .background(colors.hairline),
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .alpha(fillProgress)
                        .then(
                            if (accentFill != null) {
                                Modifier.drawBehind {
                                    drawAccentFill(accentFill)
                                }
                            } else {
                                Modifier.background(accentBrush)
                            },
                        ),
                )
            }
        }
    }
}

/**
 * Wide-screen aside. It is a quiet editorial column, not a card: brand,
 * sentence, step index and the no-recovery promise.
 */
@Composable
fun OnboardingAside(
    state: OnboardingFormState,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(start = spacing.xxl, end = spacing.xxl, top = spacing.xl),
    ) {
        Text(
            text = "Syna",
            style = type.hero,
            color = colors.ink,
        )
        Text(
            text = "A private place\nfor your people.",
            style = type.display,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.xl),
        )
        Text(
            text = "No feed. No phone number. No recovery phrase. You choose the server and " +
                "keep the only key to this identity.",
            style = type.body,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.md),
        )
        TokenOrnament(
            modifier = Modifier
                .padding(top = spacing.xxl)
                .size(132.dp),
        )
        Column(modifier = Modifier.padding(top = spacing.xxl)) {
            OnboardingAsideStep(
                number = "01",
                title = "Name yourself",
                body = "Choose how contacts see you.",
                active = state.step == OnboardingStep.IDENTITY || state.step == OnboardingStep.WELCOME,
            )
            OnboardingAsideStep(
                number = "02",
                title = "Choose a server",
                body = "Trust a relay, pin its fingerprint.",
                active = state.step == OnboardingStep.PAIRING,
            )
            OnboardingAsideStep(
                number = "03",
                title = "Review and connect",
                body = "One irreversible identity, one clear decision.",
                active = state.step == OnboardingStep.REVIEW,
                last = true,
            )
        }
    }
}

@Composable
private fun OnboardingAsideStep(
    number: String,
    title: String,
    body: String,
    active: Boolean,
    last: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = spacing.sm),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        Text(
            text = number,
            style = type.mono,
            color = if (active) colors.accent else colors.inkTertiary,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = type.label,
                color = if (active) colors.ink else colors.inkSecondary,
            )
            Text(
                text = body,
                style = type.caption,
                color = colors.inkTertiary,
            )
        }
    }
    if (!last) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.hairline),
        )
    }
}

/**
 * A welcome value row. A thin accent rule replaces the forbidden icon tile; the
 * copy carries the meaning.
 */
@Composable
fun OnboardingValueRow(
    number: String,
    title: String,
    body: String,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = spacing.md),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 7.dp)
                .width(18.dp)
                .height(2.dp)
                .background(
                    brush = LocalSynaAccentBrush.current,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(1.dp),
                ),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Text(
                    text = number,
                    style = type.mono,
                    color = colors.inkTertiary,
                )
                Text(
                    text = title,
                    style = type.title,
                    color = colors.ink,
                )
            }
            Text(
                text = body,
                style = type.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * A one-line fact used by the pairing preview and review. Long values wrap in a
 * full-width column instead of being squeezed beside their label.
 */
@Composable
fun OnboardingFactRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    tone: InlineNoticeTone? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = spacing.sm),
    ) {
        Text(
            text = label,
            style = type.caption,
            color = colors.inkTertiary,
        )
        val valueColor = when (tone) {
            InlineNoticeTone.ERROR -> colors.danger
            InlineNoticeTone.WARNING -> colors.warning
            InlineNoticeTone.SUCCESS -> colors.success
            else -> colors.ink
        }
        Text(
            text = if (mono) formatFingerprint(value) else value,
            style = if (mono) type.mono else type.label,
            color = valueColor,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * The failure/retry surface. It replaces the step body, so the title, trust
 * reason and retry action are all visible without a dialog.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingFailurePanel(
    failure: OnboardingFailureUi,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val badge = when (failure.kind) {
        OnboardingFailureKind.NETWORK -> "NETWORK"
        OnboardingFailureKind.TRUST -> "TRUST"
        OnboardingFailureKind.IDENTITY -> "IDENTITY"
        OnboardingFailureKind.SERVER -> "SERVER"
        OnboardingFailureKind.UNKNOWN -> "ERROR"
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = colors.danger,
                modifier = Modifier.size(LocalSynaSizes.current.iconMd),
            )
            GlassBadge(text = badge, tone = GlassBadgeTone.DANGER)
        }
        Text(
            text = failure.title,
            style = type.display,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.lg),
        )
        Text(
            text = failure.body,
            style = type.body,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.sm),
        )
        InlineNotice(
            title = "Nothing was saved",
            text = "Your identity is still local. Fix the connection and try again; no key " +
                "material left the device.",
            tone = InlineNoticeTone.WARNING,
            modifier = Modifier.padding(top = spacing.lg),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            if (failure.retryable) {
                GlassButton(
                    text = failure.retryLabel,
                    onClick = onRetry,
                    leadingIcon = Icons.Rounded.Refresh,
                    size = SynaButtonSize.LARGE,
                )
            }
            GlassButton(
                text = "Back to pairing",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.LARGE,
            )
        }
    }
}

/**
 * A successful connection end-cap. It is intentionally quiet; the home shell
 * should feel like the reward, not a confetti screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingConnectedPanel(
    state: OnboardingFormState,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = colors.success,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = "You are connected",
            style = type.display,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.md),
        )
        Text(
            text = "${state.trimmedName.ifBlank { "Your identity" }} is now on " +
                "${state.preview?.serverName ?: "your server"}.",
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.sm),
        )
        GlassButton(
            text = "Open Syna",
            onClick = onFinish,
            modifier = Modifier.padding(top = spacing.xl),
            size = SynaButtonSize.LARGE,
            trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
        )
        Text(
            text = "Keep this device safe. There is no recovery phrase.",
            style = type.caption,
            color = colors.inkTertiary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.md),
        )
    }
}

/** A trust line used in pairing and review, with an explicit badge tone. */
@Composable
fun PairingTrustBadge(
    trust: PairingTrust,
    modifier: Modifier = Modifier,
) {
    GlassBadge(
        text = if (trust == PairingTrust.PINNED) "PINNED" else "FIRST USE",
        tone = if (trust == PairingTrust.PINNED) GlassBadgeTone.SUCCESS else GlassBadgeTone.WARNING,
        modifier = modifier,
    )
}
