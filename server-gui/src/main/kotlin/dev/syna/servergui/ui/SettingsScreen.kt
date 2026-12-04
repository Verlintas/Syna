package dev.syna.servergui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.syna.servergui.core.AppConfig
import dev.syna.servergui.core.LanguagePreference
import dev.syna.servergui.core.ServerBinaryResolver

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

    val resolution = remember(draft.serverBinaryPath, refresh) {
        resolver.resolve(draft.serverBinaryPath)
    }
    val validation = draft.validate()
    val dirty = !draft.normalized().editableEquals(config)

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
                value = draft.bindAddress,
                onValueChange = { draft = draft.copy(bindAddress = it) },
                label = strings[StringKey.SETTINGS_BIND_LABEL],
                enabled = !locked,
                mono = true,
                supportingText = strings[StringKey.SETTINGS_BIND_SUPPORT],
                isError = validation?.contains("bind") == true || validation?.contains("port") == true,
            )
            Spacer(Modifier.height(12.dp))
            ServerReachabilityNotice(draft.bindAddress, draft.advertisedUrl, draft.tlsEnabled)
            Spacer(Modifier.height(8.dp))
            TunnelClientLinks()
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
            if (draft.tlsEnabled) {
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
                    enabled = !locked && validation == null && dirty,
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
