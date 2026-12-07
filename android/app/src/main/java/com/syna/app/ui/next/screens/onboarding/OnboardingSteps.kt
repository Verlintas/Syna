package com.syna.app.ui.next.screens.onboarding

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassCheckboxRow
import com.syna.app.ui.next.controls.GlassSegmentedControl
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.screens.home.InlineNotice
import com.syna.app.ui.next.screens.home.InlineNoticeTone
import com.syna.app.ui.next.theme.SynaLogoMark
import com.syna.app.ui.next.state.home.OnboardingCallbacks
import com.syna.app.ui.next.state.home.OnboardingFormState
import com.syna.app.ui.next.state.home.OnboardingStep
import com.syna.app.ui.next.state.home.PairingMode
import com.syna.app.ui.next.state.home.PairingTrust
import com.syna.app.ui.next.state.home.formatFingerprint
import com.syna.app.ui.next.state.home.isCleartextServer
import com.syna.app.ui.next.state.home.normalizeFingerprint
import com.syna.app.ui.next.state.home.serverHostLabel
import com.syna.app.ui.next.state.home.shortFingerprint
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * Renders one onboarding step.
 *
 * There is no nested card here and no icon tile: headings are ink, values are
 * plain rows separated by hairlines, and only fields and actions are glass.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingStepBody(
    state: OnboardingFormState,
    callbacks: OnboardingCallbacks,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (state.connected) {
            OnboardingConnectedPanel(
                state = state,
                onFinish = callbacks.onFinish,
                modifier = Modifier.padding(top = LocalSynaSpacing.current.xxl),
            )
            return@Column
        }
        when (state.step) {
            OnboardingStep.WELCOME -> WelcomeStep(state = state, callbacks = callbacks)
            OnboardingStep.IDENTITY -> IdentityStep(state = state, callbacks = callbacks)
            OnboardingStep.PAIRING -> PairingStep(state = state, callbacks = callbacks)
            OnboardingStep.REVIEW -> ReviewStep(state = state, callbacks = callbacks)
        }
    }
}

@Composable
private fun WelcomeStep(
    state: OnboardingFormState,
    callbacks: OnboardingCallbacks,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(modifier = Modifier.fillMaxWidth()) {
        SynaLogoMark(
            modifier = Modifier
                .padding(top = spacing.sm)
                .size(96.dp),
            rainbow = true,
        )
        Text(
            text = "A quieter place for your people.",
            style = type.hero,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.md),
        )
        Text(
            text = "Syna is a self-hosted messenger for the people you actually know. " +
                "Your identity lives on this device, and every message is end-to-end encrypted.",
            style = type.body,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.sm),
        )
        Column(modifier = Modifier.padding(top = spacing.lg)) {
            OnboardingValueRow(
                number = "01",
                title = "No account, no phone number",
                body = "Choose a name. There is no email, no recovery code and no central directory.",
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(colors.hairline),
            )
            OnboardingValueRow(
                number = "02",
                title = "Your server, your rules",
                body = "Pair a relay you or someone you trust operates. Pin its TLS fingerprint.",
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(colors.hairline),
            )
            OnboardingValueRow(
                number = "03",
                title = "A key you keep",
                body = "If this device is lost, this identity is gone. There is no recovery. That is the trade.",
            )
        }
        GlassButton(
            text = "Begin",
            onClick = callbacks.onBegin,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            size = SynaButtonSize.LARGE,
            trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
            fullWidth = true,
        )
        Text(
            text = "Names are server-visible metadata. Message text and attachments are not.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@Composable
private fun IdentityStep(
    state: OnboardingFormState,
    callbacks: OnboardingCallbacks,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val error = state.effectiveErrors.displayName
    val initials = state.trimmedName
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .let { words ->
            when {
                words.isEmpty() -> "?"
                words.size == 1 -> words.first().take(2).uppercase()
                else -> (words.first().take(1) + words.last().take(1)).uppercase()
            }
        }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Your identity",
            style = type.caption,
            color = colors.inkTertiary,
        )
        Text(
            text = "Name this identity",
            style = type.display,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.xs),
        )
        Text(
            text = "This is how contacts and your server see you. Names are visible metadata in v1; " +
                "you can change this later.",
            style = type.body,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.sm),
        )
        GlassTextField(
            value = state.identityName,
            onValueChange = callbacks.onNameChange,
            modifier = Modifier.padding(top = spacing.xl),
            label = "Display name",
            placeholder = "How people see you",
            supporting = error ?: "2–50 characters. Emoji are allowed.",
            error = error != null,
            maxLength = 50,
            showCounter = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onDone = { callbacks.onContinueIdentity() },
            ),
            contentDescription = "Display name",
        )
        if (state.trimmedName.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.lg),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                GlassAvatar(
                    initials = initials,
                    size = sizes.avatarLg,
                    selected = true,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Contacts will see",
                        style = type.caption,
                        color = colors.inkTertiary,
                    )
                    Text(
                        text = state.trimmedName,
                        style = type.title,
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Verified,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Open identity · no phone number",
                            style = type.caption,
                            color = colors.inkTertiary,
                        )
                    }
                }
            }
        }
        InlineNotice(
            title = "There is no recovery phrase",
            text = "This identity is a key on this device. Back up the phone's encrypted storage; " +
                "there is no server-side reset.",
            tone = InlineNoticeTone.WARNING,
            modifier = Modifier.padding(top = spacing.lg),
        )
        GlassButton(
            text = "Continue",
            onClick = callbacks.onContinueIdentity,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            size = SynaButtonSize.LARGE,
            fullWidth = true,
            trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairingStep(
    state: OnboardingFormState,
    callbacks: OnboardingCallbacks,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val errors = state.effectiveErrors
    val preview = state.preview
    val cleartext = isCleartextServer(state.serverUrl)
    val codeLabel = if (state.mode == PairingMode.OWNER_SETUP) {
        "Setup code (optional)"
    } else {
        "Invite code"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Pairing",
            style = type.caption,
            color = colors.inkTertiary,
        )
        Text(
            text = "Choose your server",
            style = type.display,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.xs),
        )
        Text(
            text = "Syna is self-hosted. Enter the relay you trust. The server's signed " +
                "identity and TLS fingerprint are shown before anything is committed.",
            style = type.body,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.sm),
        )
        GlassSegmentedControl(
            options = PairingMode.entries,
            selected = state.mode,
            onSelect = callbacks.onModeChange,
            label = { it.label },
            modifier = Modifier.padding(top = spacing.lg),
        )
        Text(
            text = if (state.mode == PairingMode.OWNER_SETUP) {
                "Use this if you operate the relay or it is still unclaimed."
            } else {
                "Use this if someone invited you to their server."
            },
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.xs),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Setup link",
                style = type.caption,
                color = colors.inkTertiary,
            )
            GlassButton(
                text = "Scan QR",
                onClick = callbacks.onScanSetupLink,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.QrCode2,
            )
        }
        GlassTextField(
            value = state.serverUrl,
            onValueChange = callbacks.onServerUrlChange,
            modifier = Modifier.padding(top = spacing.xs),
            label = "Server address",
            placeholder = "relay.example.com",
            leadingIcon = Icons.Rounded.Public,
            supporting = errors.serverUrl ?: "Use the address your server owner gave you.",
            error = errors.serverUrl != null,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
        )
        GlassTextField(
            value = state.pairingCode,
            onValueChange = callbacks.onPairingCodeChange,
            modifier = Modifier.padding(top = spacing.md),
            label = codeLabel,
            placeholder = if (state.mode == PairingMode.OWNER_SETUP) "setup-…" else "invite-…",
            supporting = errors.pairingCode ?: if (state.mode == PairingMode.INVITE) {
                "Ask the owner for an invite code or paste an invite link."
            } else {
                "Only needed when the server asks for a setup code."
            },
            error = errors.pairingCode != null,
            maxLength = 128,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        GlassTextField(
            value = state.fingerprint,
            onValueChange = callbacks.onFingerprintChange,
            modifier = Modifier.padding(top = spacing.md),
            label = "TLS fingerprint (optional)",
            placeholder = "64 hex characters",
            supporting = errors.fingerprint ?: "The SHA-256 pin. Colons and spaces are accepted.",
            error = errors.fingerprint != null,
            maxLength = 128,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        if (state.fingerprint.isBlank() && preview?.trust != PairingTrust.PINNED) {
            GlassCheckboxRow(
                label = "Trust this server on first use",
                checked = state.acceptUnknownServer,
                onCheckedChange = callbacks.onAcceptUnknownChange,
                supporting = "I understand that without a pinned fingerprint, the first HTTPS " +
                    "connection is trusted without an out-of-band check.",
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        if (cleartext) {
            InlineNotice(
                title = "Plain HTTP",
                text = "This address is not encrypted in transit. Use it only on a trusted local " +
                    "network during setup, then switch to HTTPS.",
                tone = InlineNoticeTone.WARNING,
                modifier = Modifier.padding(top = spacing.md),
            )
        }
        if (preview == null && state.canPreview && state.fingerprint.isBlank()) {
            InlineNotice(
                text = "No fingerprint was supplied. The first HTTPS connection will trust the server's " +
                    "certificate unless you switch on first-use trust. You can verify the fingerprint " +
                    "with the owner after connecting.",
                tone = InlineNoticeTone.INFO,
                modifier = Modifier.padding(top = spacing.md),
            )
        }
        if (preview != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.lg),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    Text(
                        text = "Server checked",
                        style = type.title,
                        color = colors.ink,
                    )
                    PairingTrustBadge(trust = preview.trust)
                }
                Text(
                    text = "The relay answered with a signed server identity. Review it before connecting.",
                    style = type.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = spacing.md)
                        .height(1.dp)
                        .background(colors.hairline),
                )
                OnboardingFactRow(label = "Server", value = preview.serverName)
                OnboardingFactRow(
                    label = "Address",
                    value = preview.serverUrl,
                    mono = false,
                )
                OnboardingFactRow(
                    label = "Role",
                    value = "${preview.roleLabel} · ${if (preview.setupRequired) "setup required" else "ready"}",
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "TLS pin",
                        style = type.caption,
                        color = colors.inkTertiary,
                    )
                    Text(
                        text = shortFingerprint(preview.fingerprint),
                        style = type.mono,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            if (preview == null) {
                GlassButton(
                    text = "Check server",
                    onClick = {
                        callbacks.onPreviewServer()
                    },
                    loading = state.previewing,
                    size = SynaButtonSize.LARGE,
                    leadingIcon = if (state.previewing) null else androidx.compose.material.icons.Icons.Rounded.Refresh,
                )
            } else {
                GlassButton(
                    text = "Review connection",
                    onClick = callbacks.onContinueToReview,
                    size = SynaButtonSize.LARGE,
                    trailingIcon = Icons.AutoMirrored.Rounded.ArrowForward,
                )
                GlassButton(
                    text = "Check again",
                    onClick = callbacks.onPreviewServer,
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.LARGE,
                    loading = state.previewing,
                )
            }
        }
        if (preview == null && !state.canPreview) {
            Text(
                text = "Fill the server address, and the invite code when you are joining someone else's server.",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        Text(
            text = "What happens next: the app verifies the server's signed hello, records the pin, " +
                "and returns to review. Your identity key is created only when you confirm.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.md),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewStep(
    state: OnboardingFormState,
    callbacks: OnboardingCallbacks,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val preview = state.preview
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Review",
            style = type.caption,
            color = colors.inkTertiary,
        )
        Text(
            text = "Review the connection",
            style = type.display,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.xs),
        )
        Text(
            text = "This is the last step. Creating the identity is irreversible on this device, " +
                "and the server binding is recorded locally.",
            style = type.body,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.sm),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            GlassAvatar(
                initials = state.trimmedName
                    .split(Regex("\\s+"))
                    .filter { it.isNotEmpty() }
                    .let { words ->
                        when {
                            words.isEmpty() -> "?"
                            words.size == 1 -> words.first().take(2).uppercase()
                            else -> (words.first().take(1) + words.last().take(1)).uppercase()
                        }
                    },
                size = sizes.avatarLg,
                selected = true,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.trimmedName.ifBlank { "Unnamed identity" },
                    style = type.title,
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "New identity · this device only",
                    style = type.caption,
                    color = colors.inkTertiary,
                )
            }
            GlassBadge(text = "New", tone = GlassBadgeTone.ACCENT)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = spacing.md)
                .height(1.dp)
                .background(colors.hairline),
        )
        Text(
            text = "Server",
            style = type.title,
            color = colors.ink,
        )
        if (preview == null) {
            Text(
                text = "No server has been checked. Go back and check the address first.",
                style = type.bodySmall,
                color = colors.danger,
                modifier = Modifier.padding(top = spacing.sm),
            )
        } else {
            OnboardingFactRow(label = "Name", value = preview.serverName)
            OnboardingFactRow(label = "Address", value = preview.serverUrl, mono = false)
            OnboardingFactRow(
                label = "Server ID",
                value = preview.serverIdShort,
                mono = true,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Text(
                    text = "TLS fingerprint",
                    style = type.caption,
                    color = colors.inkTertiary,
                )
                PairingTrustBadge(trust = preview.trust)
            }
            Text(
                text = if (state.reviewFingerprint.isBlank()) {
                    "No fingerprint pinned"
                } else {
                    normalizeFingerprint(state.reviewFingerprint).chunked(16).joinToString("\n")
                },
                style = type.mono,
                color = colors.inkSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
            FlowRow(
                modifier = Modifier.padding(top = spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                if (state.reviewFingerprint.isNotBlank()) {
                    GlassButton(
                        text = "Copy fingerprint",
                        onClick = callbacks.onCopyFingerprint,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.SMALL,
                        leadingIcon = Icons.Rounded.ContentCopy,
                    )
                }
                GlassButton(
                    text = "Change server",
                    onClick = callbacks.onBack,
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                )
            }
        }

        if (state.hasTrustWithoutPin) {
            InlineNotice(
                title = "First-use trust",
                text = "This server has no fingerprint pinned. Verify it with the owner after connecting. " +
                    "A changed server key later will be surfaced as a warning.",
                tone = InlineNoticeTone.WARNING,
                modifier = Modifier.padding(top = spacing.md),
            )
            GlassCheckboxRow(
                label = "I accept first-use trust for this server",
                checked = state.acceptUnknownServer,
                onCheckedChange = callbacks.onAcceptUnknownChange,
                supporting = "Required before the identity can be bound to this server.",
            )
        }
        InlineNotice(
            title = "No recovery phrase",
            text = "If this device is lost or its storage is erased, this identity and its message history " +
                "are gone. Keep an encrypted device backup.",
            tone = InlineNoticeTone.WARNING,
            modifier = Modifier.padding(top = spacing.md),
        )
        InlineNotice(
            text = "The server sees identity metadata, connection times and encrypted envelopes. " +
                "It never receives message plaintext, attachment keys or your contact list.",
            tone = InlineNoticeTone.INFO,
            modifier = Modifier.padding(top = spacing.md),
        )
        GlassButton(
            text = if (state.connecting) "Connecting…" else "Create identity & connect",
            onClick = callbacks.onConnect,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            enabled = state.canConnect,
            loading = state.connecting,
            size = SynaButtonSize.LARGE,
            fullWidth = true,
            trailingIcon = if (state.connecting) null else Icons.AutoMirrored.Rounded.ArrowForward,
        )
        Text(
            text = when {
                state.preview == null -> "Go back and check the server before creating the identity."
                state.canConnect -> "Nothing is sent until you press the button."
                state.hasTrustWithoutPin -> "Accept first-use trust to continue without a pinned fingerprint."
                else -> "Check the connection details before continuing."
            },
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}
