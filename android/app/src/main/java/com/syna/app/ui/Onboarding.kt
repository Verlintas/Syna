package com.syna.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBackIos
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.syna.app.ui.rememberSynaQrScanner
import com.syna.app.data.PatternStyle
import com.syna.app.data.ServerJoinPreview
import com.syna.app.data.SetupLink
import com.syna.app.data.UiSnapshot
import com.syna.app.data.parseSetupLink
import kotlinx.coroutines.launch

private const val STEP_WELCOME = 0
private const val STEP_NAME = 1
private const val STEP_SERVER = 2

@Composable
fun OnboardingScreen(
    snapshot: UiSnapshot,
    onCreateIdentity: (String) -> Unit,
    onPreviewServer: suspend (String, String?, Boolean) -> ServerJoinPreview,
    onConnectServer: (String, String, Boolean, String?, String?, Boolean, String?) -> Unit,
) {
    val state = snapshot.state
    var step by rememberSaveable {
        mutableIntStateOf(if (state.identity != null) STEP_SERVER else STEP_WELCOME)
    }
    var displayName by rememberSaveable { mutableStateOf("") }
    var serverUrl by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var setupMode by rememberSaveable { mutableStateOf(true) }
    var scannedFingerprint by rememberSaveable { mutableStateOf<String?>(null) }
    var scannedInviteId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(state.identity != null) {
        if (state.identity != null && step == STEP_NAME) step = STEP_SERVER
    }

    SynaBackdrop(pattern = state.settings.pattern) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.height(48.dp),
            ) {
                if (step == STEP_NAME) {
                    HeaderIconButton(
                        icon = Icons.AutoMirrored.Outlined.ArrowBackIos,
                        contentDescription = "Back",
                        onClick = { step = STEP_WELCOME },
                    )
                } else {
                    BrandMark(size = 30.dp)
                    Spacer(Modifier.width(9.dp))
                    Text(
                        text = "Syna",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Spacer(Modifier.weight(1f))
                StepIndicator(step)
            }
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    if (targetState > initialState) {
                        (slideInHorizontally { it / 6 } + fadeIn()) togetherWith
                            (slideOutHorizontally { -it / 8 } + fadeOut())
                    } else {
                        (slideInHorizontally { -it / 6 } + fadeIn()) togetherWith
                            (slideOutHorizontally { it / 8 } + fadeOut())
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
                label = "onboarding-step",
            ) { currentStep ->
                when (currentStep) {
                    STEP_WELCOME -> WelcomeStep(onContinue = { step = STEP_NAME })
                    STEP_NAME -> NameStep(
                        name = displayName,
                        onNameChange = { displayName = it.take(50) },
                        busy = snapshot.busy,
                        error = snapshot.error,
                        onContinue = { onCreateIdentity(displayName) },
                    )
                    else -> ServerStep(
                        snapshot = snapshot,
                        serverUrl = serverUrl,
                        onServerUrlChange = {
                            serverUrl = it
                            scannedInviteId = null
                        },
                        code = code,
                        onCodeChange = {
                            code = it.trim().take(64)
                            scannedInviteId = null
                        },
                        setupMode = setupMode,
                        onModeChange = {
                            setupMode = it
                            scannedInviteId = null
                        },
                        scannedFingerprint = scannedFingerprint,
                        onScan = { link ->
                            serverUrl = link.serverUrl
                            code = link.code
                            setupMode = link.setupMode
                            scannedFingerprint = link.tlsFingerprint
                            scannedInviteId = link.inviteId
                        },
                        busy = snapshot.busy,
                        error = snapshot.error,
                        onPreview = onPreviewServer,
                        onConnect = { acceptUnknownTls, verified ->
                            onConnectServer(
                                serverUrl,
                                code,
                                setupMode,
                                verified?.tlsFingerprintHex?.takeIf { it.isNotBlank() }
                                    ?: scannedFingerprint,
                                scannedInviteId,
                                acceptUnknownTls,
                                verified?.serverIdHex,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun StepIndicator(step: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.a11yLabel("Step ${step + 1} of 3"),
    ) {
        repeat(3) { index ->
            Box(
                modifier = Modifier
                    .height(4.dp)
                    .width(if (index == step) 22.dp else 12.dp)
                    .background(
                        if (index == step) {
                            LocalSynaVisuals.current.accent
                        } else {
                            LocalSynaVisuals.current.outline
                        },
                        RoundedCornerShape(50),
                    ),
            )
        }
    }
}

@Composable
private fun WelcomeStep(onContinue: () -> Unit) {
    val visuals = LocalSynaVisuals.current
    Column(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState()),
    ) {
        Spacer(Modifier.height(34.dp))
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(150.dp)
                    .background(
                        androidx.compose.ui.graphics.Brush.radialGradient(
                            listOf(visuals.accent.copy(alpha = 0.16f), Color.Transparent),
                        ),
                        CircleShape,
                    ),
            )
            BrandMark(size = 86.dp)
        }
        Spacer(Modifier.height(30.dp))
        Text(
            text = buildAnnotatedString {
                append("A private place\nfor ")
                withStyle(SpanStyle(color = visuals.accent)) { append("your people.") }
            },
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.headingSemantics(),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Syna is a self-hosted messenger built on your own server. " +
                "Your identity is a key, not an account.",
            style = MaterialTheme.typography.bodyLarge,
            color = visuals.mutedText,
        )
        Spacer(Modifier.height(26.dp))
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = visuals.surface,
            border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                WelcomePoint(
                    icon = Icons.Outlined.Lock,
                    title = "No accounts",
                    body = "No phone number, email, or password.",
                )
                WelcomePoint(
                    icon = Icons.Outlined.Shield,
                    title = "End-to-end encrypted",
                    body = "Messages and keys stay on your devices.",
                )
                WelcomePoint(
                    icon = Icons.Outlined.Lock,
                    title = "No recovery",
                    body = "No cloud backup and no device sync in v1.",
                )
                WelcomePoint(
                    icon = Icons.Outlined.Public,
                    title = "Self-host for strongest trust",
                    body = "Run your own server so no third-party operator sees metadata.",
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    Spacer(Modifier.height(10.dp))
    SynaPrimaryButton(
        text = "Create my identity",
        onClick = onContinue,
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text = "If you lose this device, this identity is gone. That is the cost of no recovery.",
        style = MaterialTheme.typography.labelSmall,
        color = visuals.mutedText,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun WelcomePoint(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(visuals.accent.copy(alpha = 0.12f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = visuals.accent, modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodySmall, color = visuals.mutedText)
        }
    }
}

@Composable
private fun NameStep(
    name: String,
    onNameChange: (String) -> Unit,
    busy: Boolean,
    error: String?,
    onContinue: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val visuals = LocalSynaVisuals.current
    val canContinue = name.trim().isNotEmpty() && !busy
    Column(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState()),
    ) {
        Spacer(Modifier.height(36.dp))
        Text(
            text = "Choose a name",
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.headingSemantics(),
        )
        Spacer(Modifier.height(9.dp))
        Text(
            text = "This is how contacts and your server see you. Names are server-visible metadata in v1.",
            style = MaterialTheme.typography.bodyLarge,
            color = visuals.mutedText,
        )
        Spacer(Modifier.height(28.dp))
        SynaField(
            value = name,
            onValueChange = onNameChange,
            label = "Display name",
            placeholder = "Mei Chen",
            supporting = "${name.length} / 50",
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = {
                focus.clearFocus()
                if (canContinue) onContinue()
            }),
        )
        Spacer(Modifier.height(18.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = visuals.surface,
            border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Shield,
                    contentDescription = null,
                    tint = visuals.accent,
                    modifier = Modifier.size(21.dp),
                )
                Spacer(Modifier.width(11.dp))
                Column {
                    Text("Server-visible metadata", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Message contents and contacts are not visible to the server.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    AnimatedVisibility(visible = error != null) {
        Column {
            Spacer(Modifier.height(8.dp))
            InlineNotice(text = error.orEmpty(), tone = NoticeTone.ERROR)
        }
    }
    Spacer(Modifier.height(10.dp))
    SynaPrimaryButton(
        text = "Continue",
        onClick = {
            focus.clearFocus()
            onContinue()
        },
        enabled = canContinue,
        busy = busy,
    )
    Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ServerStep(
    snapshot: UiSnapshot,
    serverUrl: String,
    onServerUrlChange: (String) -> Unit,
    code: String,
    onCodeChange: (String) -> Unit,
    setupMode: Boolean,
    onModeChange: (Boolean) -> Unit,
    scannedFingerprint: String?,
    onScan: (SetupLink) -> Unit,
    busy: Boolean,
    error: String?,
    onPreview: suspend (String, String?, Boolean) -> ServerJoinPreview,
    onConnect: (Boolean, ServerJoinPreview?) -> Unit,
) {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scanner = rememberSynaQrScanner { raw ->
        parseSetupLink(raw)?.let(onScan)
    }
    val visuals = LocalSynaVisuals.current
    var acceptUnknownTls by rememberSaveable { mutableStateOf(false) }
    fun acceptPastedSetupLink(raw: String): Boolean {
        val link = parseSetupLink(raw) ?: return false
        onScan(link)
        return true
    }
    var preview by remember { mutableStateOf<ServerJoinPreview?>(null) }
    var previewBusy by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    val https = serverUrl.trim().lowercase().startsWith("https://")
    val needsFirstUseConfirmation = https && scannedFingerprint == null && serverUrl.isNotBlank()
    val canConnect = serverUrl.isNotBlank() && code.length >= 6 && !busy &&
        !previewBusy && (!needsFirstUseConfirmation || acceptUnknownTls)
    val requestPreview = {
        focus.clearFocus()
        previewError = null
        previewBusy = true
        scope.launch {
            runCatching {
                onPreview(serverUrl, scannedFingerprint, acceptUnknownTls)
            }.onSuccess { preview = it }
                .onFailure {
                    previewError = it.message?.takeIf(String::isNotBlank)
                        ?: "Could not verify this server."
                }
            previewBusy = false
        }
        Unit
    }
    val plainHttp = serverUrl.isNotBlank() && !https
    Column(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState()),
    ) {
        Spacer(Modifier.height(36.dp))
        Text(
            text = "Connect your server",
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.headingSemantics(),
        )
        Spacer(Modifier.height(9.dp))
        Text(
            text = "Syna is self-hosted. Enter the relay you trust. Messages stay end-to-end " +
                "encrypted even though they pass through it.",
            style = MaterialTheme.typography.bodyLarge,
            color = visuals.mutedText,
        )
        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Setup link",
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
            )
            Spacer(Modifier.weight(1f))
            Surface(
                shape = RoundedCornerShape(50),
                color = visuals.accent.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, visuals.accent.copy(alpha = 0.32f)),
                modifier = Modifier.clickable(onClick = scanner::launch),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.QrCode2,
                        contentDescription = null,
                        tint = visuals.accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "Scan QR",
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.accent,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = visuals.surface,
            border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ModeOption(
                    text = "Owner setup",
                    selected = setupMode,
                    onClick = { onModeChange(true) },
                    modifier = Modifier.weight(1f),
                )
                ModeOption(
                    text = "Invite",
                    selected = !setupMode,
                    onClick = { onModeChange(false) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        SynaField(
            value = serverUrl,
            onValueChange = { value ->
                if (!acceptPastedSetupLink(value)) onServerUrlChange(value)
            },
            label = "Server address",
            placeholder = "https://192.168.1.20:8443",
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                imeAction = ImeAction.Next,
            ),
        )
        Spacer(Modifier.height(14.dp))
        SynaField(
            value = code,
            onValueChange = { value ->
                if (!acceptPastedSetupLink(value)) onCodeChange(value)
            },
            label = if (setupMode) "Setup code" else "Invite code",
            placeholder = if (setupMode) "Code from the server window" else "Single-use invite code",
            supporting = if (setupMode) {
                "Printed once when the server starts for the first time."
            } else {
                "Ask the server owner for a single-use invite code."
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = {
                if (canConnect) requestPreview()
            }),
        )
        if (scannedFingerprint != null) {
            Spacer(Modifier.height(12.dp))
            InlineNotice(
                text = "TLS fingerprint supplied by the scanned link and pinned before connecting.",
                tone = NoticeTone.NEUTRAL,
            )
        }
        if (needsFirstUseConfirmation) {
            Spacer(Modifier.height(12.dp))
            InlineNotice(
                text = "No TLS fingerprint was scanned. The first HTTPS connection will trust " +
                    "whatever certificate the server presents. Scan the server QR instead if you can.",
                tone = NoticeTone.WARNING,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = acceptUnknownTls,
                    onCheckedChange = { acceptUnknownTls = it },
                    modifier = Modifier.a11yLabel("Trust this server certificate on first use"),
                )
                Text(
                    "Trust this server certificate on first use",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.danger,
                )
            }
        }
        if (plainHttp) {
            Spacer(Modifier.height(14.dp))
            InlineNotice(
                text = "This development server uses plain HTTP. TLS, the signed server hello, " +
                    "and certificate pinning are not active on this connection. Use it only on a " +
                    "network you trust.",
                tone = NoticeTone.WARNING,
            )
        }
        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = visuals.surface,
            border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                InitialAvatar(
                    name = snapshot.identityName.ifBlank { "You" },
                    seed = snapshot.identityHex,
                    size = 38.dp,
                )
                Spacer(Modifier.width(11.dp))
                Column {
                    Text(
                        text = "Signing in as ${snapshot.identityName.ifBlank { "You" }}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Authentication uses your identity key. No password is sent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                }
            }
        }
        AnimatedVisibility(visible = error != null || previewError != null) {
            Column {
                Spacer(Modifier.height(14.dp))
                InlineNotice(
                    text = previewError ?: error.orEmpty(),
                    tone = NoticeTone.ERROR,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
    }
    SynaPrimaryButton(
        text = "Review server",
        onClick = requestPreview,
        enabled = canConnect,
        busy = busy || previewBusy,
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text = "No email. No phone number. No recovery. Keep this device safe.",
        style = MaterialTheme.typography.labelSmall,
        color = visuals.mutedText,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(6.dp))
    }
    preview?.let { verified ->
        ServerJoinPreviewDialog(
            preview = verified,
            setupMode = setupMode,
            onDismiss = { preview = null },
            onConfirm = {
                preview = null
                onConnect(acceptUnknownTls, verified)
            },
        )
    }
}

@Composable
private fun ModeOption(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        modifier = modifier.selectable(
            selected = selected,
            role = Role.RadioButton,
            onClick = onClick,
        ),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) visuals.raised else Color.Transparent,
        border = if (selected) {
            BorderStroke(1.dp, visuals.outline.copy(alpha = 0.7f))
        } else {
            null
        },
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(vertical = 9.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onSurface else visuals.mutedText,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}
