package dev.syna.servergui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.syna.servergui.core.AppConfig
import dev.syna.servergui.core.AutoBackupSkipReason
import dev.syna.servergui.core.AutoBackupStatus
import dev.syna.servergui.core.BackupInspection
import dev.syna.servergui.core.BackupResult
import dev.syna.servergui.core.BackupSchedule
import dev.syna.servergui.core.PlatformPaths
import dev.syna.servergui.core.RestoreProgress
import dev.syna.servergui.core.RestoreResult
import dev.syna.servergui.core.RestoreStage
import dev.syna.servergui.core.autoBackupLastRunAt
import dev.syna.servergui.core.autoBackupNextRunAt
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import javax.swing.JFileChooser

sealed interface BackupUiState {
    data object Idle : BackupUiState
    data object Running : BackupUiState
    data class Finished(val result: BackupResult) : BackupUiState
}

sealed interface RestoreUiState {
    data object Idle : RestoreUiState
    data object Verifying : RestoreUiState
    data class Ready(val inspection: BackupInspection) : RestoreUiState
    data object Running : RestoreUiState
    data class Finished(val result: RestoreResult) : RestoreUiState
}

/** Native directory chooser used by the Overview backup action. */
object BackupDirectoryChooser {
    fun chooseParent(
        initialDirectory: Path?,
        title: String,
        approveText: String,
    ): Path? {
        val chooser = JFileChooser()
        chooser.dialogTitle = title
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        chooser.isAcceptAllFileFilterUsed = false
        chooser.approveButtonText = approveText
        if (initialDirectory != null && Files.isDirectory(initialDirectory)) {
            chooser.currentDirectory = initialDirectory.toFile()
        }
        val option = chooser.showDialog(null, approveText)
        return if (option == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile?.toPath()?.toAbsolutePath()?.normalize()
        } else {
            null
        }
    }
}

/** Native file chooser for the backup passphrase file. */
object BackupPassphraseChooser {
    fun choose(initialDirectory: Path?, title: String, approveText: String): Path? {
        val chooser = JFileChooser()
        chooser.dialogTitle = title
        chooser.fileSelectionMode = JFileChooser.FILES_ONLY
        chooser.isAcceptAllFileFilterUsed = true
        chooser.approveButtonText = approveText
        if (initialDirectory != null && Files.isDirectory(initialDirectory)) {
            chooser.currentDirectory = initialDirectory.toFile()
        }
        val option = chooser.showDialog(null, approveText)
        return if (option == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile?.toPath()?.toAbsolutePath()?.normalize()
        } else {
            null
        }
    }
}

/** Native folder chooser used by the Overview restore action. */
object RestoreDirectoryChooser {
    fun chooseBackup(
        initialDirectory: Path?,
        title: String,
        approveText: String,
    ): Path? {
        val chooser = JFileChooser()
        chooser.dialogTitle = title
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        chooser.isAcceptAllFileFilterUsed = false
        chooser.approveButtonText = approveText
        if (initialDirectory != null && Files.isDirectory(initialDirectory)) {
            chooser.currentDirectory = initialDirectory.toFile()
        }
        val option = chooser.showDialog(null, approveText)
        return if (option == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile?.toPath()?.toAbsolutePath()?.normalize()
        } else {
            null
        }
    }
}

@Composable
fun BackupCard(
    state: BackupUiState,
    restoreState: RestoreUiState,
    restoreProgress: RestoreProgress?,
    config: AppConfig,
    autoStatus: AutoBackupStatus,
    binaryAvailable: Boolean,
    operationRunning: Boolean,
    tlsEnabled: Boolean,
    serverActive: Boolean,
    relayRunning: Boolean,
    onBackupNow: () -> Unit,
    onSaveAutoBackup: (AppConfig) -> Boolean,
    onRestore: () -> Unit,
    onConfirmRestore: () -> Unit,
    onDismissRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    val running = state is BackupUiState.Running
    val restoreBusy = restoreState is RestoreUiState.Verifying || restoreState is RestoreUiState.Running
    val autoRunning = autoStatus.running
    val dataOperationBusy = running || restoreBusy || autoRunning || operationRunning

    SynaCard(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(strings[StringKey.BACKUP_SECTION], heading = true)
            Spacer(Modifier.weight(1f))
            Tag(
                text = if (tlsEnabled) {
                    strings[StringKey.BACKUP_TAG_KEYS]
                } else {
                    strings[StringKey.BACKUP_TAG_DATA]
                },
                color = SynaColors.Gold,
                dot = false,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            strings[StringKey.BACKUP_DESCRIPTION],
            color = SynaColors.Text,
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            strings[StringKey.BACKUP_WARNING],
            color = SynaColors.Gold,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            strings[StringKey.BACKUP_ENCRYPTED_NOTE],
            color = SynaColors.Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(14.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PrimaryButton(
                text = when {
                    running -> strings[StringKey.BUTTON_BACKING_UP]
                    autoRunning -> strings[StringKey.BUTTON_AUTO_BACKUP_RUNNING]
                    else -> strings[StringKey.BUTTON_BACKUP_NOW]
                },
                onClick = onBackupNow,
                enabled = binaryAvailable && !dataOperationBusy,
            )
            SecondaryButton(
                text = if (restoreState is RestoreUiState.Ready) {
                    strings[StringKey.BUTTON_CHOOSE_ANOTHER]
                } else {
                    strings[StringKey.BUTTON_RESTORE]
                },
                onClick = onRestore,
                enabled = !dataOperationBusy,
                modifier = Modifier.semantics {
                    contentDescription = if (restoreState is RestoreUiState.Ready) {
                        strings[StringKey.ACTION_CHOOSE_ANOTHER_BACKUP_DESC]
                    } else {
                        strings[StringKey.ACTION_RESTORE_FROM_BACKUP_DESC]
                    }
                },
            )
            Text(
                strings[StringKey.BACKUP_FOLDER_EXPLAINER],
                modifier = Modifier.weight(1f),
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (!binaryAvailable) {
            Spacer(Modifier.height(10.dp))
            Text(
                strings[StringKey.BACKUP_BINARY_REQUIRED],
                color = SynaColors.CoralBright,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        when (state) {
            BackupUiState.Idle -> Unit

            BackupUiState.Running -> {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.mergedPoliteLiveRegion(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = SynaColors.Gold,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        strings[StringKey.BACKUP_RESULT_RUNNING],
                        color = SynaColors.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            is BackupUiState.Finished -> {
                val result = state.result
                Spacer(Modifier.height(12.dp))
                Notice(
                    message = backupResultMessage(strings, result),
                    color = if (result.success) SynaColors.Green else SynaColors.CoralBright,
                    title = if (result.success) {
                        strings[StringKey.BACKUP_COMPLETE]
                    } else {
                        strings[StringKey.BACKUP_FAILED]
                    },
                    liveRegion = true,
                )
                if (result.success && result.destination != null) {
                    Spacer(Modifier.height(6.dp))
                    DetailRow(
                        label = strings[StringKey.BACKUP_FOLDER],
                        value = result.destination.toString(),
                        copyValue = result.destination.toString(),
                        mono = true,
                    )
                }
                if (result.output.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    SectionLabel(strings[StringKey.SECTION_SERVER_OUTPUT], heading = true)
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer {
                        Text(
                            text = outputPreview(result.output),
                            color = SynaColors.Muted,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = MonoFont,
                        )
                    }
                }
            }
        }

        AutomaticBackupSection(
            config = config,
            status = autoStatus,
            relayRunning = relayRunning,
            binaryAvailable = binaryAvailable,
            onSave = onSaveAutoBackup,
        )

        RestoreSection(
            state = restoreState,
            progress = restoreProgress,
            serverActive = serverActive,
            blocked = running || autoRunning || operationRunning,
            onConfirmRestore = onConfirmRestore,
            onDismiss = onDismissRestore,
        )
    }
}

private data class AutoBackupDraft(
    val enabled: Boolean,
    val destination: String,
    val intervalHours: Int,
    val retention: Int,
    val passphraseFile: String,
) {
    companion object {
        fun from(config: AppConfig): AutoBackupDraft = AutoBackupDraft(
            enabled = config.autoBackupEnabled,
            destination = config.autoBackupDestination,
            intervalHours = config.autoBackupIntervalHours,
            retention = config.autoBackupRetention,
            passphraseFile = config.backupPassphraseFile,
        )
    }
}

private fun formatAutoBackupTime(strings: UiStrings, instant: Instant?): String =
    strings.backupTime(instant)

@Composable
private fun AutomaticBackupSection(
    config: AppConfig,
    status: AutoBackupStatus,
    relayRunning: Boolean,
    binaryAvailable: Boolean,
    onSave: (AppConfig) -> Boolean,
) {
    val strings = LocalUiStrings.current
    var draft by remember(
        config.autoBackupEnabled,
        config.autoBackupDestination,
        config.autoBackupIntervalHours,
        config.autoBackupRetention,
        config.backupPassphraseFile,
    ) {
        mutableStateOf(AutoBackupDraft.from(config))
    }
    var saveMessage by remember { mutableStateOf<String?>(null) }
    var saveFailed by remember { mutableStateOf(false) }

    val candidate = config.copy(
        autoBackupEnabled = draft.enabled,
        autoBackupDestination = draft.destination,
        autoBackupIntervalHours = draft.intervalHours,
        autoBackupRetention = draft.retention,
        backupPassphraseFile = draft.passphraseFile,
    )
    val validation = if (draft.enabled) candidate.validateAutoBackup() else null
    val dirty = draft != AutoBackupDraft.from(config)

    val destinationDirectory = remember(draft.destination, config.databasePath) {
        runCatching { PlatformPaths.resolveUserPath(draft.destination) }.getOrNull()
            ?.takeIf { Files.isDirectory(it) }
            ?: runCatching { PlatformPaths.resolveUserPath(config.databasePath).parent }.getOrNull()
    }

    val lastRun = status.lastRunAt ?: config.autoBackupLastRunAt()
    val lastSucceeded = status.lastSucceeded
        ?: config.autoBackupLastSucceeded.takeIf { lastRun != null }
    val lastMessage = status.lastMessage
        ?: config.autoBackupLastResult.takeIf { it.isNotBlank() }
    val nextRun = if (config.autoBackupEnabled) {
        config.autoBackupNextRunAt() ?: status.nextRunAt
    } else {
        null
    }
    val nextLabel = when {
        !config.autoBackupEnabled -> strings[StringKey.NEXT_OFF]
        nextRun == null -> strings[StringKey.NEXT_SCHEDULING]
        BackupSchedule.isDue(nextRun, Instant.now()) && relayRunning ->
            strings[StringKey.NEXT_DUE_NOW]
        BackupSchedule.isDue(nextRun, Instant.now()) ->
            strings[StringKey.NEXT_DUE_WAITING]
        else -> formatAutoBackupTime(strings, nextRun)
    }

    Spacer(Modifier.height(20.dp))
    HorizontalDivider(color = SynaColors.Border)
    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(strings[StringKey.AUTO_BACKUP_SECTION], heading = true)
        Spacer(Modifier.weight(1f))
        Tag(
            text = if (config.autoBackupEnabled) {
                strings[StringKey.TAG_ENABLED]
            } else {
                strings[StringKey.TAG_OFF]
            },
            color = if (config.autoBackupEnabled) SynaColors.Green else SynaColors.Muted,
            dot = false,
        )
    }
    Spacer(Modifier.height(8.dp))
    Text(
        strings[StringKey.AUTO_BACKUP_DESCRIPTION],
        color = SynaColors.Text,
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        strings[StringKey.AUTO_BACKUP_WARNING],
        color = SynaColors.Gold,
        style = MaterialTheme.typography.bodySmall,
    )

    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                strings[StringKey.AUTO_BACKUP_ENABLE],
                color = SynaColors.Text,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                strings[StringKey.AUTO_BACKUP_ENABLE_DESC],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = draft.enabled,
            onCheckedChange = {
                draft = draft.copy(enabled = it)
                saveMessage = null
            },
            modifier = Modifier.semantics {
                contentDescription = strings[StringKey.AUTO_BACKUP_ENABLE]
            },
        )
    }

    Spacer(Modifier.height(12.dp))
    SynaTextField(
        value = draft.destination,
        onValueChange = {
            draft = draft.copy(destination = it)
            saveMessage = null
        },
        label = strings[StringKey.AUTO_BACKUP_DESTINATION_LABEL],
        enabled = draft.enabled,
        mono = true,
        supportingText = strings[StringKey.AUTO_BACKUP_DESTINATION_SUPPORT],
        isError = draft.enabled && validation?.contains("destination") == true,
    )
    Spacer(Modifier.height(8.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SecondaryButton(
            text = strings[StringKey.BUTTON_CHOOSE_FOLDER],
            enabled = draft.enabled,
            modifier = Modifier.semantics {
                contentDescription = strings[StringKey.ACTION_CHOOSE_AUTO_BACKUP_DESC]
            },
            onClick = {
                val chosen = BackupDirectoryChooser.chooseParent(
                    initialDirectory = destinationDirectory,
                    title = strings[StringKey.BACKUP_CHOOSER_TITLE],
                    approveText = strings[StringKey.BUTTON_CHOOSE_FOLDER_NATIVE],
                )
                if (chosen != null) {
                    draft = draft.copy(destination = chosen.toString())
                    saveMessage = null
                }
            },
        )
        if (validation != null) {
            Text(
                text = validation,
                modifier = Modifier.politeLiveRegion(),
                color = SynaColors.CoralBright,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    Spacer(Modifier.height(12.dp))
    SynaTextField(
        value = draft.passphraseFile,
        onValueChange = {
            draft = draft.copy(passphraseFile = it)
            saveMessage = null
        },
        label = strings[StringKey.BACKUP_PASSPHRASE_LABEL],
        mono = true,
        supportingText = strings[StringKey.BACKUP_PASSPHRASE_SUPPORT],
        isError = draft.enabled && validation?.contains("passphrase") == true,
    )
    Spacer(Modifier.height(8.dp))
    SecondaryButton(
        text = strings[StringKey.BUTTON_CHOOSE_FILE],
        modifier = Modifier.semantics {
            contentDescription = strings[StringKey.ACTION_CHOOSE_PASSPHRASE_DESC]
        },
        onClick = {
            val chosen = BackupPassphraseChooser.choose(
                initialDirectory = runCatching {
                    PlatformPaths.resolveUserPath(config.databasePath).parent
                }.getOrNull(),
                title = strings[StringKey.BACKUP_PASSPHRASE_LABEL],
                approveText = strings[StringKey.BUTTON_CHOOSE_FILE_NATIVE],
            )
            if (chosen != null) {
                draft = draft.copy(passphraseFile = chosen.toString())
                saveMessage = null
            }
        },
    )

    Spacer(Modifier.height(14.dp))
    Text(
        strings[StringKey.AUTO_BACKUP_INTERVAL],
        color = SynaColors.Muted,
        style = MaterialTheme.typography.labelMedium,
    )
    Spacer(Modifier.height(6.dp))
    FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf(
            12 to strings[StringKey.INTERVAL_EVERY_12H],
            24 to strings[StringKey.INTERVAL_DAILY],
            168 to strings[StringKey.INTERVAL_WEEKLY],
        ).forEach { (hours, label) ->
            ChoiceChip(
                text = label,
                selected = draft.intervalHours == hours,
                enabled = draft.enabled,
                onClick = {
                    draft = draft.copy(intervalHours = hours)
                    saveMessage = null
                },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stackFields = LocalDensity.current.fontScale >= 1.3f || maxWidth < 480.dp
        val intervalField: @Composable (Modifier) -> Unit = { fieldModifier ->
            SynaTextField(
                value = draft.intervalHours.toString(),
                onValueChange = { text ->
                    val digits = text.filter { it.isDigit() }.take(3)
                    draft = draft.copy(intervalHours = digits.toIntOrNull() ?: 0)
                    saveMessage = null
                },
                label = strings.format(
                    StringKey.INTERVAL_HOURS_LABEL,
                    BackupSchedule.MAX_INTERVAL_HOURS,
                ),
                modifier = fieldModifier,
                enabled = draft.enabled,
                supportingText = strings[StringKey.INTERVAL_HOURS_SUPPORT],
                isError = draft.enabled && validation?.contains("interval") == true,
            )
        }
        val retentionField: @Composable (Modifier) -> Unit = { fieldModifier ->
            SynaTextField(
                value = draft.retention.toString(),
                onValueChange = { text ->
                    val digits = text.filter { it.isDigit() }.take(2)
                    draft = draft.copy(retention = digits.toIntOrNull() ?: 0)
                    saveMessage = null
                },
                label = strings.format(
                    StringKey.KEEP_NEWEST_LABEL,
                    BackupSchedule.MAX_RETENTION,
                ),
                modifier = fieldModifier,
                enabled = draft.enabled,
                supportingText = strings[StringKey.KEEP_NEWEST_SUPPORT],
                isError = draft.enabled && validation?.contains("Keep") == true,
            )
        }
        if (stackFields) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                intervalField(Modifier.fillMaxWidth())
                retentionField(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                intervalField(Modifier.weight(1f))
                retentionField(Modifier.weight(1f))
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PrimaryButton(
            text = strings[StringKey.BUTTON_SAVE_SCHEDULE],
            enabled = dirty && validation == null,
            onClick = {
                val saved = onSave(candidate)
                saveFailed = !saved
                saveMessage = if (saved) {
                    strings[StringKey.AUTO_BACKUP_SAVED]
                } else {
                    strings[StringKey.AUTO_BACKUP_SAVE_FAILED]
                }
            },
        )
        SecondaryButton(
            text = strings[StringKey.BUTTON_RESET],
            enabled = dirty,
            onClick = {
                draft = AutoBackupDraft.from(config)
                saveMessage = null
                saveFailed = false
            },
        )
    }
    if (saveMessage != null) {
        Spacer(Modifier.height(10.dp))
        Notice(
            message = saveMessage.orEmpty(),
            color = if (saveFailed) SynaColors.CoralBright else SynaColors.Green,
            title = if (saveFailed) {
                strings[StringKey.SCHEDULE_NOT_SAVED]
            } else {
                strings[StringKey.SCHEDULE_SAVED]
            },
            liveRegion = true,
        )
    }

    if (status.running) {
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.mergedPoliteLiveRegion(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
                color = SynaColors.Gold,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                strings[StringKey.AUTO_BACKUP_RUNNING],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    Spacer(Modifier.height(12.dp))
    DetailRow(
        strings[StringKey.LABEL_DESTINATION],
        config.autoBackupDestination.ifBlank { strings[StringKey.VALUE_NOT_SET] },
        copyValue = config.autoBackupDestination.takeIf { it.isNotBlank() },
        mono = true,
    )
    DetailRow(
        strings[StringKey.LABEL_INTERVAL],
        strings.intervalLabel(config.autoBackupIntervalHours),
    )
    DetailRow(
        strings[StringKey.LABEL_RETENTION],
        strings.format(StringKey.KEEP_NEWEST, config.autoBackupRetention),
    )
    DetailRow(
        strings[StringKey.LABEL_LAST_RUN],
        formatAutoBackupTime(strings, lastRun),
    )
    DetailRow(
        label = strings[StringKey.LABEL_LAST_RESULT],
        value = when (lastSucceeded) {
            true -> strings[StringKey.LAST_RESULT_SUCCEEDED]
            false -> strings.format(
                StringKey.LAST_RESULT_FAILED,
                lastMessage ?: strings[StringKey.VALUE_UNKNOWN_ERROR],
            )
            null -> strings[StringKey.LAST_RESULT_NONE]
        },
        valueColor = when (lastSucceeded) {
            false -> SynaColors.CoralBright
            true -> SynaColors.Green
            null -> SynaColors.Faint
        },
        liveRegion = true,
    )
    DetailRow(
        label = strings[StringKey.LABEL_NEXT_RUN],
        value = nextLabel,
        valueColor = if (nextLabel == strings[StringKey.NEXT_DUE_NOW] ||
            nextLabel == strings[StringKey.NEXT_DUE_WAITING]
        ) {
            SynaColors.Gold
        } else {
            SynaColors.Text
        },
        liveRegion = true,
    )

    if (config.autoBackupEnabled && !binaryAvailable) {
        Spacer(Modifier.height(8.dp))
        Notice(
            message = strings[StringKey.AUTO_FAIL_BINARY_MESSAGE],
            color = SynaColors.CoralBright,
            title = strings[StringKey.AUTO_FAIL_BINARY_TITLE],
            liveRegion = true,
        )
    }
    if (config.autoBackupEnabled && !relayRunning) {
        Spacer(Modifier.height(8.dp))
        Notice(
            message = strings[StringKey.AUTO_WAIT_RELAY_MESSAGE],
            color = SynaColors.Gold,
            title = strings[StringKey.AUTO_WAIT_RELAY_TITLE],
            liveRegion = true,
        )
    }
    if (status.lastError != null) {
        Spacer(Modifier.height(8.dp))
        Notice(
            message = status.lastError,
            color = SynaColors.CoralBright,
            title = strings[StringKey.SCHEDULER_ERROR],
            liveRegion = true,
        )
    }
    if (status.retentionWarning != null) {
        Spacer(Modifier.height(8.dp))
        Notice(
            message = status.retentionWarning,
            color = SynaColors.Gold,
            title = strings[StringKey.RETENTION_INCOMPLETE],
            liveRegion = true,
        )
    }
    if (status.lastSkipReason == AutoBackupSkipReason.INVALID_DESTINATION) {
        Spacer(Modifier.height(8.dp))
        Notice(
            message = strings[StringKey.DESTINATION_INVALID_MESSAGE],
            color = SynaColors.CoralBright,
            title = strings[StringKey.DESTINATION_ATTENTION],
            liveRegion = true,
        )
    }
}

@Composable
private fun RestoreSection(
    state: RestoreUiState,
    progress: RestoreProgress?,
    serverActive: Boolean,
    blocked: Boolean,
    onConfirmRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalUiStrings.current
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val confirmationFocusRequester = remember { FocusRequester() }
    val ready = state is RestoreUiState.Ready

    LaunchedEffect(ready) {
        if (ready) {
            // Let the confirmation lay out, then reveal it. This intentionally does not move
            // keyboard focus; the visible "Focus RESTORE field" action below does that on request.
            withFrameNanos { }
            bringIntoViewRequester.bringIntoView()
        }
    }

    if (state is RestoreUiState.Idle) return

    Spacer(Modifier.height(20.dp))
    HorizontalDivider(color = SynaColors.Border)
    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(strings[StringKey.RESTORE_SECTION], heading = true)
        Spacer(Modifier.weight(1f))
        Tag(strings[StringKey.TAG_REPLACES_DATA], SynaColors.Gold, dot = false)
    }
    Spacer(Modifier.height(10.dp))

    when (state) {
        RestoreUiState.Idle -> Unit

        RestoreUiState.Verifying -> {
            Row(
                modifier = Modifier.mergedPoliteLiveRegion(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp),
                    strokeWidth = 2.dp,
                    color = SynaColors.Gold,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    strings[StringKey.RESTORE_VERIFYING],
                    color = SynaColors.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        is RestoreUiState.Ready -> {
            val inspection = state.inspection
            val manifest = inspection.manifest
            Notice(
                message = strings[StringKey.RESTORE_VERIFIED_MESSAGE],
                color = SynaColors.Green,
                title = strings[StringKey.RESTORE_VERIFIED_TITLE],
                liveRegion = true,
            )
            Spacer(Modifier.height(8.dp))
            DetailRow(
                label = strings[StringKey.LABEL_BACKUP_FOLDER],
                value = inspection.source.toString(),
                copyValue = inspection.source.toString(),
                mono = true,
            )
            DetailRow(
                label = strings[StringKey.LABEL_SHA256],
                value = inspection.databaseSha256 ?: "—",
                copyValue = inspection.databaseSha256,
                mono = true,
            )
            if (manifest != null) {
                DetailRow(
                    strings[StringKey.LABEL_BLOBS],
                    strings.format(StringKey.BLOBS_FILES, manifest.blobs),
                )
                DetailRow(
                    strings[StringKey.LABEL_AVATARS],
                    strings.format(StringKey.BLOBS_FILES, manifest.avatars),
                )
                DetailRow(
                    label = strings[StringKey.LABEL_TLS],
                    value = if (manifest.tls) {
                        strings[StringKey.TLS_INCLUDED]
                    } else {
                        strings[StringKey.TLS_NOT_INCLUDED]
                    },
                    valueColor = if (manifest.tls) SynaColors.Gold else SynaColors.Text,
                )
                DetailRow(
                    label = strings[StringKey.LABEL_DATABASE_SIZE],
                    value = inspection.databaseBytes?.let {
                        strings.format(StringKey.DATABASE_BYTES, it)
                    } ?: "—",
                )
            }

            if (inspection.warnings.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Notice(
                    message = inspection.warnings.joinToString("\n"),
                    color = SynaColors.Gold,
                    title = strings[StringKey.BACKUP_NOTES],
                )
            }

            Spacer(Modifier.height(10.dp))
            Notice(
                message = strings[StringKey.RESTORE_PRIVATE_KEYS_MESSAGE],
                color = SynaColors.Gold,
                title = strings[StringKey.BACKUP_TAG_KEYS],
            )
            Spacer(Modifier.height(10.dp))
            Notice(
                message = if (serverActive) {
                    strings[StringKey.RESTORE_ACTIVE_MESSAGE]
                } else {
                    strings[StringKey.RESTORE_STOPPED_MESSAGE]
                },
                color = SynaColors.Gold,
                title = if (serverActive) {
                    strings[StringKey.RESTORE_ACTIVE_TITLE]
                } else {
                    strings[StringKey.RESTORE_STOPPED_TITLE]
                },
            )

            Spacer(Modifier.height(12.dp))
            RestoreConfirmation(
                source = inspection.source,
                serverActive = serverActive,
                blocked = blocked,
                onConfirmRestore = onConfirmRestore,
                onDismiss = onDismiss,
                focusRequester = confirmationFocusRequester,
                modifier = Modifier
                    .bringIntoViewRequester(bringIntoViewRequester)
                    .semantics { paneTitle = strings[StringKey.RESTORE_CONFIRMATION] },
            )
        }

        RestoreUiState.Running -> {
            Row(
                modifier = Modifier.mergedPoliteLiveRegion(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp),
                    strokeWidth = 2.dp,
                    color = SynaColors.Gold,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    progress?.let { strings.restoreStageMessage(it.stage) }
                        ?: strings[StringKey.RESTORE_PROGRESS_DEFAULT],
                    color = SynaColors.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (progress?.stage == RestoreStage.RESTARTING) {
                Spacer(Modifier.height(6.dp))
                Text(
                    strings[StringKey.RESTORE_RESTARTING_NOTE],
                    modifier = Modifier.mergedPoliteLiveRegion(),
                    color = SynaColors.Faint,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        is RestoreUiState.Finished -> {
            val result = state.result
            Notice(
                message = restoreResultMessage(strings, result),
                color = if (result.success) SynaColors.Green else SynaColors.CoralBright,
                title = if (result.success) {
                    strings[StringKey.RESTORE_COMPLETE]
                } else {
                    strings[StringKey.RESTORE_FAILED]
                },
                liveRegion = true,
            )
            if (result.source != null) {
                Spacer(Modifier.height(8.dp))
                DetailRow(
                    label = strings[StringKey.LABEL_RESTORED_FROM],
                    value = result.source.toString(),
                    copyValue = result.source.toString(),
                    mono = true,
                )
            }
            result.restoredDatabase?.let { database ->
                DetailRow(
                    strings[StringKey.LABEL_LIVE_DATABASE],
                    database.toString(),
                    copyValue = database.toString(),
                    mono = true,
                )
            }
            if (result.restoredTrees.isNotEmpty()) {
                DetailRow(
                    strings[StringKey.LABEL_RESTORED_TREES],
                    result.restoredTrees.joinToString(", "),
                )
            }
            val safetyBackup = result.safetyBackup
            if (safetyBackup?.success == true && safetyBackup.destination != null) {
                DetailRow(
                    label = strings[StringKey.LABEL_SAFETY_BACKUP],
                    value = safetyBackup.destination.toString(),
                    copyValue = safetyBackup.destination.toString(),
                    mono = true,
                )
            }
            if (result.serverRestarted) {
                DetailRow(
                    label = strings[StringKey.LABEL_SERVER],
                    value = if (result.serverWasRunning) {
                        strings[StringKey.VALUE_RESTARTED_AFTER_RESTORE]
                    } else {
                        strings[StringKey.VALUE_RESTARTED]
                    },
                    valueColor = SynaColors.Green,
                )
            }
            if (result.warnings.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Notice(
                    message = result.warnings.joinToString("\n"),
                    color = SynaColors.Gold,
                    title = strings[StringKey.RESTORE_NOTES],
                    liveRegion = true,
                )
            }
            val problems = result.inspection?.problems.orEmpty()
            if (!result.success && problems.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                SectionLabel(strings[StringKey.SECTION_PROBLEMS], heading = true)
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Text(
                        text = problems.joinToString("\n") { "• $it" },
                        modifier = Modifier.mergedPoliteLiveRegion(),
                        color = SynaColors.CoralBright,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (result.success && result.serverRestarted) {
                    Tag(
                        strings[StringKey.TAG_RELAY_RESTART_REQUESTED],
                        SynaColors.Green,
                        dot = false,
                    )
                } else if (!result.success) {
                    Text(
                        strings[StringKey.RESTORE_NO_AUTO_RETRY],
                        color = SynaColors.Faint,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.weight(1f))
                SecondaryButton(
                    text = strings[StringKey.BUTTON_CLOSE],
                    onClick = onDismiss,
                    modifier = Modifier.semantics {
                        contentDescription = strings[StringKey.ACTION_CLOSE_RESTORE_DESC]
                    },
                )
            }
        }
    }
}

@Composable
private fun RestoreConfirmation(
    source: Path,
    serverActive: Boolean,
    blocked: Boolean,
    onConfirmRestore: () -> Unit,
    onDismiss: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    var confirmation by remember(source) { mutableStateOf("") }
    val strings = LocalUiStrings.current
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = strings[StringKey.RESTORE_CONFIRMATION],
                modifier = Modifier.headingSemantics(),
                color = SynaColors.Text,
                style = MaterialTheme.typography.labelLarge,
            )
            Spacer(Modifier.weight(1f))
            GhostButton(
                text = strings[StringKey.BUTTON_FOCUS_RESTORE],
                onClick = { focusRequester.requestFocus() },
                modifier = Modifier.semantics {
                    contentDescription = strings[StringKey.RESTORE_FOCUS_DESC]
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        SynaTextField(
            value = confirmation,
            onValueChange = { confirmation = it },
            label = strings[StringKey.RESTORE_CONFIRM_LABEL],
            mono = true,
            supportingText = strings[StringKey.RESTORE_CONFIRM_SUPPORT],
            modifier = Modifier.focusRequester(focusRequester),
        )
        Spacer(Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrimaryButton(
                text = if (serverActive) {
                    strings[StringKey.BUTTON_STOP_RESTORE_RESTART]
                } else {
                    strings[StringKey.BUTTON_RESTORE_FROM_BACKUP]
                },
                enabled = confirmation == "RESTORE" && !blocked,
                onClick = onConfirmRestore,
            )
            SecondaryButton(
                text = strings[StringKey.BUTTON_CANCEL],
                onClick = onDismiss,
                modifier = Modifier.semantics {
                    contentDescription = strings[StringKey.ACTION_CANCEL_RESTORE_DESC]
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            strings[StringKey.RESTORE_READONLY_NOTE],
            color = SynaColors.Faint,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun backupResultMessage(strings: UiStrings, result: BackupResult): String =
    if (result.success && result.destination != null) {
        strings.format(StringKey.BACKUP_WRITTEN_TO, result.destination)
    } else {
        result.message
    }

private fun restoreResultMessage(strings: UiStrings, result: RestoreResult): String =
    if (result.success && result.source != null) {
        strings.format(StringKey.RESTORE_COMPLETED_MESSAGE, result.source)
    } else {
        result.message
    }

private fun outputPreview(text: String, maxLines: Int = 24): String {
    val lines = text.lineSequence().toList()
    return if (lines.size <= maxLines) {
        lines.joinToString("\n")
    } else {
        lines.take(maxLines).joinToString("\n") + "\n…"
    }
}
