package com.syna.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.data.ChatMessage
import com.syna.app.data.LocalAttachmentStore
import com.syna.app.data.MessageAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Chat Info / Group Info sections for shared media, files and links.
 *
 * Sections with no content are omitted, and the composable adds its own trailing
 * spacing only when at least one section is shown.
 */
@Composable
internal fun ConversationMediaSections(
    messages: List<ChatMessage>,
    serverId: String,
    onDownloadAttachment: (String) -> Unit,
) {
    val images = remember(messages) { imageAttachments(messages) }
    val files = remember(messages) { fileAttachments(messages) }
    val links = remember(messages) { extractLinks(messages) }
    if (images.isEmpty() && files.isEmpty() && links.isEmpty()) return

    var viewer by remember { mutableStateOf<ViewerImage?>(null) }

    if (images.isNotEmpty()) {
        SectionLabel("Media", trailing = images.size.toString())
        Spacer(Modifier.height(7.dp))
        SectionCard {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(images, key = { it.id }) { message ->
                    MediaTile(
                        message = message,
                        serverId = serverId,
                        onOpen = { viewer = it },
                        onDownload = onDownloadAttachment,
                    )
                }
            }
        }
        Spacer(Modifier.height(22.dp))
    }

    if (files.isNotEmpty()) {
        SectionLabel("Files", trailing = files.size.toString())
        Spacer(Modifier.height(7.dp))
        SectionCard {
            files.forEachIndexed { index, message ->
                if (index > 0) {
                    HorizontalDivider(
                        color = LocalSynaVisuals.current.outline.copy(alpha = 0.45f),
                        modifier = Modifier.padding(start = 62.dp),
                    )
                }
                FileAttachmentRow(
                    message = message,
                    serverId = serverId,
                    onDownload = onDownloadAttachment,
                )
            }
        }
        Spacer(Modifier.height(22.dp))
    }

    if (links.isNotEmpty()) {
        SectionLabel("Links", trailing = links.size.toString())
        Spacer(Modifier.height(7.dp))
        SectionCard {
            links.forEachIndexed { index, link ->
                if (index > 0) {
                    HorizontalDivider(
                        color = LocalSynaVisuals.current.outline.copy(alpha = 0.45f),
                        modifier = Modifier.padding(start = 62.dp),
                    )
                }
                LinkRow(link = link)
            }
        }
        Spacer(Modifier.height(22.dp))
    }

    viewer?.let { target ->
        FullScreenImageViewer(
            target = target,
            onDismiss = { viewer = null },
        )
    }
}

@Composable
private fun MediaTile(
    message: ChatMessage,
    serverId: String,
    onOpen: (ViewerImage) -> Unit,
    onDownload: (String) -> Unit,
) {
    val attachment = message.attachment ?: return
    val visuals = LocalSynaVisuals.current
    val materialized = rememberMaterializedAttachment(
        blobId = attachment.blobId,
        localPath = attachment.localPath,
        serverId = serverId,
    )
    val local = materialized.file
    val opening = materialized.loading && attachment.downloadState == "ready"
    val bitmap by produceState<ImageBitmap?>(initialValue = null, local?.absolutePath) {
        value = local?.let { file ->
            withContext(Dispatchers.IO) {
                decodeSampledBitmap(file.absolutePath, 360, 360)?.asImageBitmap()
            }
        }
    }
    val title = attachment.fileName?.takeIf { it.isNotBlank() } ?: "Photo"
    Surface(
        modifier = Modifier
            .width(118.dp)
            .height(104.dp)
            .clickable {
                when {
                    local != null -> onOpen(
                        ViewerImage(
                            path = local.absolutePath,
                            name = attachment.fileName,
                            mime = attachment.mime,
                            timestamp = message.timestamp,
                        ),
                    )
                    opening -> Unit
                    attachment.downloadState != "downloading" -> onDownload(message.id)
                }
            },
        shape = RoundedCornerShape(14.dp),
        color = visuals.raised,
        border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.55f)),
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val image = bitmap
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 9.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = visuals.accent,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = when {
                            local != null -> "Tap to view"
                            opening -> "Opening…"
                            else -> downloadStateLabel(attachment)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.mutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
        }
    }
}

@Composable
private fun FileAttachmentRow(
    message: ChatMessage,
    serverId: String,
    onDownload: (String) -> Unit,
) {
    val attachment = message.attachment ?: return
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val voice = message.kind == "voice"
    val scope = rememberCoroutineScope()
    var opening by remember(attachment.blobId) { mutableStateOf(false) }
    var openError by remember(attachment.blobId) { mutableStateOf(false) }
    val name = attachment.fileName?.takeIf { it.isNotBlank() }
        ?: if (voice) "Voice message" else "File"
    val detail = buildList {
        add(if (voice) "Voice" else attachment.mime.ifBlank { "File" })
        attachment.durationMs?.takeIf { it > 0 }?.let { add(formatDuration(it)) }
        if (attachment.plaintextSize > 0) add(formatBytes(attachment.plaintextSize))
    }.joinToString(" · ")
    val state = when {
        opening -> "Opening…"
        openError -> "Could not open · Tap to retry"
        attachment.downloadState == "ready" -> "Tap to open"
        attachment.downloadState == "downloading" -> downloadProgressLabel(attachment.progress)
        attachment.downloadState == "failed" -> "Download failed · Tap to retry"
        else -> "Tap to download"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                when {
                    opening -> Unit
                    attachment.downloadState == "ready" -> scope.launch {
                        opening = true
                        openError = false
                        val local = withContext(Dispatchers.IO) {
                            LocalAttachmentStore.forContext(context)
                                .materialize(attachment.blobId, serverId)
                        }
                        opening = false
                        if (local != null) {
                            openAttachment(context, local.absolutePath, attachment.mime)
                        } else {
                            openError = true
                        }
                    }
                    attachment.downloadState != "downloading" -> onDownload(message.id)
                }
            }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(visuals.accent.copy(alpha = 0.16f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (voice) {
                    Icons.Outlined.Mic
                } else {
                    Icons.AutoMirrored.Outlined.InsertDriveFile
                },
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "$detail · $state",
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.politeLiveRegion(),
            )
        }
        Spacer(Modifier.width(8.dp))
        if (attachment.downloadState == "ready") {
            Chevron()
        } else {
            Icon(
                imageVector = Icons.Outlined.FileDownload,
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun LinkRow(link: String) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { copyText(context, "Link", link) }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(visuals.accent.copy(alpha = 0.16f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Link,
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = link,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Tap to copy link",
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Outlined.ContentCopy,
            contentDescription = null,
            tint = visuals.mutedText,
            modifier = Modifier.size(17.dp),
        )
    }
}

private fun downloadStateLabel(attachment: MessageAttachment): String = when (attachment.downloadState) {
    "downloading" -> downloadProgressLabel(attachment.progress)
    "failed" -> "Failed · retry"
    else -> "Tap to download"
}

internal fun downloadProgressLabel(progress: Int): String =
    if (progress in 0..99) "Downloading… $progress%" else "Downloading…"

private fun formatDuration(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
