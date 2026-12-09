package com.syna.app.ui.next.screens.qr

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.synaAccentGlow
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.synaTopBarSurface
import com.syna.app.ui.next.state.chat.QrActions
import com.syna.app.ui.next.state.chat.QrScannerStatus
import com.syna.app.ui.next.state.chat.QrScannerUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * The scanner affordance.
 *
 * Milestone 3 presents the complete scanner state machine and controls; the
 * camera preview and decoder arrive with the integration milestone. The frame,
 * torch, gallery and manual-entry paths are real, and every error explains what
 * the user can do next.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QrScannerScreen(
    state: QrScannerUiState,
    actions: QrActions = QrActions(),
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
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
                            text = "Scan a code",
                            style = type.title,
                            color = colors.ink,
                        )
                        Text(
                            text = "Syna IDs, server invites and device links",
                            style = type.caption,
                            color = colors.inkSecondary,
                        )
                    }
                    if (state.status == QrScannerStatus.SCANNING) {
                        GlassIconButton(
                            icon = if (state.torchOn) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                            contentDescription = if (state.torchOn) "Turn torch off" else "Turn torch on",
                            onClick = actions.onToggleTorch,
                            size = sizes.controlSmall,
                            iconSize = sizes.iconSm,
                            tone = SynaIconTone.GLASS,
                            selected = state.torchOn,
                            modifier = Modifier.semantics {
                                stateDescription = if (state.torchOn) "On" else "Off"
                            },
                        )
                    }
                }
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
                    .padding(horizontal = spacing.lg, vertical = spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.status == QrScannerStatus.SCANNING) {
                    ScanViewfinder()
                    Spacer(Modifier.height(spacing.md))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                            tint = colors.inkTertiary,
                            modifier = Modifier.size(sizes.iconXs),
                        )
                        Text(
                            text = state.hint,
                            style = type.bodySmall,
                            color = colors.inkSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(start = spacing.xs),
                        )
                    }
                    Spacer(Modifier.height(spacing.md))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(spacing.xs),
                    ) {
                        if (state.galleryAvailable) {
                            GlassButton(
                                text = "From gallery",
                                onClick = actions.onOpenGallery,
                                variant = SynaButtonVariant.SECONDARY,
                                size = SynaButtonSize.SMALL,
                                leadingIcon = Icons.Rounded.PhotoLibrary,
                            )
                        }
                        GlassButton(
                            text = "Enter link",
                            onClick = actions.onManualEntry,
                            variant = SynaButtonVariant.GHOST,
                            size = SynaButtonSize.SMALL,
                            leadingIcon = Icons.Rounded.Keyboard,
                        )
                    }
                    Text(
                        text = "Syna never uploads camera frames. Decoding happens on this device.",
                        style = type.caption,
                        color = colors.inkTertiary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = spacing.lg),
                    )
                } else {
                    ScannerStatusPanel(
                        state = state,
                        actions = actions,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScanViewfinder(modifier: Modifier = Modifier) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val phase: Float = if (reduced) {
        0.5f
    } else {
        val transition = rememberInfiniteTransition(label = "syna-scan-line")
        val animated by transition.animateFloat(
            initialValue = 0.12f,
            targetValue = 0.88f,
            animationSpec = infiniteRepeatable(
                animation = tween(2_200, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "syna-scan-line-phase",
        )
        animated
    }
    val shape = RoundedCornerShape(radii.xl)
    Box(
        modifier = modifier
            .widthIn(max = 340.dp)
            .fillMaxWidth(0.88f)
            .aspectRatio(1f)
            .synaAccentGlow(shape = shape, elevation = 20.dp, alpha = 0.22f)
            .clip(shape)
            .background(colors.surfaceSunken),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val inset = 22.dp.toPx()
            val length = 34.dp.toPx()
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
            val lineY = size.height * phase
            val lineStart = Offset(size.width * 0.18f, lineY)
            val lineEnd = Offset(size.width * 0.82f, lineY)
            drawLine(
                color = colors.accent.copy(alpha = 0.12f),
                start = lineStart,
                end = lineEnd,
                strokeWidth = sizes.strokeRim.toPx() * 4.5f,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = colors.accent.copy(alpha = 0.48f),
                start = lineStart,
                end = lineEnd,
                strokeWidth = sizes.strokeRim.toPx(),
                cap = StrokeCap.Round,
            )
        }
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(colors.surfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.QrCodeScanner,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(sizes.iconLg),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScannerStatusPanel(
    state: QrScannerUiState,
    actions: QrActions,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val error = state.status == QrScannerStatus.ERROR ||
        state.status == QrScannerStatus.UNAVAILABLE
    val scannedKind = scannedPayloadKind(state.lastPayload)
    val headingText = when (state.status) {
        QrScannerStatus.REQUESTING_PERMISSION -> "Camera permission needed"
        QrScannerStatus.FOUND -> when (scannedKind) {
            ScannedPayloadKind.SERVER_INVITE -> "Server invite found"
            ScannedPayloadKind.SYNA_ID -> "Syna ID found"
            ScannedPayloadKind.DEVICE_LINK -> "Device link found"
            ScannedPayloadKind.UNKNOWN -> "Code found"
        }
        QrScannerStatus.ERROR -> "Scanning stopped"
        QrScannerStatus.UNAVAILABLE -> "Scanning unavailable"
        QrScannerStatus.SCANNING -> "Point at a code"
    }
    val detailText = when (state.status) {
        QrScannerStatus.FOUND -> "Scanned on this device. Review it before you continue."
        else -> state.error ?: state.hint
    }
    val useLabel = when (scannedKind) {
        ScannedPayloadKind.SERVER_INVITE -> "Use this invite"
        ScannedPayloadKind.SYNA_ID -> "Add this Syna ID"
        ScannedPayloadKind.DEVICE_LINK -> "Link this device"
        ScannedPayloadKind.UNKNOWN -> "Use this code"
    }
    val icon = when (state.status) {
        QrScannerStatus.REQUESTING_PERMISSION -> Icons.Rounded.CameraAlt
        QrScannerStatus.FOUND -> Icons.Rounded.QrCodeScanner
        QrScannerStatus.ERROR -> Icons.Rounded.WarningAmber
        QrScannerStatus.UNAVAILABLE -> Icons.Rounded.WarningAmber
        QrScannerStatus.SCANNING -> Icons.Rounded.QrCodeScanner
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = spacing.xl)
            .clip(RoundedCornerShape(radii.lg))
            .background(if (error) colors.danger.copy(alpha = 0.10f) else colors.surface)
            .padding(spacing.xl)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(sizes.avatarXl)
                .clip(CircleShape)
                .background(if (error) colors.danger.copy(alpha = 0.12f) else colors.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (error) colors.danger else colors.accent,
                modifier = Modifier.size(sizes.iconLg),
            )
        }
        Text(
            text = headingText,
            style = type.heading,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = spacing.md)
                .semantics { heading() },
        )
        Text(
            text = detailText,
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .widthIn(max = 360.dp)
                .padding(top = spacing.xs),
        )
        if (state.status == QrScannerStatus.FOUND && state.lastPayload != null) {
            Text(
                text = state.lastPayload,
                style = type.mono,
                color = colors.ink,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.md)
                    .clip(RoundedCornerShape(radii.sm))
                    .background(colors.surfaceRaised)
                    .padding(spacing.sm),
            )
        }
        FlowRow(
            modifier = Modifier.padding(top = spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            when (state.status) {
                QrScannerStatus.REQUESTING_PERMISSION -> {
                    GlassButton(
                        text = "Allow camera",
                        onClick = actions.onRequestPermission,
                        variant = SynaButtonVariant.PRIMARY,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.CameraAlt,
                    )
                    GlassButton(
                        text = "Enter link",
                        onClick = actions.onManualEntry,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.Keyboard,
                    )
                }

                QrScannerStatus.FOUND -> {
                    GlassButton(
                        text = useLabel,
                        onClick = { state.lastPayload?.let(actions.onResult) },
                        variant = SynaButtonVariant.PRIMARY,
                        size = SynaButtonSize.MEDIUM,
                    )
                    GlassButton(
                        text = "Scan again",
                        onClick = actions.onScanAgain,
                        variant = SynaButtonVariant.SECONDARY,
                        size = SynaButtonSize.MEDIUM,
                    )
                }

                QrScannerStatus.ERROR -> {
                    GlassButton(
                        text = "Try again",
                        onClick = actions.onScanAgain,
                        variant = SynaButtonVariant.SECONDARY,
                        size = SynaButtonSize.MEDIUM,
                    )
                    GlassButton(
                        text = "Enter link",
                        onClick = actions.onManualEntry,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.Keyboard,
                    )
                    if (state.permissionPermanentlyDenied) {
                        GlassButton(
                            text = "Open settings",
                            onClick = actions.onOpenSettings,
                            variant = SynaButtonVariant.GHOST,
                            size = SynaButtonSize.MEDIUM,
                            leadingIcon = Icons.Rounded.Settings,
                        )
                    }
                }

                QrScannerStatus.UNAVAILABLE -> {
                    GlassButton(
                        text = "Enter link",
                        onClick = actions.onManualEntry,
                        variant = SynaButtonVariant.SECONDARY,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.Keyboard,
                    )
                    GlassButton(
                        text = "Open settings",
                        onClick = actions.onOpenSettings,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.Settings,
                    )
                }

                QrScannerStatus.SCANNING -> {
                    GlassButton(
                        text = "Enter link",
                        onClick = actions.onManualEntry,
                        variant = SynaButtonVariant.SECONDARY,
                        size = SynaButtonSize.MEDIUM,
                        leadingIcon = Icons.Rounded.Keyboard,
                    )
                }
            }
        }
        if (state.status == QrScannerStatus.FOUND) {
            GlassBadge(
                text = "Checked locally",
                tone = GlassBadgeTone.SUCCESS,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
    }
}

/**
 * The scanner state carries the payload, not its kind, so the result copy is
 * derived from the same prefixes the rest of the identity surfaces use. The
 * vocabulary stays "Syna ID", "Server invite" and "Device link" everywhere.
 */
private enum class ScannedPayloadKind { SERVER_INVITE, SYNA_ID, DEVICE_LINK, UNKNOWN }

private fun scannedPayloadKind(payload: String?): ScannedPayloadKind = when {
    payload.isNullOrBlank() -> ScannedPayloadKind.UNKNOWN
    payload.startsWith("syna://id/") -> ScannedPayloadKind.SYNA_ID
    payload.startsWith("syna://link/") -> ScannedPayloadKind.DEVICE_LINK
    payload.contains("/join/") -> ScannedPayloadKind.SERVER_INVITE
    else -> ScannedPayloadKind.UNKNOWN
}
