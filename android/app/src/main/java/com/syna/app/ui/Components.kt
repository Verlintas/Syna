package com.syna.app.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PeopleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.syna.app.R
import com.syna.app.data.ForwardTarget
import com.syna.app.data.ChatMessage
import com.syna.app.data.MAX_EDIT_TEXT_SCALARS
import com.syna.app.data.MAX_FORWARD_TARGETS
import com.syna.app.data.MAX_PINNED_MESSAGES_PER_CONVERSATION
import com.syna.app.data.MUTE_DURATION_ALWAYS
import com.syna.app.data.MUTE_DURATION_EIGHT_HOURS
import com.syna.app.data.MUTE_DURATION_ONE_HOUR
import com.syna.app.data.MUTE_DURATION_ONE_WEEK
import com.syna.app.data.MUTE_UNTIL_ALWAYS
import com.syna.app.data.REACTION_EMOJIS
import com.syna.app.data.ReactionChip
import com.syna.app.data.EDITED_MARKER
import com.syna.app.data.boundDraftText
import com.syna.app.data.editMessageTextError
import com.syna.app.data.initialsFor
import com.syna.app.data.muteLabel
import com.syna.app.data.replyPreviewFor
import com.syna.app.data.toggleForwardTargetId
import com.syna.app.ui.glass.GlassButton
import com.syna.app.ui.glass.GlassIconButton
import com.syna.app.ui.glass.LocalGlassAccent
import com.syna.app.ui.glass.LocalGlassColors
import com.syna.app.ui.glass.LocalGlassType
import com.syna.app.ui.glass.glassAccentInk
import com.syna.app.ui.glass.glassControlScale
import com.syna.app.ui.glass.rememberGlassAccentBrush
import java.io.File
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun formatDisappearing(ms: Long): String = when (ms) {
    60L * 60 * 1000 -> "1 hour"
    24L * 60 * 60 * 1000 -> "1 day"
    7L * 24 * 60 * 60 * 1000 -> "7 days"
    else -> "Off"
}

fun formatBurnAfterRead(ms: Long): String = when (ms) {
    8_000L -> "8 seconds"
    30_000L -> "30 seconds"
    120_000L -> "2 minutes"
    else -> "Off"
}

/** Recipient-facing cover shown until a burn-after-reading message is tapped. */
@Composable
fun BurnCover(
    burnAfterReadMs: Long,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = modifier.padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(
            Icons.Outlined.Lock,
            contentDescription = null,
            tint = visuals.accent,
            modifier = Modifier.size(20.dp),
        )
        Column {
            Text(
                "Burn after reading",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = visuals.incomingText,
            )
            Text(
                "Tap to view. It deletes ${formatBurnAfterRead(burnAfterReadMs)} after opening.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
        }
    }
}

/** Local date and time for a timed mute, matching the rest of the UI's locale. */
fun formatMuteUntil(until: Long): String = formatMessageStamp(until)

/** Value label for the Mute notifications row. */
fun muteSummaryLabel(until: Long, muted: Boolean): String = when {
    !muted -> "Off"
    until == MUTE_UNTIL_ALWAYS || until <= 0L -> "Muted"
    else -> "Muted until ${formatMuteUntil(until)}"
}

/**
 * Mute-duration picker for Chat Info and Group Info. The row itself stays a
 * 48dp target; the selected duration is announced as a radio option and the
 * current value is mirrored in a polite live region.
 */
@Composable
fun MuteNotificationsDialog(
    currentUntil: Long,
    onDismiss: () -> Unit,
    onSelect: (Int?) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val now = remember { System.currentTimeMillis() }
    val options = listOf(
        null to "Off",
        MUTE_DURATION_ONE_HOUR to "1 hour",
        MUTE_DURATION_EIGHT_HOURS to "8 hours",
        MUTE_DURATION_ONE_WEEK to "1 week",
        MUTE_DURATION_ALWAYS to "Always",
    )
    val selected = when {
        currentUntil <= now -> null
        currentUntil == MUTE_UNTIL_ALWAYS -> MUTE_DURATION_ALWAYS
        muteLabel(currentUntil, now) == "1 week" -> MUTE_DURATION_ONE_WEEK
        muteLabel(currentUntil, now) == "8 hours" -> MUTE_DURATION_EIGHT_HOURS
        else -> MUTE_DURATION_ONE_HOUR
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mute notifications") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "Messages still arrive and stay encrypted; only notifications for this " +
                        "conversation are silenced. Timed mutes resume automatically at the " +
                        "selected time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Current: ${muteSummaryLabel(currentUntil, currentUntil > now)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = visuals.mutedText,
                    modifier = Modifier.politeLiveRegion(),
                )
                Spacer(Modifier.height(4.dp))
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .selectable(
                                selected = value == selected,
                                role = Role.RadioButton,
                                onClick = {
                                    onSelect(value)
                                    onDismiss()
                                },
                            )
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label, modifier = Modifier.weight(1f))
                        if (value == selected) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = visuals.accent)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun DisappearingMessagesDialog(
    currentMs: Long,
    currentBurnMs: Long = 0,
    allowBurn: Boolean = true,
    group: Boolean = false,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit,
    onSelectBurn: (Long) -> Unit = {},
) {
    val visuals = LocalSynaVisuals.current
    val timerOptions = listOf(
        0L to "Off",
        60L * 60 * 1000 to "1 hour",
        24L * 60 * 60 * 1000 to "1 day",
        7L * 24 * 60 * 60 * 1000 to "7 days",
    )
    val burnOptions = listOf(
        0L to "Off",
        8_000L to "8 seconds",
        30_000L to "30 seconds",
        120_000L to "2 minutes",
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Disappearing messages") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    if (group) {
                        "Timer from send deletes the message after the selected time on each " +
                            "member's device. Burn after reading starts when a member opens it. " +
                            "Existing messages are unchanged."
                    } else {
                        "Timer from send deletes the message after the selected time on both devices. " +
                            "Burn after reading starts when the recipient opens it. Existing messages are unchanged."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(10.dp))
                Text("TIMER FROM SEND", style = MaterialTheme.typography.labelSmall, color = visuals.mutedText)
                Spacer(Modifier.height(4.dp))
                timerOptions.forEach { (value, label) ->
                    val selected = if (value == 0L && currentMs == 0L) {
                        currentBurnMs == 0L
                    } else {
                        value == currentMs
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = {
                                    if (value == 0L) {
                                        onSelect(0)
                                        onSelectBurn(0)
                                    } else {
                                        onSelect(value)
                                    }
                                    onDismiss()
                                },
                            )
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label, modifier = Modifier.weight(1f))
                        if (selected) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = visuals.accent)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (allowBurn) {
                    Text("BURN AFTER READING", style = MaterialTheme.typography.labelSmall, color = visuals.mutedText)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (group) {
                            "Group burn deletes local copies only; the relay may retain encrypted " +
                                "history. No read receipt is sent, so the sender keeps a copy for up to 24 hours."
                        } else {
                            "Burn sends one receipt for that message even when general read receipts are off."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    Spacer(Modifier.height(4.dp))
                    burnOptions.forEach { (value, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .selectable(
                                    selected = value == currentBurnMs,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onSelectBurn(value)
                                        onDismiss()
                                    },
                                )
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(label, modifier = Modifier.weight(1f))
                            if (value == currentBurnMs) {
                                Icon(Icons.Outlined.Check, contentDescription = null, tint = visuals.accent)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
fun BrandMark(
    size: Dp = 72.dp,
    modifier: Modifier = Modifier,
    accent: Color = LocalSynaVisuals.current.accent,
) {
    val visuals = LocalSynaVisuals.current
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.30f))
            .background(visuals.accentBrush),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.syna_mark),
            contentDescription = null,
            tint = visuals.onAccent.copy(alpha = 0.92f),
            modifier = Modifier.size(size * 0.66f),
        )
    }
}

@Composable
fun InitialAvatar(
    name: String,
    seed: String,
    size: Dp,
    modifier: Modifier = Modifier,
    ring: Color? = null,
    avatarPath: String? = null,
) {
    val colors = LocalGlassColors.current
    val maxPx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(48)
    val avatar = rememberAvatarBitmap(avatarPath, maxPx)
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.avatarFill)
            .border(0.5.dp, colors.avatarEdge, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val image = avatar
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Canvas(modifier = Modifier.size(size)) {
                val side = this.size.minDimension
                drawCircle(
                    color = colors.ink.copy(alpha = 0.05f),
                    radius = side * 0.48f,
                    center = Offset(side * 0.35f, side * 0.28f),
                )
            }
            Text(
                text = initialsFor(name),
                color = colors.ink,
                fontSize = (size.value * 0.32f).sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
            )
        }
        if (ring != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .border(width = 2.dp, color = ring, shape = CircleShape),
            )
        }
    }
}

/**
 * Small in-memory cache for decoded avatars. LazyColumn recycles rows quickly,
 * and reading the same file from disk on every pass caused visible jank. The
 * cache is bounded by 8 MiB of bitmap memory, and larger decodes are sampled
 * down before they reach it.
 */
private val avatarBitmapCache = object : LruCache<String, ImageBitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap): Int =
        value.width * value.height * 4
}

private fun avatarCacheKey(path: String, maxPx: Int): String = "$path@$maxPx"

private fun cachedAvatar(path: String, maxPx: Int): ImageBitmap? =
    synchronized(avatarBitmapCache) { avatarBitmapCache.get(avatarCacheKey(path, maxPx)) }

private fun cacheAvatar(path: String, maxPx: Int, image: ImageBitmap) {
    synchronized(avatarBitmapCache) {
        avatarBitmapCache.put(avatarCacheKey(path, maxPx), image)
    }
}

private fun decodeAvatarBitmap(file: File, maxPx: Int = 512): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxPx.coerceAtMost(512)) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(file.absolutePath, options)
}

@Composable
private fun rememberAvatarBitmap(avatarPath: String?, maxPx: Int): ImageBitmap? {
    val state = produceState<ImageBitmap?>(
        initialValue = avatarPath?.takeIf { it.isNotBlank() }?.let { cachedAvatar(it, maxPx) },
        avatarPath,
        maxPx,
    ) {
        if (avatarPath.isNullOrBlank()) {
            value = null
            return@produceState
        }
        val cached = cachedAvatar(avatarPath, maxPx)
        if (cached != null) {
            value = cached
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                File(avatarPath).takeIf { it.isFile }
                    ?.let { decodeAvatarBitmap(it, maxPx) }
                    ?.asImageBitmap()
            }.getOrNull()
        }
        if (decoded != null) cacheAvatar(avatarPath, maxPx, decoded)
        value = decoded
    }
    return state.value
}

@Composable
fun ServerAvatar(
    size: Dp,
    connected: Boolean,
    modifier: Modifier = Modifier,
    avatarPath: String? = null,
) {
    val visuals = LocalSynaVisuals.current
    val maxPx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(48)
    val avatar = rememberAvatarBitmap(avatarPath, maxPx)
    val glyphColor = if (connected) visuals.accent else visuals.mutedText
    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(size * 0.30f))
                .background(
                    Brush.linearGradient(
                        listOf(
                            visuals.raised,
                            visuals.surface,
                        ),
                    ),
                )
                .border(
                    width = 1.dp,
                    color = visuals.outline.copy(alpha = 0.75f),
                    shape = RoundedCornerShape(size * 0.30f),
                ),
            contentAlignment = Alignment.Center,
        ) {
            val image = avatar
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
            } else {
                Canvas(modifier = Modifier.size(size * 0.58f)) {
                val unit = this.size.minDimension
                val stroke = unit * 0.09f
                val barWidth = unit * 0.84f
                val barHeight = unit * 0.30f
                for (index in 0..1) {
                    val top = index * unit * 0.42f
                    drawRoundRect(
                        color = glyphColor,
                        topLeft = Offset(0f, top),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(barHeight * 0.32f, barHeight * 0.32f),
                        style = Stroke(width = stroke),
                    )
                    drawCircle(
                        color = glyphColor,
                        radius = unit * 0.045f,
                        center = Offset(barWidth * 0.18f, top + barHeight * 0.5f),
                    )
                }
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(size * 0.15f)
                .background(
                    if (connected) BadgeBlue else visuals.outline,
                    CircleShape,
                )
                .border(1.5.dp, visuals.surface, CircleShape),
        )
    }
}

@Composable
fun BadgeCheck(
    color: Color,
    modifier: Modifier = Modifier,
    checkColor: Color = Color.White,
    label: String? = null,
) {
    Canvas(
        modifier = modifier.then(
            if (label != null) Modifier.a11yLabel(label) else Modifier,
        ),
    ) {
        val unit = this.size.minDimension
        drawCircle(color = color, radius = unit / 2)
        val path = Path().apply {
            moveTo(unit * 0.28f, unit * 0.52f)
            lineTo(unit * 0.44f, unit * 0.67f)
            lineTo(unit * 0.73f, unit * 0.34f)
        }
        drawPath(
            path = path,
            color = checkColor,
            style = Stroke(width = unit * 0.11f, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
    }
}

@Composable
fun ServerChip(
    serverName: String,
    connected: Boolean,
    avatarPath: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    GlassButton(
        onClick = onClick,
        modifier = modifier.widthIn(min = 92.dp, max = 220.dp),
        shape = CircleShape,
        minWidth = 0.dp,
        minHeight = 48.dp,
        tint = colors.glassFill,
        contentPadding = PaddingValues(start = 6.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
        onClickLabel = "Open server menu",
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ServerAvatar(size = 23.dp, connected = connected, avatarPath = avatarPath)
            Spacer(Modifier.width(7.dp))
            Text(
                text = serverName.ifBlank { "No server" },
                style = type.caption.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = LocalGlassColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(0.5.dp, colors.hairline),
    ) {
        Column { content() }
    }
}

@Composable
fun SettingRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    destructive: Boolean = false,
) {
    val colors = LocalGlassColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (destructive) LocalSynaVisuals.current.danger else colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (destructive) LocalSynaVisuals.current.danger else colors.ink,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
                textAlign = TextAlign.End,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

fun Modifier.clickableRow(onClick: () -> Unit): Modifier = clickable(onClick = onClick)

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: String? = null) {
    val colors = LocalGlassColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = colors.inkSecondary,
            modifier = Modifier.headingSemantics(),
        )
        if (trailing != null) {
            Spacer(Modifier.weight(1f))
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkTertiary,
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
fun InlineNotice(
    text: String,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    tone: NoticeTone = NoticeTone.NEUTRAL,
) {
    val visuals = LocalSynaVisuals.current
    val warningColor = if (visuals.dark) BadgeGold else Color(0xFFA96F08)
    val iconColor = when (tone) {
        NoticeTone.NEUTRAL -> visuals.mutedText
        NoticeTone.WARNING -> warningColor
        NoticeTone.ERROR -> visuals.danger
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .politeLiveRegion(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, LocalSynaVisuals.current.outline.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(
                imageVector = if (tone == NoticeTone.ERROR) Icons.Outlined.ErrorOutline else Icons.Outlined.Info,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (action != null && onAction != null) {
                Text(
                    text = action,
                    style = MaterialTheme.typography.labelLarge,
                    color = LocalSynaVisuals.current.accent,
                    modifier = Modifier.clickable(onClick = onAction),
                )
            }
        }
    }
}

enum class NoticeTone { NEUTRAL, WARNING, ERROR }

@Composable
fun SynaPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    icon: ImageVector? = null,
) {
    val colors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val brush = rememberGlassAccentBrush(accent, colors.isDark)
    val contentColor = glassAccentInk(accent, colors.isDark)
    val scale = glassControlScale()
    GlassButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        enabled = enabled,
        loading = busy,
        releaseHaptic = true,
        minWidth = 48.dp * scale,
        minHeight = 52.dp * scale,
        fillBrush = if (enabled) brush else null,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 20.dp,
            vertical = 14.dp,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (!busy && icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
fun SynaField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    semanticsLabel: String? = null,
    supporting: String? = null,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 4,
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val visuals = LocalSynaVisuals.current
    val colors = LocalGlassColors.current
    Column(modifier = modifier.fillMaxWidth()) {
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            Spacer(Modifier.height(7.dp))
        }
        TextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.inkTertiary,
                )
            },
            singleLine = singleLine,
            maxLines = maxLines,
            shape = RoundedCornerShape(16.dp),
            textStyle = MaterialTheme.typography.bodyLarge,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = colors.surfaceRaised,
                unfocusedContainerColor = colors.surfaceRaised,
                disabledContainerColor = colors.surfaceRaised,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                cursorColor = visuals.accent,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    (semanticsLabel ?: label)?.let { Modifier.a11yLabel(it) } ?: Modifier,
                )
                .border(
                    width = 0.5.dp,
                    color = colors.hairline,
                    shape = RoundedCornerShape(16.dp),
                ),
        )
        if (supporting != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = supporting,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
fun Chevron(size: Dp = 16.dp) {
    Icon(
        imageVector = Icons.Outlined.ChevronRight,
        contentDescription = null,
        tint = LocalSynaVisuals.current.mutedText,
        modifier = Modifier.size(size),
    )
}

/**
 * The production composer, restyled to the v6 neutral tray with glass attach,
 * voice and a flowing-rainbow send orb. Every callback and limit stays with the
 * chat screens that host it.
 */
@Composable
fun SynaComposer(
    text: String,
    onTextChange: (String) -> Unit,
    placeholder: String,
    connected: Boolean,
    enabled: Boolean = true,
    onSend: (String) -> Unit,
    onAttach: () -> Unit,
    onVoice: () -> Unit,
    onTyping: (() -> Unit)? = null,
    allowOfflineSend: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    val colors = LocalGlassColors.current
    val active = connected && enabled
    val canSend = text.isNotBlank() && enabled && (connected || allowOfflineSend)
    Surface(
        modifier = modifier,
        color = colors.surface,
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(colors.hairline),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                GlassIconButton(
                    icon = Icons.Outlined.AttachFile,
                    contentDescription = "Attach file",
                    onClick = onAttach,
                    enabled = active,
                    iconSize = 19.dp,
                )
                Spacer(Modifier.width(4.dp))
                BasicTextField(
                    value = text,
                    onValueChange = { updated ->
                        val bounded = updated.take(8000)
                        if (bounded != text) {
                            onTextChange(bounded)
                            if (active && bounded.isNotEmpty()) onTyping?.invoke()
                        }
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.ink),
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Default,
                    ),
                    cursorBrush = SolidColor(visuals.accent),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(colors.surfaceRaised)
                                .border(0.5.dp, colors.hairline, RoundedCornerShape(24.dp))
                                .padding(horizontal = 15.dp, vertical = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (text.isEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.inkTertiary,
                                )
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.width(4.dp))
                if (text.isNotBlank()) {
                    ComposerSendOrb(
                        enabled = canSend,
                        onClick = {
                            val body = text.trim()
                            if (body.isNotEmpty()) onSend(body)
                        },
                    )
                } else {
                    GlassIconButton(
                        icon = Icons.Outlined.Mic,
                        contentDescription = "Record voice message",
                        onClick = onVoice,
                        enabled = active,
                        iconSize = 19.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposerSendOrb(enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val brush = rememberGlassAccentBrush(accent, colors.isDark)
    GlassIconButton(
        icon = Icons.AutoMirrored.Outlined.Send,
        contentDescription = "Send",
        onClick = onClick,
        enabled = enabled,
        iconSize = 19.dp,
        tint = if (enabled) glassAccentInk(accent, colors.isDark) else colors.inkTertiary,
        fillBrush = if (enabled) brush else null,
        onClickLabel = "Send message",
        releaseHaptic = true,
    )
}

@Composable
fun HeaderIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassIconButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier,
        iconSize = 19.dp,
        onClickLabel = contentDescription,
    )
}

/** Three-dot typing indicator with a small, looping opacity wave. */
@Composable
fun TypingDots(
    modifier: Modifier = Modifier,
    color: Color = LocalSynaVisuals.current.mutedText,
) {
    if (isReducedMotion()) {
        // Reduced motion: a static three-dot mark keeps the state legible
        // without a loop. The "typing" text beside it carries the meaning.
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .size(3.dp)
                        .background(color.copy(alpha = 0.65f), CircleShape),
                )
            }
        }
        return
    }
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(
        label = "typing-dots",
    )
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(
                durationMillis = 900,
                easing = androidx.compose.animation.core.LinearEasing,
            ),
            repeatMode = androidx.compose.animation.core.RepeatMode.Restart,
        ),
        label = "typing-phase",
    )
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        repeat(3) { index ->
            val distance = (phase - index + 3f) % 3f
            val alpha = (1f - distance / 3f).coerceIn(0.28f, 1f)
            Box(
                modifier = Modifier
                    .size(3.dp)
                    .background(color.copy(alpha = alpha), CircleShape),
            )
        }
    }
}

/** Floating jump-to-latest control used by long chat histories. */
@Composable
fun ScrollToBottomButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        modifier = modifier
            .size(48.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = "Jump to the latest message",
                onClick = onClick,
            ),
        shape = CircleShape,
        color = visuals.surface,
        border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.7f)),
        shadowElevation = 10.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(23.dp),
            )
        }
    }
}

fun copyText(
    context: android.content.Context,
    label: String,
    text: String,
    sensitive: Boolean = true,
) {
    val kind = when {
        label.equals("Syna ID", ignoreCase = true) -> com.syna.app.security.ClipContentKind.SYNA_ID
        label.contains("invite", ignoreCase = true) ->
            com.syna.app.security.ClipContentKind.INVITE_LINK
        label.contains("fingerprint", ignoreCase = true) ->
            com.syna.app.security.ClipContentKind.TLS_FINGERPRINT
        else -> com.syna.app.security.ClipContentKind.MESSAGE
    }
    com.syna.app.security.SensitiveClipboard.copy(
        context,
        if (sensitive) kind else com.syna.app.security.ClipContentKind.DIAGNOSTICS,
        text,
    )
}

/** Horizontal quick-reaction row shared by 1:1 and group action sheets. */
@Composable
fun ReactionQuickRow(
    enabled: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (emoji in REACTION_EMOJIS) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = "React with $emoji",
                        onClick = { onSelect(emoji) },
                    )
                    .semantics {
                        contentDescription = "React with $emoji"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = visuals.raised,
                    border = BorderStroke(
                        0.5.dp,
                        visuals.outline.copy(alpha = if (enabled) 0.6f else 0.25f),
                    ),
                ) {
                    Text(
                        text = emoji,
                        fontSize = 22.sp,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

/**
 * Reaction chips under one message bubble. Chips exist only for targets that
 * have reactions, so untouched messages keep their original height.
 */
@Composable
fun ReactionsFooter(
    chips: List<ReactionChip>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (chips.isEmpty()) return
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(top = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (chip in chips) {
            val description = buildString {
                append(chip.emoji)
                append(' ')
                append(if (chip.count == 1) "1 reaction" else "${chip.count} reactions")
                if (chip.selfReacted) append(", you reacted")
            }
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Toggle ${chip.emoji} reaction",
                        onClick = { onToggle(chip.emoji) },
                    )
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (chip.selfReacted) {
                        visuals.accent.copy(alpha = 0.16f)
                    } else {
                        visuals.surface.copy(alpha = 0.9f)
                    },
                    border = BorderStroke(
                        if (chip.selfReacted) 1.5.dp else 0.5.dp,
                        if (chip.selfReacted) visuals.accent else visuals.outline.copy(alpha = 0.6f),
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = chip.emoji, fontSize = 13.sp)
                        Text(
                            text = chip.count.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (chip.selfReacted) visuals.accent else visuals.mutedText,
                        )
                    }
                }
            }
        }
    }
}

/** Subtle, screen-reader-labelled marker shown after a message was edited. */
@Composable
fun EditedMarker(modifier: Modifier = Modifier) {
    Text(
        text = EDITED_MARKER,
        style = MaterialTheme.typography.labelSmall,
        color = LocalSynaVisuals.current.mutedText,
        modifier = modifier.semantics { contentDescription = EDITED_MARKER },
    )
}

/**
 * 48dp header control that opens the pinned-messages sheet. The badge shows the
 * local pin count and the label announces it for screen readers.
 */
@Composable
fun PinnedHeaderButton(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    val label = if (count == 1) {
        "Pinned messages, 1 pinned"
    } else {
        "Pinned messages, $count pinned"
    }
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = "Open pinned messages",
                onClick = onClick,
            )
            .a11yLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.PushPin,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.size(21.dp),
        )
        Surface(
            shape = CircleShape,
            color = visuals.accent,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 4.dp, end = 4.dp)
                .size(17.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                    color = visuals.onAccent,
                )
            }
        }
    }
}

/**
 * Compact one-line pinned summary under a chat header. Tapping it opens the
 * pinned-messages sheet; it is intentionally not dismissible so a pinned
 * message is never hidden without another way back to the list.
 */
@Composable
fun PinnedMessageBanner(
    count: Int,
    senderName: String,
    snippet: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = visuals.accent.copy(alpha = 0.10f),
        border = BorderStroke(0.5.dp, visuals.accent.copy(alpha = 0.30f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = Role.Button,
                    onClickLabel = "Open pinned messages",
                    onClick = onClick,
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.PushPin,
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (count == 1) "Pinned" else "Pinned · $count",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.accent,
                )
                Text(
                    text = "$senderName: $snippet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Chevron(14.dp)
        }
    }
}

/** Compact long-press actions shared by 1:1 and group message bubbles. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageActionsSheet(
    canCopy: Boolean,
    canForward: Boolean = false,
    canEdit: Boolean = false,
    canPin: Boolean = false,
    isPinned: Boolean = false,
    onDismiss: () -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onForward: () -> Unit = {},
    onEdit: () -> Unit = {},
    onPin: () -> Unit = {},
    onDelete: () -> Unit,
    reactionsEnabled: Boolean = true,
    onReact: (String) -> Unit = {},
    onInfo: (() -> Unit)? = null,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .sheetDismissSemantics(onDismiss)
                .navigationBarsPadding()
                .padding(horizontal = 10.dp)
                .padding(bottom = 18.dp),
        ) {
            Text(
                text = "Message actions",
                style = MaterialTheme.typography.labelLarge,
                color = visuals.mutedText,
                modifier = Modifier
                    .padding(start = 14.dp, top = 2.dp, bottom = 6.dp)
                    .headingSemantics(),
            )
            ReactionQuickRow(
                enabled = reactionsEnabled,
                onSelect = onReact,
            )
            if (!reactionsEnabled) {
                Text(
                    text = "Reactions are available after this message is sent.",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                    modifier = Modifier.padding(start = 14.dp, bottom = 6.dp),
                )
            }
            MessageActionRow(
                icon = Icons.AutoMirrored.Outlined.Reply,
                label = "Reply",
                description = "Quote this message",
                onClick = onReply,
            )
            if (canEdit) {
                MessageActionRow(
                    icon = Icons.Outlined.Edit,
                    label = "Edit",
                    description = "Change this message's text",
                    onClick = onEdit,
                )
            }
            if (canCopy) {
                MessageActionRow(
                    icon = Icons.Outlined.ContentCopy,
                    label = "Copy",
                    description = "Copy message text",
                    onClick = onCopy,
                )
            }
            if (canForward) {
                MessageActionRow(
                    icon = Icons.AutoMirrored.Outlined.Forward,
                    label = "Forward",
                    description = "Send to another chat",
                    onClick = onForward,
                )
            }
            if (onInfo != null) {
                MessageActionRow(
                    icon = Icons.Outlined.Info,
                    label = "Message info",
                    description = "Time, delivery, and message details",
                    onClick = onInfo,
                )
            }
            if (canPin) {
                MessageActionRow(
                    icon = Icons.Outlined.PushPin,
                    label = if (isPinned) "Unpin message" else "Pin message",
                    description = if (isPinned) {
                        "Remove from pinned messages"
                    } else {
                        "Keep at the top of this chat on this device"
                    },
                    onClick = onPin,
                )
            }
            MessageActionRow(
                icon = Icons.Outlined.DeleteOutline,
                label = "Delete for me",
                description = "Remove this message from this device",
                destructive = true,
                onClick = onDelete,
            )
        }
    }
}

/**
 * Bottom sheet listing one conversation's local pins, newest first. Each row
 * offers a 48dp jump action and a 48dp unpin action; the empty state appears
 * after the last pin is removed. Pins are local to this device.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinnedMessagesSheet(
    pinned: List<ChatMessage>,
    senderNameFor: (ChatMessage) -> String,
    onDismiss: () -> Unit,
    onJump: (String) -> Unit,
    onUnpin: (String) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetDismissSemantics(onDismiss)
                .navigationBarsPadding()
                .padding(horizontal = 10.dp)
                .padding(bottom = 18.dp),
        ) {
            Text(
                text = "Pinned messages",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier
                    .padding(start = 12.dp, end = 12.dp)
                    .headingSemantics(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = when {
                    pinned.isEmpty() -> "No pinned messages"
                    pinned.size == 1 -> "1 message pinned on this device"
                    else -> "${pinned.size} messages pinned on this device"
                },
                style = MaterialTheme.typography.labelMedium,
                color = visuals.mutedText,
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .politeLiveRegion(),
            )
            Text(
                text = "Only you can see pins. They are never sent to the server or other members. " +
                    "Up to $MAX_PINNED_MESSAGES_PER_CONVERSATION per chat.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
            if (pinned.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = null,
                        tint = visuals.mutedText.copy(alpha = 0.7f),
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Pin a message from its long-press menu to keep it here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = visuals.mutedText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp),
                ) {
                    items(pinned, key = { it.id }) { message ->
                        PinnedMessageRow(
                            message = message,
                            senderName = senderNameFor(message),
                            onJump = { onJump(message.id) },
                            onUnpin = { onUnpin(message.id) },
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PinnedMessageRow(
    message: ChatMessage,
    senderName: String,
    onJump: () -> Unit,
    onUnpin: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = visuals.raised,
        border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = senderName,
                    style = MaterialTheme.typography.labelMedium,
                    color = visuals.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = replyPreviewFor(message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = formatMessageStamp(message.timestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                )
            }
            HeaderIconButton(
                icon = Icons.Outlined.ArrowUpward,
                contentDescription = "Jump to pinned message from $senderName",
                onClick = onJump,
            )
            HeaderIconButton(
                icon = Icons.Outlined.Close,
                contentDescription = "Unpin message from $senderName",
                onClick = onUnpin,
            )
        }
    }
}

/**
 * Pre-filled editor for an outgoing text message. Save validates the same
 * 8,000-scalar / 16,000-byte bounds as the composer before handing the trimmed
 * replacement text to the repository.
 */
@Composable
fun EditMessageDialog(
    initialText: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    val visuals = LocalSynaVisuals.current
    val error = editMessageTextError(text.trim())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit message") },
        text = {
            Column {
                TextField(
                    value = text,
                    onValueChange = { updated -> text = boundDraftText(updated) },
                    label = { Text("Message") },
                    isError = error != null,
                    supportingText = {
                        Text(
                            text = error ?: "${text.codePointCount(0, text.length)}/$MAX_EDIT_TEXT_SCALARS",
                        )
                    },
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        errorIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 260.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = error == null,
                onClick = {
                    val body = text.trim()
                    if (editMessageTextError(body) == null) {
                        onSave(body)
                        onDismiss()
                    }
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        containerColor = visuals.surface,
    )
}

@Composable
private fun MessageActionRow(
    icon: ImageVector,
    label: String,
    description: String,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (destructive) visuals.danger else visuals.accent,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(13.dp))
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (destructive) visuals.danger else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
            )
        }
    }
}

/**
 * Searchable multi-select conversation picker used to forward a message.
 * Contacts and groups come pre-filtered by [com.syna.app.data.forwardTargets];
 * the sheet excludes the source conversation again and caps the selection at
 * [MAX_FORWARD_TARGETS].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForwardPickerSheet(
    targets: List<ForwardTarget>,
    excludedConversationId: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (List<ForwardTarget>) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf("") }
    var selectedIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var limitNotice by rememberSaveable { mutableStateOf(false) }
    val selectable = remember(targets, excludedConversationId) {
        targets.asSequence()
            .filter { it.conversationId != excludedConversationId }
            .distinctBy { it.conversationId }
            .toList()
    }
    val filtered = remember(query, selectable) {
        val needle = query.trim()
        if (needle.isEmpty()) {
            selectable
        } else {
            selectable.filter { it.name.contains(needle, ignoreCase = true) }
        }
    }
    val selected = remember(selectedIds, selectable) {
        selectedIds.mapNotNull { id -> selectable.firstOrNull { it.conversationId == id } }
    }
    val selectedCount = selected.size

    fun toggle(target: ForwardTarget) {
        val id = target.conversationId
        val selectedNow = selected.map { it.conversationId }
        if (id !in selectedNow && selectedNow.size >= MAX_FORWARD_TARGETS) {
            limitNotice = true
            return
        }
        limitNotice = false
        selectedIds = toggleForwardTargetId(
            selectedIds = selectedNow,
            targetId = id,
            excludedConversationId = excludedConversationId,
        )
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
                .verticalScroll(rememberScrollState())
                .sheetDismissSemantics(onDismiss)
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 22.dp),
        ) {
            Text(
                "Forward message",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Choose up to $MAX_FORWARD_TARGETS conversations. " +
                    "The original message stays where it is.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(14.dp))
            if (selectable.isNotEmpty()) {
                SynaField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search conversations",
                    semanticsLabel = "Search conversations to forward to",
                )
                Spacer(Modifier.height(6.dp))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when (selectedCount) {
                        0 -> "No conversations selected"
                        1 -> "1 conversation selected"
                        else -> "$selectedCount conversations selected"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selectedCount > 0) visuals.accent else visuals.mutedText,
                    modifier = Modifier.politeLiveRegion(),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "Up to $MAX_FORWARD_TARGETS",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                )
            }
            if (limitNotice) {
                Text(
                    text = "You can forward to up to $MAX_FORWARD_TARGETS conversations at once.",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.danger,
                    modifier = Modifier
                        .padding(horizontal = 2.dp, vertical = 2.dp)
                        .politeLiveRegion(),
                )
            }
            when {
                selectable.isEmpty() -> Text(
                    "No other conversations yet. Add a contact or join a group first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                filtered.isEmpty() -> Text(
                    "No matching conversations.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                else -> LazyColumn(
                    modifier = Modifier.height(
                        (filtered.size.coerceAtMost(5) * 56 + 4).dp,
                    ),
                ) {
                    items(filtered, key = { it.conversationId }) { target ->
                        val isSelected = target.conversationId in selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isSelected) {
                                        visuals.accent.copy(alpha = 0.12f)
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .toggleable(
                                    value = isSelected,
                                    role = Role.Checkbox,
                                    onValueChange = { toggle(target) },
                                )
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (target.isGroup) {
                                GroupAvatar(
                                    name = target.name,
                                    seed = target.conversationId,
                                    size = 40.dp,
                                    avatarPath = target.avatarPath,
                                )
                            } else {
                                InitialAvatar(
                                    name = target.name,
                                    seed = target.conversationId,
                                    size = 40.dp,
                                    avatarPath = target.avatarPath,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = target.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (target.isGroup) "Group" else "Contact",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = visuals.accent,
                                    checkmarkColor = visuals.onAccent,
                                ),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SynaPrimaryButton(
                text = "Forward to $selectedCount",
                onClick = { onConfirm(selected) },
                enabled = selectedCount > 0,
                icon = Icons.AutoMirrored.Outlined.Forward,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        selectedIds = emptyList()
                        limitNotice = false
                    },
                    enabled = selectedCount > 0,
                ) {
                    Text("Clear")
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        }
    }
}

/**
 * A compact quoted strip rendered inside a message bubble. It is intentionally
 * not clickable or scrollable so accessibility reads it with the bubble.
 */
@Composable
fun QuotedMessageStrip(
    senderName: String,
    preview: String,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 9.dp, end = 9.dp, top = 8.dp),
        shape = RoundedCornerShape(10.dp),
        color = visuals.accent.copy(alpha = 0.12f),
        border = BorderStroke(0.5.dp, visuals.accent.copy(alpha = 0.30f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(30.dp)
                    .background(visuals.accent, RoundedCornerShape(3.dp)),
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = senderName,
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Dismissible reply target shown above the composer. */
@Composable
fun ReplyComposerBar(
    senderName: String,
    preview: String,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = visuals.raised,
        border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(34.dp)
                    .background(visuals.accent, RoundedCornerShape(3.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Replying to $senderName",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Cancel reply",
                        onClick = onDismiss,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Cancel reply",
                    tint = visuals.mutedText,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
fun GroupAvatar(
    name: String,
    seed: String,
    size: Dp,
    modifier: Modifier = Modifier,
    ring: Color? = null,
    avatarPath: String? = null,
) {
    val colors = LocalGlassColors.current
    val maxPx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(48)
    val avatar = rememberAvatarBitmap(avatarPath, maxPx)
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.avatarFill)
            .border(0.5.dp, colors.avatarEdge, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val image = avatar
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Icon(
                imageVector = androidx.compose.material.icons.Icons.Outlined.PeopleOutline,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(size * 0.46f),
            )
        }
        if (ring != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .border(2.dp, ring, CircleShape),
            )
        }
    }
}

fun Modifier.headingSemantics(): Modifier = semantics { heading() }

fun Modifier.politeLiveRegion(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }

fun Modifier.a11yLabel(text: String): Modifier = semantics { contentDescription = text }

fun Modifier.sheetDismissSemantics(onDismiss: () -> Unit): Modifier = semantics {
    dismiss {
        onDismiss()
        true
    }
}
