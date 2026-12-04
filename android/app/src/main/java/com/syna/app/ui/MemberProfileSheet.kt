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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.syna.app.data.Contact
import com.syna.app.data.GroupMemberRecord
import com.syna.app.data.GroupPermissions
import com.syna.core.synaIdHuman

/** Read-only profile for one signed group member. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemberProfileSheet(
    member: GroupMemberRecord,
    name: String,
    avatarPath: String,
    contact: Contact?,
    groupOwnerIdHex: String,
    isSelf: Boolean = false,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val human = runCatching { synaIdHuman(member.synaIdHex) }.getOrDefault(member.synaIdHex)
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
                .padding(horizontal = 24.dp)
                .padding(bottom = 26.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InitialAvatar(name = name, seed = member.synaIdHex, size = 68.dp, avatarPath = avatarPath)
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.headingSemantics(),
                    )
                    Spacer(Modifier.height(5.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = visuals.accent.copy(alpha = 0.12f),
                    ) {
                        Text(
                            GroupPermissions.roleLabel(member.role),
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.accent,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
            MemberInfoLine("Syna ID", human, monospace = true)
            if (member.joinedAt > 0) {
                MemberInfoLine("Joined", formatMessageStamp(member.joinedAt))
            }
            MemberInfoLine(
                "Safety number",
                when {
                    isSelf -> "This is you · your own identity on this device"
                    contact?.verified == true -> "Verified on this device"
                    contact == null -> "Not a local contact"
                    else -> "Not verified"
                },
            )
            if (isSelf) {
                MemberInfoLine("Profile", "Managed in Profile")
            }
            if (member.synaIdHex.equals(groupOwnerIdHex, ignoreCase = true)) {
                MemberInfoLine("Group role", "Owner")
            }
            Spacer(Modifier.height(18.dp))
            TextButton(
                onClick = { copyText(context, "Syna ID", human) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Copy Syna ID")
            }
        }
    }
}

@Composable
private fun MemberInfoLine(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = visuals.mutedText)
        Spacer(Modifier.width(12.dp))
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
