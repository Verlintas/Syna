package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.syna.app.security.SecurityDiagnosticsUi
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * Settings → Security diagnostic sheet (CLI-01, CLI-04, CLI-10, CLI-11).
 *
 * Read-only: it reports the at-rest key protection level, advisory device
 * posture findings, the patch level and the fact that Syna is unaudited. It
 * never gates identity, onboarding or sending.
 */
@Composable
fun SecuritySettingsSheet(
    visible: Boolean,
    state: SettingsUiState,
    onDismiss: () -> Unit,
) {
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Security status",
        description = "What protects this device's local data, and what it cannot protect.",
    ) {
        val security = state.security
        GlassListRow(
            title = "Encryption at rest",
            subtitle = "Messages and keys: ${security.keyProtection}.",
            leading = { SecuritySheetLead(Icons.Rounded.Lock) },
            showDivider = true,
        )
        GlassListRow(
            title = "Device integrity",
            subtitle = security.postureSummary,
            leading = { SecuritySheetLead(Icons.Rounded.Fingerprint) },
            showDivider = true,
        )
        GlassListRow(
            title = "Android security patch",
            subtitle = security.securityPatch.ifBlank { "Not reported by this device" } +
                if (security.patchBelowFloor) {
                    " · below Syna's ${security.patchFloor} floor"
                } else {
                    ""
                },
            leading = { SecuritySheetLead(Icons.Rounded.Security) },
            showDivider = true,
        )
        if (security.unaudited) {
            GlassListRow(
                title = "Unaudited",
                subtitle = "Syna is pre-release and has not had an independent security audit. " +
                    "These indicators are advisory, not a guarantee.",
                leading = { SecuritySheetLead(Icons.Rounded.BugReport) },
                showDivider = false,
            )
        }
        Spacer(Modifier.height(LocalSynaSpacing.current.md))
        SecurityNote(security)
    }
}

@Composable
private fun SecurityNote(security: SecurityDiagnosticsUi) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            Text(
                text = if (security.hardwareBacked) {
                    "The state key is held by the device's secure hardware where the OS " +
                        "reports it. A compromised operating system can still use the key."
                } else {
                    "The state key is software-backed on this device. It stays inside the " +
                        "app sandbox but is not protected by a TEE or StrongBox."
                },
                style = type.caption,
                color = colors.inkTertiary,
            )
        }
        if (security.postureWarnings.isNotEmpty()) {
            Spacer(Modifier.height(spacing.sm))
            Text(
                text = "Warnings: ${security.postureWarnings.joinToString("; ")}. " +
                    "Syna continues to work; these conditions are outside the app's control.",
                style = type.caption,
                color = colors.inkTertiary,
            )
        }
    }
}

@Composable
private fun SecuritySheetLead(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    Box(
        modifier = Modifier
            .size(sizes.listIconDisc)
            .clip(CircleShape)
            .background(colors.surfaceRaised),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.inkSecondary,
            modifier = Modifier.size(sizes.listIcon),
        )
    }
}
