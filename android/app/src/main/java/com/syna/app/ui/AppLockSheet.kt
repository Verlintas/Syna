package com.syna.app.ui

import android.app.KeyguardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.syna.app.data.Settings

/**
 * Configures the device-credential gate. Enabling it requires a real screen
 * lock; Syna deliberately has no second, recoverable app password.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppLockSheet(
    settings: Settings,
    onSettingsChange: (Settings) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val keyguard = remember { context.getSystemService(KeyguardManager::class.java) }
    val secure = keyguard?.isDeviceSecure == true
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var error by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { androidx.compose.material3.BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 26.dp),
        ) {
            Text(
                "App lock",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Require your device screen lock before Syna shows messages and contacts. " +
                    "There is no separate Syna password and no recovery code.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            if (!secure) {
                Spacer(Modifier.height(10.dp))
                InlineNotice(
                    text = "This device has no screen lock. Set one in Android settings before " +
                        "enabling App lock.",
                    tone = NoticeTone.WARNING,
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Lock Syna", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Uses the screen lock already set on this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                }
                Switch(
                    checked = settings.appLockEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled && !secure) {
                            error = "Set a device screen lock before enabling App lock."
                        } else {
                            error = null
                            onSettingsChange(settings.copy(appLockEnabled = enabled))
                        }
                    },
                )
            }
            if (error != null) {
                Spacer(Modifier.height(10.dp))
                InlineNotice(text = error.orEmpty(), tone = NoticeTone.ERROR)
            }
            if (settings.appLockEnabled) {
                Spacer(Modifier.height(12.dp))
                InlineNotice(
                    text = "While Syna is locked, notification details and reply actions are " +
                        "hidden. Lock-screen previews are still controlled by Android.",
                    tone = NoticeTone.NEUTRAL,
                )
            }
            Spacer(Modifier.height(20.dp))
            Text(
                "Lock after leaving the app",
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(9.dp))
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf(
                    0L to "Immediately",
                    30_000L to "After 30 seconds",
                    60_000L to "After 1 minute",
                    300_000L to "After 5 minutes",
                ).forEach { (timeout, label) ->
                    val selected = settings.appLockTimeoutMs == timeout
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = settings.appLockEnabled) {
                                onSettingsChange(settings.copy(appLockTimeoutMs = timeout))
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) {
                            visuals.accent.copy(alpha = 0.12f)
                        } else {
                            visuals.raised
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selected) visuals.accent.copy(alpha = 0.55f) else visuals.outline,
                        ),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selected) visuals.accent else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}
