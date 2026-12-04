package com.syna.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.data.ServerJoinPreview

/**
 * Reviews a verified server before admission. This is intentionally a decision
 * point, not a progress message: it shows the identity and transport facts that
 * the invite code alone cannot authenticate.
 */
@Composable
fun ServerJoinPreviewDialog(
    preview: ServerJoinPreview,
    setupMode: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val identity = formatServerIdHuman(preview.serverIdHex)
        .ifBlank { preview.serverIdHex }
    // A claimed server needs an invite; an unclaimed server needs owner setup.
    val modeMismatch = preview.claimed == setupMode
    val mode = if (setupMode) "Claim server" else "Join server"
    val https = preview.serverUrl.trim().lowercase().startsWith("https://")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${preview.name.ifBlank { "Syna server" }} · $mode") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PreviewRow("Server", preview.serverUrl)
                PreviewRow("Server ID", identity, monospace = true)
                PreviewRow(
                    "Identity fingerprint",
                    preview.serverFingerprintHex,
                    monospace = true,
                )
                PreviewRow(
                    "Transport fingerprint",
                    when {
                        preview.tlsFingerprintHex.isNotBlank() -> preview.tlsFingerprintHex
                        https -> "Not recorded — first HTTPS use would trust the presented certificate"
                        else -> "Not used (plain HTTP)"
                    },
                    monospace = preview.tlsFingerprintHex.isNotBlank(),
                )
                if (modeMismatch) {
                    Text(
                        if (preview.claimed) {
                            "This server already has an owner. Switch to Invite mode before confirming."
                        } else {
                            "This server is unclaimed. Switch to Owner setup before confirming."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    if (preview.claimed) {
                        "This server already has an owner. Your invite code determines the " +
                            "role it grants. Confirm the server ID with the person who invited you."
                    } else {
                        "This server is not claimed yet. Setting it up makes this identity " +
                            "its owner. Check the server ID and transport fingerprint with the operator " +
                            "before continuing."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !modeMismatch) { Text(mode) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun PreviewRow(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    Row {
        Text(
            "$label: ",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            value,
            style = if (monospace) {
                MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            } else {
                MaterialTheme.typography.bodySmall
            },
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}
