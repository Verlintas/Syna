package com.syna.app.ui.next.screens.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.layout.isImeVisible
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
import com.syna.app.ui.next.state.chat.EditTargetUi
import com.syna.app.ui.next.state.chat.PendingAttachmentUi
import com.syna.app.ui.next.state.chat.ReplyTargetUi
import com.syna.app.ui.next.state.chat.VoiceRecordingUi
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.SynaMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

private enum class ComposerContentMode {
    RECORDING,
    DISABLED,
    NORMAL,
}

/**
 * The conversation composer.
 *
 * The tray is neutral and the actions are glass. The attach action keeps a fixed
 * slot whether or not the field is focused; the attachment choices live in the
 * normal content column directly above the input row, never over it. Voice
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
    val spacing = LocalSynaSpacing.current
    val reduced = LocalSynaReducedMotion.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var attachOpen by remember { mutableStateOf(false) }
    val recorder = composer.recording
    val fieldMaxLines = if (density.fontScale >= 1.45f || isImeVisible()) 3 else 5

    var lastPending by remember { mutableStateOf<List<PendingAttachmentUi>>(emptyList()) }
    LaunchedEffect(composer.pending) {
        if (composer.pending.isNotEmpty()) lastPending = composer.pending
    }
    var lastReply by remember { mutableStateOf<ReplyTargetUi?>(null) }
    LaunchedEffect(composer.reply) {
        composer.reply?.let { lastReply = it }
    }
    var lastEdit by remember { mutableStateOf<EditTargetUi?>(null) }
    LaunchedEffect(composer.edit) {
        composer.edit?.let { lastEdit = it }
    }
    var lastBurnMs by remember { mutableStateOf(0L) }
    LaunchedEffect(composer.burnAfterReadMs) {
        if (composer.burnAfterReadMs > 0L) lastBurnMs = composer.burnAfterReadMs
    }

    LaunchedEffect(composer.reply?.messageId, composer.edit?.messageId) {
        if (composer.reply != null || composer.edit != null) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    fun startVoice() {
        if (recorder != null) return
        attachOpen = false
        actions.onVoiceStart()
    }

    fun sendDraft() {
        if (!composer.canSend) return
        attachOpen = false
        actions.onSend(composer.draft, composer.reply, composer.edit)
    }

    BackHandler(enabled = attachOpen) {
        attachOpen = false
    }

    ComposerTray(modifier = modifier) {
        val mode = when {
            recorder != null -> ComposerContentMode.RECORDING
            disabledReason != null || composer.disabledReason != null -> ComposerContentMode.DISABLED
            else -> ComposerContentMode.NORMAL
        }
        var lastRecording by remember { mutableStateOf<VoiceRecordingUi?>(null) }
        LaunchedEffect(recorder) {
            if (recorder != null) lastRecording = recorder
        }
        AnimatedContent(
            targetState = mode,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = {
                if (reduced) {
                    fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                } else {
                    (
                        fadeIn(tween(SynaMotion.StateMs)) +
                            expandVertically(tween(SynaMotion.StateMs))
                        ) togetherWith (
                        fadeOut(tween(SynaMotion.StateMs)) +
                            shrinkVertically(tween(SynaMotion.StateMs))
                        )
                }
            },
            contentAlignment = Alignment.TopStart,
            label = "composer-mode",
        ) { currentMode ->
            when (currentMode) {
                ComposerContentMode.RECORDING -> {
                    val active = recorder ?: lastRecording ?: VoiceRecordingUi(0L)
                    VoiceRecorderBar(
                        recording = active,
                        onCancel = actions.onVoiceCancel,
                        onSend = { actions.onVoiceSend(active.elapsedMs) },
                        onLock = actions.onVoiceLock,
                    )
                }

                ComposerContentMode.DISABLED -> {
                    ComposerDisabled(
                        reason = disabledReason ?: composer.disabledReason.orEmpty(),
                    )
                }

                ComposerContentMode.NORMAL -> {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val pendingVisible = composer.pending.isNotEmpty()
                        AnimatedVisibility(
                            visible = pendingVisible,
                            enter = stateEnter(reduced),
                            exit = stateExit(reduced),
                        ) {
                            PendingAttachments(
                                pending = if (pendingVisible) composer.pending else lastPending,
                                onRemove = actions.onRemovePending,
                            )
                        }
                        val replyVisible = composer.isReplying || composer.isEditing
                        AnimatedVisibility(
                            visible = replyVisible,
                            enter = stateEnter(reduced),
                            exit = stateExit(reduced),
                        ) {
                            ReplyEditBar(
                                reply = composer.reply ?: lastReply,
                                edit = composer.edit ?: lastEdit,
                                onClear = {
                                    if (composer.isEditing) {
                                        actions.onCancelEdit()
                                    } else {
                                        actions.onReplyDismiss()
                                    }
                                },
                            )
                        }
                        val burnVisible = composer.burnAfterReadMs > 0L
                        AnimatedVisibility(
                            visible = burnVisible,
                            enter = stateEnter(reduced),
                            exit = stateExit(reduced),
                        ) {
                            BurnPolicyChip(
                                policyMs = if (burnVisible) composer.burnAfterReadMs else lastBurnMs,
                                onClear = { actions.onSetBurnAfterRead(0L) },
                            )
                        }
                        AnimatedVisibility(
                            visible = attachOpen,
                            enter = stateEnter(reduced),
                            exit = stateExit(reduced),
                        ) {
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
                                },
                                modifier = Modifier.weight(1f),
                                placeholder = composer.hint,
                                onSendKeyboard = { sendDraft() },
                                onFocusChange = { hasFocus ->
                                    if (hasFocus) attachOpen = false
                                },
                                maxLines = fieldMaxLines,
                                focusRequester = focusRequester,
                            )
                            ComposerActions(
                                onAttach = {
                                    focusManager.clearFocus()
                                    attachOpen = !attachOpen
                                },
                                onVoiceMode = { startVoice() },
                                onSend = { sendDraft() },
                                canSend = composer.canSend,
                                attachEnabled = canAttach,
                                voiceEnabled = canRecordVoice,
                                attachExpanded = attachOpen,
                            )
                        }
                        val counterVisible =
                            composer.isEditing || composer.draft.length >= composer.maxLength - 200
                        AnimatedVisibility(
                            visible = counterVisible,
                            enter = stateEnter(reduced),
                            exit = stateExit(reduced),
                        ) {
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
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun stateEnter(reduced: Boolean): EnterTransition =
    if (reduced) {
        fadeIn(tween(1))
    } else {
        fadeIn(tween(SynaMotion.StateMs)) + expandVertically(tween(SynaMotion.StateMs))
    }

private fun stateExit(reduced: Boolean): ExitTransition =
    if (reduced) {
        fadeOut(tween(1))
    } else {
        fadeOut(tween(SynaMotion.StateMs)) + shrinkVertically(tween(SynaMotion.StateMs))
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
