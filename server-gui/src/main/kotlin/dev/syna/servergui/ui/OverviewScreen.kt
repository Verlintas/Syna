package dev.syna.servergui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.syna.servergui.core.AppConfig
import dev.syna.servergui.core.AutoBackupStatus
import dev.syna.servergui.core.BinaryResolution
import dev.syna.servergui.core.PlatformPaths
import dev.syna.servergui.core.ReachabilityProbe
import dev.syna.servergui.core.ReachabilityProbeResult
import dev.syna.servergui.core.RestoreProgress
import dev.syna.servergui.core.ServerPhase
import dev.syna.servergui.core.ServerSnapshot
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun OverviewScreen(
    config: AppConfig,
    configFile: String,
    snapshot: ServerSnapshot,
    resolution: BinaryResolution,
    backupState: BackupUiState,
    autoStatus: AutoBackupStatus,
    restoreState: RestoreUiState,
    restoreProgress: RestoreProgress?,
    operationRunning: Boolean,
    onBackupNow: () -> Unit,
    onSaveAutoBackup: (AppConfig) -> Boolean,
    onRestore: () -> Unit,
    onConfirmRestore: () -> Unit,
    onDismissRestore: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    val missingBinary = !resolution.isFound
    val databasePath = snapshot.databasePath ?: resolveDatabaseForDisplay(config.databasePath)
    val blobDirectory = snapshot.blobDirectory ?: config.blobDirectory
    val avatarDirectory = snapshot.avatarDirectory ?: config.avatarDirectory
    val bindAddress = snapshot.startup.listenBind ?: snapshot.bindAddress ?: config.bindAddress
    val binaryPath = snapshot.binaryPath?.toString() ?: resolution.found?.displayPath
    val binarySource = snapshot.binarySource?.label ?: resolution.found?.source?.label
    // A stopped snapshot has no process state; fall back to the saved config
    // instead of claiming TLS is disabled.
    val tlsEnabled = if (snapshot.phase == ServerPhase.STOPPED) {
        config.tlsEnabled
    } else {
        snapshot.tlsEnabled
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        SynaCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(strings[StringKey.OVERVIEW_SERVER_STATUS], heading = true)
                Spacer(Modifier.weight(1f))
                StatusPill(snapshot.phase)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = statusHeadline(strings, snapshot.phase, missingBinary),
                color = SynaColors.Text,
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = statusDescription(strings, snapshot.phase, missingBinary),
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodyMedium,
            )

            if (snapshot.phase == ServerPhase.RUNNING || snapshot.phase == ServerPhase.STARTING) {
                Spacer(Modifier.height(18.dp))
                HorizontalDivider(color = SynaColors.Border)
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(38.dp)) {
                    Metric(
                        strings[StringKey.METRIC_PROCESS],
                        snapshot.pid?.toString() ?: "—",
                        mono = true,
                    )
                    Metric(
                        if (snapshot.phase == ServerPhase.STARTING) {
                            strings[StringKey.METRIC_STARTING_FOR]
                        } else {
                            strings[StringKey.METRIC_UPTIME]
                        },
                        uptimeLabel(strings, snapshot.startedAt),
                    )
                    Metric(strings[StringKey.METRIC_BINARY_SOURCE], binarySource ?: "—")
                }
            }

            if (snapshot.phase == ServerPhase.FAULT && snapshot.error != null &&
                !(missingBinary && snapshot.error.contains("Server binary not found"))
            ) {
                Spacer(Modifier.height(18.dp))
                Notice(
                    message = snapshot.error,
                    color = SynaColors.CoralBright,
                    title = strings[StringKey.NOTICE_PROCESS_ERROR],
                    liveRegion = true,
                )
            }

            if (missingBinary) {
                Spacer(Modifier.height(18.dp))
                Notice(
                    message = strings[StringKey.MISSING_BINARY_MESSAGE],
                    color = SynaColors.CoralBright,
                    title = strings[StringKey.TITLE_BINARY_NOT_FOUND],
                    liveRegion = true,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GhostButton(
                        strings[StringKey.BUTTON_OPEN_SETTINGS],
                        onOpenSettings,
                        color = SynaColors.CoralBright,
                    )
                    if (snapshot.phase == ServerPhase.FAULT) {
                        GhostButton(strings[StringKey.BUTTON_VIEW_LOGS], onOpenLogs)
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        BackupCard(
            state = backupState,
            restoreState = restoreState,
            restoreProgress = restoreProgress,
            config = config,
            autoStatus = autoStatus,
            binaryAvailable = !missingBinary,
            operationRunning = operationRunning,
            tlsEnabled = config.tlsEnabled,
            serverActive = snapshot.phase.isActive,
            relayRunning = snapshot.phase == ServerPhase.RUNNING,
            onBackupNow = onBackupNow,
            onSaveAutoBackup = onSaveAutoBackup,
            onRestore = onRestore,
            onConfirmRestore = onConfirmRestore,
            onDismissRestore = onDismissRestore,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(18.dp))

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 820.dp) {
                Column {
                    PairingPanel(snapshot, Modifier.fillMaxWidth(), advertisedUrl = config.advertisedUrl)
                    Spacer(Modifier.height(18.dp))
                    ServerDetailsCard(
                        configFile = configFile,
                        serverId = snapshot.startup.serverId,
                        advertisedUrl = config.advertisedUrl,
                        databasePath = databasePath,
                        blobDirectory = blobDirectory,
                        avatarDirectory = avatarDirectory,
                        bindAddress = bindAddress,
                        tlsEnabled = tlsEnabled,
                        tlsFingerprint = snapshot.startup.tlsFingerprint,
                        tlsCertificate = snapshot.startup.tlsCertificate,
                        binaryPath = binaryPath,
                        binarySource = binarySource,
                        onOpenLogs = onOpenLogs,
                        onOpenSettings = onOpenSettings,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    PairingPanel(snapshot, Modifier.weight(0.95f), advertisedUrl = config.advertisedUrl)
                    ServerDetailsCard(
                        configFile = configFile,
                        serverId = snapshot.startup.serverId,
                        advertisedUrl = config.advertisedUrl,
                        databasePath = databasePath,
                        blobDirectory = blobDirectory,
                        avatarDirectory = avatarDirectory,
                        bindAddress = bindAddress,
                        tlsEnabled = tlsEnabled,
                        tlsFingerprint = snapshot.startup.tlsFingerprint,
                        tlsCertificate = snapshot.startup.tlsCertificate,
                        binaryPath = binaryPath,
                        binarySource = binarySource,
                        onOpenLogs = onOpenLogs,
                        onOpenSettings = onOpenSettings,
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        SecurityBoundaryCard()

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ServerDetailsCard(
    configFile: String,
    serverId: String?,
    advertisedUrl: String,
    databasePath: String,
    blobDirectory: String,
    avatarDirectory: String,
    bindAddress: String,
    tlsEnabled: Boolean,
    tlsFingerprint: String?,
    tlsCertificate: String?,
    binaryPath: String?,
    binarySource: String?,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    SynaCard(modifier) {
        SectionLabel(strings[StringKey.SECTION_LOCAL_SERVER], heading = true)
        Spacer(Modifier.height(12.dp))
        DetailRow(
            label = strings[StringKey.LABEL_SERVER_ID],
            value = serverId?.chunked(4)?.joinToString(" ")
                ?: strings[StringKey.VALUE_NOT_REPORTED],
            copyValue = serverId,
            mono = true,
            valueColor = if (serverId == null) SynaColors.Faint else SynaColors.Text,
        )
        DetailRow(
            strings[StringKey.LABEL_DATABASE],
            databasePath,
            copyValue = databasePath,
            mono = true,
        )
        DetailRow(
            strings[StringKey.LABEL_BLOB_STORAGE],
            blobDirectory,
            copyValue = blobDirectory,
            mono = true,
        )
        DetailRow(
            strings[StringKey.LABEL_AVATAR_STORAGE],
            avatarDirectory,
            copyValue = avatarDirectory,
            mono = true,
        )
        DetailRow(strings[StringKey.LABEL_BIND], bindAddress, copyValue = bindAddress, mono = true)
        DetailRow(
            label = strings[StringKey.LABEL_ADVERTISED_URL],
            value = advertisedUrl.ifBlank { strings[StringKey.VALUE_NOT_SET] },
            copyValue = advertisedUrl.takeIf { it.isNotBlank() },
            mono = true,
            valueColor = if (advertisedUrl.isBlank()) SynaColors.Faint else SynaColors.Text,
        )
        DetailRow(
            label = strings[StringKey.LABEL_TLS],
            value = if (tlsEnabled) {
                strings[StringKey.TLS_ENABLED]
            } else {
                strings[StringKey.TLS_DISABLED]
            },
            valueColor = if (tlsEnabled) SynaColors.Green else SynaColors.CoralBright,
        )
        if (tlsFingerprint != null) {
            DetailRow(
                label = strings[StringKey.LABEL_TLS_FINGERPRINT],
                value = tlsFingerprint,
                copyValue = tlsFingerprint,
                mono = true,
            )
        }
        if (tlsCertificate != null) {
            DetailRow(
                strings[StringKey.LABEL_TLS_CERT],
                tlsCertificate,
                copyValue = tlsCertificate,
                mono = true,
            )
        }
        DetailRow(
            label = strings[StringKey.LABEL_BINARY],
            value = binaryPath ?: strings[StringKey.VALUE_NOT_FOUND],
            copyValue = binaryPath,
            mono = true,
            valueColor = if (binaryPath == null) SynaColors.CoralBright else SynaColors.Text,
        )
        DetailRow(
            label = strings[StringKey.METRIC_BINARY_SOURCE],
            value = binarySource ?: "—",
            valueColor = if (binarySource == null) SynaColors.Faint else SynaColors.Text,
        )
        DetailRow(
            strings[StringKey.LABEL_CONFIG_FILE],
            configFile,
            copyValue = configFile,
            mono = true,
        )
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = SynaColors.Border)
        Spacer(Modifier.height(12.dp))
        var probing by remember(advertisedUrl) { mutableStateOf(false) }
        var probeResult by remember(advertisedUrl) {
            mutableStateOf<ReachabilityProbeResult?>(null)
        }
        val scope = rememberCoroutineScope()
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(strings[StringKey.SECTION_PUBLIC_REACHABILITY], heading = true)
            Spacer(Modifier.weight(1f))
            GhostButton(
                text = if (probing) {
                    strings[StringKey.BUTTON_TESTING]
                } else {
                    strings[StringKey.BUTTON_TEST_URL]
                },
                enabled = advertisedUrl.isNotBlank() && !probing,
                onClick = {
                    scope.launch {
                        probing = true
                        try {
                            probeResult = ReachabilityProbe.probe(
                                advertisedUrl = advertisedUrl,
                                expectedServerId = serverId,
                                expectedTlsFingerprint = tlsFingerprint,
                            )
                        } finally {
                            probing = false
                        }
                    }
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            strings[StringKey.REACHABILITY_DESCRIPTION],
            color = SynaColors.Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        val result = probeResult
        if (result != null) {
            Spacer(Modifier.height(8.dp))
            Notice(
                message = result.message,
                color = if (result.reachable) SynaColors.Green else SynaColors.CoralBright,
                title = if (result.reachable) {
                    strings[StringKey.TITLE_URL_REACHABLE]
                } else {
                    strings[StringKey.TITLE_URL_FAILED]
                },
                liveRegion = true,
            )
        }
        if (advertisedUrl.isBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                strings[StringKey.NO_ADVERTISED_URL_HINT],
                color = SynaColors.Faint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GhostButton(strings[StringKey.BUTTON_VIEW_LOGS], onOpenLogs)
            GhostButton(strings[StringKey.BUTTON_SETTINGS], onOpenSettings)
        }
    }
}

@Composable
private fun SecurityBoundaryCard() {
    val strings = LocalUiStrings.current
    SynaCard(Modifier.fillMaxWidth()) {
        SectionLabel(strings[StringKey.SECTION_SECURITY_BOUNDARY], heading = true)
        Spacer(Modifier.height(12.dp))
        BoundaryItem(
            strings[StringKey.SECURITY_SUPERVISOR_TITLE],
            strings[StringKey.SECURITY_SUPERVISOR_TEXT],
        )
        BoundaryItem(
            strings[StringKey.SECURITY_PAIRING_TITLE],
            strings[StringKey.SECURITY_PAIRING_TEXT],
        )
        BoundaryItem(
            strings[StringKey.SECURITY_SMALL_TITLE],
            strings[StringKey.SECURITY_SMALL_TEXT],
        )
        BoundaryItem(
            strings[StringKey.SECURITY_BACKUP_TITLE],
            strings[StringKey.SECURITY_BACKUP_TEXT],
        )
        BoundaryItem(
            strings[StringKey.SECURITY_TLS_TITLE],
            strings[StringKey.SECURITY_TLS_TEXT],
        )
    }
}

@Composable
private fun BoundaryItem(title: String, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "•",
            modifier = Modifier.width(18.dp),
            color = SynaColors.Coral,
            fontFamily = FontFamily.Monospace,
        )
        Column(Modifier.weight(1f)) {
            Text(title, color = SynaColors.Text, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(2.dp))
            Text(text, color = SynaColors.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun uptimeLabel(strings: UiStrings, startedAt: Instant?): String {
    var now by remember(startedAt) { mutableStateOf(Instant.now()) }

    LaunchedEffect(startedAt) {
        while (startedAt != null) {
            now = Instant.now()
            delay(1_000)
        }
    }

    if (startedAt == null) return "—"
    val totalSeconds = Duration.between(startedAt, now).seconds.coerceAtLeast(0)
    val days = totalSeconds / 86_400
    val hours = (totalSeconds % 86_400) / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return strings.durationLabel(days, hours, minutes, seconds)
}

private fun statusHeadline(
    strings: UiStrings,
    phase: ServerPhase,
    missingBinary: Boolean,
): String = when (phase) {
    ServerPhase.STOPPED -> if (missingBinary) {
        strings[StringKey.HEADLINE_NO_BINARY]
    } else {
        strings[StringKey.HEADLINE_STOPPED]
    }
    ServerPhase.STARTING -> strings[StringKey.HEADLINE_STARTING]
    ServerPhase.RUNNING -> strings[StringKey.HEADLINE_RUNNING]
    ServerPhase.STOPPING -> strings[StringKey.HEADLINE_STOPPING]
    ServerPhase.FAULT -> strings[StringKey.HEADLINE_FAULT]
}

private fun statusDescription(
    strings: UiStrings,
    phase: ServerPhase,
    missingBinary: Boolean,
): String = when (phase) {
    ServerPhase.STOPPED -> if (missingBinary) {
        strings[StringKey.DESC_STOPPED_NO_BINARY]
    } else {
        strings[StringKey.DESC_STOPPED]
    }
    ServerPhase.STARTING -> strings[StringKey.DESC_STARTING]
    ServerPhase.RUNNING -> strings[StringKey.DESC_RUNNING]
    ServerPhase.STOPPING -> strings[StringKey.DESC_STOPPING]
    ServerPhase.FAULT -> strings[StringKey.DESC_FAULT]
}

private fun resolveDatabaseForDisplay(raw: String): String =
    runCatching { PlatformPaths.resolveUserPath(raw).toString() }.getOrElse { raw }
