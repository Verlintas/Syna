package com.syna.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageStatus

/** Local message metadata: exact time, direction, delivery, ids, and expiry. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageInfoSheet(
    message: ChatMessage,
    senderName: String? = null,
    onCancelQueued: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmCancel by remember(message.id) { mutableStateOf(false) }
    val direction = if (message.outgoing) "Sent" else "Received"
    val status = when (message.status) {
        MessageStatus.SENDING -> "Sending"
        MessageStatus.QUEUED -> "Queued — not sent yet"
        MessageStatus.SENT -> "Sent to the relay"
        MessageStatus.FAILED -> "Not sent"
        MessageStatus.RECEIVED -> "Received"
        MessageStatus.SEEN -> "Read"
        MessageStatus.CANCELLED -> "Cancelled — not sent"
    }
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
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                "Message info",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(14.dp))
            InfoLine("Direction", direction)
            InfoLine("Time", formatMessageStamp(message.timestamp))
            InfoLine("Status", status)
            if (message.outgoing &&
                message.status == MessageStatus.QUEUED &&
                onCancelQueued != null
            ) {
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = { confirmCancel = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Cancel queued send", color = visuals.danger)
                }
            }
            if (!senderName.isNullOrBlank()) {
                InfoLine("Sender", senderName)
            }
            message.editedAt?.let { InfoLine("Edited", formatMessageStamp(it)) }
            message.serverSeq?.let { InfoLine("Relay sequence", it.toString()) }
            if (message.burnAfterReadMs > 0) {
                InfoLine(
                    "Burn after reading",
                    if (message.expiresAt > 0) {
                        "Deletes ${formatMessageStamp(message.expiresAt)}"
                    } else {
                        "Starts when opened (${formatBurnAfterRead(message.burnAfterReadMs)})"
                    },
                )
            } else if (message.expiresAt > 0) {
                InfoLine("Disappearing", "Deletes ${formatMessageStamp(message.expiresAt)}")
            }
            message.attachment?.let { attachment ->
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = visuals.outline.copy(alpha = 0.5f),
                )
                InfoLine("Attachment", attachment.fileName ?: attachment.mime)
                InfoLine(
                    "Size",
                    "${attachment.plaintextSize} bytes · ${attachment.mime}",
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = visuals.outline.copy(alpha = 0.5f),
            )
            InfoLine("Message ID", message.id, monospace = true)
            message.protocolId?.let { InfoLine("Protocol ID", it, monospace = true) }
        }
    }
    if (confirmCancel && onCancelQueued != null) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Cancel queued send?") },
            text = {
                Text(
                    "This removes the message from the outbox. It will not be sent when " +
                        "the connection returns, and the bubble stays in this chat as " +
                        "cancelled history.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancel = false
                    onCancelQueued()
                    onDismiss()
                }) {
                    Text("Cancel send", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancel = false }) { Text("Keep queued") }
            },
        )
    }
}

@Composable
private fun InfoLine(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    val visuals = LocalSynaVisuals.current
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = visuals.mutedText,
            modifier = Modifier.width(116.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            value,
            style = if (monospace) {
                MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            } else {
                MaterialTheme.typography.bodyMedium
            },
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

