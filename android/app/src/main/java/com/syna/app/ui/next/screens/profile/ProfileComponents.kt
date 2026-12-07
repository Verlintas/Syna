package com.syna.app.ui.next.screens.profile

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Verified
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.media.rememberAvatarImage
import com.syna.app.ui.next.screens.qr.QrCodeImage
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDivider
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.SynaPanel
import com.syna.app.ui.next.screens.home.InlineNotice
import com.syna.app.ui.next.screens.home.InlineNoticeTone
import com.syna.app.ui.next.screens.home.ReviewPanel
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.home.ProfileIdentityUi
import com.syna.app.ui.next.state.home.ProfilePhotoAction
import com.syna.app.ui.next.state.home.ProfileServerUi
import com.syna.app.ui.next.state.home.ProfileSetting
import com.syna.app.ui.next.state.home.ProfileSettingGroupUi
import com.syna.app.ui.next.state.home.ProfileSettingRowUi
import com.syna.app.ui.next.state.home.ServerHealth
import com.syna.app.ui.next.state.home.serverHealthLabel
import com.syna.app.ui.next.state.home.serverRoleDescription
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import kotlin.math.abs

/**
 * The identity hero.
 *
 * It is not a glass card: the identity is content. The avatar gets the static
 * accent ring, the Syna ID stays monospaced, and every action is a real 48dp
 * glass control. The photo affordance is a small camera control overlapping the
 * avatar, not a fake icon tile.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IdentityHero(
    identity: ProfileIdentityUi,
    onCopyId: () -> Unit,
    onEditName: () -> Unit,
    onEditPhoto: () -> Unit,
    onShareQr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(modifier = modifier.fillMaxWidth()) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stacked = LocalDensity.current.fontScale >= 1.45f || maxWidth < 340.dp
            if (stacked) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(spacing.md),
                ) {
                    IdentityAvatar(
                        identity = identity,
                        onEditPhoto = onEditPhoto,
                        avatarSize = sizes.avatarLg,
                    )
                    IdentityDetails(
                        identity = identity,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(spacing.lg),
                ) {
                    IdentityAvatar(
                        identity = identity,
                        onEditPhoto = onEditPhoto,
                        avatarSize = sizes.avatarXl,
                    )
                    IdentityDetails(
                        identity = identity,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md)
                .clip(RoundedCornerShape(LocalSynaRadii.current.sm))
                .background(colors.surfaceRaised.copy(alpha = 0.5f))
                .padding(start = spacing.md, top = spacing.xs, bottom = spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Text(
                text = "syna:",
                style = type.mono,
                color = colors.inkTertiary,
                maxLines = 1,
            )
            Text(
                text = identity.shortId,
                style = type.monoStrong,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            GlassIconButton(
                icon = Icons.Rounded.ContentCopy,
                contentDescription = "Copy Syna ID",
                onClick = onCopyId,
                size = 40.dp,
                iconSize = sizes.iconXs,
            )
        }

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            GlassButton(
                text = "Edit name",
                onClick = onEditName,
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Edit,
            )
            GlassButton(
                text = "Change photo",
                onClick = onEditPhoto,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.PhotoLibrary,
            )
            GlassButton(
                text = "Share QR",
                onClick = onShareQr,
                variant = SynaButtonVariant.TONAL,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.QrCode2,
            )
        }

        if (identity.securityLabel.isNotBlank()) {
            Text(
                text = identity.securityLabel,
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(top = spacing.md),
            )
        }
    }
}

@Composable
private fun IdentityAvatar(
    identity: ProfileIdentityUi,
    onEditPhoto: () -> Unit,
    avatarSize: androidx.compose.ui.unit.Dp,
) {
    val spacing = LocalSynaSpacing.current
    Box {
        GlassAvatar(
            initials = identity.initials,
            size = avatarSize,
            selected = true,
            image = rememberAvatarImage(identity.avatarPath, maxPx = 640),
            contentDescription = "Profile photo for ${identity.displayName}",
        )
        GlassIconButton(
            icon = Icons.Rounded.CameraAlt,
            contentDescription = "Change profile photo",
            onClick = onEditPhoto,
            modifier = Modifier.align(Alignment.BottomEnd),
            size = 34.dp,
            iconSize = 15.dp,
            tone = SynaIconTone.GLASS,
        )
    }
}

@Composable
private fun IdentityDetails(
    identity: ProfileIdentityUi,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            Text(
                text = identity.displayName,
                style = type.display,
                color = colors.ink,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (identity.verified) {
                Icon(
                    imageVector = Icons.Rounded.Verified,
                    contentDescription = "Verified identity",
                    tint = colors.accent,
                    modifier = Modifier
                        .padding(top = spacing.xs)
                        .size(sizes.iconSm),
                )
            }
        }
        Text(
            text = identity.bio,
            style = type.body,
            color = colors.inkSecondary,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacing.xs),
        )
        if (identity.joinedLabel.isNotBlank()) {
            Text(
                text = identity.joinedLabel,
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
    }
}

/**
 * The active server card. It is neutral content inside a solid panel; the
 * server glyph, role and health marks all resolve from tokens.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileServerCard(
    server: ProfileServerUi,
    onOpenServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    ReviewPanel(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            ServerGlyph(
                name = server.name,
                size = 46.dp,
                health = server.health,
                selected = server.active,
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    Text(
                        text = server.name,
                        style = type.title,
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (server.active) {
                        GlassBadge(text = "ACTIVE", tone = GlassBadgeTone.ACCENT)
                    }
                }
                Text(
                    text = server.url.removePrefix("https://").removePrefix("http://"),
                    style = type.mono,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                FlowRow(
                    modifier = Modifier.padding(top = spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    GlassBadge(
                        text = server.roleLabel.uppercase(),
                        tone = GlassBadgeTone.NEUTRAL,
                    )
                    GlassBadge(
                        text = serverHealthLabel(server.health).uppercase(),
                        tone = when (server.health) {
                            ServerHealth.HEALTHY -> GlassBadgeTone.SUCCESS
                            ServerHealth.SYNCING -> GlassBadgeTone.WARNING
                            ServerHealth.OFFLINE -> GlassBadgeTone.DANGER
                            ServerHealth.UNKNOWN -> GlassBadgeTone.NEUTRAL
                        },
                    )
                    GlassBadge(text = server.memberLabel.uppercase(), tone = GlassBadgeTone.NEUTRAL)
                }
            }
        }

        GlassDivider(
            modifier = Modifier.padding(vertical = spacing.md),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(sizes.iconXs),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "TLS fingerprint",
                    style = type.caption,
                    color = colors.inkTertiary,
                )
                Text(
                    text = server.fingerprintShort.ifBlank { "Not pinned yet" },
                    style = type.mono,
                    color = colors.inkSecondary,
                    maxLines = 1,
                )
            }
            Text(
                text = serverRoleDescription(server.roleLabel),
                style = type.caption,
                color = colors.inkTertiary,
                textAlign = TextAlign.End,
                maxLines = 2,
                modifier = Modifier.widthIn(max = 140.dp),
            )
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            GlassButton(
                text = "Server settings",
                onClick = onOpenServer,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Dns,
            )
            GlassButton(
                text = "Manage server",
                onClick = onOpenServer,
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.Shield,
            )
        }
    }
}

/**
 * One settings group. Rows are neutral content, but every interactive row and
 * trailing control remains a 48dp target.
 */
@Composable
fun ProfileSettingsGroup(
    group: ProfileSettingGroupUi,
    onOpenSetting: (ProfileSetting) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSynaSpacing.current
    SynaPanel(modifier = modifier) {
        group.rows.forEachIndexed { index, row ->
            ProfileSettingsRow(
                row = row,
                onClick = { onOpenSetting(row.setting) },
                showDivider = index != group.rows.lastIndex,
            )
        }
    }
    Spacer(Modifier.height(spacing.sm))
}

@Composable
private fun ProfileSettingsRow(
    row: ProfileSettingRowUi,
    onClick: () -> Unit,
    showDivider: Boolean,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val icon = iconFor(row.setting)
    val iconTint = if (row.accentLeading) colors.accent else colors.inkSecondary
    val supporting = buildString {
        append(row.supporting)
        if (row.valueLabel != null) {
            if (isNotEmpty()) append(" · ")
            append(row.valueLabel)
        }
    }
    GlassListRow(
        title = row.label,
        subtitle = supporting,
        leading = {
            Box(
                modifier = Modifier
                    .size(sizes.listIconDisc)
                    .clip(CircleShape)
                    .background(colors.surfaceRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(sizes.listIcon),
                )
            }
        },
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                if (row.badge != null) {
                    GlassBadge(text = row.badge, tone = GlassBadgeTone.SUCCESS)
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = colors.inkTertiary,
                    modifier = Modifier.size(sizes.iconXs),
                )
            }
        },
        onClick = if (row.enabled) onClick else null,
        enabled = row.enabled,
        showDivider = showDivider,
        dividerInset = spacing.lg + sizes.listIconDisc + spacing.md,
    )
}

private fun iconFor(setting: ProfileSetting) = when (setting) {
    ProfileSetting.APPEARANCE -> Icons.Rounded.Palette
    ProfileSetting.NOTIFICATIONS -> Icons.Rounded.Notifications
    ProfileSetting.PRIVACY -> Icons.Rounded.Shield
    ProfileSetting.APP_LOCK -> Icons.Rounded.Lock
    ProfileSetting.DEVICES -> Icons.Rounded.Devices
    ProfileSetting.STORAGE -> Icons.Rounded.Storage
    ProfileSetting.SERVER -> Icons.Rounded.Dns
    ProfileSetting.ABOUT -> Icons.Rounded.Info
}

/**
 * A deterministic, non-scannable QR-like mark for milestone 2 reviews. The
 * real encoder remains in the QR data layer and is wired in integration.
 */
@Composable
fun ContactCodePreview(
    seed: String,
    modifier: Modifier = Modifier,
    contentDescription: String = "Contact code preview",
) {
    val colors = LocalSynaColors.current
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(LocalSynaRadii.current.md))
            .background(colors.surface)
            .semantics { this.contentDescription = contentDescription },
    ) {
        drawContactCode(seed = seed, colors = colors)
    }
}

private fun DrawScope.drawContactCode(
    seed: String,
    colors: com.syna.app.ui.next.theme.SynaColors,
) {
    val modules = 25
    val quiet = 2
    val total = modules + quiet * 2
    val cell = size.minDimension / total
    fun module(x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x >= modules || y >= modules) return false
        val finder: Boolean = when {
            x in 0..6 && y in 0..6 -> {
                val edge = x == 0 || y == 0 || x == 6 || y == 6
                val center = x in 2..4 && y in 2..4
                edge || center
            }
            x in modules - 7..modules - 1 && y in 0..6 -> {
                val lx = x - (modules - 7)
                val edge = lx == 0 || y == 0 || lx == 6 || y == 6
                val center = lx in 2..4 && y in 2..4
                edge || center
            }
            x in 0..6 && y in modules - 7..modules - 1 -> {
                val ly = y - (modules - 7)
                val edge = x == 0 || ly == 0 || x == 6 || ly == 6
                val center = x in 2..4 && ly in 2..4
                edge || center
            }
            (x < 8 && y < 8) || (x > modules - 9 && y < 8) || (x < 8 && y > modules - 9) -> false
            else -> {
                var h = seed.hashCode() xor (x * 73_856_093) xor (y * 19_349_663)
                h = h xor (h ushr 16)
                h *= -2_048_147_547
                h = h xor (h ushr 13)
                (h ushr 5) and 1 == 1
            }
        }
        return finder
    }
    for (y in 0 until modules) {
        for (x in 0 until modules) {
            if (!module(x, y)) continue
            drawRect(
                color = colors.ink,
                topLeft = Offset(
                    x = (x + quiet) * cell,
                    y = (y + quiet) * cell,
                ),
                size = Size(cell + 0.2f, cell + 0.2f),
            )
        }
    }
    // A quiet accent corner prevents the preview from pretending to be a
    // complete machine-readable code while still using the active token.
    drawCircle(
        color = colors.accent,
        radius = cell * 1.4f,
        center = Offset((quiet + modules - 3.5f) * cell, (quiet + modules - 3.5f) * cell),
    )
    drawCircle(
        color = colors.surface,
        radius = cell * 0.55f,
        center = Offset((quiet + modules - 3.5f) * cell, (quiet + modules - 3.5f) * cell),
    )
}

@Composable
fun EditNameSheet(
    visible: Boolean,
    identity: ProfileIdentityUi,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf(identity.displayName) }
    var showError by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            name = identity.displayName
            showError = false
        }
    }
    val trimmed = name.trim()
    val valid = trimmed.length in 2..50
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Edit display name",
        description = "This name is visible to contacts and members of this server.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
            )
            GlassButton(
                text = "Save name",
                onClick = {
                    if (valid) {
                        onSave(trimmed)
                        onDismiss()
                    } else {
                        showError = true
                    }
                },
                size = SynaButtonSize.SMALL,
                enabled = valid || !showError,
            )
        },
    ) {
        GlassTextField(
            value = name,
            onValueChange = {
                name = it
                showError = false
            },
            label = "Display name",
            placeholder = "How people see you",
            supporting = "2–50 characters. Emoji are allowed.",
            error = showError,
            maxLength = 50,
            showCounter = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        InlineNotice(
            text = "Changing your name updates your signed profile. Existing conversations keep " +
                "their history; contacts see the new name after the profile update arrives.",
            tone = InlineNoticeTone.INFO,
            modifier = Modifier.padding(top = LocalSynaSpacing.current.md),
        )
    }
}

@Composable
fun PhotoSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    onAction: (ProfilePhotoAction) -> Unit,
) {
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Profile photo",
        description = "Photos are content, not glass. The local file is encrypted before upload.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
            )
        },
    ) {
        ProfilePhotoRow(
            icon = Icons.Rounded.PhotoLibrary,
            title = "Choose from photos",
            subtitle = "Pick an existing image from this device.",
            onClick = {
                onAction(ProfilePhotoAction.CHOOSE_FROM_LIBRARY)
                onDismiss()
            },
        )
        ProfilePhotoRow(
            icon = Icons.Rounded.CameraAlt,
            title = "Take a photo",
            subtitle = "Open the camera and crop a square avatar.",
            onClick = {
                onAction(ProfilePhotoAction.TAKE_PHOTO)
                onDismiss()
            },
        )
        ProfilePhotoRow(
            icon = Icons.Rounded.Delete,
            title = "Remove photo",
            subtitle = "Return to the initials avatar.",
            onClick = {
                onAction(ProfilePhotoAction.REMOVE_PHOTO)
                onDismiss()
            },
        )
        InlineNotice(
            text = "Only the resized avatar and its encrypted attachment are shared with contacts. " +
                "The original image stays on this device.",
            tone = InlineNoticeTone.INFO,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@Composable
private fun ProfilePhotoRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    GlassListRow(
        title = title,
        subtitle = subtitle,
        leading = {
            Box(
                modifier = Modifier
                    .size(sizes.listIconDisc)
                    .clip(CircleShape)
                    .background(colors.surfaceRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(sizes.listIcon),
                )
            }
        },
        onClick = onClick,
    )
}

@Composable
fun ShareCodeSheet(
    visible: Boolean,
    identity: ProfileIdentityUi,
    onDismiss: () -> Unit,
    onCopyId: () -> Unit,
    onShare: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Share contact code",
        description = "Anyone on this server can scan or paste this identity to start a verified conversation.",
        actions = {
            GlassButton(
                text = "Copy ID",
                onClick = onCopyId,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.ContentCopy,
            )
            GlassButton(
                text = "Open QR",
                onClick = {
                    onDismiss()
                    onShare()
                },
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.QrCode2,
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            QrCodeImage(
                payload = "syna:${identity.synaIdHuman.removePrefix("syna:")}",
                modifier = Modifier
                    .widthIn(max = 248.dp)
                    .padding(horizontal = spacing.xs),
                contentDescription = "Syna ID QR code for ${identity.displayName}",
            )
            Text(
                text = identity.displayName,
                style = type.title,
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = spacing.md),
            )
            Text(
                text = "syna:${identity.synaIdHuman.removePrefix("syna:")}",
                style = type.mono,
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = spacing.xs),
            )
            Text(
                text = "Anyone with this code can add you on this server. It contains no message " +
                    "content or account password.",
                style = type.caption,
                color = colors.inkTertiary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(top = spacing.sm)
                    .widthIn(max = 320.dp),
            )
        }
    }
}
