package com.syna.app.ui.next.screens.composer

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.InsertPhoto
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VoiceChat
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassLinearProgress
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.state.chat.AttachmentOption
import com.syna.app.ui.next.state.chat.EditTargetUi
import com.syna.app.ui.next.state.chat.PendingAttachmentUi
import com.syna.app.ui.next.state.chat.ReplyTargetUi
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.VoiceRecordingUi
import com.syna.app.ui.next.media.formatMediaSize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.roundToInt

/**
 * Shared composer kit.
 *
 * The composer is a content-adjacent control surface, not a floating glass
 * slab: its tray is neutral, the text field and every actionable glyph use the
 * new glass kit. This file owns the pieces both the direct and group chats use
 * so a voice note cannot look different depending on which screen sent it.
 */

/** The neutral tray under a conversation. The IME inset is applied by SynaScaffold. */
@Composable
fun ComposerTray(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.sheet),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(LocalSynaSizes.current.strokeHairline)
                .background(colors.hairline),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = spacing.md,
                    end = spacing.md,
                    top = spacing.sm,
                    bottom = spacing.sm,
                ),
            content = content,
        )
    }
}

/**
 * The chat text field. It is a hand-decorated BasicTextField: no Material
 * TextField participates, the placeholder is ours, and focus is surfaced so the
 * caller can close transient trays. Focus also animates the border, glass tint
 * and stroke width over the shared state duration.
 */
@Composable
fun ComposerField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Message",
    enabled: Boolean = true,
    onSendKeyboard: () -> Unit = {},
    onFocusChange: (Boolean) -> Unit = {},
    minLines: Int = 1,
    maxLines: Int = 5,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(radii.lg)
    val motionMs = if (reduced) 0 else SynaMotion.StateMs
    val borderWidth by animateDpAsState(
        targetValue = if (focused) sizes.strokeFocus else sizes.strokeHairline,
        animationSpec = tween(motionMs),
        label = "composer-field-border-width",
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused) colors.accent else colors.hairline,
        animationSpec = tween(motionMs),
        label = "composer-field-border-color",
    )
    val glassTint by animateColorAsState(
        targetValue = if (focused) {
            lerp(colors.fieldFill, colors.accent, 0.08f)
        } else {
            colors.fieldFill
        },
        animationSpec = tween(motionMs),
        label = "composer-field-glass-tint",
    )
    LaunchedEffect(focused) { onFocusChange(focused) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = sizes.touchTarget)
            .synaGlass(
                shape = shape,
                tint = glassTint,
                emphasized = focused,
                elevation = 3.dp,
            )
            .clip(shape)
            .border(
                width = borderWidth,
                color = borderColor,
                shape = shape,
            )
            .padding(horizontal = spacing.md, vertical = spacing.sm),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.CenterStart)
                .semantics {
                    if (placeholder.isNotBlank()) contentDescription = placeholder
                }
                .then(
                    if (focusRequester != null) {
                        Modifier.focusRequester(focusRequester)
                    } else {
                        Modifier
                    },
                ),
            enabled = enabled,
            textStyle = type.body.copy(color = colors.ink),
            cursorBrush = SolidColor(colors.accent),
            interactionSource = interaction,
            minLines = minLines,
            maxLines = maxLines,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Send,
            ),
            keyboardActions = KeyboardActions(onSend = { onSendKeyboard() }),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = type.body,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clearAndSetSemantics { },
                        )
                    }
                    inner()
                }
            },
        )
    }
}

/** Attach + voice/send. The send control is the only accent-filled control in the tray. */
@Composable
fun ComposerActions(
    onAttach: () -> Unit,
    onVoiceMode: () -> Unit,
    onSend: () -> Unit,
    canSend: Boolean,
    modifier: Modifier = Modifier,
    attachEnabled: Boolean = true,
    voiceEnabled: Boolean = true,
    showAttach: Boolean = true,
    attachExpanded: Boolean = false,
) {
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val spacing = LocalSynaSpacing.current
    var sendPulse by remember { mutableIntStateOf(0) }
    val sendScale = remember { Animatable(1f) }
    val sendRotation = remember { Animatable(0f) }
    LaunchedEffect(sendPulse) {
        if (sendPulse == 0) return@LaunchedEffect
        if (reduced) {
            sendScale.snapTo(1f)
            sendRotation.snapTo(0f)
            return@LaunchedEffect
        }
        sendScale.snapTo(1f)
        sendRotation.snapTo(0f)
        sendScale.animateTo(0.88f, tween(SynaMotion.PressMs))
        sendRotation.animateTo(-8f, tween(SynaMotion.PressMs))
        sendScale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 520f))
        sendRotation.animateTo(0f, tween(SynaMotion.ReleaseMs))
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        // The attach slot never changes width, so the field no longer jumps when
        // focus (or the tray) changes. `showAttach` is kept for API compatibility;
        // the action is always present and simply disabled when attaching is off.
        GlassIconButton(
            icon = Icons.Rounded.Add,
            contentDescription = if (attachExpanded) {
                "Close attachment options"
            } else {
                "Add attachment"
            },
            onClick = onAttach,
            enabled = attachEnabled,
            size = sizes.touchTarget,
            iconSize = sizes.iconLg,
            tone = SynaIconTone.GLASS,
            selected = attachExpanded,
            onClickLabel = if (attachExpanded) "Collapse" else "Expand",
            modifier = Modifier.semantics {
                stateDescription = if (attachExpanded) "Expanded" else "Collapsed"
            },
        )
        // One stable action slot: the send and mic actions never coexist, so an
        // outgoing node cannot stay clickable under the incoming one.
        val sending = canSend
        GlassIconButton(
            icon = if (sending) {
                Icons.AutoMirrored.Rounded.Send
            } else {
                Icons.Rounded.Mic
            },
            contentDescription = if (sending) {
                "Send message"
            } else {
                "Record a voice message"
            },
            onClick = {
                if (sending) {
                    sendPulse += 1
                    onSend()
                } else {
                    onVoiceMode()
                }
            },
            enabled = if (sending) true else voiceEnabled,
            size = sizes.touchTarget,
            iconSize = sizes.iconLg,
            tone = if (sending) SynaIconTone.ACCENT else SynaIconTone.GLASS,
            modifier = if (sending) {
                Modifier.graphicsLayer {
                    scaleX = sendScale.value
                    scaleY = sendScale.value
                    rotationZ = sendRotation.value
                }
            } else {
                Modifier
            },
        )
    }
}

/**
 * Attachment choices. It is a FlowRow inside the tray, so at 200% font the
 * choices wrap instead of scrolling off the right edge.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComposerAttachTray(
    onPick: (AttachmentOption) -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit,
) {
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val scrollState = rememberScrollState()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = spacing.sm)
            .heightIn(max = sizes.touchTarget * 4)
            .verticalScroll(scrollState),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            AttachChoice("Photos", Icons.Rounded.InsertPhoto, onPick, AttachmentOption.PHOTO)
            AttachChoice("Camera", Icons.Rounded.PhotoCamera, onPick, AttachmentOption.CAMERA)
            AttachChoice("File", Icons.Rounded.Folder, onPick, AttachmentOption.FILE)
            AttachChoice("Audio", Icons.Rounded.VoiceChat, onPick, AttachmentOption.AUDIO)
            GlassButton(
                text = "Close",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Close,
            )
        }
    }
}

@Composable
private fun AttachChoice(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onPick: (AttachmentOption) -> Unit,
    option: AttachmentOption,
) {
    GlassButton(
        text = label,
        onClick = { onPick(option) },
        variant = SynaButtonVariant.SECONDARY,
        size = SynaButtonSize.SMALL,
        leadingIcon = icon,
    )
}

/** A reply quote above the field. The close action remains a 48dp target. */
@Composable
fun ReplyEditBar(
    reply: ReplyTargetUi?,
    edit: EditTargetUi?,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (reply == null && edit == null) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val accent = edit != null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = spacing.xs)
            .clip(RoundedCornerShape(radii.sm))
            .background(if (accent) colors.accentSoft else colors.surfaceRaised)
            .padding(start = spacing.md, end = spacing.xs, top = spacing.xs, bottom = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(sizes.strokeStrong)
                .height(sizes.iconLg)
                .clip(CircleShape)
                .background(if (accent) colors.accent else colors.hairlineStrong),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = spacing.sm),
        ) {
            Text(
                text = when {
                    edit != null -> "Editing message"
                    reply?.outgoing == true -> "Replying to yourself"
                    else -> "Replying to ${reply?.senderName.orEmpty()}"
                },
                style = type.caption,
                color = if (accent) colors.accent else colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = edit?.originalText ?: reply?.preview.orEmpty(),
                style = type.bodySmall,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        GlassIconButton(
            icon = Icons.Rounded.Close,
            contentDescription = if (accent) "Cancel editing" else "Cancel reply",
            onClick = onClear,
            size = sizes.controlSmall,
            iconSize = sizes.iconSm,
            tone = SynaIconTone.GLASS,
        )
    }
}

/** Pending uploads live above the field, each with its own progress or error. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PendingAttachments(
    pending: List<PendingAttachmentUi>,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (pending.isEmpty()) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = spacing.xs),
    ) {
        if (pending.size > 1) {
            Text(
                text = pendingCountLabel(pending.size),
                style = type.micro,
                color = colors.inkTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = spacing.xxs),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            pending.forEach { item ->
                Row(
                    modifier = Modifier
                        .widthIn(max = sizes.menuMaxWidth)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(radii.sm))
                        .background(colors.surfaceRaised)
                        .padding(start = spacing.sm, end = spacing.xs, top = spacing.xs, bottom = spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (item.option == AttachmentOption.PHOTO ||
                            item.option == AttachmentOption.CAMERA
                        ) {
                            Icons.Rounded.InsertPhoto
                        } else {
                            Icons.Rounded.Folder
                        },
                        contentDescription = null,
                        tint = if (item.failed) colors.danger else colors.accent,
                        modifier = Modifier.size(sizes.iconMd),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = spacing.sm),
                    ) {
                        Text(
                            text = item.name,
                            style = type.caption,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                item.failed -> "Upload failed"
                                item.isUploading -> "${formatMediaSize(context, item.bytes)} · " +
                                    "${(item.progress.coerceIn(0f, 1f) * 100).toInt()}%"
                                else -> formatMediaSize(context, item.bytes)
                            },
                            style = type.micro,
                            color = if (item.failed) colors.danger else colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.isUploading) {
                            GlassLinearProgress(
                                progress = item.progress,
                                modifier = Modifier.padding(top = 3.dp),
                                height = 3.dp,
                                contentDescription = "Uploading ${item.name}",
                            )
                        }
                    }
                    GlassIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Remove ${item.name}",
                        onClick = { onRemove(item.id) },
                        size = sizes.controlSmall,
                        iconSize = sizes.iconSm,
                        tone = SynaIconTone.GLASS,
                    )
                }
            }
        }
    }
}

/** Plural-aware pending count; never renders "1 files". */
private fun pendingCountLabel(count: Int): String =
    if (count == 1) "1 file" else "$count files"

/** Burn-after-read policy is visible while composing, not hidden in a menu. */
@Composable
fun BurnPolicyChip(
    policyMs: Long,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (policyMs <= 0L) return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    Row(
        modifier = modifier
            .padding(bottom = spacing.xs)
            .clip(RoundedCornerShape(radii.pill))
            .background(colors.warning.copy(alpha = 0.12f))
            .border(0.6.dp, colors.warning.copy(alpha = 0.34f), RoundedCornerShape(radii.pill)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.LocalFireDepartment,
            contentDescription = null,
            tint = colors.warning,
            modifier = Modifier
                .padding(start = spacing.sm, end = spacing.xs)
                .size(sizes.iconXs),
        )
        Text(
            text = "Burns after read · ${burnLabel(policyMs)}",
            style = type.caption,
            color = colors.warning,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = spacing.xs),
        )
        GlassIconButton(
            icon = Icons.Rounded.Close,
            contentDescription = "Turn off burn after read",
            onClick = onClear,
            size = sizes.controlSmall,
            iconSize = sizes.iconXs,
            tone = SynaIconTone.GLASS,
        )
    }
}

fun burnLabel(policyMs: Long): String = when {
    policyMs <= 0L -> "Off"
    policyMs < 60_000L -> "${policyMs / 1000}s"
    policyMs < 3_600_000L -> "${policyMs / 60_000}m"
    policyMs < 86_400_000L -> "${policyMs / 3_600_000}h"
    else -> "${policyMs / 86_400_000L}d"
}

/**
 * Recording state. The bars are drawn, not an animated gradient; the elapsed
 * clock is mono so the row does not jump as digits change.
 */
@Composable
fun VoiceRecorderBar(
    recording: VoiceRecordingUi,
    onCancel: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    onLock: (() -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val cancel = recording.cancelArmed
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.lg))
            .background(if (cancel) colors.danger.copy(alpha = 0.12f) else colors.surfaceRaised)
            .padding(start = spacing.md, end = spacing.xs, top = spacing.xs, bottom = spacing.xs),
    ) {
        val compact = maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.45f
        val gap = if (compact) spacing.xs else spacing.sm
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            // Cancel is always visible: a recording must be discardable without
            // guessing a hidden swipe, including at compact widths.
            GlassIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "Cancel recording",
                onClick = onCancel,
                size = sizes.touchTarget,
                iconSize = sizes.iconSm,
                tone = SynaIconTone.GLASS,
            )
            Text(
                text = formatElapsed(recording.elapsedMs),
                style = type.monoStrong,
                color = if (cancel) colors.danger else colors.ink,
                maxLines = 1,
            )
            VoiceWaveformBars(
                amplitudes = recording.amplitudes,
                progress = 1f,
                animate = true,
                modifier = Modifier
                    .weight(1f)
                    .height(if (compact) sizes.iconLg else 30.dp),
                activeColor = if (cancel) colors.danger else colors.accent,
            )
            if (!compact) {
                if (recording.locked) {
                    // Locked recording: stopping must not delete audio. This is
                    // stop-and-send; discard stays available through the label.
                    GlassIconButton(
                        icon = Icons.Rounded.Stop,
                        contentDescription = "Stop and send recording",
                        onClick = onSend,
                        size = sizes.touchTarget,
                        iconSize = sizes.iconSm,
                        tone = SynaIconTone.ACCENT,
                    )
                } else if (onLock != null) {
                    GlassIconButton(
                        icon = Icons.Rounded.Lock,
                        contentDescription = "Lock recording",
                        onClick = onLock,
                        size = sizes.touchTarget,
                        iconSize = sizes.iconSm,
                        tone = SynaIconTone.GLASS,
                    )
                }
            }
            GlassButton(
                text = if (cancel) "Discard" else "Send",
                onClick = if (cancel) onCancel else onSend,
                variant = if (cancel) SynaButtonVariant.DANGER else SynaButtonVariant.PRIMARY,
                size = SynaButtonSize.SMALL,
            )
        }
    }
}

fun formatElapsed(elapsedMs: Long): String {
    val total = (elapsedMs.coerceAtLeast(0L) / 1000L).toInt()
    return "%d:%02d".format(total / 60, total % 60)
}

/**
 * A compact waveform used by voice bubbles and the recorder. The inactive bars
 * are secondary ink; the played portion is the active accent. It is a plain
 * Canvas so a long recording does not allocate one composable per bar.
 *
 * When [animate] is true this is an approved continuous state indicator for
 * live recording/playback; reduced motion freezes it at the static bar heights.
 * No other caller may switch the loop on for decoration.
 */
@Composable
fun VoiceWaveformBars(
    amplitudes: List<Float>,
    progress: Float,
    modifier: Modifier = Modifier,
    activeColor: androidx.compose.ui.graphics.Color? = null,
    barCount: Int = 32,
    animate: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val reduced = LocalSynaReducedMotion.current
    val active = activeColor ?: colors.accent
    val inactive = colors.inkTertiary.copy(alpha = 0.46f)
    val values = remember(amplitudes, barCount) {
        if (amplitudes.isEmpty()) {
            List(barCount) { index -> 0.22f + ((index * 37) % 71) / 100f }
        } else {
            List(barCount) { index ->
                amplitudes[index % amplitudes.size].coerceIn(0.08f, 1f)
            }
        }
    }
    val phase: Float = if (animate && !reduced) {
        val transition = rememberInfiniteTransition(label = "syna-waveform")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "syna-waveform-phase",
        )
        value
    } else {
        0f
    }
    Canvas(modifier = modifier) {
        val count = values.size
        val gap = size.width * 0.012f
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
        val played = progress.coerceIn(0f, 1f)
        val corner = CornerRadius(barWidth / 2f, barWidth / 2f)
        values.forEachIndexed { index, amplitude ->
            val fraction = (index + 0.5f) / count
            val wobble = if (animate && !reduced) {
                1f + 0.16f * sin(phase * 2.0 * PI + index * 0.7).toFloat()
            } else {
                1f
            }
            val height = (size.height * (0.18f + amplitude * 0.82f) * wobble)
                .coerceIn(2f, size.height)
            drawRoundRect(
                color = if (fraction <= played) active else inactive,
                topLeft = Offset(index * (barWidth + gap), (size.height - height) / 2f),
                size = Size(barWidth, height),
                cornerRadius = corner,
            )
        }
    }
}

/** A small glass disc used by attachment cards outside the composer. */
@Composable
fun AttachmentKindIcon(
    option: AttachmentOption,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val icon = when (option) {
        AttachmentOption.PHOTO, AttachmentOption.CAMERA -> Icons.Rounded.InsertPhoto
        AttachmentOption.FILE -> Icons.Rounded.Folder
        AttachmentOption.AUDIO -> Icons.Rounded.VoiceChat
        AttachmentOption.CONTACT -> Icons.Rounded.Person
    }
    Box(
        modifier = modifier
            .size(sizes.avatarSm)
            .clip(CircleShape)
            .background(colors.accentSoft),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(sizes.iconSm),
        )
    }
}

/** Internal spacing helper kept here so the tray and field share one gap. */
internal val ComposerFieldGap: Dp = 8.dp

/** A no-op action bundle used by isolated previews. */
internal val PreviewSettingsActions = SettingsActions()
