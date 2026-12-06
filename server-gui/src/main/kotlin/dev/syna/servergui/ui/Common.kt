package dev.syna.servergui.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.Canvas as GraphicsCanvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.common.BitMatrix
import dev.syna.servergui.core.BinaryResolution
import dev.syna.servergui.core.BinarySource
import dev.syna.servergui.core.BinaryStatus
import dev.syna.servergui.core.CodeFormatting
import dev.syna.servergui.core.ServerPhase
import dev.syna.servergui.core.ServerSnapshot
import dev.syna.servergui.core.buildSetupQrPayload
import dev.syna.servergui.core.generateQrMatrix
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.jetbrains.skia.Image as SkiaImage

val MonoFont: FontFamily = FontFamily.Monospace

/** Marks a node as a screen-reader heading without changing its visuals. */
fun Modifier.headingSemantics(enabled: Boolean = true): Modifier =
    if (enabled) semantics { heading() } else this

/** Announces changing status text without interrupting the screen reader. */
fun Modifier.politeLiveRegion(): Modifier =
    semantics { liveRegion = LiveRegionMode.Polite }

/** Polite live region that merges its status text into one announcement. */
fun Modifier.mergedPoliteLiveRegion(): Modifier =
    semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }

/**
 * Visible keyboard-focus ring for custom clickable/selectable controls.
 *
 * Draws a 2 dp [SynaColors.FocusRing] stroke inset 2 dp from the control edge. The gap keeps
 * the ring legible over tinted selected backgrounds, and Blue stays distinct from Coral
 * selection and Gold warnings. Place this before `clickable`/`selectable` so
 * [onFocusChanged] observes the focus target those modifiers create.
 */
@Composable
fun Modifier.synaFocusRing(cornerRadius: Dp, color: Color = SynaColors.FocusRing): Modifier {
    var focused by remember { mutableStateOf(false) }
    val ringVisible = focused
    return this
        .onFocusChanged { focused = it.isFocused }
        .drawWithContent {
            drawContent()
            if (ringVisible) {
                val stroke = 2.dp.toPx()
                val inset = 2.dp.toPx()
                val ringRadius = (cornerRadius.toPx() - inset).coerceAtLeast(0f)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(inset, inset),
                    size = Size(
                        width = (size.width - inset * 2f).coerceAtLeast(stroke),
                        height = (size.height - inset * 2f).coerceAtLeast(stroke),
                    ),
                    cornerRadius = CornerRadius(ringRadius),
                    style = Stroke(width = stroke),
                )
            }
        }
}

private val synaMarkBitmap: ImageBitmap by lazy {
    val stream = object {}.javaClass.getResourceAsStream("/syna_mark.png")
        ?: error("syna_mark.png is missing from the application resources")
    stream.use { SkiaImage.makeFromEncoded(it.readBytes()).toComposeImageBitmap() }
}

@Composable
fun SynaMark(size: Dp = 34.dp) {
    Box(
        modifier = Modifier
            .clearAndSetSemantics {}
            .size(size)
            .clip(RoundedCornerShape(size * 0.29f))
            .background(SynaColors.Coral),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = synaMarkBitmap,
            contentDescription = null,
            modifier = Modifier.size(size * 0.66f),
            colorFilter = ColorFilter.tint(SynaColors.OnCoral),
        )
    }
}

@Composable
fun SynaCard(
    modifier: Modifier = Modifier,
    padding: Dp = 22.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(SynaColors.Surface)
            .border(1.dp, SynaColors.Border, shape)
            .padding(padding),
        content = content,
    )
}

@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    heading: Boolean = false,
) {
    Text(
        text = text.uppercase(),
        modifier = modifier.headingSemantics(heading),
        color = SynaColors.Faint,
        style = MaterialTheme.typography.labelSmall,
    )
}

@Composable
fun Tag(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    dot: Boolean = true,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .clip(shape)
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.28f), shape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun statusLabel(phase: ServerPhase): String {
    val strings = LocalUiStrings.current
    return when (phase) {
        ServerPhase.STOPPED -> strings[StringKey.STATUS_STOPPED]
        ServerPhase.STARTING -> strings[StringKey.STATUS_STARTING]
        ServerPhase.RUNNING -> strings[StringKey.STATUS_RUNNING]
        ServerPhase.STOPPING -> strings[StringKey.STATUS_STOPPING]
        ServerPhase.FAULT -> strings[StringKey.STATUS_FAULT]
    }
}

fun statusColor(phase: ServerPhase): Color = when (phase) {
    ServerPhase.STOPPED -> SynaColors.Muted
    ServerPhase.STARTING, ServerPhase.STOPPING -> SynaColors.Gold
    ServerPhase.RUNNING -> SynaColors.Green
    ServerPhase.FAULT -> SynaColors.CoralBright
}

@Composable
fun StatusPill(phase: ServerPhase, modifier: Modifier = Modifier) {
    Tag(statusLabel(phase), statusColor(phase), modifier)
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 38.dp),
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = SynaColors.Coral,
            contentColor = SynaColors.OnCoral,
            disabledContainerColor = SynaColors.Border,
            disabledContentColor = SynaColors.Faint,
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 38.dp),
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (enabled) SynaColors.BorderStrong else SynaColors.Border.copy(alpha = 0.5f)),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = SynaColors.Text,
            disabledContentColor = SynaColors.Faint,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Compact single-select option, used for the automatic-backup interval. */
@Composable
fun ChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(8.dp)
    val contentColor = when {
        !enabled -> SynaColors.Faint
        selected -> SynaColors.CoralBright
        else -> SynaColors.Muted
    }
    Box(
        modifier = modifier
            .synaFocusRing(cornerRadius = 8.dp)
            .clip(shape)
            .background(
                if (selected) SynaColors.Coral.copy(alpha = 0.12f) else Color.Transparent,
            )
            .border(
                width = 1.dp,
                color = if (selected) SynaColors.Coral.copy(alpha = 0.55f) else SynaColors.Border,
                shape = shape,
            )
            .heightIn(min = 44.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selected) {
                // A shape cue in addition to the tint, so selection is not color-only.
                Box(
                    Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(contentColor)
                        .clearAndSetSemantics {},
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = text,
                color = contentColor,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
fun GhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = SynaColors.Muted,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = color,
            disabledContentColor = SynaColors.Faint,
        ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SmallAction(
    text: String,
    onClick: () -> Unit,
    color: Color = SynaColors.CoralBright,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .synaFocusRing(cornerRadius = 7.dp)
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(7.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = if (enabled) color else SynaColors.Faint,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun CopyButton(
    value: String,
    label: String? = null,
    enabled: Boolean = true,
    description: String? = null,
    modifier: Modifier = Modifier,
) {
    var copied by remember(value) { mutableStateOf(false) }
    val strings = LocalUiStrings.current
    val visibleLabel = label ?: strings[StringKey.BUTTON_COPY]

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }

    val descriptionModifier = if (description != null) {
        Modifier.semantics {
            contentDescription = if (copied) {
                strings.format(StringKey.COPY_DESCRIPTION, description)
            } else {
                description
            }
        }
    } else {
        Modifier
    }

    SmallAction(
        text = if (copied) strings[StringKey.STATUS_COPIED] else visibleLabel,
        color = if (copied) SynaColors.Green else SynaColors.CoralBright,
        enabled = enabled,
        modifier = modifier.then(descriptionModifier).mergedPoliteLiveRegion(),
        onClick = {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            if (runCatching { clipboard.setContents(StringSelection(value), null) }.isSuccess) {
                copied = true
            }
        },
    )
}

@Composable
fun Notice(
    message: String,
    color: Color,
    modifier: Modifier = Modifier,
    title: String? = null,
    liveRegion: Boolean = false,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .then(if (liveRegion) Modifier.mergedPoliteLiveRegion() else Modifier)
            .fillMaxWidth()
            .clip(shape)
            .background(color.copy(alpha = 0.07f))
            .border(1.dp, color.copy(alpha = 0.26f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 5.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (title != null) {
                Text(
                    text = title,
                    color = color,
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.height(2.dp))
            }
            Text(
                text = message,
                color = SynaColors.Text.copy(alpha = 0.86f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
fun DetailRow(
    label: String,
    value: String,
    copyValue: String? = null,
    mono: Boolean = false,
    valueColor: Color = SynaColors.Text,
    modifier: Modifier = Modifier,
    liveRegion: Boolean = false,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
    ) {
        // At large text scales a 112 dp label column leaves too little room for the value.
        // Stack label and value instead of clipping either one.
        val stacked = fontScale >= 1.3f || maxWidth < 320.dp
        val valueBlock: @Composable (Modifier) -> Unit = { valueModifier ->
            SelectionContainer(valueModifier) {
                Text(
                    text = value,
                    color = valueColor,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = if (mono) MonoFont else FontFamily.Default,
                    lineHeight = 18.sp,
                )
            }
        }
        if (stacked) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (liveRegion) Modifier.mergedPoliteLiveRegion() else Modifier),
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        text = label,
                        modifier = Modifier.weight(1f).padding(top = 1.dp),
                        color = SynaColors.Muted,
                        style = MaterialTheme.typography.labelMedium,
                        softWrap = true,
                    )
                    if (copyValue != null) {
                        Spacer(Modifier.width(8.dp))
                        CopyButton(
                            copyValue,
                            description = LocalUiStrings.current.format(
                                StringKey.COPY_LABEL,
                                label,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                valueBlock(Modifier.fillMaxWidth())
            }
        } else {
            Row(verticalAlignment = Alignment.Top) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .then(if (liveRegion) Modifier.mergedPoliteLiveRegion() else Modifier),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = label,
                        modifier = Modifier.width(112.dp).padding(top = 1.dp),
                        color = SynaColors.Muted,
                        style = MaterialTheme.typography.labelMedium,
                        softWrap = true,
                    )
                    valueBlock(Modifier.weight(1f))
                }
                if (copyValue != null) {
                    Spacer(Modifier.width(8.dp))
                    CopyButton(
                        copyValue,
                        description = LocalUiStrings.current.format(
                            StringKey.COPY_LABEL,
                            label,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
fun Metric(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
) {
    Column(modifier) {
        Text(label.uppercase(), color = SynaColors.Faint, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            color = SynaColors.Text,
            style = MaterialTheme.typography.titleMedium,
            fontFamily = if (mono) MonoFont else FontFamily.Default,
        )
    }
}

@Composable
fun SynaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    mono: Boolean = false,
    supportingText: String? = null,
    isError: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        singleLine = true,
        isError = isError,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            fontFamily = if (mono) MonoFont else FontFamily.Default,
        ),
        supportingText = supportingText?.let { text ->
            {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) SynaColors.Danger else SynaColors.Faint,
                )
            }
        },
        shape = RoundedCornerShape(10.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = SynaColors.Coral,
            unfocusedBorderColor = SynaColors.Border,
            disabledBorderColor = SynaColors.Border.copy(alpha = 0.5f),
            errorBorderColor = SynaColors.Danger,
            focusedContainerColor = SynaColors.Background,
            unfocusedContainerColor = SynaColors.Background,
            disabledContainerColor = SynaColors.Background.copy(alpha = 0.55f),
            errorContainerColor = SynaColors.Background,
            cursorColor = SynaColors.Coral,
            focusedTextColor = SynaColors.Text,
            unfocusedTextColor = SynaColors.Text,
            disabledTextColor = SynaColors.Muted,
            errorTextColor = SynaColors.Text,
            focusedLabelColor = SynaColors.Coral,
            unfocusedLabelColor = SynaColors.Muted,
            disabledLabelColor = SynaColors.Faint,
            errorLabelColor = SynaColors.Danger,
        ),
    )
}

@Composable
private fun WaitingRow(message: String) {
    Row(
        modifier = Modifier.mergedPoliteLiveRegion(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(15.dp),
            strokeWidth = 2.dp,
            color = SynaColors.Gold,
        )
        Spacer(Modifier.width(10.dp))
        Text(message, color = SynaColors.Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PairingCodeCard(
    title: String,
    code: String,
    maskedByDefault: Boolean,
    warning: String,
    footnote: String,
    qrPayload: String? = null,
    qrContentDescription: String? = null,
) {
    var revealed by remember(code) { mutableStateOf(!maskedByDefault) }
    val strings = LocalUiStrings.current
    val qrDescription = qrContentDescription ?: strings[StringKey.PAIRING_QR_DEFAULT]

    Column {
        Text(title, color = SynaColors.Muted, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (revealed) CodeFormatting.forDisplay(code) else CodeFormatting.masked(code),
            color = SynaColors.Text,
            fontFamily = MonoFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 23.sp,
            lineHeight = 30.sp,
            letterSpacing = 2.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (maskedByDefault) {
                SmallAction(
                    text = if (revealed) {
                        strings[StringKey.BUTTON_HIDE]
                    } else {
                        strings[StringKey.BUTTON_REVEAL]
                    },
                    color = SynaColors.Muted,
                    onClick = { revealed = !revealed },
                )
            }
            CopyButton(
                code,
                label = strings[StringKey.BUTTON_COPY_CODE],
                enabled = revealed,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(warning, color = SynaColors.Gold, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(4.dp))
        Text(footnote, color = SynaColors.Faint, style = MaterialTheme.typography.bodySmall)
        if (revealed && qrPayload != null) {
            Spacer(Modifier.height(14.dp))
            QrCodeBlock(payload = qrPayload, contentDescription = qrDescription)
            Spacer(Modifier.height(8.dp))
            Text(
                strings[StringKey.PAIRING_QR_SCAN_HINT],
                color = SynaColors.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun QrCodeBlock(
    payload: String,
    size: Dp = 172.dp,
    contentDescription: String? = null,
) {
    val strings = LocalUiStrings.current
    val resolvedDescription = contentDescription ?: strings[StringKey.QR_CODE]
    // Normalize the payload once at its native module size, then scale a single
    // image. Drawing the old 512x512 expanded matrix as one rect per pixel took
    // over 130k draw calls and left the pairing panel blank or frozen.
    val bitmap = remember(payload) {
        generateQrMatrix(payload)?.let { matrix ->
            runCatching { matrix.toQrImageBitmap() }.getOrNull()
        }
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.White,
        modifier = Modifier
            .size(size)
            .semantics {
                this.contentDescription = if (bitmap == null) {
                    strings.format(StringKey.QR_UNAVAILABLE_DESC, resolvedDescription)
                } else {
                    resolvedDescription
                }
            },
    ) {
        if (bitmap == null) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size)) {
                Text(
                    strings[StringKey.QR_UNAVAILABLE],
                    color = Color(0xFF6E6862),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        } else {
            Canvas(modifier = Modifier.size(size).padding(10.dp)) {
                drawImage(
                    image = bitmap,
                    dstSize = IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()),
                    filterQuality = FilterQuality.None,
                )
            }
        }
    }
}

/** Rasterizes one bitmap pixel per QR module; scaling is left to the draw call. */
private fun BitMatrix.toQrImageBitmap(): ImageBitmap {
    val bitmap = ImageBitmap(width, height)
    val canvas = GraphicsCanvas(bitmap)
    val background = Paint().apply { color = Color.White }
    val foreground = Paint().apply { color = Color(0xFF101114) }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), background)
    for (y in 0 until height) {
        for (x in 0 until width) {
            if (get(x, y)) {
                canvas.drawRect(
                    x.toFloat(),
                    y.toFloat(),
                    (x + 1).toFloat(),
                    (y + 1).toFloat(),
                    foreground,
                )
            }
        }
    }
    return bitmap
}

@Composable
fun PairingPanel(
    snapshot: ServerSnapshot,
    modifier: Modifier = Modifier,
    card: Boolean = true,
    advertisedUrl: String? = null,
) {
    val strings = LocalUiStrings.current
    val info = snapshot.startup
    val setupQr = info.setupCode?.let { code ->
        advertisedUrl?.let { url ->
            buildSetupQrPayload(url, code, setupMode = true, tlsFingerprint = info.tlsFingerprint)
        }
    }
    val inviteQr = info.inviteCode?.let { code ->
        advertisedUrl?.let { url ->
            buildSetupQrPayload(url, code, setupMode = false, tlsFingerprint = info.tlsFingerprint)
        }
    }

    val content: @Composable ColumnScope.() -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(strings[StringKey.SECTION_PAIRING], heading = true)
            Spacer(Modifier.weight(1f))
            if (snapshot.phase == ServerPhase.RUNNING) {
                Tag(strings[StringKey.TAG_LIVE], SynaColors.Green)
            }
        }
        Spacer(Modifier.height(14.dp))

        when {
            snapshot.phase == ServerPhase.STOPPED -> {
                Text(
                    strings[StringKey.PAIRING_START_HINT],
                    color = SynaColors.Muted,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    strings[StringKey.PAIRING_MEMORY_HINT],
                    color = SynaColors.Faint,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            snapshot.phase == ServerPhase.STOPPING -> {
                WaitingRow(strings[StringKey.WAITING_STOPPING_SERVER])
            }

            info.setupCode != null -> {
                PairingCodeCard(
                    title = strings[StringKey.PAIRING_SETUP_CODE],
                    code = info.setupCode,
                    maskedByDefault = false,
                    warning = strings[StringKey.PAIRING_SETUP_WARNING],
                    footnote = strings[StringKey.PAIRING_SETUP_FOOTNOTE],
                    qrPayload = setupQr,
                    qrContentDescription = strings[StringKey.PAIRING_QR_SETUP_DESC],
                )
            }

            info.claimed == true -> {
                Tag(strings[StringKey.TAG_OWNER_CLAIMED], SynaColors.Gold)
                Spacer(Modifier.height(10.dp))
                Text(
                    strings[StringKey.PAIRING_OWNER_CLAIMED_TEXT],
                    color = SynaColors.Muted,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(14.dp))

                when {
                    info.inviteCode != null -> {
                        PairingCodeCard(
                            title = strings[StringKey.PAIRING_INVITE_CODE],
                            code = info.inviteCode,
                            maskedByDefault = true,
                            warning = strings[StringKey.PAIRING_INVITE_WARNING],
                            footnote = strings[StringKey.PAIRING_INVITE_FOOTNOTE],
                            qrPayload = inviteQr,
                            qrContentDescription = strings[StringKey.PAIRING_QR_INVITE_DESC],
                        )
                    }

                    info.inviteAlreadyUsed -> {
                        HorizontalDivider(color = SynaColors.Border, modifier = Modifier.padding(vertical = 6.dp))
                        Text(
                            strings[StringKey.PAIRING_INVITE_USED],
                            color = SynaColors.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }

                    else -> WaitingRow(strings[StringKey.WAITING_INVITE_CODE])
                }
            }

            snapshot.phase == ServerPhase.FAULT -> {
                Notice(
                    message = snapshot.error ?: strings[StringKey.PAIRING_SERVER_NOT_RUNNING],
                    color = SynaColors.CoralBright,
                    title = strings[StringKey.PAIRING_NO_SESSION],
                )
            }

            else -> WaitingRow(strings[StringKey.WAITING_SETUP_CODE])
        }
    }

    if (card) {
        SynaCard(modifier, content = content)
    } else {
        Column(modifier = modifier, content = content)
    }
}

fun binaryStatusColor(status: BinaryStatus): Color = when (status) {
    BinaryStatus.FOUND -> SynaColors.Green
    BinaryStatus.NOT_A_FILE, BinaryStatus.NOT_EXECUTABLE, BinaryStatus.INVALID_PATH,
    BinaryStatus.REPOSITORY_NOT_FOUND -> SynaColors.Gold
    BinaryStatus.MISSING -> SynaColors.Muted
}

@Composable
fun BinaryDetectionPanel(
    resolution: BinaryResolution,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    Column(modifier) {
        if (resolution.found != null) {
            Notice(
                message = strings.format(
                    StringKey.BINARY_FOUND_MESSAGE,
                    resolution.found.displayPath,
                    strings.binarySourceLabel(resolution.found.source),
                ),
                color = SynaColors.Green,
                title = strings[StringKey.BINARY_FOUND_TITLE],
            )
        } else {
            Notice(
                message = strings[StringKey.BINARY_NOT_FOUND_HINT],
                color = SynaColors.CoralBright,
                title = strings[StringKey.TITLE_BINARY_NOT_FOUND],
            )
        }

        Spacer(Modifier.height(14.dp))
        val bySource = resolution.candidates.associateBy { it.source }
        BinarySource.entries.forEachIndexed { index, source ->
            val candidate = bySource[source]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = (index + 1).toString(),
                    modifier = Modifier.width(20.dp).padding(top = 1.dp),
                    color = SynaColors.Faint,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = MonoFont,
                )
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        strings.binarySourceLabel(source),
                        color = SynaColors.Muted,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Spacer(Modifier.height(2.dp))
                    SelectionContainer {
                        Text(
                            text = candidate?.displayPath ?: strings[StringKey.VALUE_NOT_SET],
                            color = if (candidate == null) SynaColors.Faint else SynaColors.Text,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = MonoFont,
                        )
                    }
                }
                Tag(
                    text = candidate?.status?.let(strings::binaryStatusLabel)
                        ?: strings[StringKey.VALUE_SKIPPED],
                    color = candidate?.status?.let(::binaryStatusColor) ?: SynaColors.Faint,
                    dot = false,
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = resolution.repoRoot?.let { strings.format(StringKey.REPOSITORY_ROOT, it) }
                ?: strings[StringKey.REPOSITORY_NOT_FOUND],
            color = SynaColors.Faint,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

fun isLoopbackBind(bindAddress: String): Boolean {
    val separator = bindAddress.lastIndexOf(':')
    if (separator <= 0) return false
    val host = bindAddress.substring(0, separator).trim().removePrefix("[").removeSuffix("]")
    return host == "127.0.0.1" ||
        host.equals("localhost", ignoreCase = true) ||
        host == "::1" ||
        host == "0:0:0:0:0:0:0:1"
}

fun reachabilityNotes(
    strings: UiStrings,
    bindAddress: String,
    advertisedUrl: String,
    tlsEnabled: Boolean,
): List<String> = buildList {
    if (isLoopbackBind(bindAddress)) {
        add(strings[StringKey.REACH_LOOPBACK])
    } else {
        add(strings[StringKey.REACH_BEYOND_LOOPBACK])
    }
    if (advertisedUrl.isBlank()) {
        add(strings[StringKey.REACH_NO_URL])
    } else if (tlsEnabled && advertisedUrl.startsWith("http://")) {
        add(strings[StringKey.REACH_TLS_URL_HTTP])
    } else if (!tlsEnabled && advertisedUrl.startsWith("https://")) {
        add(strings[StringKey.REACH_NO_TLS_URL_HTTPS])
    }
    if (!tlsEnabled) {
        add(strings[StringKey.REACH_TLS_OFF])
    }
    add(strings[StringKey.REACH_NAT])
}

@Composable
fun ServerReachabilityNotice(
    bindAddress: String,
    advertisedUrl: String,
    tlsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val strings = LocalUiStrings.current
    Notice(
        message = reachabilityNotes(strings, bindAddress, advertisedUrl, tlsEnabled)
            .joinToString("\n\n"),
        color = if (tlsEnabled) SynaColors.Gold else SynaColors.CoralBright,
        title = strings[StringKey.SECTION_REACHABILITY_TITLE],
        modifier = modifier,
    )
}

@Composable
fun TunnelClientLinks(modifier: Modifier = Modifier) {
    val strings = LocalUiStrings.current
    val uriHandler = LocalUriHandler.current
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            strings[StringKey.TUNNEL_THIRD_PARTY],
            color = SynaColors.Faint,
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { uriHandler.openUri("https://panel.chmlfrp.net/tunnel/download") }) {
                Text("ChmlFrp", color = SynaColors.Blue, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { uriHandler.openUri("https://github.com/fatedier/frp/releases") }) {
                Text("frp", color = SynaColors.Blue, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { uriHandler.openUri("https://tailscale.com/download") }) {
                Text("Tailscale", color = SynaColors.Blue, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(
            strings[StringKey.TUNNEL_USAGE],
            color = SynaColors.Muted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
