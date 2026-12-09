package com.syna.app.ui.next.screens.qr

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.synaAccentGlow
import com.syna.app.ui.next.glass.synaReveal
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.synaTopBarSurface
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.chat.QrActions
import com.syna.app.ui.next.state.chat.QrViewerKind
import com.syna.app.ui.next.state.chat.QrViewerUiState
import com.syna.app.ui.next.state.chat.formatShortCountdown
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import kotlinx.coroutines.delay

/**
 * The identity QR viewer.
 *
 * The code itself is black-on-white by contract; the frame, corners, avatar and
 * actions use the active theme. Copy and share remain available even if QR
 * generation fails, so a codec problem never traps the user.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QrViewerScreen(
    state: QrViewerUiState,
    actions: QrActions = QrActions(),
    modifier: Modifier = Modifier,
    serverName: String = "",
    serverAvatarPath: String = "",
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.expiresAtMs) {
        if (state.expiresAtMs == null) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000)
        }
    }
    SynaScaffold(
        modifier = modifier,
        header = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .synaTopBarSurface(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.sm, vertical = spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        onClick = actions.onBack,
                        size = sizes.touchTarget,
                        iconSize = sizes.iconLg,
                        tone = SynaIconTone.GLASS,
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = spacing.xs),
                    ) {
                        Text(
                            text = state.title,
                            style = type.title,
                            color = colors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (state.canShare) "Share only with people you trust" else "This code is private",
                            style = type.caption,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (state.kind != QrViewerKind.DEVICE_LINK) {
                        GlassIconButton(
                            icon = Icons.Rounded.QrCodeScanner,
                            contentDescription = "Scan a code instead",
                            onClick = actions.onShowScanner,
                            size = sizes.controlSmall,
                            iconSize = sizes.iconSm,
                            tone = SynaIconTone.GLASS,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(sizes.strokeHairline)
                        .background(colors.hairline),
                )
            }
        },
    ) { contentModifier ->
        Box(
            modifier = contentModifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = spacing.lg, vertical = spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    GlassAvatar(
                        initials = state.initials,
                        size = sizes.avatarLg,
                        online = true,
                        contentDescription = state.displayName,
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = spacing.md),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = state.displayName,
                                style = type.title,
                                color = colors.ink,
                                maxLines = 2,
                            )
                            if (state.verified) {
                                Icon(
                                    imageVector = Icons.Rounded.Verified,
                                    contentDescription = "Verified",
                                    tint = colors.accent,
                                    modifier = Modifier
                                        .padding(start = spacing.xs)
                                        .size(sizes.iconXs),
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val serverMark = state.kind == QrViewerKind.IDENTITY &&
                                serverName.isNotBlank()
                            if (serverMark) {
                                ServerGlyph(
                                    name = serverName,
                                    size = sizes.iconSm,
                                    avatarPath = serverAvatarPath,
                                )
                            }
                            Text(
                                text = state.subtitle,
                                style = type.bodySmall,
                                color = colors.inkSecondary,
                                maxLines = 3,
                                modifier = if (serverMark) {
                                    Modifier.padding(start = spacing.xs)
                                } else {
                                    Modifier
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(spacing.lg))
                if (state.error != null) {
                    QrUnavailablePanel(message = state.error)
                } else if (!state.hasPayload) {
                    QrUnavailablePanel(message = "No identity payload is available on this device.")
                } else {
                    QrFrame {
                        QrCodeImage(
                            payload = state.payload,
                            contentDescription = "QR code for ${state.displayName}",
                        )
                    }
                }
                Spacer(Modifier.height(spacing.md))
                if (state.expiresAtMs != null) {
                    val remaining = (state.expiresAtMs - nowMs).coerceAtLeast(0L)
                    val expired = remaining <= 0L
                    GlassBadge(
                        text = if (expired) "Expired · generate a new code" else {
                            "Expires in ${formatShortCountdown(remaining)}"
                        },
                        tone = if (expired) GlassBadgeTone.WARNING else GlassBadgeTone.NEUTRAL,
                        icon = Icons.Rounded.Timer,
                    )
                }
                Spacer(Modifier.height(spacing.sm))
                Text(
                    text = viewerIdentityLabel(state.kind),
                    style = type.label,
                    color = colors.inkSecondary,
                )
                Text(
                    text = state.synaId,
                    style = type.monoStrong,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = spacing.xxs),
                )
                Spacer(Modifier.height(spacing.lg))
                Text(
                    text = state.payload,
                    style = type.mono,
                    color = colors.inkTertiary,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(radii.sm))
                        .background(colors.surfaceRaised)
                        .padding(spacing.sm),
                )
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = spacing.md),
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    if (state.canCopy) {
                        GlassButton(
                            text = "Copy",
                            onClick = actions.onCopy,
                            variant = SynaButtonVariant.SECONDARY,
                            size = SynaButtonSize.MEDIUM,
                            leadingIcon = Icons.Rounded.ContentCopy,
                        )
                    }
                    if (state.canShare) {
                        GlassButton(
                            text = "Share",
                            onClick = actions.onShare,
                            variant = SynaButtonVariant.PRIMARY,
                            size = SynaButtonSize.MEDIUM,
                            leadingIcon = Icons.Rounded.Share,
                        )
                    }
                }
                Row(
                    modifier = Modifier.padding(top = spacing.xl),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = null,
                        tint = colors.inkTertiary,
                        modifier = Modifier.size(sizes.iconXs),
                    )
                    Text(
                        text = "The QR contains your public identity, never a private key.",
                        style = type.caption,
                        color = colors.inkTertiary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = spacing.xs),
                    )
                }
            }
        }
    }
}

/**
 * A themed frame with four accent corner brackets. The QR card inside remains
 * pure paper so a scanner never has to contend with a tinted background.
 *
 * The accent glow is an elevation shadow. On a 320dp window the 16dp gutter
 * cannot contain a 22dp shadow, so compact widths keep a small in-bounds glow
 * instead of letting the light be clipped at the screen edge.
 */
@Composable
private fun QrFrame(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = LocalSynaColors.current
    val radii = LocalSynaRadii.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val shape = RoundedCornerShape(radii.xl)
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val glowElevation = if (maxWidth < 360.dp) 8.dp else 22.dp
        Box(
            modifier = Modifier
                .widthIn(max = 380.dp)
                .fillMaxWidth()
                .synaReveal()
                .synaAccentGlow(shape = shape, elevation = glowElevation)
                .clip(shape)
                .background(colors.surface)
                .border(0.8.dp, colors.hairlineStrong, shape)
                .padding(spacing.lg),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val inset = 10.dp.toPx()
                val length = 26.dp.toPx()
                val stroke = sizes.strokeStrong.toPx()
                val color = colors.accent
                fun corner(x: Float, y: Float, dx: Float, dy: Float) {
                    drawLine(
                        color = color,
                        start = Offset(x, y),
                        end = Offset(x + dx * length, y),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = color,
                        start = Offset(x, y),
                        end = Offset(x, y + dy * length),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
                corner(inset, inset, 1f, 1f)
                corner(size.width - inset, inset, -1f, 1f)
                corner(inset, size.height - inset, 1f, -1f)
                corner(size.width - inset, size.height - inset, -1f, -1f)
            }
            content()
        }
    }
}

/** One identity vocabulary across the viewer and the scanner. */
private fun viewerIdentityLabel(kind: QrViewerKind): String = when (kind) {
    QrViewerKind.IDENTITY -> "Syna ID"
    QrViewerKind.GROUP_INVITE -> "Server invite"
    QrViewerKind.DEVICE_LINK -> "Device link"
}

@Composable
private fun QrUnavailablePanel(message: String) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.lg))
            .background(colors.danger.copy(alpha = 0.10f))
            .padding(spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.QrCode2,
            contentDescription = null,
            tint = colors.danger,
            modifier = Modifier.size(LocalSynaSizes.current.iconLg),
        )
        Text(
            text = "QR code unavailable",
            style = type.heading,
            color = colors.ink,
            modifier = Modifier.padding(top = spacing.sm),
        )
        Text(
            text = message,
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.xs),
        )
    }
}
