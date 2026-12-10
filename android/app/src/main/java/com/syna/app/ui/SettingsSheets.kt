package com.syna.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import android.app.KeyguardManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.outlined.ArrowBackIos
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.syna.app.AppIconChangeResult
import com.syna.app.AppIconChoice
import com.syna.app.AppIconManager
import com.syna.app.R
import com.syna.app.data.AccentTheme
import com.syna.app.data.Appearance
import com.syna.app.data.BannedUser
import com.syna.app.data.displayNameFor
import com.syna.app.data.isHex32
import com.syna.core.synaIdHuman
import com.syna.app.data.ChatWallpaper
import com.syna.app.data.CreatedInvite
import com.syna.app.data.InviteSummary
import com.syna.app.data.OwnerTransferPolicy
import com.syna.app.data.PatternStyle
import com.syna.app.data.ServerAddressPreview
import com.syna.app.data.ServerMemberSummary
import com.syna.app.data.Settings
import java.io.File
import com.syna.app.data.UiSnapshot
import com.syna.app.ui.LocalSynaVisuals

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: Settings,
    onSettingsChange: (Settings) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val filesDir = remember(context) { context.applicationContext.filesDir }
    val cacheDir = remember(context) { context.applicationContext.cacheDir }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var scale by remember(settings.uiScale) { mutableFloatStateOf(settings.uiScale.coerceIn(0.8f, 1.3f)) }
    var storage by remember { mutableStateOf<StorageSnapshot?>(null) }
    var storageBusy by remember { mutableStateOf(false) }
    var storageStatus by remember { mutableStateOf<String?>(null) }
    var storageFailed by remember { mutableStateOf(false) }
    var pendingStorageClear by remember { mutableStateOf<StorageClearTarget?>(null) }

    fun clearStorage(target: StorageClearTarget) {
        if (storageBusy) return
        scope.launch {
            storageBusy = true
            storageStatus = null
            storageFailed = false
            try {
                val (result, refreshed) = withContext(Dispatchers.IO) {
                    StorageUsage.clear(cacheDir, target) to StorageUsage.snapshot(filesDir, cacheDir)
                }
                storage = refreshed
                storageFailed = !result.complete
                storageStatus = when {
                    !result.complete ->
                        "Some temporary files could not be cleared. Close other apps and try again."
                    result.deletedBytes == 0L -> "There was nothing left to clear."
                    target == StorageClearTarget.TEMPORARY_MEDIA ->
                        "Cleared ${StorageUsage.format(result.deletedBytes)} of temporary media."
                    else ->
                        "Cleared ${StorageUsage.format(result.deletedBytes)} of app cache."
                }
            } catch (failure: Exception) {
                storageFailed = true
                storageStatus = failure.message?.takeIf { it.isNotBlank() }
                    ?: "The cache could not be cleared."
            } finally {
                storageBusy = false
            }
        }
    }

    LaunchedEffect(filesDir, cacheDir) {
        storageBusy = true
        try {
            storage = withContext(Dispatchers.IO) {
                StorageUsage.snapshot(filesDir, cacheDir)
            }
        } catch (failure: Exception) {
            storageFailed = true
            storageStatus = failure.message?.takeIf { it.isNotBlank() }
                ?: "Local storage could not be measured."
        } finally {
            storageBusy = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetDismissSemantics(onDismiss)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                "Appearance",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Themes, colors, and interface scale are local to this device.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(26.dp))
            SettingLabel("Accent")
            AccentTheme.entries.chunked(3).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    row.forEach { theme ->
                        AccentChoice(
                            theme = theme,
                            selected = settings.accent == theme,
                            onClick = { onSettingsChange(settings.copy(accent = theme)) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            SettingLabel("Appearance")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Appearance.entries.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { appearance ->
                            FilterChip(
                                selected = settings.appearance == appearance,
                                onClick = { onSettingsChange(settings.copy(appearance = appearance)) },
                                label = { Text(appearanceLabel(appearance)) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = chipColors(visuals),
                            )
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            SettingLabel("Interface scale")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Slider(
                    value = scale,
                    onValueChange = { scale = it },
                    valueRange = 0.8f..1.3f,
                    steps = 9,
                    onValueChangeFinished = {
                        onSettingsChange(settings.copy(uiScale = scale))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .a11yLabel("Interface scale"),
                )
                Spacer(Modifier.width(12.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = scalePreviewLabel(scale),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
            Text(
                "Scales the entire interface, including spacing, controls, and text.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(26.dp))
            SettingLabel("Background pattern")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PatternStyle.entries.forEach { pattern ->
                    FilterChip(
                        selected = settings.pattern == pattern,
                        onClick = { onSettingsChange(settings.copy(pattern = pattern)) },
                        label = { Text(patternLabel(pattern)) },
                        shape = RoundedCornerShape(12.dp),
                        colors = chipColors(visuals),
                    )
                }
            }
            Spacer(Modifier.height(26.dp))
            SettingLabel("App icon")
            AppIconSettingsSection()
            Spacer(Modifier.height(26.dp))
            SettingLabel("Notifications")
            NotificationSettingsSection()
            Spacer(Modifier.height(26.dp))
            SettingLabel("Privacy")
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Read receipts", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Send a receipt when you open a chat. On by default; turn off anytime.",
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.mutedText,
                            )
                        }
                        Switch(
                            checked = settings.readReceipts,
                            onCheckedChange = { onSettingsChange(settings.copy(readReceipts = it)) },
                            modifier = Modifier.a11yLabel("Read receipts"),
                        )
                    }
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Typing indicators", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Let contacts see when you are typing. On by default; turn off anytime.",
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.mutedText,
                            )
                        }
                        Switch(
                            checked = settings.typingIndicators,
                            onCheckedChange = { onSettingsChange(settings.copy(typingIndicators = it)) },
                            modifier = Modifier.a11yLabel("Typing indicators"),
                        )
                    }
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Hide notification details", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Show only “Syna” and “New message” on the lock screen. " +
                                    "Message content is never shown.",
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.mutedText,
                            )
                        }
                        Switch(
                            checked = settings.hideNotificationDetails,
                            onCheckedChange = {
                                onSettingsChange(settings.copy(hideNotificationDetails = it))
                            },
                            modifier = Modifier.a11yLabel("Hide notification details"),
                        )
                    }
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Push wakeups", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Let a UnifiedPush distributor wake Syna to sync. Turning it off " +
                                    "removes the relay endpoint and the distributor stops seeing " +
                                    "wake timing; the app still receives while it is open.",
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.mutedText,
                            )
                        }
                        Switch(
                            checked = settings.pushNotificationsEnabled,
                            onCheckedChange = {
                                onSettingsChange(settings.copy(pushNotificationsEnabled = it))
                            },
                            modifier = Modifier.a11yLabel("Push wakeups"),
                        )
                    }
                }
            }
            Spacer(Modifier.height(26.dp))
            SettingLabel("Storage")
            StorageSettingsSection(
                snapshot = storage,
                busy = storageBusy,
                status = storageStatus,
                failed = storageFailed,
                onClearTemporaryMedia = {
                    pendingStorageClear = StorageClearTarget.TEMPORARY_MEDIA
                },
                onClearAppCache = {
                    pendingStorageClear = StorageClearTarget.APP_CACHE
                },
            )
            Spacer(Modifier.height(22.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("Done")
            }
        }
    }
    pendingStorageClear?.let { target ->
        val temporaryMedia = target == StorageClearTarget.TEMPORARY_MEDIA
        AlertDialog(
            onDismissRequest = { if (!storageBusy) pendingStorageClear = null },
            title = {
                Text(if (temporaryMedia) "Clear temporary media?" else "Clear app cache?")
            },
            text = {
                Text(
                    if (temporaryMedia) {
                        "This deletes decrypted copies from the app cache. Encrypted attachments, " +
                            "messages, identity, and keys stay on this device. Media is decrypted " +
                            "again the next time you open it."
                    } else {
                        "This deletes every temporary file in the app cache, including decrypted " +
                            "media and voice previews. Encrypted attachments, messages, identity, " +
                            "and keys stay on this device. Nothing on the server changes."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !storageBusy,
                    onClick = {
                        pendingStorageClear = null
                        clearStorage(target)
                    },
                ) {
                    Text("Clear", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !storageBusy,
                    onClick = { pendingStorageClear = null },
                ) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun StorageSettingsSection(
    snapshot: StorageSnapshot?,
    busy: Boolean,
    status: String?,
    failed: Boolean,
    onClearTemporaryMedia: () -> Unit,
    onClearAppCache: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Local storage", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = storageSummaryLabel(snapshot),
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
                if (busy) {
                    Spacer(Modifier.width(10.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
            HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
            StorageSizeRow("Encrypted attachments", snapshot?.encryptedAttachments)
            HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
            StorageSizeRow("Decrypted media", snapshot?.decryptedMedia)
            HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
            StorageSizeRow("Other app cache", snapshot?.otherCache)
            HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
            StorageSizeRow("Avatar cache", snapshot?.avatarCache)
            HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
            StorageSizeRow("Encrypted app state", snapshot?.encryptedState)
            HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
            Text(
                "Encrypted attachments stay; this only clears temporary decrypted copies. " +
                    "Messages, identity, keys, avatar images, and encrypted attachments are " +
                    "never deleted. Server storage is unaffected.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            )
            HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
            StorageActionRow(
                title = "Clear temporary media",
                subtitle = "Removes decrypted copies that can be recreated from encrypted files.",
                enabled = !busy && snapshot != null && snapshot.decryptedMedia.bytes > 0L,
                onClick = onClearTemporaryMedia,
            )
            HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
            StorageActionRow(
                title = "Clear app cache",
                subtitle = "Removes all temporary files in this app's cache. Keeps everything else.",
                enabled = !busy && snapshot != null && snapshot.appCache.bytes > 0L,
                onClick = onClearAppCache,
            )
            if (status != null) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed) visuals.danger else visuals.accent,
                    modifier = Modifier
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .politeLiveRegion(),
                )
            }
        }
    }
}

@Composable
private fun StorageSizeRow(title: String, usage: StorageSize?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = storageSizeLabel(usage),
            style = MaterialTheme.typography.bodySmall,
            color = LocalSynaVisuals.current.mutedText,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun StorageActionRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = LocalSynaVisuals.current.mutedText,
            )
        }
        Spacer(Modifier.width(8.dp))
        TextButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .a11yLabel(title),
        ) {
            Text("Clear")
        }
    }
}

private fun storageSummaryLabel(snapshot: StorageSnapshot?): String {
    if (snapshot == null) return "Calculating local storage…"
    if (snapshot.localFiles == 0) return "Nothing stored locally"
    return "${StorageUsage.format(snapshot.localBytes)} · ${storageFileCount(snapshot.localFiles)}"
}

private fun storageSizeLabel(usage: StorageSize?): String {
    if (usage == null) return "…"
    val size = StorageUsage.format(usage.bytes)
    if (usage.files == 0) return size
    if (usage.truncated) return "$size · ${usage.files}+ files"
    return "$size · ${usage.files} ${if (usage.files == 1) "file" else "files"}"
}

private fun storageFileCount(files: Int): String =
    if (files == 1) "1 file" else "$files files"

@Composable
private fun chipColors(visuals: SynaVisuals) = FilterChipDefaults.filterChipColors(
    containerColor = Color.Transparent,
    labelColor = visuals.mutedText,
    selectedContainerColor = visuals.accent.copy(alpha = 0.15f),
    selectedLabelColor = visuals.accent,
)

@Composable
private fun SettingLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(bottom = 10.dp)
            .headingSemantics(),
    )
}

@Composable
private fun AppIconSettingsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val visuals = LocalSynaVisuals.current
    var selected by remember { mutableStateOf<AppIconChoice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusFailed by remember { mutableStateOf(false) }

    LaunchedEffect(context) {
        selected = withContext(Dispatchers.IO) {
            try {
                AppIconManager.currentChoice(context)
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                AppIconChoice.DEFAULT
            }
        }
    }

    fun choose(choice: AppIconChoice) {
        if (busy || selected == choice) return
        busy = true
        status = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    AppIconManager.select(context, choice)
                } catch (failure: Exception) {
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    AppIconChangeResult(
                        choice = choice,
                        applied = false,
                        message = "The launcher icon could not be changed. The previous icon is still selected.",
                    )
                }
            }
            // Re-read Android's actual state instead of trusting the local
            // variable, so a partial switch never shows a false selection.
            selected = withContext(Dispatchers.IO) {
                try {
                    AppIconManager.currentChoice(context)
                } catch (failure: Exception) {
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    result.choice
                }
            }
            statusFailed = !result.applied
            status = when {
                !result.applied ->
                    result.message ?: "The launcher icon could not be changed."
                result.message != null -> result.message
                else -> "${result.choice.label} icon selected."
            }
            busy = false
        }
    }

    Text(
        "Choose the icon shown on your home screen.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(10.dp))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppIconChoice.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { choice ->
                    AppIconTile(
                        choice = choice,
                        selected = selected == choice,
                        enabled = !busy && selected != null,
                        onClick = { choose(choice) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }

    if (selected == null || busy) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                if (selected == null) "Reading the current icon…" else "Applying the icon…",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
        }
    }

    status?.let { message ->
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = if (statusFailed) visuals.danger else visuals.accent,
            modifier = Modifier.politeLiveRegion(),
        )
    }

    Spacer(Modifier.height(8.dp))
    Text(
        "Applies immediately. Some launchers need a moment or a restart, and the icon " +
            "may briefly move or reorder.",
        style = MaterialTheme.typography.bodySmall,
        color = visuals.mutedText,
    )
}

@Composable
private fun AppIconTile(
    choice: AppIconChoice,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        modifier = modifier
            .heightIn(min = 96.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .a11yLabel("${choice.label} app icon"),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) {
            visuals.accent.copy(alpha = 0.12f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) visuals.accent else visuals.outline.copy(alpha = 0.5f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.size(60.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppIconPreview(
                    choice = choice,
                    modifier = Modifier.size(52.dp),
                )
                if (selected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(20.dp)
                            .background(visuals.accent, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = choice.label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AppIconPreview(choice: AppIconChoice, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val sizePx = with(density) { 64.dp.roundToPx() }
    val image = remember(choice, context, sizePx) {
        try {
            ContextCompat.getDrawable(context, appIconMipmapRes(choice))
                ?.toBitmap(width = sizePx, height = sizePx)
                ?.asImageBitmap()
        } catch (failure: RuntimeException) {
            null
        }
    }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = choice.label.take(1),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun appIconMipmapRes(choice: AppIconChoice): Int = when (choice) {
    AppIconChoice.BLACK_BLEND -> R.mipmap.ic_launcher_black_blend
    AppIconChoice.BLACK_MELTING -> R.mipmap.ic_launcher_black_melting
    AppIconChoice.WHITE_BLEND -> R.mipmap.ic_launcher_white_blend
    AppIconChoice.WHITE_WAVE -> R.mipmap.ic_launcher_white_wave
    AppIconChoice.SPECIAL_GOLD -> R.mipmap.ic_launcher_special_gold
    AppIconChoice.SPECIAL_TRANS -> R.mipmap.ic_launcher_special_trans
}

@Composable
private fun AccentChoice(theme: AccentTheme, selected: Boolean, onClick: () -> Unit) {
    val color = when (theme) {
        AccentTheme.CORAL, AccentTheme.AMBER -> Color(0xFFFF6B5F)
        AccentTheme.TEAL, AccentTheme.INDIGO -> Color(0xFF5C6BFF)
        AccentTheme.RAINBOW -> Color(0xFF9B7BFF)
        AccentTheme.MONO -> Color(0xFF8D8D96)
    }
    val label = accentLabel(theme)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .widthIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(
                    if (theme == AccentTheme.RAINBOW) {
                        Brush.sweepGradient(
                            listOf(
                                Color(0xFF4DE1FF),
                                Color(0xFF7C5CFF),
                                Color(0xFFC44BFF),
                                Color(0xFFFF4F9A),
                                Color(0xFFFF6B5F),
                                Color(0xFFFFD08A),
                                Color(0xFF7DF9D2),
                                Color(0xFF4DE1FF),
                            ),
                        )
                    } else {
                        Brush.linearGradient(listOf(color, color))
                    },
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = Color(0xFF111214),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WallpaperSheet(
    settings: Settings,
    onSettingsChange: (Settings) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dark = LocalSynaVisuals.current.dark
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .sheetDismissSemantics(onDismiss)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                "Chat background",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Wallpaper applies only to conversations. Pattern is shared with the rest of the app.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(22.dp))
            ChatWallpaper.entries.chunked(2).forEach { row ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(bottom = 12.dp),
                ) {
                    row.forEach { wallpaper ->
                        WallpaperChoice(
                            wallpaper = wallpaper,
                            selected = settings.wallpaper == wallpaper,
                            dark = dark,
                            onClick = { onSettingsChange(settings.copy(wallpaper = wallpaper, wallpaperPath = "")) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            CustomWallpaperRow(
                settings = settings,
                onSettingsChange = onSettingsChange,
            )
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Done")
            }
        }
    }
}

@Composable
private fun CustomWallpaperRow(
    settings: Settings,
    onSettingsChange: (Settings) -> Unit,
) {
    val context = LocalContext.current
    val visuals = LocalSynaVisuals.current
    val scope = rememberCoroutineScope()
    var importing by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(false)
    }
    var error by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                importing = true
                error = null
                try {
                    val target = withContext(Dispatchers.IO) {
                        val target = File(context.filesDir, "chat-wallpaper")
                        val input = context.contentResolver.openInputStream(uri)
                            ?: error("The image could not be opened.")
                        try {
                            input.use { stream ->
                                target.outputStream().use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    var total = 0
                                    while (true) {
                                        val read = stream.read(buffer)
                                        if (read < 0) break
                                        total += read
                                        require(total <= 25 * 1024 * 1024) {
                                            "Wallpaper images are limited to 25 MiB."
                                        }
                                        output.write(buffer, 0, read)
                                    }
                                }
                            }
                            // Sample the validation decode to the same bound
                            // used when the wallpaper is displayed; never decode
                            // a 25 MiB camera original at full resolution here.
                            val bounds = BitmapFactory.Options().apply {
                                inJustDecodeBounds = true
                            }
                            BitmapFactory.decodeFile(target.absolutePath, bounds)
                            require(bounds.outWidth > 0 && bounds.outHeight > 0) {
                                "That file is not a supported image."
                            }
                            var sample = 1
                            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) {
                                sample *= 2
                            }
                            val options = BitmapFactory.Options().apply { inSampleSize = sample }
                            require(BitmapFactory.decodeFile(target.absolutePath, options) != null) {
                                "That file is not a supported image."
                            }
                            target
                        } catch (failure: Exception) {
                            target.delete()
                            throw failure
                        }
                    }
                    onSettingsChange(
                        settings.copy(
                            wallpaperPath = target.absolutePath,
                            wallpaper = com.syna.app.data.ChatWallpaper.NONE,
                        ),
                    )
                } catch (failure: Exception) {
                    error = failure.message ?: "The image could not be imported."
                } finally {
                    importing = false
                }
            }
        }
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (settings.wallpaperPath.isNotBlank()) {
            visuals.accent.copy(alpha = 0.12f)
        } else {
            visuals.surface
        },
        border = BorderStroke(
            1.dp,
            if (settings.wallpaperPath.isNotBlank()) visuals.accent.copy(alpha = 0.45f) else visuals.outline,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = !importing,
                onClickLabel = "Choose custom photo",
                onClick = { picker.launch("image/*") },
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                androidx.compose.material.icons.Icons.Outlined.Image,
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(21.dp),
            )
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        importing -> "Importing photo…"
                        settings.wallpaperPath.isNotBlank() -> "Custom photo selected"
                        else -> "Custom photo"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = when {
                        importing -> "Preparing the image"
                        settings.wallpaperPath.isNotBlank() -> "Applies to chats only"
                        else -> "Choose an image from this device"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
            }
            if (settings.wallpaperPath.isNotBlank()) {
                TextButton(
                    onClick = {
                        onSettingsChange(settings.copy(wallpaperPath = ""))
                    },
                ) {
                    Text("Remove", color = visuals.danger)
                }
            } else {
                Text(
                    text = if (importing) "Importing…" else "Choose",
                    style = MaterialTheme.typography.labelLarge,
                    color = visuals.accent,
                )
            }
        }
    }
    if (error != null) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = error.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = visuals.danger,
            modifier = Modifier.politeLiveRegion(),
        )
    }
}

@Composable
private fun WallpaperChoice(
    wallpaper: ChatWallpaper,
    selected: Boolean,
    dark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.selectable(
            selected = selected,
            role = Role.RadioButton,
            onClick = onClick,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) LocalSynaVisuals.current.accent else MaterialTheme.colorScheme.outline,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(76.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(76.dp)
                    .background(Brush.verticalGradient(wallpaperColors(wallpaper, dark))),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    BadgeCheck(
                        color = LocalSynaVisuals.current.accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = wallpaperLabel(wallpaper),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdentitySheet(
    name: String,
    synaIdHuman: String,
    avatarPath: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetDismissSemantics(onDismiss)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 28.dp)
                .padding(bottom = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            InitialAvatar(
                name = name.ifBlank { "You" },
                seed = synaIdHuman,
                size = 84.dp,
                ring = LocalSynaVisuals.current.accent,
                avatarPath = avatarPath,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = name.ifBlank { "You" },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Your Syna ID",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(22.dp))
            QrCode(
                payload = synaIdHuman,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp),
            )
            Spacer(Modifier.height(20.dp))
            Text(
                text = synaIdHuman,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { copyText(context, "Syna ID", synaIdHuman) },
                shape = RoundedCornerShape(15.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = androidx.compose.material.icons.Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(9.dp))
                Text("Copy Syna ID")
            }
            Spacer(Modifier.height(18.dp))
            Text(
                text = "Share this ID in person. Your name and avatar are visible to the server; " +
                    "your messages stay end-to-end encrypted. There is no recovery if this device is lost.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerDetailsSheet(
    snapshot: UiSnapshot,
    onDismiss: () -> Unit,
    onReconnect: () -> Unit,
    onPreviewServerAddress: suspend (String) -> ServerAddressPreview,
    onChangeServerAddress: suspend (String, String, String, String, Boolean) -> Unit,
    onDismissInviteLinksMayBeStale: suspend () -> Unit,
    onUpdateServerName: suspend (String) -> Unit,
    onUpdateServerAvatar: suspend (Uri) -> Unit,
    onClearServerAvatar: suspend () -> Unit,
    onSetBackgroundSync: suspend (Boolean) -> Unit,
    onListMembers: suspend () -> List<ServerMemberSummary>,
    onCreateInvite: suspend () -> CreatedInvite,
    onListInvites: suspend () -> List<InviteSummary>,
    onRevokeInvite: suspend (String) -> Unit,
    onListBans: suspend () -> List<BannedUser>,
    onCreateBan: suspend (String, String?) -> Unit,
    onUnban: suspend (String) -> Unit,
    onTransferOwnership: suspend (String) -> Unit,
    onLeaveServer: suspend () -> Unit,
    onRemoveActiveServer: suspend () -> Unit,
) {
    val context = LocalContext.current
    val state = snapshot.state
    val visuals = LocalSynaVisuals.current
    val scope = rememberCoroutineScope()
    val https = state.serverUrl.startsWith("https://")
    val tlsPin = tlsPinTrustLabel(
        source = state.tlsPinSource,
        fingerprint = state.tlsFingerprintHex,
        isHttps = https,
    )
    fun resolveMemberName(idHex: String): String? {
        val normalized = idHex.trim()
        if (normalized.isBlank()) return null
        val name = state.displayNameFor(normalized)
        return name.takeIf { it.isNotBlank() && !it.equals(normalized, ignoreCase = true) }
    }
    var showEditName by remember { mutableStateOf(false) }
    var showChangeAddress by remember { mutableStateOf(false) }
    var showRemoveAvatar by remember { mutableStateOf(false) }
    var showInvites by remember { mutableStateOf(false) }
    var showMembers by remember { mutableStateOf(false) }
    var showBans by remember { mutableStateOf(false) }
    var showTransfer by remember { mutableStateOf(false) }
    var showLeave by remember { mutableStateOf(false) }
    var showRemoveLocal by remember { mutableStateOf(false) }
    var removeLocalBusy by remember { mutableStateOf(false) }
    var removeLocalError by remember { mutableStateOf<String?>(null) }
    var leaveText by remember { mutableStateOf("") }
    var leaveBusy by remember { mutableStateOf(false) }
    var leaveError by remember { mutableStateOf<String?>(null) }
    var avatarBusy by remember { mutableStateOf(false) }
    var avatarError by remember { mutableStateOf<String?>(null) }
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                avatarBusy = true
                avatarError = null
                try {
                    onUpdateServerAvatar(uri)
                } catch (failure: Exception) {
                    avatarError = failure.message ?: "The server photo could not be updated."
                } finally {
                    avatarBusy = false
                }
            }
        }
    }
    BackHandler(onBack = onDismiss)
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .heightIn(min = 58.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HeaderIconButton(
                    icon = Icons.AutoMirrored.Outlined.ArrowBackIos,
                    contentDescription = "Back",
                    onClick = onDismiss,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "Server",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.headingSemantics(),
                )
            }
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .weight(1f)
                    .align(Alignment.CenterHorizontally)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 30.dp),
            ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ServerAvatar(
                    size = 54.dp,
                    connected = snapshot.connected,
                    avatarPath = state.serverAvatarPath,
                )
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        text = state.serverName.ifBlank { "Syna server" },
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.headingSemantics(),
                    )
                    Text(
                        text = when {
                            !snapshot.connected -> "Offline"
                            state.serverRole == "owner" -> "Connected · Owner"
                            else -> "Connected · Member"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (snapshot.connected) LocalSynaVisuals.current.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Server verification, when available, reflects operator identity and service " +
                    "health — not the security of DMs or groups. Message content is protected " +
                    "end to end. For the strongest trust, run your own server.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
            if (state.serverRole == "owner") {
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { showEditName = true }, enabled = !avatarBusy) {
                        Text("Edit name")
                    }
                    TextButton(
                        onClick = {
                            avatarPicker.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly,
                                ),
                            )
                        },
                        enabled = !avatarBusy,
                    ) {
                        Text(if (state.serverAvatarPath.isBlank()) "Add photo" else "Change photo")
                    }
                }
                if (state.serverAvatarPath.isNotBlank()) {
                    TextButton(
                        onClick = { showRemoveAvatar = true },
                        enabled = !avatarBusy,
                    ) { Text("Remove photo") }
                }
                TextButton(
                    onClick = { showInvites = true },
                    enabled = !avatarBusy,
                ) { Text("Invites") }
                TextButton(
                    onClick = { showMembers = true },
                    enabled = !avatarBusy,
                ) { Text("Members") }
                TextButton(
                    onClick = { showBans = true },
                    enabled = !avatarBusy,
                ) { Text("Bans") }
                TextButton(
                    onClick = { showTransfer = true },
                    enabled = !avatarBusy,
                ) { Text("Transfer ownership") }
                if (avatarError != null) {
                    Text(
                        avatarError.orEmpty(),
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
            Spacer(Modifier.height(26.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f)) {
                    DetailRow(
                        label = "Address",
                        value = state.serverUrl,
                        copyable = true,
                        copyLabel = "Server address",
                    )
                }
                TextButton(
                    onClick = { showChangeAddress = true },
                    enabled = !avatarBusy,
                    modifier = Modifier.a11yLabel("Change server address"),
                ) {
                    Text("Change address")
                }
            }
            if (state.inviteLinksMayBeStale) {
                Spacer(Modifier.height(10.dp))
                InlineNotice(
                    text = "This server moved to a new address. Setup and group invite links " +
                        "shared before the move still use the old address; create new links " +
                        "before sharing. Existing links were not revoked.",
                    tone = NoticeTone.WARNING,
                )
                TextButton(
                    onClick = {
                        scope.launch {
                            runCatching { onDismissInviteLinksMayBeStale() }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Dismiss invite-link notice")
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            DetailRow(
                label = "Server ID",
                value = formatServerIdHuman(state.serverIdHex),
                copyable = true,
                copyLabel = "Server ID",
                monospace = true,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            DetailRow(
                label = "Fingerprint",
                value = state.serverFingerprintHex,
                copyable = true,
                copyLabel = "Server fingerprint",
                monospace = true,
            )
            if (state.tlsFingerprintHex.isNotBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                DetailRow(
                    label = "Certificate fingerprint",
                    value = state.tlsFingerprintHex,
                    copyable = true,
                    copyLabel = "TLS certificate fingerprint",
                    monospace = true,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            DetailRow(
                label = "Certificate trust",
                value = tlsPin.title,
            )
            Text(
                tlsPin.detail,
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            DetailRow(
                label = "Transport",
                value = tlsPinTransportSummary(
                    source = state.tlsPinSource,
                    fingerprint = state.tlsFingerprintHex,
                    isHttps = https,
                ),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            DetailRow(label = "Protocol", value = "Syna Protocol v0.1 · Suite Classic")
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            DetailRow(label = "Mailbox cursor", value = state.lastProcessedSeq.toString())
            if (state.serverUrl.startsWith("http://")) {
                Spacer(Modifier.height(18.dp))
                InlineNotice(
                    text = "Plain HTTP transport. TLS, the signed server hello, and certificate " +
                        "pinning are not active on this connection.",
                )
            }
            if (!snapshot.connected) {
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onReconnect,
                    shape = RoundedCornerShape(15.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Reconnect")
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(
                "This identity can be added to multiple servers. Contacts, groups, messages, " +
                    "and sessions are kept separately for each server.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(22.dp))
            Text(
                "What this server can see",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(8.dp))
            Surface(
                color = visuals.raised,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    ServerPrivacyLine(
                        "Account metadata",
                        "Syna ID, display name, avatar, profile version, server role, and bans.",
                    )
                    ServerPrivacyLine(
                        "Routing metadata",
                        "Sender and recipient IDs, group IDs, timestamps, envelope sizes, " +
                            "delivery sequence, and your IP address.",
                    )
                    ServerPrivacyLine(
                        "Not readable",
                        "Message text, attachment bytes, voice notes, file keys, and local " +
                            "contact names. These stay end-to-end encrypted.",
                    )
                    ServerPrivacyLine(
                        "Retention",
                        "The relay may retain encrypted envelopes until expiry and in operator " +
                            "backups. Deleting a message for you does not recall it from others.",
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Background delivery",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "Keep receiving messages for this server while another server is open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Switch(
                    checked = state.backgroundSync,
                    onCheckedChange = { checked ->
                        scope.launch { runCatching { onSetBackgroundSync(checked) } }
                    },
                    modifier = Modifier.a11yLabel("Background delivery for this server"),
                )
            }
            Spacer(Modifier.height(10.dp))
            if (state.serverRole == "owner") {
                Text(
                    "Server name and photo are server-visible metadata. Only the owner can change them.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
            }
            TextButton(
                onClick = {
                    copyText(context, "Server fingerprint", state.serverFingerprintHex)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Copy fingerprint")
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            Spacer(Modifier.height(12.dp))
            TextButton(
                onClick = {
                    removeLocalError = null
                    showRemoveLocal = true
                },
                enabled = !avatarBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Remove from this device")
            }
            Text(
                "Keeps the identity on the relay but removes this server and its local data " +
                    "from this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = {
                    leaveText = ""
                    leaveError = null
                    showLeave = true
                },
                enabled = !avatarBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Leave and delete identity on server", color = visuals.danger)
            }
            Text(
                "Permanently deletes this identity on the relay, removes local server data, " +
                    "and cannot be undone.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
            }
        }
    }
    if (showChangeAddress) {
        ChangeServerAddressDialog(
            currentServerUrl = state.serverUrl,
            serverName = state.serverName,
            onPreview = onPreviewServerAddress,
            onChange = onChangeServerAddress,
            onDismiss = { showChangeAddress = false },
            onApplied = {
                showChangeAddress = false
                onDismiss()
            },
        )
    }
    if (showRemoveLocal) {
        AlertDialog(
            onDismissRequest = { if (!removeLocalBusy) showRemoveLocal = false },
            title = { Text("Remove this server from the device?") },
            text = {
                Column {
                    Text(
                        "Your identity and account stay on the relay. This device loses the " +
                            "server's contacts, groups, messages, drafts, and cached media. " +
                            "You can add the server again later with a new invite.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    if (state.serverRole == "owner") {
                        Spacer(Modifier.height(8.dp))
                        InlineNotice(
                            text = "You are the owner. Removing this server from the device " +
                                "does not transfer ownership or delete the relay.",
                            tone = NoticeTone.WARNING,
                        )
                    }
                    if (removeLocalError != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            removeLocalError.orEmpty(),
                            color = visuals.danger,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !removeLocalBusy,
                    onClick = {
                        scope.launch {
                            removeLocalBusy = true
                            removeLocalError = null
                            try {
                                onRemoveActiveServer()
                                showRemoveLocal = false
                                onDismiss()
                            } catch (failure: Exception) {
                                removeLocalError = failure.message
                                    ?: "This server could not be removed."
                            } finally {
                                removeLocalBusy = false
                            }
                        }
                    },
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showRemoveLocal = false },
                    enabled = !removeLocalBusy,
                ) { Text("Cancel") }
            },
        )
    }
    if (showLeave) {
        AlertDialog(
            onDismissRequest = { if (!leaveBusy) showLeave = false },
            modifier = Modifier.imePadding(),
            properties = DialogProperties(decorFitsSystemWindows = false),
            title = { Text("Leave ${state.serverName.ifBlank { "this server" }}?") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .imePadding(),
                ) {
                    Text(
                        "This permanently deletes your identity on the relay and cannot be " +
                            "undone. This server's local data is removed; your local key and " +
                            "other saved servers are kept.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    if (state.serverRole == "owner") {
                        Spacer(Modifier.height(8.dp))
                        InlineNotice(
                            text = "You are the server owner. Transfer ownership first, or " +
                                "delete your groups if the relay refuses to remove you.",
                            tone = NoticeTone.WARNING,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = leaveText,
                        onValueChange = { leaveText = it.uppercase().take(5); leaveError = null },
                        singleLine = true,
                        label = { Text("Type LEAVE to confirm") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (leaveError != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            leaveError.orEmpty(),
                            color = visuals.danger,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = leaveText == "LEAVE" && !leaveBusy,
                    onClick = {
                        scope.launch {
                            leaveBusy = true
                            leaveError = null
                            try {
                                onLeaveServer()
                                showLeave = false
                                onDismiss()
                            } catch (failure: Exception) {
                                leaveError = failure.message ?: "This server could not be left."
                            } finally {
                                leaveBusy = false
                            }
                        }
                    },
                ) {
                    Text("Leave", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeave = false }, enabled = !leaveBusy) {
                    Text("Cancel")
                }
            },
        )
    }
    if (showMembers) {
        MembersDialog(
            serverName = state.serverName,
            serverIdHex = state.serverIdHex,
            identityHex = snapshot.identityHex,
            onList = onListMembers,
            onCreateBan = onCreateBan,
            onTransferOwnership = onTransferOwnership,
            resolveName = ::resolveMemberName,
            onDismiss = { showMembers = false },
        )
    }
    if (showInvites) {
        InvitesDialog(
            onCreate = onCreateInvite,
            onList = onListInvites,
            onRevoke = onRevokeInvite,
            onDismiss = { showInvites = false },
        )
    }
    if (showBans) {
        BansDialog(
            serverName = state.serverName,
            serverIdHex = state.serverIdHex,
            identityHex = snapshot.identityHex,
            resolveName = ::resolveMemberName,
            onList = onListBans,
            onCreate = onCreateBan,
            onUnban = onUnban,
            onDismiss = { showBans = false },
        )
    }
    if (showTransfer) {
        TransferOwnershipDialog(
            serverName = state.serverName,
            serverIdHex = state.serverIdHex,
            resolveName = ::resolveMemberName,
            initialTarget = null,
            onTransfer = onTransferOwnership,
            onDismiss = { showTransfer = false },
        )
    }
    if (showEditName) {
        var name by remember(state.serverName) { mutableStateOf(state.serverName.ifBlank { "Syna" }) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { if (!busy) showEditName = false },
            title = { Text("Edit server name") },
            text = {
                Column {
                    Text(
                        "The server name is signed by the server key and visible to members.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(10); error = null },
                        singleLine = true,
                        label = { Text("Server name") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            error.orEmpty(),
                            color = visuals.danger,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                onUpdateServerName(name.trim())
                                showEditName = false
                            } catch (failure: Exception) {
                                error = failure.message ?: "The server name could not be updated."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    if (busy) {
                        Text("Saving…", modifier = Modifier.politeLiveRegion())
                    } else {
                        Text("Save")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditName = false }, enabled = !busy) { Text("Cancel") }
            },
        )
    }
    if (showRemoveAvatar) {
        AlertDialog(
            onDismissRequest = { if (!avatarBusy) showRemoveAvatar = false },
            title = { Text("Remove server photo?") },
            text = { Text("Members will see the generated server monogram after the signed profile updates.") },
            confirmButton = {
                TextButton(
                    enabled = !avatarBusy,
                    onClick = {
                        showRemoveAvatar = false
                        scope.launch {
                            avatarBusy = true
                            avatarError = null
                            try {
                                onClearServerAvatar()
                            } catch (failure: Exception) {
                                avatarError = failure.message ?: "The server photo could not be removed."
                            } finally {
                                avatarBusy = false
                            }
                        }
                    },
                ) { Text("Remove", color = visuals.danger) }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveAvatar = false }, enabled = !avatarBusy) { Text("Cancel") }
            },
        )
    }
}

private val ServerAddressPreviewSaver = listSaver<ServerAddressPreview?, Any>(
    save = { preview ->
        if (preview == null) {
            emptyList()
        } else {
            listOf(
                preview.serverUrl,
                preview.serverIdHex,
                preview.storedServerIdHex,
                preview.serverFingerprintHex,
                preview.storedServerFingerprintHex,
                preview.storedTlsFingerprintHex,
                preview.tlsFingerprintHex,
                preview.tlsChanged,
                preview.plainHttp,
                preview.serverName,
            )
        }
    },
    restore = { values ->
        if (values.isEmpty()) {
            null
        } else {
            ServerAddressPreview(
                serverUrl = values[0] as String,
                serverIdHex = values[1] as String,
                storedServerIdHex = values[2] as String,
                serverFingerprintHex = values[3] as String,
                storedServerFingerprintHex = values[4] as String,
                storedTlsFingerprintHex = values[5] as String,
                tlsFingerprintHex = values[6] as String,
                tlsChanged = values[7] as Boolean,
                plainHttp = values[8] as Boolean,
                serverName = values[9] as String,
            )
        }
    },
)

@Composable
private fun ChangeServerAddressDialog(
    currentServerUrl: String,
    serverName: String,
    onPreview: suspend (String) -> ServerAddressPreview,
    onChange: suspend (String, String, String, String, Boolean) -> Unit,
    onDismiss: () -> Unit,
    onApplied: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val scope = rememberCoroutineScope()
    val currentServerIsHttp = currentServerUrl.trim().startsWith("http://", ignoreCase = true)
    var newUrl by rememberSaveable { mutableStateOf("") }
    var preview by rememberSaveable(stateSaver = ServerAddressPreviewSaver) {
        mutableStateOf<ServerAddressPreview?>(null)
    }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var acceptTlsChange by rememberSaveable { mutableStateOf(false) }
    val dialogState = serverAddressDialogUiState(
        hasPreview = preview != null && preview?.plainHttp != true,
        tlsChanged = preview?.tlsChanged == true,
        acceptTlsChange = acceptTlsChange,
        busy = busy,
        currentServerIsHttp = currentServerIsHttp,
    )

    fun checkAddress() {
        if (currentServerIsHttp) {
            error = "This server uses plain HTTP. Remove it and add it again from a debug build."
            return
        }
        val input = newUrl.trim()
        if (input.isBlank()) {
            error = "Enter the new server address."
            return
        }
        if (input.startsWith("http://", ignoreCase = true)) {
            error = "Changing to a plain HTTP server address is unsupported. Use an HTTPS address."
            return
        }
        scope.launch {
            busy = true
            busyLabel = "Checking the new address…"
            error = null
            preview = null
            acceptTlsChange = false
            try {
                val checked = onPreview(input)
                if (checked.plainHttp) {
                    error = "Changing to a plain HTTP server address is unsupported. " +
                        "Use an HTTPS address."
                } else {
                    preview = checked
                }
            } catch (failure: Exception) {
                error = failure.message ?: "The new address could not be checked."
            } finally {
                busy = false
                busyLabel = null
            }
        }
    }

    fun applyAddress() {
        val reviewed = preview ?: return
        if (currentServerIsHttp || reviewed.plainHttp) {
            error = "Changing to a plain HTTP server address is unsupported. Use an HTTPS address."
            return
        }
        scope.launch {
            busy = true
            busyLabel = "Changing the address…"
            error = null
            try {
                // The canonical reviewed URL is both the target and the bound
                // expectation, so a different address cannot slip in between.
                onChange(
                    reviewed.serverUrl,
                    reviewed.serverUrl,
                    reviewed.serverIdHex,
                    reviewed.tlsFingerprintHex,
                    acceptTlsChange,
                )
                busy = false
                busyLabel = null
                onApplied()
            } catch (failure: Exception) {
                error = failure.message ?: "The server address could not be changed."
            } finally {
                busy = false
                busyLabel = null
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text("Change server address") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 540.dp)
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
            ) {
                Text(
                    "Use this when the same server moved to a new HTTPS address. Your identity, " +
                        "token, contacts, groups, messages, sessions, drafts, pins, and " +
                        "unread state stay on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Server",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    serverName.ifBlank { "Syna server" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Current address",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    currentServerUrl,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (currentServerIsHttp) {
                    Spacer(Modifier.height(10.dp))
                    InlineNotice(
                        text = "This server uses an unencrypted HTTP address. Its address cannot " +
                            "be changed in place. Remove it from this device and add the server " +
                            "again from a debug build. Release builds do not allow HTTP.",
                        tone = NoticeTone.WARNING,
                    )
                }
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = newUrl,
                    onValueChange = {
                        newUrl = it.trim()
                        preview = null
                        acceptTlsChange = false
                        error = null
                    },
                    label = { Text("New address") },
                    placeholder = { Text("https://relay.example.test:8443") },
                    singleLine = true,
                    enabled = !busy && !currentServerIsHttp,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = ::checkAddress,
                    enabled = newUrl.isNotBlank() && !busy && !currentServerIsHttp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Check address")
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    dialogState.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (dialogState.canApply) visuals.accent else visuals.mutedText,
                    modifier = Modifier.politeLiveRegion(),
                )
                preview?.let { checked ->
                    Spacer(Modifier.height(14.dp))
                    if (checked.plainHttp) {
                        InlineNotice(
                            text = "Plain HTTP has no authenticated server identity and no TLS " +
                                "certificate. The address cannot be changed to HTTP.",
                            tone = NoticeTone.WARNING,
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .politeLiveRegion()
                                .semantics {
                                    stateDescription =
                                        "Address checked. The signed server identity matches " +
                                            "this saved server."
                                },
                        ) {
                            InlineNotice(
                                text = "Server identity matches this saved server. " +
                                    "The signed server hello was verified.",
                                tone = NoticeTone.NEUTRAL,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "New address",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                checked.serverUrl,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Server ID",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                formatServerIdHuman(checked.serverIdHex),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    if (checked.tlsChanged) {
                        Text(
                            "TLS certificate changed",
                            style = MaterialTheme.typography.titleSmall,
                            color = visuals.danger,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "The new address presents a different certificate. FRP nodes may " +
                                "terminate TLS differently. Compare these fingerprints before " +
                                "trusting the change.",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Old certificate",
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.mutedText,
                        )
                        Text(
                            checked.storedTlsFingerprintHex.ifBlank { "No pin was recorded." },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "New certificate",
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.mutedText,
                        )
                        Text(
                            checked.tlsFingerprintHex,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = acceptTlsChange,
                                onCheckedChange = {
                                    acceptTlsChange = it
                                    error = null
                                },
                                enabled = !busy,
                                modifier = Modifier.a11yLabel(
                                    "I verified this certificate change",
                                ),
                            )
                            Text(
                                "I verified this certificate change",
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.danger,
                            )
                        }
                    } else if (!checked.plainHttp) {
                        Text(
                            if (checked.storedTlsFingerprintHex.isBlank()) {
                                "HTTPS certificate will be recorded for this server."
                            } else {
                                "TLS certificate unchanged."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.accent,
                        )
                        if (checked.tlsFingerprintHex.isNotBlank()) {
                            Text(
                                checked.tlsFingerprintHex,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = visuals.mutedText,
                            )
                        }
                    }
                }
                if (busyLabel != null) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            busyLabel.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
                if (error != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        error.orEmpty(),
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    if (currentServerIsHttp) {
                        "Address changes require HTTPS. Re-adding the server records a new " +
                            "authenticated connection instead of editing this HTTP address."
                    } else {
                        "The old address does not need to be reachable. The new address must " +
                            "present this server's signed identity before anything is saved. " +
                            "Shared setup and group invite links keep the old address; create new " +
                            "links after the change."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
            }
        },
        // The confirm action stays outside the scroll so a long certificate
        // review never pushes it off-screen.
        confirmButton = {
            Button(
                onClick = ::applyAddress,
                enabled = dialogState.canApply,
                modifier = Modifier.semantics {
                    stateDescription = dialogState.applyStateDescription
                },
            ) {
                Text("Use new address")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

@Composable
private fun ServerPrivacyLine(title: String, body: String) {
    val visuals = LocalSynaVisuals.current
    Column(modifier = Modifier.padding(vertical = 5.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = visuals.accent)
        Spacer(Modifier.height(2.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = visuals.mutedText)
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    copyable: Boolean = false,
    copyLabel: String = label,
    monospace: Boolean = false,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = value.ifBlank { "—" },
                style = if (monospace) {
                    MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (copyable && value.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clickable { copyText(context, copyLabel, value) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = androidx.compose.material.icons.Icons.Outlined.ContentCopy,
                    contentDescription = "Copy $copyLabel",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

fun accentLabel(theme: AccentTheme): String = when (theme) {
    AccentTheme.CORAL -> "Ember"
    AccentTheme.TEAL -> "Aurora"
    AccentTheme.INDIGO -> "Aurora"
    AccentTheme.AMBER -> "Ember"
    AccentTheme.RAINBOW -> "Rainbow"
    AccentTheme.MONO -> "Mono"
}

fun appearanceLabel(appearance: Appearance): String = when (appearance) {
    Appearance.SYSTEM -> "System"
    Appearance.GRAPHITE -> "Deep Grey"
    Appearance.PURE_BLACK -> "Pure Black"
    Appearance.PAPER_WHITE -> "Pure Paper"
    Appearance.NEBULA_ION -> "Nebula Ion"
    Appearance.NEBULA_EMBER -> "Nebula Ember"
}

fun patternLabel(pattern: PatternStyle): String = when (pattern) {
    PatternStyle.NONE -> "None"
    PatternStyle.DOTS -> "Dots"
    PatternStyle.GRID -> "Grid"
    PatternStyle.CONTOUR -> "Contour"
}

fun wallpaperLabel(wallpaper: ChatWallpaper): String = when (wallpaper) {
    ChatWallpaper.NONE -> "Plain"
    ChatWallpaper.WARM -> "Warm"
    ChatWallpaper.COOL -> "Cool"
    ChatWallpaper.SAGE -> "Sage"
    ChatWallpaper.MIDNIGHT -> "Midnight"
}

@Composable
private fun TransferOwnershipDialog(
    serverName: String,
    serverIdHex: String,
    resolveName: (String) -> String?,
    initialTarget: String?,
    onTransfer: suspend (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember(initialTarget) { mutableStateOf(initialTarget.orEmpty()) }
    var confirmation by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val keyguard = remember { context.getSystemService(KeyguardManager::class.java) }
    val normalizedTarget = target.trim()
    val resolvedName = resolveName(normalizedTarget)
    val targetHuman = when {
        normalizedTarget.isBlank() -> ""
        normalizedTarget.startsWith("syna:", ignoreCase = true) -> normalizedTarget
        isHex32(normalizedTarget) -> runCatching { synaIdHuman(normalizedTarget) }
            .getOrDefault(normalizedTarget)
        else -> normalizedTarget
    }

    fun performTransfer() {
        busy = true
        errorText = null
        scope.launch {
            try {
                onTransfer(normalizedTarget)
                onDismiss()
            } catch (failure: Exception) {
                errorText = failure.message?.takeIf { it.isNotBlank() }
                    ?: "The ownership transfer could not be completed."
            } finally {
                busy = false
            }
        }
    }

    val credentialLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            performTransfer()
        } else {
            busy = false
            errorText = "Device confirmation was cancelled."
        }
    }

    fun confirm() {
        if (normalizedTarget.isBlank()) {
            errorText = "Enter the Syna ID of an existing member."
            return
        }
        if (!OwnerTransferPolicy.isConfirmed(confirmation)) {
            errorText = "Type TRANSFER exactly to continue."
            return
        }
        if (keyguard == null || !keyguard.isDeviceSecure) {
            // No device credential is configured; typed TRANSFER is the only
            // confirmation available on this device.
            performTransfer()
            return
        }
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            "Transfer server ownership",
            "Confirm moving owner control to another member",
        )
        if (intent == null) {
            errorText = "A device screen lock is required to transfer ownership."
            return
        }
        busy = true
        credentialLauncher.launch(intent)
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text("Transfer server ownership?") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
            ) {
                Text(
                    "This happens immediately. The target must already be a member of this " +
                        "server, and cannot be you. You become a member and lose owner controls " +
                        "such as bans, invites, and server profile edits. Only the new owner can " +
                        "transfer it back.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Server: $serverName · ${formatShortServerId(serverIdHex)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "Group ownership is separate. This does not change who owns any group.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.danger,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = target,
                    onValueChange = {
                        target = it
                        errorText = null
                    },
                    label = { Text("Member Syna ID") },
                    placeholder = { Text("syna:… or 32-character hex") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    when {
                        normalizedTarget.isBlank() -> "Resolved target: enter a member ID."
                        resolvedName != null -> "Resolved target: $resolvedName"
                        else -> "Resolved target: no local profile; transferring by ID."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.accent,
                    modifier = Modifier.politeLiveRegion(),
                )
                if (targetHuman.isNotBlank()) {
                    Text(
                        targetHuman,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = visuals.mutedText,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = visuals.raised,
                    border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "Target: " + (resolvedName ?: if (normalizedTarget.isBlank()) {
                                "not selected"
                            } else {
                                "unknown local profile"
                            }),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        if (targetHuman.isNotBlank()) {
                            Text(
                                targetHuman,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = visuals.mutedText,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Server: $serverName · ${formatServerIdHuman(serverIdHex)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Consequence: you lose owner controls (bans, invites, server " +
                                "profile) immediately. The target becomes the only owner.",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.danger,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = confirmation,
                    onValueChange = {
                        confirmation = it.uppercase()
                        errorText = null
                    },
                    label = { Text("Type TRANSFER to confirm") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Transferring ownership…",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
                if (errorText != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        errorText.orEmpty(),
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = ::confirm,
                enabled = !busy &&
                    normalizedTarget.isNotBlank() &&
                    OwnerTransferPolicy.isConfirmed(confirmation),
            ) {
                Text(if (busy) "Transferring…" else "Transfer")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
            ) { Text("Cancel") }
        },
    )
}

@Composable
private fun InvitesDialog(
    onCreate: suspend () -> CreatedInvite,
    onList: suspend () -> List<InviteSummary>,
    onRevoke: suspend (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var invites by remember { mutableStateOf<List<InviteSummary>>(emptyList()) }
    var created by remember { mutableStateOf<CreatedInvite?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            loading = true
            runCatching { onList() }
                .onSuccess { invites = it }
                .onFailure { error = it.message ?: "Invites could not be loaded." }
            loading = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Member invites") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "Each invite admits one identity and expires after 7 days. " +
                        "The code is shown once; copy or share it now.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                created?.let { invite ->
                    Spacer(Modifier.height(14.dp))
                    Surface(
                        color = visuals.raised,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.5.dp, visuals.outline),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text("Invite code", style = MaterialTheme.typography.labelMedium, color = visuals.mutedText)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                invite.code,
                                style = MaterialTheme.typography.headlineSmall,
                                fontFamily = FontFamily.Monospace,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                invite.link,
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.mutedText,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { copyText(context, "Invite code", invite.code, sensitive = true) }) {
                                    Text("Copy code")
                                }
                                TextButton(onClick = { copyText(context, "Invite link", invite.link, sensitive = true) }) {
                                    Text("Copy link")
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        if (!busy) {
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    created = onCreate()
                                    refresh()
                                } catch (failure: Exception) {
                                    error = failure.message ?: "The invite could not be created."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(16.dp)
                                .a11yLabel("Creating invite")
                                .politeLiveRegion(),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text("Create invite")
                    }
                }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "Existing invites",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.headingSemantics(),
                )
                Spacer(Modifier.height(6.dp))
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(18.dp)
                            .a11yLabel("Loading invites")
                            .politeLiveRegion(),
                        strokeWidth = 2.dp,
                    )
                } else if (invites.isEmpty()) {
                    Text("No invites yet.", style = MaterialTheme.typography.bodySmall, color = visuals.mutedText)
                } else {
                    invites.forEach { invite ->
                        HorizontalDivider(color = visuals.outline.copy(alpha = 0.4f))
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${invite.status.replaceFirstChar { it.uppercase() }} · " +
                                        "${invite.uses}/${invite.maxUses} used",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    "Expires ${inviteExpiry(invite.expiresAt)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = visuals.mutedText,
                                )
                            }
                            if (invite.status == "active") {
                                TextButton(
                                    onClick = {
                                        if (!busy) {
                                            busy = true
                                            scope.launch {
                                                try {
                                                    onRevoke(invite.inviteId)
                                                    refresh()
                                                } catch (failure: Exception) {
                                                    error = failure.message ?: "The invite could not be revoked."
                                                } finally {
                                                    busy = false
                                                }
                                            }
                                        }
                                    },
                                    enabled = !busy,
                                ) {
                                    Text("Revoke", color = visuals.danger)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Close") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MembersDialog(
    serverName: String,
    serverIdHex: String,
    identityHex: String,
    onList: suspend () -> List<ServerMemberSummary>,
    onCreateBan: suspend (String, String?) -> Unit,
    onTransferOwnership: suspend (String) -> Unit,
    resolveName: (String) -> String?,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    var members by remember { mutableStateOf<List<ServerMemberSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var reloadKey by remember { mutableStateOf(0) }
    var actionTarget by remember { mutableStateOf<ServerMemberSummary?>(null) }
    var banTarget by remember { mutableStateOf<ServerMemberSummary?>(null) }
    var transferTarget by remember { mutableStateOf<ServerMemberSummary?>(null) }

    LaunchedEffect(reloadKey) {
        loading = true
        runCatching { onList() }
            .onSuccess { members = it }
            .onFailure { error = it.message ?: "Members could not be loaded." }
        loading = false
    }
    val filtered = members.filter { member ->
        query.isBlank() ||
            member.displayName.contains(query, ignoreCase = true) ||
            member.synaIdHex.contains(query, ignoreCase = true)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Server members") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "Only the owner sees this directory. It contains signed profile metadata, " +
                        "not message content or contact lists. Tap a member for actions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Server: $serverName · ${formatShortServerId(serverIdHex)}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(10.dp))
                SynaField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search members by name or ID",
                )
                Spacer(Modifier.height(8.dp))
                when {
                    loading -> CircularProgressIndicator(
                        modifier = Modifier
                            .size(18.dp)
                            .a11yLabel("Loading server members")
                            .politeLiveRegion(),
                        strokeWidth = 2.dp,
                    )
                    error != null -> Text(
                        error.orEmpty(),
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    members.isEmpty() -> Text(
                        "No members yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    filtered.isEmpty() -> Text(
                        "No matching members.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    else -> filtered.forEach { member ->
                        val isSelf = member.synaIdHex.equals(identityHex, ignoreCase = true)
                        val name = member.displayName.ifBlank {
                            if (isSelf) "You" else "Unnamed member"
                        }
                        HorizontalDivider(color = visuals.outline.copy(alpha = 0.4f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { actionTarget = member }
                                .padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            InitialAvatar(
                                name = name,
                                seed = member.synaIdHex,
                                size = 36.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    runCatching { synaIdHuman(member.synaIdHex) }
                                        .getOrDefault(member.synaIdHex),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = visuals.mutedText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                when {
                                    isSelf -> "You"
                                    member.role == "owner" -> "Owner"
                                    member.role == "admin" -> "Admin"
                                    else -> "Member"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (member.role == "owner") visuals.accent else visuals.mutedText,
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
    actionTarget?.let { member ->
        ServerMemberActionSheet(
            member = member,
            serverName = serverName,
            serverIdHex = serverIdHex,
            isSelf = member.synaIdHex.equals(identityHex, ignoreCase = true),
            onBan = {
                actionTarget = null
                banTarget = member
            },
            onTransfer = {
                actionTarget = null
                transferTarget = member
            },
            onDismiss = { actionTarget = null },
        )
    }
    banTarget?.let { member ->
        BanIdentityDialog(
            initialId = member.synaIdHex,
            initialReason = "",
            serverName = serverName,
            serverIdHex = serverIdHex,
            identityHex = identityHex,
            resolveName = { id ->
                if (id.equals(member.synaIdHex, ignoreCase = true)) {
                    member.displayName.ifBlank { resolveName(id) }
                } else {
                    resolveName(id)
                }
            },
            onConfirm = { target, reason ->
                onCreateBan(target, reason)
                reloadKey++
            },
            onDismiss = { banTarget = null },
        )
    }
    transferTarget?.let { member ->
        TransferOwnershipDialog(
            serverName = serverName,
            serverIdHex = serverIdHex,
            resolveName = { id ->
                if (id.equals(member.synaIdHex, ignoreCase = true)) {
                    member.displayName.ifBlank { resolveName(id) }
                } else {
                    resolveName(id)
                }
            },
            initialTarget = member.synaIdHex,
            onTransfer = { target ->
                onTransferOwnership(target)
                reloadKey++
            },
            onDismiss = { transferTarget = null },
        )
    }
}

/**
 * Owner action sheet for one server member. The profile facts stay visible so
 * ban/transfer actions never rely on a raw ID typed from memory.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerMemberActionSheet(
    member: ServerMemberSummary,
    serverName: String,
    serverIdHex: String,
    isSelf: Boolean,
    onBan: () -> Unit,
    onTransfer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val human = runCatching { synaIdHuman(member.synaIdHex) }.getOrDefault(member.synaIdHex)
    val name = member.displayName.ifBlank { if (isSelf) "You" else "Unnamed member" }
    val canModerate = !isSelf && member.role != "owner"
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 26.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InitialAvatar(name = name, seed = member.synaIdHex, size = 56.dp)
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.headingSemantics(),
                    )
                    Text(
                        human,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = visuals.mutedText,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                if (isSelf) {
                    "This is you · server ${formatShortServerId(serverIdHex)}"
                } else {
                    "${member.role.replaceFirstChar { it.uppercase() }} · " +
                        "server ${formatShortServerId(serverIdHex)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
            if (member.createdAt > 0) {
                Text(
                    "Member since ${formatMessageStamp(member.createdAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
            }
            Spacer(Modifier.height(12.dp))
            TextButton(
                onClick = { copyText(context, "Server member Syna ID", human) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Copy Syna ID") }
            if (canModerate) {
                TextButton(onClick = onBan, modifier = Modifier.fillMaxWidth()) {
                    Text("Ban member", color = visuals.danger)
                }
                TextButton(onClick = onTransfer, modifier = Modifier.fillMaxWidth()) {
                    Text("Transfer server ownership to this member", color = visuals.danger)
                }
            } else if (!isSelf) {
                Text(
                    "The current owner cannot be banned or receive ownership again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Close")
            }
            Text(
                "Server: $serverName",
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun inviteExpiry(expiresAt: Long): String =
    if (expiresAt <= 0) "—"
    else java.text.DateFormat.getDateTimeInstance(
        java.text.DateFormat.MEDIUM,
        java.text.DateFormat.SHORT,
    ).format(java.util.Date(expiresAt))

@Composable
private fun BansDialog(
    serverName: String,
    serverIdHex: String,
    identityHex: String,
    resolveName: (String) -> String?,
    onList: suspend () -> List<BannedUser>,
    onCreate: suspend (String, String?) -> Unit,
    onUnban: suspend (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val scope = rememberCoroutineScope()
    var bans by remember { mutableStateOf<List<BannedUser>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var addOpen by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            loading = true
            runCatching { onList() }
                .onSuccess { bans = it }
                .onFailure { error = it.message ?: "Bans could not be loaded." }
            loading = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Banned identities") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "A banned identity cannot authenticate or redeem an invite on this server. " +
                        "It does not remove group membership, queued 1:1 envelopes, or group history; " +
                        "those remain available if the ban is lifted. Group owners cannot be banned; " +
                        "have them transfer or delete the group first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Server: $serverName · ${formatShortServerId(serverIdHex)}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { addOpen = true },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Ban an identity") }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "Active bans",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.headingSemantics(),
                )
                Spacer(Modifier.height(6.dp))
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(18.dp)
                            .a11yLabel("Loading banned identities")
                            .politeLiveRegion(),
                        strokeWidth = 2.dp,
                    )
                } else if (bans.isEmpty()) {
                    Text("No banned identities.", style = MaterialTheme.typography.bodySmall, color = visuals.mutedText)
                } else {
                    bans.forEach { ban ->
                        val resolved = resolveName(ban.synaIdHex)
                        HorizontalDivider(color = visuals.outline.copy(alpha = 0.4f))
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                if (resolved != null) {
                                    Text(
                                        resolved,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                Text(
                                    runCatching { synaIdHuman(ban.synaIdHex) }
                                        .getOrDefault(ban.synaIdHex),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = visuals.mutedText,
                                )
                                ban.reason?.takeIf { it.isNotBlank() }?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = visuals.mutedText)
                                }
                                Text(
                                    "Banned ${inviteExpiry(ban.createdAt)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            TextButton(
                                enabled = !busy,
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        try {
                                            onUnban(ban.synaIdHex)
                                            refresh()
                                        } catch (failure: Exception) {
                                            error = failure.message ?: "The ban could not be removed."
                                        } finally {
                                            busy = false
                                        }
                                    }
                                },
                            ) { Text("Unban", color = visuals.accent) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Close") }
        },
    )
    if (addOpen) {
        BanIdentityDialog(
            initialId = "",
            initialReason = "",
            serverName = serverName,
            serverIdHex = serverIdHex,
            identityHex = identityHex,
            resolveName = resolveName,
            onConfirm = { target, reason ->
                onCreate(target, reason)
                refresh()
            },
            onDismiss = { addOpen = false },
        )
    }
}

@Composable
private fun BanIdentityDialog(
    initialId: String,
    initialReason: String,
    serverName: String,
    serverIdHex: String,
    identityHex: String,
    resolveName: (String) -> String?,
    onConfirm: suspend (String, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val scope = rememberCoroutineScope()
    var id by remember(initialId) { mutableStateOf(initialId) }
    var reason by remember(initialReason) { mutableStateOf(initialReason) }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val normalized = id.trim()
    val selfTarget = normalized.isNotBlank() &&
        normalized.equals(identityHex, ignoreCase = true)
    val resolvedName = resolveName(normalized)
    val human = when {
        normalized.isBlank() -> ""
        normalized.startsWith("syna:", ignoreCase = true) -> normalized
        isHex32(normalized) -> runCatching { synaIdHuman(normalized) }.getOrDefault(normalized)
        else -> normalized
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text("Ban identity?") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
            ) {
                Text(
                    "This ban applies only to this server. It does not remove group membership, " +
                        "queued 1:1 envelopes, or group history; those remain if the ban is lifted.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Server: $serverName · ${formatShortServerId(serverIdHex)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = id,
                    onValueChange = {
                        id = it
                        error = null
                    },
                    label = { Text("Syna ID") },
                    placeholder = { Text("syna:… or 32-character hex") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    when {
                        normalized.isBlank() -> "Target: enter a Syna ID."
                        resolvedName != null -> "Target: $resolvedName"
                        else -> "Target: no local profile; the ID is banned as entered."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.accent,
                    modifier = Modifier.politeLiveRegion(),
                )
                if (human.isNotBlank()) {
                    Text(
                        human,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        color = visuals.mutedText,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = visuals.raised,
                    border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "Target: " + (resolvedName ?: if (normalized.isBlank()) {
                                "not selected"
                            } else {
                                "unknown local profile"
                            }),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        if (human.isNotBlank()) {
                            Text(
                                human,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = visuals.mutedText,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Server: $serverName · ${formatServerIdHuman(serverIdHex)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Consequence: the identity cannot authenticate or redeem an invite " +
                                "on this server. Existing memberships and queued ciphertext are " +
                                "not deleted.",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.danger,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it.take(200); error = null },
                    label = { Text("Reason (optional)") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = confirmation,
                    onValueChange = { confirmation = it.uppercase(); error = null },
                    label = { Text("Type BAN to confirm") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (selfTarget) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "You cannot ban your own identity on the server you own.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.danger,
                    )
                }
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error.orEmpty(),
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && normalized.isNotBlank() && !selfTarget &&
                    confirmation.equals("BAN", ignoreCase = true),
                onClick = {
                    scope.launch {
                        busy = true
                        error = null
                        try {
                            onConfirm(normalized, reason.trim().takeIf { it.isNotBlank() })
                            onDismiss()
                        } catch (failure: Exception) {
                            error = failure.message ?: "The identity could not be banned."
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                Text(if (busy) "Banning…" else "Ban identity")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}
