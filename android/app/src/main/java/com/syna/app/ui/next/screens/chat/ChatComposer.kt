package com.syna.app.ui.next.screens.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.screens.composer.BurnPolicyChip
import com.syna.app.ui.next.screens.composer.ComposerActions
import com.syna.app.ui.next.screens.composer.ComposerAttachTray
import com.syna.app.ui.next.screens.composer.ComposerField
import com.syna.app.ui.next.screens.composer.ComposerTray
import com.syna.app.ui.next.screens.composer.PendingAttachments
import com.syna.app.ui.next.screens.composer.ReplyEditBar
import com.syna.app.ui.next.screens.composer.VoiceRecorderBar
import com.syna.app.ui.next.state.chat.AttachmentOption
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.ComposerUiState
import com.syna.app.ui.next.state.chat.ReplyTargetUi
import com.syna.app.ui.next.state.chat.VoiceRecordingUi
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sin

/**
 * The conversation composer.
 *
 * The tray is neutral and the actions are glass. Focus expands the text field by
 * giving up the attach slot; the attach tray is still one tap away on blur. Voice
 * recording is a local interaction state until the caller wires the recorder, but
 * its elapsed clock, waveform and cancel/send paths use the same presentation
 * contract milestone 4 will drive.
 */
@Composable
fun ChatComposer(
    composer: ComposerUiState,
    actions: ChatActions,
    modifier: Modifier = Modifier,
    canAttach: Boolean = true,
    canRecordVoice: Boolean = true,
    disabledReason: String? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val sizes = LocalSynaSizes.current
    val spacing = LocalSynaSpacing.current
    val focusRequester = remember { FocusRequester() }
    var attachOpen by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<VoiceRecordingUi?>(composer.recording) }

    LaunchedEffect(recorder != null) {
        while (recorder != null) {
            delay(100)
            val current = recorder ?: break
            recorder = current.copy(
                elapsedMs = current.elapsedMs + 100L,
                amplitudes = buildList {
                    val count = 32
                    repeat(count) { index ->
                        val seconds = (current.elapsedMs / 1000.0) + index * 0.11
                        add((0.24 + 0.62 * abs(sin(seconds * 2.1 + index * 0.7))).toFloat())
                    }
                },
            )
        }
    }

    LaunchedEffect(composer.reply?.messageId, composer.edit?.messageId) {
        if (composer.reply != null || composer.edit != null) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    fun startVoice() {
        if (recorder != null) return
        recorder = VoiceRecordingUi(elapsedMs = 0L, locked = false)
        actions.onVoiceStart()
    }

    fun sendDraft() {
        if (!composer.canSend) return
        actions.onSend(composer.draft, composer.reply, composer.edit)
    }

    ComposerTray(modifier = modifier) {
        PendingAttachments(
            pending = composer.pending,
            onRemove = actions.onRemovePending,
        )
        if (composer.isReplying || composer.isEditing) {
            ReplyEditBar(
                reply = composer.reply,
                edit = composer.edit,
                onClear = {
                    if (composer.isEditing) actions.onCancelEdit() else actions.onReplyDismiss()
                },
            )
        }
        BurnPolicyChip(
            policyMs = composer.burnAfterReadMs,
            onClear = { actions.onSetBurnAfterRead(0L) },
        )
        if (recorder != null) {
            VoiceRecorderBar(
                recording = recorder ?: VoiceRecordingUi(0L),
                onCancel = {
                    recorder = null
                                actions.onVoiceCancel()
                },
                onSend = {
                    val duration = recorder?.elapsedMs ?: 0L
                    recorder = null
                                actions.onVoiceSend(duration)
                },
                onLock = {
                    recorder = recorder?.copy(locked = true)
                    actions.onVoiceLock()
                },
            )
        } else if (disabledReason != null || composer.disabledReason != null) {
            ComposerDisabled(
                reason = disabledReason ?: composer.disabledReason.orEmpty(),
            )
        } else {
            if (attachOpen) {
                ComposerAttachTray(
                    onPick = { option ->
                        attachOpen = false
                        actions.onAttach(option)
                    },
                    onDismiss = { attachOpen = false },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                ComposerField(
                    value = composer.draft,
                    onValueChange = { next ->
                        actions.onDraftChange(next.take(composer.maxLength))
                        if (next.isNotBlank()) actions.onTyping()
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = composer.hint,
                    onSendKeyboard = { sendDraft() },
                    onFocusChange = { focused = it },
                    maxLines = 5,
                    focusRequester = focusRequester,
                )
                ComposerActions(
                    onAttach = {
                        attachOpen = !attachOpen
                        focused = false
                    },
                    onVoiceMode = { startVoice() },
                    onSend = { sendDraft() },
                    canSend = composer.canSend,
                    attachEnabled = canAttach,
                    voiceEnabled = canRecordVoice,
                    showAttach = !focused,
                )
            }
            if (composer.isEditing || composer.draft.length >= composer.maxLength - 200) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text(
                        text = if (composer.isEditing) {
                            "Editing · ${composer.draft.length}/${composer.maxLength}"
                        } else {
                            "${composer.draft.length}/${composer.maxLength}"
                        },
                        style = type.micro,
                        color = if (composer.draft.length >= composer.maxLength) {
                            colors.danger
                        } else {
                            colors.inkTertiary
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposerDisabled(
    reason: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = spacing.xs)
            .widthIn(min = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(sizes.avatarSm)
                .padding(end = spacing.sm),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(sizes.iconSm),
            )
        }
        Text(
            text = reason,
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.weight(1f),
        )
    }
}
