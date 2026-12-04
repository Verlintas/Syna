package dev.syna.servergui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.syna.servergui.core.AppConfig
import dev.syna.servergui.core.AppConfigStore
import dev.syna.servergui.core.AutoBackupScheduler
import dev.syna.servergui.core.AutoBackupStatus
import dev.syna.servergui.core.BackupInspector
import dev.syna.servergui.core.BackupKind
import dev.syna.servergui.core.BackupResult
import dev.syna.servergui.core.BackupSchedule
import dev.syna.servergui.core.BinaryResolution
import dev.syna.servergui.core.LanguagePreference
import dev.syna.servergui.core.LogEntry
import dev.syna.servergui.core.PlatformPaths
import dev.syna.servergui.core.RestoreProgress
import dev.syna.servergui.core.RestoreResult
import dev.syna.servergui.core.RestoreStage
import dev.syna.servergui.core.ServerBinaryResolver
import dev.syna.servergui.core.ServerPhase
import dev.syna.servergui.core.ServerSnapshot
import dev.syna.servergui.core.ServerSupervisor
import java.nio.file.Path
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class AppScreen {
    OVERVIEW,
    LOGS,
    SETTINGS;

    fun title(strings: UiStrings): String = when (this) {
        OVERVIEW -> strings[StringKey.NAV_OVERVIEW]
        LOGS -> strings[StringKey.NAV_LOGS]
        SETTINGS -> strings[StringKey.NAV_SETTINGS]
    }

    fun subtitle(strings: UiStrings): String = when (this) {
        OVERVIEW -> strings[StringKey.SCREEN_OVERVIEW_SUBTITLE]
        LOGS -> strings[StringKey.SCREEN_LOGS_SUBTITLE]
        SETTINGS -> strings[StringKey.SCREEN_SETTINGS_SUBTITLE]
    }
}

@Composable
fun SynaApp(
    initialConfig: AppConfig,
    configWarning: String?,
    configStore: AppConfigStore,
    resolver: ServerBinaryResolver,
    supervisor: ServerSupervisor,
    onLanguagePreferenceChanged: (LanguagePreference) -> Unit = {},
) {
    var config by remember { mutableStateOf(initialConfig) }
    val strings = remember(config.language) {
        UiStrings.of(config.language.resolveLanguage())
    }
    val currentStrings by rememberUpdatedState(strings)
    var showWizard by remember { mutableStateOf(!initialConfig.wizardCompleted) }
    var screen by remember { mutableStateOf(AppScreen.OVERVIEW) }
    var configNotice by remember { mutableStateOf(configWarning) }
    var backupState by remember { mutableStateOf<BackupUiState>(BackupUiState.Idle) }
    var lastBackupParent by remember { mutableStateOf<Path?>(null) }
    var restoreState by remember { mutableStateOf<RestoreUiState>(RestoreUiState.Idle) }
    var lastRestoreLocation by remember { mutableStateOf<Path?>(null) }
    val restoreProgress = remember { MutableStateFlow<RestoreProgress?>(null) }
    val restoreProgressValue by restoreProgress.collectAsState()
    val backupScope = rememberCoroutineScope()
    val restoreScope = rememberCoroutineScope()

    val scheduler = remember {
        AutoBackupScheduler(
            configProvider = { config },
            relayRunning = { supervisor.snapshot.value.phase == ServerPhase.RUNNING },
            backupRunning = { supervisor.operationRunning.value },
            runBackup = { candidate, parent, kind -> supervisor.backup(candidate, parent, kind) },
            onConfigChanged = { updated ->
                // The scheduler only owns the backup status fields. Merge them
                // into a fresh read of the file so a newer path or schedule
                // edit made while the backup ran is preserved.
                configStore.update { current ->
                    current.copy(
                        autoBackupLastRunEpochMs = updated.autoBackupLastRunEpochMs,
                        autoBackupNextRunEpochMs = updated.autoBackupNextRunEpochMs,
                        autoBackupLastSucceeded = updated.autoBackupLastSucceeded,
                        autoBackupLastResult = updated.autoBackupLastResult,
                    )
                }.fold(
                    onSuccess = { saved ->
                        config = saved
                        onLanguagePreferenceChanged(saved.language)
                    },
                    onFailure = { error ->
                        configNotice = currentStrings.format(
                            StringKey.CONFIG_SAVE_FAILED_AUTO,
                            configStore.file.toString(),
                            error.message ?: error::class.simpleName.orEmpty(),
                        )
                    },
                )
            },
        )
    }
    val autoStatus by scheduler.status.collectAsState()

    val snapshot by supervisor.snapshot.collectAsState()
    val logs by supervisor.logs.collectAsState()
    val operationRunning by supervisor.operationRunning.collectAsState()
    val recovery by supervisor.recoveryState.collectAsState()
    val recoveryBlocking = recovery.blocksPathEdits

    DisposableEffect(Unit) {
        supervisor.beginRecovery(config)
        scheduler.start()
        onDispose {
            scheduler.shutdown()
            supervisor.shutdownNow()
        }
    }

    val persistConfig: (AppConfig) -> Boolean = { candidate ->
        val normalized = candidate.normalized()
        configStore.update { current ->
            var merged = current.withEditableFrom(normalized)
            val scheduleChanged = merged.autoBackupEnabled && (
                !current.autoBackupEnabled ||
                    merged.autoBackupIntervalHours != current.autoBackupIntervalHours ||
                    merged.autoBackupDestination != current.autoBackupDestination ||
                    merged.autoBackupNextRunEpochMs <= 0L
                )
            merged = when {
                !merged.autoBackupEnabled -> merged.copy(autoBackupNextRunEpochMs = 0L)
                scheduleChanged -> merged.copy(
                    autoBackupNextRunEpochMs = BackupSchedule.nextRunAt(
                        Instant.now(),
                        merged.autoBackupIntervalHours,
                    ).toEpochMilli(),
                )
                else -> merged
            }
            merged
        }.fold(
            onSuccess = { saved ->
                config = saved
                configNotice = null
                onLanguagePreferenceChanged(saved.language)
                scheduler.refreshFromConfig()
                true
            },
            onFailure = { error ->
                configNotice = currentStrings.format(
                    StringKey.CONFIG_SAVE_FAILED,
                    configStore.file.toString(),
                    error.message ?: error::class.simpleName.orEmpty(),
                )
                false
            },
        )
    }

    val startBackup: () -> Unit = {
        val restoreBusy = restoreState is RestoreUiState.Verifying ||
            restoreState is RestoreUiState.Running
        if (backupState !is BackupUiState.Running && !autoStatus.running &&
            !restoreBusy && !operationRunning && !recoveryBlocking
        ) {
            val parent = BackupDirectoryChooser.chooseParent(
                initialDirectory = lastBackupParent ?: initialBackupDirectory(config),
                title = strings[StringKey.BACKUP_CHOOSER_TITLE],
                approveText = strings[StringKey.BUTTON_CHOOSE_FOLDER_NATIVE],
            )
            if (parent != null) {
                lastBackupParent = parent
                backupScope.launch {
                    backupState = BackupUiState.Running
                    backupState = BackupUiState.Finished(
                        try {
                            supervisor.backup(config, parent)
                        } catch (error: Exception) {
                            BackupResult(
                                success = false,
                                message = strings.format(
                                    StringKey.BACKUP_COULD_NOT_RUN,
                                    error.message ?: error::class.simpleName.orEmpty(),
                                ),
                            )
                        },
                    )
                }
            }
        }
    }

    val startRestore: () -> Unit = {
        if (restoreState !is RestoreUiState.Verifying && restoreState !is RestoreUiState.Running &&
            backupState !is BackupUiState.Running && !autoStatus.running && !operationRunning &&
            !recoveryBlocking
        ) {
            val source = RestoreDirectoryChooser.chooseBackup(
                initialDirectory = lastRestoreLocation ?: initialBackupDirectory(config),
                title = strings[StringKey.RESTORE_CHOOSER_TITLE],
                approveText = strings[StringKey.BUTTON_CHOOSE_BACKUP],
            )
            if (source != null) {
                lastRestoreLocation = source.parent ?: source
                restoreProgress.value = null
                restoreScope.launch {
                    restoreState = RestoreUiState.Verifying
                    val inspection = withContext(Dispatchers.IO) { BackupInspector.inspect(source) }
                    restoreState = if (inspection.verified) {
                        RestoreUiState.Ready(inspection)
                    } else {
                        RestoreUiState.Finished(
                            RestoreResult(
                                success = false,
                                message = strings[StringKey.RESTORE_NOT_VERIFIED],
                                source = inspection.source,
                                inspection = inspection,
                            ),
                        )
                    }
                }
            }
        }
    }

    val confirmRestore: () -> Unit = confirm@{
        val ready = restoreState as? RestoreUiState.Ready
        if (ready != null) {
            if (autoStatus.running || backupState is BackupUiState.Running ||
                operationRunning || recoveryBlocking
            ) {
                restoreState = RestoreUiState.Finished(
                    RestoreResult(
                        success = false,
                        message = if (autoStatus.running) {
                            strings[StringKey.RESTORE_AUTO_BUSY]
                        } else {
                            strings[StringKey.RESTORE_OPERATION_BUSY]
                        },
                        source = ready.inspection.source,
                        inspection = ready.inspection,
                    ),
                )
                return@confirm
            }
            val serverActive = snapshot.phase.isActive
            val wasRunning = snapshot.phase == ServerPhase.RUNNING ||
                snapshot.phase == ServerPhase.STARTING
            restoreScope.launch {
                // Cover the window between stopping the relay and handing the
                // restore to the supervisor: closing the window there must not
                // leave half-swapped live data.
                supervisor.beginRestore()
                restoreState = RestoreUiState.Running
                restoreProgress.value = RestoreProgress(
                    stage = if (serverActive) {
                        RestoreStage.STOPPING_RELAY
                    } else {
                        RestoreStage.PREPARING
                    },
                    message = if (serverActive) {
                        strings[StringKey.RESTORE_STOPPING_RELAY]
                    } else {
                        strings[StringKey.RESTORE_PREPARING]
                    },
                )

                if (serverActive) {
                    val stopped = try {
                        supervisor.stopAndAwait()
                    } catch (_: Exception) {
                        false
                    }
                    if (!stopped) {
                        supervisor.abandonRestore()
                        restoreState = RestoreUiState.Finished(
                            RestoreResult(
                                success = false,
                                message = strings[StringKey.RESTORE_RELAY_DID_NOT_STOP],
                                source = ready.inspection.source,
                                inspection = ready.inspection,
                            ),
                        )
                        return@launch
                    }
                }

                val safetyParent = initialSafetyBackupParent(config)
                if (safetyParent == null) {
                    supervisor.abandonRestore()
                    restoreState = RestoreUiState.Finished(
                        RestoreResult(
                            success = false,
                            message = strings[StringKey.RESTORE_NO_SAFETY_PARENT],
                            source = ready.inspection.source,
                            inspection = ready.inspection,
                        ),
                    )
                    return@launch
                }

                val result = try {
                    supervisor.restore(
                        config = config,
                        backupDirectory = ready.inspection.source,
                        safetyParent = safetyParent,
                        restartAfter = wasRunning,
                        onProgress = { progress -> restoreProgress.value = progress },
                    )
                } catch (error: Exception) {
                    supervisor.abandonRestore()
                    RestoreResult(
                        success = false,
                        message = strings.format(
                            StringKey.RESTORE_COULD_NOT_RUN,
                            error.message ?: error::class.simpleName.orEmpty(),
                        ),
                        source = ready.inspection.source,
                        inspection = ready.inspection,
                    )
                }
                restoreState = RestoreUiState.Finished(result)
            }
        }
    }

    val dismissRestore: () -> Unit = {
        if (restoreState !is RestoreUiState.Running) {
            restoreState = RestoreUiState.Idle
            restoreProgress.value = null
        }
    }

    CompositionLocalProvider(LocalUiStrings provides strings) {
        if (showWizard) {
            FirstRunWizard(
                initialConfig = config,
                snapshot = snapshot,
                resolver = resolver,
                configNotice = configNotice,
                onPersist = persistConfig,
                onStart = supervisor::start,
                onStop = supervisor::stop,
                recoveryBlocking = recoveryBlocking,
                recoveryFailed = recovery.failed,
                onAbandonRecovery = supervisor::abandonRecovery,
                onFinish = { finished ->
                    if (persistConfig(finished)) {
                        showWizard = false
                        screen = AppScreen.OVERVIEW
                        true
                    } else {
                        false
                    }
                },
                onDismissNotice = { configNotice = null },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            AppShell(
                config = config,
                configFile = configStore.file.toString(),
                configNotice = configNotice,
                snapshot = snapshot,
                logs = logs,
                screen = screen,
                resolver = resolver,
                backupState = backupState,
                autoStatus = autoStatus,
                restoreState = restoreState,
                restoreProgress = restoreProgressValue,
                operationRunning = operationRunning,
                recoveryBlocking = recoveryBlocking,
                recoveryFailed = recovery.failed,
                onAbandonRecovery = supervisor::abandonRecovery,
                onDismissNotice = { configNotice = null },
                onNavigate = { screen = it },
                onStart = { supervisor.start(config) },
                onStop = supervisor::stop,
                onRestart = { supervisor.restart(config) },
                onClearLogs = supervisor::clearLogs,
                onSaveConfig = persistConfig,
                onSaveAutoBackup = persistConfig,
                onBackupNow = startBackup,
                onRestore = startRestore,
                onConfirmRestore = confirmRestore,
                onDismissRestore = dismissRestore,
            )
        }
    }
}

@Composable
private fun AppShell(
    config: AppConfig,
    configFile: String,
    configNotice: String?,
    snapshot: ServerSnapshot,
    logs: List<LogEntry>,
    screen: AppScreen,
    resolver: ServerBinaryResolver,
    backupState: BackupUiState,
    autoStatus: AutoBackupStatus,
    restoreState: RestoreUiState,
    restoreProgress: RestoreProgress?,
    operationRunning: Boolean,
    recoveryBlocking: Boolean,
    recoveryFailed: Boolean,
    onAbandonRecovery: () -> Unit,
    onDismissNotice: () -> Unit,
    onNavigate: (AppScreen) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onClearLogs: () -> Unit,
    onSaveConfig: (AppConfig) -> Boolean,
    onSaveAutoBackup: (AppConfig) -> Boolean,
    onBackupNow: () -> Unit,
    onRestore: () -> Unit,
    onConfirmRestore: () -> Unit,
    onDismissRestore: () -> Unit,
) {
    val strings = LocalUiStrings.current
    val resolution: BinaryResolution = remember(config.serverBinaryPath, snapshot.phase, screen) {
        resolver.resolve(config.serverBinaryPath)
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(SynaColors.Background, SynaColors.BackgroundDeep),
                ),
            ),
    ) {
        Sidebar(
            screen = screen,
            snapshot = snapshot,
            onNavigate = onNavigate,
            modifier = Modifier.width(224.dp).fillMaxHeight(),
        )
        Box(Modifier.width(1.dp).fillMaxHeight().background(SynaColors.Border))

        Column(Modifier.weight(1f).fillMaxHeight()) {
            Header(
                screen = screen,
                snapshot = snapshot,
                bindAddress = snapshot.startup.listenBind
                    ?: snapshot.bindAddress
                    ?: config.bindAddress,
                onStart = onStart,
                onStop = onStop,
                onRestart = onRestart,
            )
            HorizontalDivider(color = SynaColors.Border)

            if (configNotice != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 30.dp, end = 30.dp, top = 12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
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
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 30.dp, vertical = 20.dp),
            ) {
                when (screen) {
                    AppScreen.OVERVIEW -> OverviewScreen(
                        config = config,
                        configFile = configFile,
                        snapshot = snapshot,
                        resolution = resolution,
                        backupState = backupState,
                        autoStatus = autoStatus,
                        restoreState = restoreState,
                        restoreProgress = restoreProgress,
                        operationRunning = operationRunning,
                        onBackupNow = onBackupNow,
                        onSaveAutoBackup = onSaveAutoBackup,
                        onRestore = onRestore,
                        onConfirmRestore = onConfirmRestore,
                        onDismissRestore = onDismissRestore,
                        onOpenLogs = { onNavigate(AppScreen.LOGS) },
                        onOpenSettings = { onNavigate(AppScreen.SETTINGS) },
                        modifier = Modifier.fillMaxSize(),
                    )
                    AppScreen.LOGS -> LogsScreen(
                        logs = logs,
                        onClear = onClearLogs,
                        modifier = Modifier.fillMaxSize(),
                    )
                    AppScreen.SETTINGS -> SettingsScreen(
                        config = config,
                        configFile = configFile,
                        locked = snapshot.phase.isActive || operationRunning || recoveryBlocking,
                        recoveryFailed = recoveryFailed,
                        onAbandonRecovery = onAbandonRecovery,
                        resolver = resolver,
                        onSave = onSaveConfig,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun Sidebar(
    screen: AppScreen,
    snapshot: ServerSnapshot,
    onNavigate: (AppScreen) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    Column(
        modifier = modifier
            .background(SynaColors.BackgroundDeep.copy(alpha = 0.72f))
            .padding(horizontal = 18.dp, vertical = 22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SynaMark(34.dp)
            Spacer(Modifier.width(11.dp))
            Column {
                Text(
                    text = "SYNA",
                    color = SynaColors.Text,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 2.6.sp,
                )
                Text(
                    text = strings[StringKey.BRAND_SERVER_CONSOLE],
                    color = SynaColors.Faint,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }

        Spacer(Modifier.height(34.dp))
        SectionLabel(strings[StringKey.WORKSPACE], Modifier.padding(horizontal = 12.dp))
        Spacer(Modifier.height(8.dp))
        SidebarItem(
            "01",
            AppScreen.OVERVIEW.title(strings),
            screen == AppScreen.OVERVIEW,
        ) { onNavigate(AppScreen.OVERVIEW) }
        SidebarItem(
            "02",
            AppScreen.LOGS.title(strings),
            screen == AppScreen.LOGS,
        ) { onNavigate(AppScreen.LOGS) }
        SidebarItem(
            "03",
            AppScreen.SETTINGS.title(strings),
            screen == AppScreen.SETTINGS,
        ) { onNavigate(AppScreen.SETTINGS) }

        Spacer(Modifier.weight(1f))

        val statusShape = RoundedCornerShape(14.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(statusShape)
                .background(SynaColors.Surface)
                .border(1.dp, SynaColors.Border, statusShape)
                .padding(14.dp),
        ) {
            SectionLabel(strings[StringKey.SECTION_PROCESS])
            Spacer(Modifier.height(8.dp))
            StatusPill(snapshot.phase)
            Spacer(Modifier.height(8.dp))
            Text(
                text = when {
                    snapshot.pid != null -> strings.format(StringKey.PROCESS_PID, snapshot.pid)
                    snapshot.phase == ServerPhase.FAULT ->
                        strings[StringKey.PROCESS_CHECK_OVERVIEW]
                    else -> strings[StringKey.PROCESS_NONE]
                },
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = strings[StringKey.M1_LOCAL_SUPERVISOR],
            color = SynaColors.Faint,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun SidebarItem(
    index: String,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .synaFocusRing(cornerRadius = 10.dp)
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(if (selected) SynaColors.Coral.copy(alpha = 0.10f) else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = index,
            modifier = Modifier.clearAndSetSemantics {},
            color = if (selected) SynaColors.Coral else SynaColors.Faint,
            fontFamily = MonoFont,
            fontSize = 10.sp,
        )
        Spacer(Modifier.width(11.dp))
        Text(
            text = label,
            color = if (selected) SynaColors.Text else SynaColors.Muted,
            style = MaterialTheme.typography.labelLarge,
        )
        if (selected) {
            Spacer(Modifier.weight(1f))
            Box(Modifier.width(4.dp).height(4.dp).clip(CircleShape).background(SynaColors.Coral))
        }
    }
}

@Composable
private fun Header(
    screen: AppScreen,
    snapshot: ServerSnapshot,
    bindAddress: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
) {
    val strings = LocalUiStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 30.dp, end = 30.dp, top = 24.dp, bottom = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = screen.title(strings),
                modifier = Modifier.headingSemantics(),
                color = SynaColors.Text,
                style = MaterialTheme.typography.headlineLarge,
            )
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(snapshot.phase)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = strings.format(
                        StringKey.HEADER_SUBTITLE,
                        screen.subtitle(strings),
                        bindAddress,
                    ),
                    color = SynaColors.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            when (snapshot.phase) {
                ServerPhase.STOPPED, ServerPhase.FAULT -> {
                    PrimaryButton(strings[StringKey.BUTTON_START_SERVER], onStart)
                }
                ServerPhase.STARTING -> {
                    SecondaryButton(
                        text = strings[StringKey.BUTTON_STOP],
                        onClick = onStop,
                        modifier = Modifier.semantics {
                            contentDescription = strings[StringKey.ACTION_STOP_SERVER_DESC]
                        },
                    )
                }
                ServerPhase.RUNNING -> {
                    SecondaryButton(
                        text = strings[StringKey.BUTTON_RESTART],
                        onClick = onRestart,
                        modifier = Modifier.semantics {
                            contentDescription = strings[StringKey.ACTION_RESTART_SERVER_DESC]
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    SecondaryButton(
                        text = strings[StringKey.BUTTON_STOP],
                        onClick = onStop,
                        modifier = Modifier.semantics {
                            contentDescription = strings[StringKey.ACTION_STOP_SERVER_DESC]
                        },
                    )
                }
                ServerPhase.STOPPING -> {
                    SecondaryButton(
                        strings[StringKey.BUTTON_STOPPING],
                        onStop,
                        enabled = false,
                    )
                }
            }
        }
    }
}

private fun initialBackupDirectory(config: AppConfig): Path? =
    runCatching { PlatformPaths.resolveUserPath(config.databasePath).parent }.getOrNull()

private fun initialSafetyBackupParent(config: AppConfig): Path? =
    initialBackupDirectory(config) ?: runCatching { PlatformPaths.dataDirectory() }.getOrNull()
