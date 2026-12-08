package dev.syna.servergui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.syna.servergui.core.AppConfig
import dev.syna.servergui.core.DataRootMigration
import dev.syna.servergui.core.DataRootMigrationProgress
import dev.syna.servergui.core.DataRootMigrationResult
import dev.syna.servergui.core.DataRootMigrationStage
import dev.syna.servergui.core.LanguagePreference
import dev.syna.servergui.core.PlatformPaths
import dev.syna.servergui.core.ServerBinaryResolver
import dev.syna.servergui.core.resolveLivePaths
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import javax.swing.JFileChooser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    config: AppConfig,
    configFile: String,
    locked: Boolean,
    recoveryFailed: Boolean,
    onAbandonRecovery: () -> Unit,
    resolver: ServerBinaryResolver,
    onSave: (AppConfig) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    // Keep unsaved edits across unrelated config updates such as the
    // auto-backup status. The screen is recreated when it is reopened.
    var draft by remember { mutableStateOf(config) }
    var refresh by remember { mutableStateOf(0) }
    var saveMessage by remember { mutableStateOf<String?>(null) }
    var saveFailed by remember { mutableStateOf(false) }
    var languageSaveResult by remember { mutableStateOf<Boolean?>(null) }
    val migrationScope = rememberCoroutineScope()
    var migrationSourceDatabase by remember { mutableStateOf("") }
    var migrationTarget by remember { mutableStateOf("") }
    var migrationConfirm by remember { mutableStateOf("") }
    var migrationExpanded by remember { mutableStateOf(false) }
    var migrationRunning by remember { mutableStateOf(false) }
    val migrationProgress = remember { MutableStateFlow<DataRootMigrationProgress?>(null) }
    val migrationProgressValue by migrationProgress.collectAsState()
    var migrationResult by remember { mutableStateOf<DataRootMigrationResult?>(null) }

    val resolution = remember(draft.serverBinaryPath, refresh) {
        resolver.resolve(draft.serverBinaryPath)
    }
    val validation = draft.validate()
    val dirty = !draft.normalized().editableEquals(config)
    val savedLive = remember(config) {
        runCatching { config.normalized().resolveLivePaths(includeDisabledTls = true) }.getOrNull()
    }
    val liveDatabaseExists = savedLive?.database?.let {
        Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS)
    } == true
    val draftDatabase = runCatching { PlatformPaths.resolveUserPath(draft.databasePath) }.getOrNull()
    val targetHasDatabase = draftDatabase?.let {
        Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS)
    } == true
    val databaseChanged = draftDatabase != null && savedLive?.database != draftDatabase
    val requiresMigration = liveDatabaseExists && databaseChanged && !targetHasDatabase
    val canMigrate = liveDatabaseExists && !locked && !migrationRunning
    LaunchedEffect(draft.storageRoot) {
        if (migrationTarget.isBlank() &&
            draft.storageRoot.isNotBlank() &&
            draft.storageRoot.trim() != config.storageRoot.trim()
        ) {
            migrationTarget = draft.storageRoot
        }
    }

    val chooseMigrationSource: () -> Unit = {
        if (!locked && !migrationRunning) {
            val chooser = JFileChooser()
            chooser.dialogTitle = strings[StringKey.MIGRATION_SOURCE_LABEL]
            chooser.fileSelectionMode = JFileChooser.FILES_ONLY
            chooser.isAcceptAllFileFilterUsed = true
            val initial = migrationSourceDatabase.takeIf { it.isNotBlank() }?.let { value ->
                runCatching { Path.of(value).parent?.toFile() }.getOrNull()
            } ?: savedLive?.database?.parent?.toFile()
            if (initial != null && initial.isDirectory) chooser.currentDirectory = initial
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                migrationSourceDatabase = chooser.selectedFile
                    ?.toPath()
                    ?.toAbsolutePath()
                    ?.normalize()
                    ?.toString()
                    .orEmpty()
                migrationConfirm = ""
                migrationExpanded = false
                migrationResult = null
            }
        }
    }

    val chooseMigrationTarget: () -> Unit = {
        if (!locked && !migrationRunning) {
            val selected = BackupDirectoryChooser.chooseParent(
                initialDirectory = runCatching {
                    PlatformPaths.resolveUserPath(migrationTarget)
                }.getOrNull() ?: savedLive?.database?.parent,
                title = strings[StringKey.MIGRATION_TARGET_LABEL],
                approveText = strings[StringKey.BUTTON_CHOOSE_FOLDER_NATIVE],
            )
            if (selected != null) {
                migrationTarget = selected.toString()
                migrationConfirm = ""
                migrationExpanded = false
                migrationResult = null
            }
        }
    }

    val beginMigration: () -> Unit = begin@{
        if (locked || migrationRunning || migrationConfirm != "MIGRATE") return@begin
        val target = runCatching {
            PlatformPaths.resolveUserPath(migrationTarget)
        }.getOrElse { error ->
            migrationResult = DataRootMigrationResult(
                success = false,
                message = error.message ?: strings[StringKey.MIGRATION_FAILED],
            )
            return@begin
        }
        val selectedSource = migrationSourceDatabase.trim().takeIf { it.isNotEmpty() }?.let { value ->
            runCatching { Path.of(value) }.getOrElse { error ->
                migrationResult = DataRootMigrationResult(
                    success = false,
                    message = error.message ?: strings[StringKey.MIGRATION_FAILED],
                )
                return@begin
            }
        }
        migrationScope.launch {
            migrationRunning = true
            migrationResult = null
            migrationProgress.value = DataRootMigrationProgress(
                DataRootMigrationStage.PREPARING,
                "",
            )
            val plan = withContext(Dispatchers.IO) {
                DataRootMigration.plan(
                    source = config,
                    targetRoot = target,
                    sourceDatabase = selectedSource,
                )
            }.getOrElse { error ->
                migrationRunning = false
                migrationProgress.value = null
                migrationResult = DataRootMigrationResult(
                    success = false,
                    message = error.message ?: strings[StringKey.MIGRATION_FAILED],
                )
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                DataRootMigration.execute(plan) { progress ->
                    migrationProgress.value = progress
                }
            }
            migrationRunning = false
            migrationProgress.value = null
            val targetConfig = result.targetConfig
            if (result.success && targetConfig != null) {
                if (onSave(targetConfig)) {
                    draft = targetConfig
                    migrationTarget = targetConfig.storageRoot
                    migrationConfirm = ""
                    migrationExpanded = false
                    migrationResult = result
                    saveMessage = null
                    saveFailed = false
                } else {
                    migrationResult = result.copy(
                        success = false,
                        message = strings[StringKey.MIGRATION_SAVE_FAILED],
                    )
                }
            } else {
                migrationResult = result
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        if (locked) {
            Notice(
                message = strings[StringKey.SETTINGS_ACTIVE_MESSAGE],
                color = SynaColors.Gold,
                title = strings[StringKey.SETTINGS_ACTIVE_TITLE],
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

        SynaCard(Modifier.fillMaxWidth()) {
            SectionLabel(strings[StringKey.SECTION_LANGUAGE], heading = true)
            Spacer(Modifier.height(6.dp))
            Text(
                strings[StringKey.SETTINGS_LANGUAGE_DESC],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .semantics {
                        contentDescription = strings[StringKey.ACTION_LANGUAGE_SELECTOR_DESC]
                    }
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val options = listOf(
                    LanguagePreference.SYSTEM to strings[StringKey.LANGUAGE_SYSTEM],
                    LanguagePreference.ENGLISH to strings[StringKey.LANGUAGE_ENGLISH],
                    LanguagePreference.SIMPLIFIED_CHINESE to
                        strings[StringKey.LANGUAGE_CHINESE],
                )
                options.forEach { (preference, label) ->
                    ChoiceChip(
                        text = label,
                        selected = draft.language == preference,
                        onClick = {
                            if (draft.language != preference) {
                                // Persist only the language preference; unrelated unsaved
                                // connection edits must not be written or discarded by
                                // this selector.
                                val candidate = config.copy(language = preference)
                                val saved = onSave(candidate)
                                languageSaveResult = saved
                                if (saved) {
                                    draft = draft.copy(language = preference)
                                    saveMessage = null
                                    saveFailed = false
                                }
                            }
                        },
                    )
                }
            }
            if (languageSaveResult != null) {
                Spacer(Modifier.height(10.dp))
                Notice(
                    message = if (languageSaveResult == true) {
                        strings[StringKey.LANGUAGE_SAVED]
                    } else {
                        strings[StringKey.LANGUAGE_SAVE_FAILED]
                    },
                    color = if (languageSaveResult == true) {
                        SynaColors.Green
                    } else {
                        SynaColors.CoralBright
                    },
                    title = strings[StringKey.SECTION_LANGUAGE],
                    liveRegion = true,
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        SynaCard(Modifier.fillMaxWidth()) {
            SectionLabel(strings[StringKey.SECTION_EXECUTION], heading = true)
            Spacer(Modifier.height(6.dp))
            Text(
                strings[StringKey.SETTINGS_EXECUTION_DESC],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(14.dp))
            SynaTextField(
                value = draft.serverBinaryPath,
                onValueChange = { draft = draft.copy(serverBinaryPath = it) },
                label = strings[StringKey.SETTINGS_BINARY_LABEL],
                enabled = !locked,
                mono = true,
                supportingText = strings[StringKey.SETTINGS_BINARY_SUPPORT],
            )

            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                SectionLabel(strings[StringKey.SECTION_BINARY_DETECTION], heading = true)
                Spacer(Modifier.weight(1f))
                GhostButton(
                    strings[StringKey.BUTTON_RE_CHECK],
                    onClick = { refresh += 1 },
                )
            }
            Spacer(Modifier.height(10.dp))
            BinaryDetectionPanel(resolution)
        }

        Spacer(Modifier.height(18.dp))

        SynaCard(Modifier.fillMaxWidth()) {
            SectionLabel(strings[StringKey.SECTION_STORAGE_NETWORK], heading = true)
            Spacer(Modifier.height(14.dp))
            SynaTextField(
                value = draft.storageRoot,
                onValueChange = { draft = draft.withStorageRoot(it) },
                label = strings[StringKey.SETTINGS_DATA_ROOT_LABEL],
                enabled = !locked,
                mono = true,
                supportingText = strings[StringKey.SETTINGS_DATA_ROOT_SUPPORT],
                isError = validation?.contains("data root") == true,
            )
            Spacer(Modifier.height(12.dp))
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
                    onClick = { draft = draft.copy(storageRoot = "") },
                    enabled = !locked,
                )
                Spacer(Modifier.height(12.dp))
            } else {
                SynaTextField(
                    value = draft.databasePath,
                    onValueChange = { draft = draft.copy(databasePath = it) },
                    label = strings[StringKey.SETTINGS_DATABASE_LABEL],
                    enabled = !locked,
                    mono = true,
                    supportingText = strings[StringKey.SETTINGS_DATABASE_SUPPORT],
                    isError = validation?.contains("database") == true,
                )
                Spacer(Modifier.height(12.dp))
                SynaTextField(
                    value = draft.blobDirectory,
                    onValueChange = { draft = draft.copy(blobDirectory = it) },
                    label = strings[StringKey.SETTINGS_BLOB_LABEL],
                    enabled = !locked,
                    mono = true,
                    supportingText = strings[StringKey.SETTINGS_BLOB_SUPPORT],
                    isError = validation?.contains("blob") == true,
                )
                Spacer(Modifier.height(12.dp))
                SynaTextField(
                    value = draft.avatarDirectory,
                    onValueChange = { draft = draft.copy(avatarDirectory = it) },
                    label = strings[StringKey.SETTINGS_AVATAR_LABEL],
                    enabled = !locked,
                    mono = true,
                    supportingText = strings[StringKey.SETTINGS_AVATAR_SUPPORT],
                    isError = validation?.contains("avatar") == true,
                )
                Spacer(Modifier.height(12.dp))
            }
            SynaTextField(
                value = draft.bindAddress,
                onValueChange = { draft = draft.copy(bindAddress = it) },
                label = strings[StringKey.SETTINGS_BIND_LABEL],
                enabled = !locked,
                mono = true,
                supportingText = strings[StringKey.SETTINGS_BIND_SUPPORT],
                isError = validation?.contains("bind") == true || validation?.contains("port") == true,
            )
            Spacer(Modifier.height(8.dp))
            ServerReachabilityNotice(draft.bindAddress, draft.advertisedUrl, draft.tlsEnabled)
            Spacer(Modifier.height(8.dp))
            TunnelClientLinks()
            Spacer(Modifier.height(12.dp))
            SynaTextField(
                value = draft.advertisedUrl,
                onValueChange = { draft = draft.copy(advertisedUrl = it) },
                label = strings[StringKey.SETTINGS_URL_LABEL],
                enabled = !locked,
                mono = true,
                supportingText = strings[StringKey.SETTINGS_URL_SUPPORT],
                isError = validation?.contains("advertised") == true,
            )
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        strings[StringKey.TLS_TITLE],
                        color = SynaColors.Text,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        strings[StringKey.SETTINGS_TLS_DESC],
                        color = SynaColors.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = draft.tlsEnabled,
                    onCheckedChange = { draft = draft.copy(tlsEnabled = it) },
                    enabled = !locked,
                    modifier = Modifier.semantics {
                        contentDescription = strings[StringKey.ACTION_ENABLE_TLS_DESC]
                    },
                )
            }
            if (draft.tlsEnabled && draft.storageRoot.isBlank()) {
                Spacer(Modifier.height(10.dp))
                SynaTextField(
                    value = draft.tlsDirectory,
                    onValueChange = { draft = draft.copy(tlsDirectory = it) },
                    label = strings[StringKey.SETTINGS_TLS_DIR_LABEL],
                    enabled = !locked,
                    mono = true,
                    supportingText = strings[StringKey.SETTINGS_TLS_DIR_SUPPORT],
                    isError = validation?.contains("TLS") == true,
                )
            }

            if (requiresMigration) {
                Spacer(Modifier.height(12.dp))
                Notice(
                    message = strings[StringKey.SETTINGS_ROOT_CHANGE_NEEDS_MIGRATION],
                    color = SynaColors.Gold,
                    title = strings[StringKey.SETTINGS_DATA_ROOT_LABEL],
                    liveRegion = true,
                )
            }

            if (validation != null) {
                Spacer(Modifier.height(12.dp))
                Notice(
                    message = validation,
                    color = SynaColors.CoralBright,
                    title = strings[StringKey.SETTINGS_CHECK_VALUES],
                    liveRegion = true,
                )
            }

            if (saveMessage != null) {
                Spacer(Modifier.height(12.dp))
                Notice(
                    message = saveMessage.orEmpty(),
                    color = if (saveFailed) SynaColors.CoralBright else SynaColors.Green,
                    title = if (saveFailed) {
                        strings[StringKey.SETTINGS_NOT_SAVED]
                    } else {
                        strings[StringKey.SETTINGS_SAVED]
                    },
                    liveRegion = true,
                )
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = SynaColors.Border)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    text = strings[StringKey.BUTTON_SAVE_SETTINGS],
                    enabled = !locked && validation == null && dirty && !requiresMigration,
                    onClick = {
                        val candidate = draft.normalized()
                        val saved = onSave(candidate)
                        if (saved) {
                            draft = candidate
                            saveMessage = strings[StringKey.SETTINGS_SAVED_MESSAGE]
                            saveFailed = false
                        } else {
                            saveMessage = strings[StringKey.SETTINGS_SAVE_FAILED_MESSAGE]
                            saveFailed = true
                        }
                    },
                )
                SecondaryButton(
                    text = strings[StringKey.BUTTON_RESET],
                    enabled = !locked && dirty,
                    onClick = {
                        draft = config
                        saveMessage = null
                        saveFailed = false
                    },
                )
            }

            Spacer(Modifier.height(18.dp))
            HorizontalDivider(color = SynaColors.Border)
            Spacer(Modifier.height(14.dp))
            SectionLabel(strings[StringKey.SECTION_DATA_MIGRATION], heading = true)
            Spacer(Modifier.height(6.dp))
            Text(
                strings[StringKey.MIGRATION_DESCRIPTION],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(10.dp))
            Notice(
                message = strings[StringKey.MIGRATION_SAFETY_NOTE],
                color = SynaColors.Gold,
                title = strings[StringKey.SECTION_DATA_MIGRATION],
            )
            Spacer(Modifier.height(12.dp))
            SynaTextField(
                value = migrationSourceDatabase,
                onValueChange = {
                    migrationSourceDatabase = it
                    migrationConfirm = ""
                    migrationExpanded = false
                    migrationResult = null
                },
                label = strings[StringKey.MIGRATION_SOURCE_LABEL],
                enabled = !locked && !migrationRunning,
                mono = true,
                supportingText = strings[StringKey.MIGRATION_SOURCE_SUPPORT],
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(
                    text = strings[StringKey.BUTTON_CHOOSE_DATABASE],
                    onClick = chooseMigrationSource,
                    enabled = !locked && !migrationRunning,
                )
                if (migrationSourceDatabase.isNotBlank()) {
                    GhostButton(
                        text = strings[StringKey.BUTTON_CLEAR],
                        onClick = {
                            migrationSourceDatabase = ""
                            migrationConfirm = ""
                            migrationExpanded = false
                            migrationResult = null
                        },
                        enabled = !locked && !migrationRunning,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SynaTextField(
                value = migrationTarget,
                onValueChange = {
                    migrationTarget = it
                    migrationConfirm = ""
                    migrationResult = null
                },
                label = strings[StringKey.MIGRATION_TARGET_LABEL],
                enabled = !locked && !migrationRunning,
                mono = true,
                supportingText = strings[StringKey.MIGRATION_TARGET_SUPPORT],
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(
                    text = strings[StringKey.BUTTON_CHOOSE_FOLDER_NATIVE],
                    onClick = chooseMigrationTarget,
                    enabled = !locked && !migrationRunning,
                )
                if (!migrationExpanded) {
                    PrimaryButton(
                        text = strings[StringKey.BUTTON_MIGRATE_DATA],
                        enabled = canMigrate && migrationTarget.isNotBlank(),
                        onClick = {
                            migrationExpanded = true
                            migrationConfirm = ""
                            migrationResult = null
                        },
                    )
                }
            }
            if (!liveDatabaseExists) {
                Spacer(Modifier.height(8.dp))
                Notice(
                    message = strings[StringKey.MIGRATION_NO_DATABASE],
                    color = SynaColors.Muted,
                    title = strings[StringKey.SECTION_DATA_MIGRATION],
                )
            }
            if (migrationExpanded) {
                Spacer(Modifier.height(10.dp))
                SynaTextField(
                    value = migrationConfirm,
                    onValueChange = { migrationConfirm = it },
                    label = strings[StringKey.MIGRATION_CONFIRM_LABEL],
                    enabled = !locked && !migrationRunning,
                    mono = true,
                    supportingText = strings[StringKey.MIGRATION_CONFIRM_SUPPORT],
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        text = strings[StringKey.BUTTON_START_MIGRATION],
                        enabled = canMigrate && migrationConfirm == "MIGRATE" &&
                            migrationTarget.isNotBlank(),
                        onClick = beginMigration,
                    )
                    SecondaryButton(
                        text = strings[StringKey.BUTTON_CANCEL],
                        enabled = !migrationRunning,
                        onClick = {
                            migrationExpanded = false
                            migrationConfirm = ""
                        },
                    )
                }
            }
            if (migrationRunning) {
                Spacer(Modifier.height(10.dp))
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
                        migrationProgressValue?.let {
                            strings.migrationStageMessage(it.stage)
                        } ?: strings[StringKey.MIGRATION_STAGE_PREPARING],
                        color = SynaColors.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            migrationResult?.let { result ->
                Spacer(Modifier.height(10.dp))
                Notice(
                    message = if (result.success) {
                        strings[StringKey.MIGRATION_OLD_DATA_NOTE]
                    } else {
                        result.message
                    },
                    color = if (result.success) SynaColors.Green else SynaColors.CoralBright,
                    title = if (result.success) {
                        strings[StringKey.MIGRATION_COMPLETE]
                    } else {
                        strings[StringKey.MIGRATION_FAILED]
                    },
                    liveRegion = true,
                )
                result.targetRoot?.let { target ->
                    Spacer(Modifier.height(4.dp))
                    DetailRow(
                        label = strings[StringKey.LABEL_MIGRATION_TARGET],
                        value = target.toString(),
                        copyValue = target.toString(),
                        mono = true,
                    )
                }
                result.safetyBackup?.let { safety ->
                    DetailRow(
                        label = strings[StringKey.LABEL_MIGRATION_SAFETY],
                        value = safety.toString(),
                        copyValue = safety.toString(),
                        mono = true,
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        SynaCard(Modifier.fillMaxWidth()) {
            SectionLabel(strings[StringKey.SECTION_GUI_CONFIG], heading = true)
            Spacer(Modifier.height(12.dp))
            DetailRow(
                strings[StringKey.LABEL_CONFIG_FILE],
                configFile,
                copyValue = configFile,
                mono = true,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                strings[StringKey.SETTINGS_CONFIG_JSON_DESC],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                strings[StringKey.SETTINGS_CONFIG_PERMISSIONS],
                color = SynaColors.Faint,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Spacer(Modifier.height(8.dp))
    }
}
