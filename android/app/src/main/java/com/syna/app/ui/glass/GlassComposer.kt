package com.syna.app.ui.glass

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The chat composer: one broad glass tray for attach / text / mic, and a
 * saturated luminous send lens. It uses BasicTextField so no Material text
 * field chrome leaks into the language, and grows to four lines before
 * scrolling internally.
 */
@Composable
fun GlassComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    contactName: String = "",
    onAttach: () -> Unit = {},
    onMic: () -> Unit = {},
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val canSend = value.isNotBlank()
    val focusManager = LocalFocusManager.current
    val sendHaptic = rememberGlassHaptic()
    val sendInteraction = remember { MutableInteractionSource() }
    val send = {
        if (canSend) {
            sendHaptic.confirm()
            onSend()
            focusManager.clearFocus()
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        GlassSurface(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 54.dp),
            shape = RoundedCornerShape(28.dp),
            tint = colors.cyan,
            secondaryTint = colors.violet,
            intensity = 1.1f,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 6.dp,
                vertical = 6.dp,
            ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ComposerGlyph(
                    icon = Icons.Rounded.AttachFile,
                    contentDescription = "Attach a file",
                    onClick = onAttach,
                )
                BasicTextField(
                    value = value,
                    onValueChange = { if (it.length <= 4_000) onValueChange(it) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                    textStyle = type.body.copy(color = colors.ink),
                    cursorBrush = SolidColor(colors.coral),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    maxLines = 4,
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty()) {
                                Text(
                                    text = if (contactName.isBlank()) {
                                        "Write a message"
                                    } else {
                                        "Message $contactName"
                                    },
                                    style = type.body,
                                    color = colors.inkTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                ComposerGlyph(
                    icon = Icons.Rounded.Mic,
                    contentDescription = "Record a voice note",
                    onClick = onMic,
                )
            }
        }

        Box(
            modifier = Modifier
                .size(54.dp)
                .alpha(if (canSend) 1f else 0.45f)
                .glassPress(sendInteraction, pressedScale = 0.9f),
        ) {
            LuminousGlassSurface(
                modifier = Modifier.fillMaxSize(),
                shape = CircleShape,
            ) {}
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = sendInteraction,
                        indication = null,
                        enabled = canSend,
                        role = Role.Button,
                        onClickLabel = "Send message",
                        onClick = send,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "Send",
                    tint = colors.onLuminous,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun ComposerGlyph(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val colors = LocalGlassColors.current
    val interaction = remember { MutableInteractionSource() }
    val haptic = rememberGlassHaptic()
    Box(
        modifier = Modifier
            .size(42.dp)
            .glassPress(interaction, pressedScale = 0.88f)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptic.tap()
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = colors.inkSecondary,
            modifier = Modifier.size(21.dp),
        )
    }
}
