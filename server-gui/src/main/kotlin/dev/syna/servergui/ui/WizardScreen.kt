package dev.syna.servergui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.syna.servergui.core.AppConfig
import dev.syna.servergui.core.BinaryResolution
import dev.syna.servergui.core.PlatformPaths
import dev.syna.servergui.core.ServerBinaryResolver
import dev.syna.servergui.core.ServerPhase
import dev.syna.servergui.core.ServerSnapshot
import java.nio.file.Files
import java.nio.file.LinkOption

private val stepNames = listOf(
    StringKey.WIZARD_STEP_BINARY,
    StringKey.WIZARD_STEP_NETWORK,
    StringKey.WIZARD_STEP_START,
)

@Composable
fun FirstRunWizard(
    initialConfig: AppConfig,
    snapshot: ServerSnapshot,
    resolver: ServerBinaryResolver,
    configNotice: String?,
    onPersist: (AppConfig) -> Boolean,
    onStart: (AppConfig) -> Unit,
    onStop: () -> Unit,
    recoveryBlocking: Boolean,
    recoveryFailed: Boolean,
    onAbandonRecovery: () -> Unit,
    onFinish: (AppConfig) -> Boolean,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    // Unrelated config writes (for example auto-backup status) must not erase
    // wizard fields the operator is still editing.
    var draft by remember { mutableStateOf(initialConfig) }
    var step by remember { mutableStateOf(0) }
    var refresh by remember { mutableStateOf(0) }

    val resolution = remember(draft.serverBinaryPath, refresh) {
        resolver.resolve(draft.serverBinaryPath)
    }
    val validation = draft.validate()
    val locked = snapshot.phase.isActive || recoveryBlocking
    val existingDatabase = remember(initialConfig.databasePath) {
        runCatching { PlatformPaths.resolveUserPath(initialConfig.databasePath) }.getOrNull()
            ?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
    }
    val draftDatabase = remember(draft.databasePath) {
        runCatching { PlatformPaths.resolveUserPath(draft.databasePath) }.getOrNull()
    }
    val movingAwayFromExisting = existingDatabase != null &&
        draftDatabase != existingDatabase &&
        (draftDatabase == null ||
            !Files.isRegularFile(draftDatabase, LinkOption.NOFOLLOW_LINKS))

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(SynaColors.Background, SynaColors.BackgroundDeep),
                ),
            )
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 42.dp, vertical = 28.dp),
    ) {
        WizardHeader(step)
        Spacer(Modifier.height(24.dp))

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                if (configNotice != null) {
                    Row(verticalAlignment = Alignment.Top) {
                        Notice(
                            message = configNotice,
                            color = SynaColors.Gold,
                            title = strings[StringKey.NOTICE_CONFIGURATION],
                            modifier = Modifier.weight(1f),
                            liveRegion = true,
                        )
                        Spacer(Modifier.width(6.dp))
                        GhostButton(
                            text = strings[StringKey.BUTTON_DISMISS],
                            onClick = onDismissNotice,
                            modifier = Modifier.semantics {
                                contentDescription = strings[StringKey.ACTION_DISMISS_CONFIG_DESC]
                            },
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                }

                SynaCard(Modifier.fillMaxWidth(), padding = 30.dp) {
                    if (locked) {
                        Notice(
                            message = strings[StringKey.WIZARD_SERVER_ACTIVE_MESSAGE],
                            color = SynaColors.Gold,
                            title = strings[StringKey.WIZARD_SERVER_RUNNING_TITLE],
                        )
                        if (recoveryFailed) {
                            Spacer(Modifier.height(8.dp))
                            GhostButton(
                                text = strings[StringKey.BUTTON_ABANDON_RECOVERY],
                                onClick = onAbandonRecovery,
                            )
                        }
                        Spacer(Modifier.height(18.dp))
                    }

                    when (step) {
                        0 -> WizardStepBinary(
                            draft = draft,
                            locked = locked,
                            resolution = resolution,
                            onDraftChange = { draft = it },
                            onRefresh = { refresh += 1 },
                        )
                        1 -> WizardStepNetwork(
                            draft = draft,
                            locked = locked,
                            validation = validation,
                            onDraftChange = { draft = it },
                        )
                        else -> WizardStepStart(
                            draft = draft,
                            snapshot = snapshot,
                            resolution = resolution,
                            existingDatabase = existingDatabase,
                            movingAwayFromExisting = movingAwayFromExisting,
                            onStart = {
                                val candidate = draft.normalized()
                                draft = candidate
                                if (onPersist(candidate)) {
                                    onStart(candidate)
                                }
                            },
                            onStop = onStop,
                        )
                    }

                    Spacer(Modifier.height(24.dp))
                    HorizontalDivider(color = SynaColors.Border)
                    Spacer(Modifier.height(16.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (step > 0) {
                            SecondaryButton(
                                strings[StringKey.BUTTON_BACK],
                                onClick = { step -= 1 },
                            )
                        }
                        Spacer(Modifier.weight(1f))

                        when (step) {
                            0 -> {
                                PrimaryButton(
                                    text = strings[StringKey.BUTTON_CONTINUE],
                                    enabled = resolution.isFound,
                                    onClick = {
                                        val normalized = draft.normalized()
                                        draft = normalized
                                        onPersist(normalized)
                                        step = 1
                                    },
                                )
                            }
                            1 -> {
                                PrimaryButton(
                                    text = strings[StringKey.BUTTON_CONTINUE],
                                    enabled = validation == null,
                                    onClick = {
                                        val normalized = draft.normalized()
                                        draft = normalized
                                        onPersist(normalized)
                                        step = 2
                                    },
                                )
                            }
                            else -> {
                                PrimaryButton(
                                    text = strings[StringKey.BUTTON_FINISH_SETUP],
                                    enabled = !movingAwayFromExisting,
                                    onClick = {
                                        onFinish(draft.normalized().copy(wizardCompleted = true))
                                    },
                                )
                            }
                        }
                    }

                    if (step == 0 && !resolution.isFound) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            strings[StringKey.WIZARD_BINARY_REQUIRED],
                            color = SynaColors.CoralBright,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (step == 1 && validation != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            strings[StringKey.WIZARD_FIX_VALUES],
                            color = SynaColors.CoralBright,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    strings[StringKey.WIZARD_FOOTER],
                    color = SynaColors.Faint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun WizardHeader(step: Int) {
    val strings = LocalUiStrings.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        SynaMark(38.dp)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(
                text = "SYNA",
                color = SynaColors.Text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 3.sp,
            )
            Text(
                text = strings[StringKey.BRAND_SERVER_SETUP],
                color = SynaColors.Faint,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Spacer(Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = strings.format(StringKey.WIZARD_STEP_OF, step + 1, stepNames.size),
                color = SynaColors.Text,
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = strings[stepNames[step]],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    Spacer(Modifier.height(18.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(3) { index ->
            Box(
                Modifier
                    .weight(1f)
                    .height(3.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (index <= step) SynaColors.Coral else SynaColors.Border),
            )
        }
    }
}

@Composable
private fun WizardStepBinary(
    draft: AppConfig,
    locked: Boolean,
    resolution: BinaryResolution,
    onDraftChange: (AppConfig) -> Unit,
    onRefresh: () -> Unit,
) {
    val strings = LocalUiStrings.current
    SectionLabel(strings[StringKey.WIZARD_STEP1_LABEL], heading = true)
    Spacer(Modifier.height(8.dp))
    Text(
        strings[StringKey.WIZARD_STEP1_TITLE],
        modifier = Modifier.headingSemantics(),
        color = SynaColors.Text,
        style = MaterialTheme.typography.headlineMedium,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        strings[StringKey.WIZARD_STEP1_DESC],
        color = SynaColors.Muted,
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(18.dp))

    SynaTextField(
        value = draft.serverBinaryPath,
        onValueChange = { onDraftChange(draft.copy(serverBinaryPath = it)) },
        label = strings[StringKey.SETTINGS_BINARY_LABEL],
        enabled = !locked,
        mono = true,
        supportingText = strings[StringKey.WIZARD_BINARY_SUPPORT],
    )
    Spacer(Modifier.height(18.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(strings[StringKey.SECTION_DETECTION_ORDER])
        Spacer(Modifier.weight(1f))
        GhostButton(strings[StringKey.BUTTON_RE_CHECK], onClick = onRefresh)
    }
    Spacer(Modifier.height(10.dp))
    BinaryDetectionPanel(resolution)
}

@Composable
private fun WizardStepNetwork(
    draft: AppConfig,
    locked: Boolean,
    validation: String?,
    onDraftChange: (AppConfig) -> Unit,
) {
    val strings = LocalUiStrings.current
    SectionLabel(strings[StringKey.WIZARD_STEP2_LABEL], heading = true)
    Spacer(Modifier.height(8.dp))
    Text(
        strings[StringKey.WIZARD_STEP2_TITLE],
        modifier = Modifier.headingSemantics(),
        color = SynaColors.Text,
        style = MaterialTheme.typography.headlineMedium,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        strings[StringKey.WIZARD_STEP2_DESC],
        color = SynaColors.Muted,
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(18.dp))

    SynaTextField(
        value = draft.storageRoot,
        onValueChange = { onDraftChange(draft.withStorageRoot(it)) },
        label = strings[StringKey.SETTINGS_DATA_ROOT_LABEL],
        enabled = !locked,
        mono = true,
        supportingText = strings[StringKey.WIZARD_DATA_ROOT_SUPPORT],
        isError = validation?.contains("data root") == true,
    )
    Spacer(Modifier.height(14.dp))

    if (draft.storageRoot.isNotBlank()) {
        Notice(
            message = strings.format(
                StringKey.SETTINGS_DATA_ROOT_PATHS,
                draft.storageRoot.trim(),
            ),
            color = SynaColors.Blue,
            title = strings[StringKey.SETTINGS_DATA_ROOT_LABEL],
        )
        Spacer(Modifier.height(6.dp))
        GhostButton(
            text = strings[StringKey.BUTTON_USE_SEPARATE_PATHS],
            onClick = { onDraftChange(draft.copy(storageRoot = "")) },
            enabled = !locked,
        )
        Spacer(Modifier.height(14.dp))
    } else {
        SynaTextField(
            value = draft.databasePath,
            onValueChange = { onDraftChange(draft.copy(databasePath = it)) },
            label = strings[StringKey.SETTINGS_DATABASE_LABEL],
            enabled = !locked,
            mono = true,
            supportingText = strings[StringKey.SETTINGS_DATABASE_SUPPORT],
            isError = validation?.contains("database") == true,
        )
        Spacer(Modifier.height(14.dp))
        SynaTextField(
            value = draft.blobDirectory,
            onValueChange = { onDraftChange(draft.copy(blobDirectory = it)) },
            label = strings[StringKey.SETTINGS_BLOB_LABEL],
            enabled = !locked,
            mono = true,
            supportingText = strings[StringKey.WIZARD_BLOB_SUPPORT],
            isError = validation?.contains("blob") == true,
        )
        Spacer(Modifier.height(14.dp))
        SynaTextField(
            value = draft.avatarDirectory,
            onValueChange = { onDraftChange(draft.copy(avatarDirectory = it)) },
            label = strings[StringKey.SETTINGS_AVATAR_LABEL],
            enabled = !locked,
            mono = true,
            supportingText = strings[StringKey.WIZARD_AVATAR_SUPPORT],
            isError = validation?.contains("avatar") == true,
        )
        Spacer(Modifier.height(14.dp))
    }

    SynaTextField(
        value = draft.bindAddress,
        onValueChange = { onDraftChange(draft.copy(bindAddress = it)) },
        label = strings[StringKey.SETTINGS_BIND_LABEL],
        enabled = !locked,
        mono = true,
        supportingText = strings[StringKey.WIZARD_BIND_SUPPORT],
        isError = validation?.contains("bind") == true || validation?.contains("port") == true,
    )
    Spacer(Modifier.height(14.dp))
    SynaTextField(
        value = draft.advertisedUrl,
        onValueChange = { onDraftChange(draft.copy(advertisedUrl = it)) },
        label = strings[StringKey.SETTINGS_URL_LABEL],
        enabled = !locked,
        mono = true,
        supportingText = strings[StringKey.SETTINGS_URL_SUPPORT],
        isError = validation?.contains("advertised") == true,
    )
    Spacer(Modifier.height(14.dp))
    ServerReachabilityNotice(draft.bindAddress, draft.advertisedUrl, draft.tlsEnabled)

    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                strings[StringKey.TLS_TITLE],
                color = SynaColors.Text,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                strings[StringKey.WIZARD_TLS_DESC],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = draft.tlsEnabled,
            onCheckedChange = { onDraftChange(draft.copy(tlsEnabled = it)) },
            enabled = !locked,
            modifier = Modifier.semantics {
                contentDescription = strings[StringKey.ACTION_ENABLE_TLS_DESC]
            },
        )
    }
    if (draft.tlsEnabled && draft.storageRoot.isBlank()) {
        Spacer(Modifier.height(12.dp))
        SynaTextField(
            value = draft.tlsDirectory,
            onValueChange = { onDraftChange(draft.copy(tlsDirectory = it)) },
            label = strings[StringKey.SETTINGS_TLS_DIR_LABEL],
            enabled = !locked,
            mono = true,
            supportingText = strings[StringKey.WIZARD_TLS_DIR_SUPPORT],
            isError = validation?.contains("TLS") == true,
        )
    }

    Spacer(Modifier.height(14.dp))
    Notice(
        message = if (draft.tlsEnabled) {
            strings[StringKey.WIZARD_TLS_NOTICE]
        } else {
            strings[StringKey.WIZARD_TLS_DISABLED_NOTICE]
        },
        color = if (draft.tlsEnabled) SynaColors.Blue else SynaColors.CoralBright,
        title = if (draft.tlsEnabled) {
            strings[StringKey.WIZARD_TLS_NOTICE_TITLE]
        } else {
            strings[StringKey.WIZARD_TLS_DISABLED_TITLE]
        },
    )

    if (validation != null) {
        Spacer(Modifier.height(14.dp))
        Notice(
            validation,
            SynaColors.CoralBright,
            title = strings[StringKey.SETTINGS_CHECK_VALUES],
        )
    }
}

@Composable
private fun WizardStepStart(
    draft: AppConfig,
    snapshot: ServerSnapshot,
    resolution: BinaryResolution,
    existingDatabase: java.nio.file.Path?,
    movingAwayFromExisting: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val strings = LocalUiStrings.current
    SectionLabel(strings[StringKey.WIZARD_STEP3_LABEL], heading = true)
    Spacer(Modifier.height(8.dp))
    Text(
        strings[StringKey.WIZARD_STEP3_TITLE],
        modifier = Modifier.headingSemantics(),
        color = SynaColors.Text,
        style = MaterialTheme.typography.headlineMedium,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        strings[StringKey.WIZARD_STEP3_DESC],
        color = SynaColors.Muted,
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(18.dp))

    val summaryShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(summaryShape)
            .background(SynaColors.Background)
            .border(1.dp, SynaColors.Border, summaryShape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        DetailRow(
            strings[StringKey.LABEL_BINARY],
            resolution.found?.displayPath ?: strings[StringKey.VALUE_NOT_FOUND],
            mono = true,
            valueColor = if (resolution.isFound) SynaColors.Text else SynaColors.CoralBright,
        )
        DetailRow(strings[StringKey.LABEL_DATABASE], draft.databasePath, mono = true)
        DetailRow(strings[StringKey.LABEL_BLOBS], draft.blobDirectory, mono = true)
        DetailRow(strings[StringKey.LABEL_AVATARS], draft.avatarDirectory, mono = true)
        DetailRow(strings[StringKey.LABEL_BIND], draft.bindAddress, mono = true)
        DetailRow(
            strings[StringKey.LABEL_TLS],
            if (draft.tlsEnabled) {
                strings[StringKey.WIZARD_TLS_SUMMARY_ENABLED]
            } else {
                strings[StringKey.TLS_DISABLED]
            },
        )
    }

    if (movingAwayFromExisting && existingDatabase != null) {
        Spacer(Modifier.height(14.dp))
        Notice(
            message = strings.format(
                StringKey.WIZARD_EXISTING_DATA_MOVED,
                existingDatabase.toString(),
            ),
            color = SynaColors.Gold,
            title = strings[StringKey.SECTION_DATA_MIGRATION],
            liveRegion = true,
        )
    }

    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusPill(snapshot.phase)
        Spacer(Modifier.width(12.dp))
        Text(
            text = when (snapshot.phase) {
                ServerPhase.STOPPED -> strings[StringKey.WIZARD_STATUS_STOPPED]
                ServerPhase.STARTING -> strings[StringKey.WIZARD_STATUS_STARTING]
                ServerPhase.RUNNING -> strings[StringKey.WIZARD_STATUS_RUNNING]
                ServerPhase.STOPPING -> strings[StringKey.WIZARD_STATUS_STOPPING]
                ServerPhase.FAULT -> strings[StringKey.WIZARD_STATUS_FAULT]
            },
            modifier = Modifier.politeLiveRegion(),
            color = SynaColors.Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.weight(1f))

        when (snapshot.phase) {
            ServerPhase.STOPPED, ServerPhase.FAULT -> {
                PrimaryButton(
                    text = strings[StringKey.BUTTON_START_SERVER],
                    enabled = !movingAwayFromExisting,
                    onClick = onStart,
                )
            }
            ServerPhase.STARTING, ServerPhase.RUNNING -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (snapshot.phase == ServerPhase.STARTING) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(16.dp).height(16.dp),
                            strokeWidth = 2.dp,
                            color = SynaColors.Gold,
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    SecondaryButton(strings[StringKey.WIZARD_STOP_SERVER], onClick = onStop)
                }
            }
            ServerPhase.STOPPING -> {
                SecondaryButton(
                    strings[StringKey.BUTTON_STOPPING],
                    onClick = {},
                    enabled = false,
                )
            }
        }
    }

    if (snapshot.phase == ServerPhase.FAULT && snapshot.error != null) {
        Spacer(Modifier.height(12.dp))
        Notice(
            message = snapshot.error,
            color = SynaColors.CoralBright,
            title = strings[StringKey.NOTICE_PROCESS_ERROR],
            liveRegion = true,
        )
    }

    Spacer(Modifier.height(18.dp))
    HorizontalDivider(color = SynaColors.Border)
    Spacer(Modifier.height(18.dp))
    PairingPanel(snapshot, card = false, advertisedUrl = draft.advertisedUrl)
}
