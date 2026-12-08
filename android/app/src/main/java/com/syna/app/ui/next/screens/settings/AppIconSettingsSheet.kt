package com.syna.app.ui.next.screens.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.syna.app.AppIconChangeResult
import com.syna.app.AppIconChoice
import com.syna.app.AppIconManager
import com.syna.app.R
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Launcher icon picker. The aliases are declared in the manifest; this sheet
 * only asks [AppIconManager] to switch the selected alias and re-reads Android's
 * actual state before showing a selection.
 */
@Composable
fun AppIconSettingsSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf<AppIconChoice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        status = null
        statusError = false
        busy = false
        current = withContext(Dispatchers.IO) {
            runCatching { AppIconManager.currentChoice(context) }
                .getOrDefault(AppIconChoice.DEFAULT)
        }
    }

    fun choose(choice: AppIconChoice) {
        if (busy || choice == current) return
        busy = true
        status = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { AppIconManager.select(context, choice) }
                    .getOrElse {
                        AppIconChangeResult(
                            choice = choice,
                            applied = false,
                            message = it.message
                                ?: "The launcher icon could not be changed.",
                        )
                    }
            }
            current = withContext(Dispatchers.IO) {
                runCatching { AppIconManager.currentChoice(context) }
                    .getOrDefault(result.choice)
            }
            statusError = !result.applied
            status = if (result.applied) {
                "${choice.label} icon selected."
            } else {
                result.message ?: "The launcher icon could not be changed."
            }
            busy = false
        }
    }

    GlassSheet(
        visible = visible,
        onDismissRequest = { if (!busy) onDismiss() },
        title = "App icon",
        description = "Choose the icon Android shows on your home screen.",
    ) {
        AppIconChoice.entries.forEach { choice ->
            GlassListRow(
                title = choice.label,
                subtitle = if (choice == current) "Current launcher icon" else "Tap to switch",
                leading = {
                    AppIconPreview(choice)
                },
                trailing = {
                    if (choice == current) {
                        GlassBadge(
                            text = "Selected",
                            tone = GlassBadgeTone.ACCENT,
                            icon = Icons.Rounded.Check,
                        )
                    }
                },
                selected = choice == current,
                onClick = { choose(choice) },
            )
        }
        status?.let {
            Text(
                text = it,
                style = type.bodySmall,
                color = if (statusError) colors.danger else colors.inkSecondary,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
        Text(
            text = "Changing the icon only changes the launcher entry. Your identity, " +
                "messages and servers stay on this device.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@Composable
private fun AppIconPreview(choice: AppIconChoice) {
    val context = LocalContext.current
    val bitmap = remember(choice, context) {
        runCatching {
            ContextCompat.getDrawable(context, choice.previewRes())
                ?.toBitmap(width = 96, height = 96)
                ?.asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape),
        )
    } else {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(LocalSynaColors.current.surfaceRaised),
        )
    }
}

private fun AppIconChoice.previewRes(): Int = when (this) {
    AppIconChoice.BLACK_BLEND -> R.mipmap.ic_launcher_black_blend
    AppIconChoice.BLACK_MELTING -> R.mipmap.ic_launcher_black_melting
    AppIconChoice.WHITE_BLEND -> R.mipmap.ic_launcher_white_blend
    AppIconChoice.WHITE_WAVE -> R.mipmap.ic_launcher_white_wave
    AppIconChoice.SPECIAL_GOLD -> R.mipmap.ic_launcher_special_gold
    AppIconChoice.SPECIAL_TRANS -> R.mipmap.ic_launcher_special_trans
}
