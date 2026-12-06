package com.syna.app.ui.glass

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Storage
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Profile: an open identity block over the pure canvas, then solid grouped
 * cards. The only colour on the screen is the flowing copy control and the
 * mint relay line; settings open the appearance sheet.
 */
@Composable
fun GlassProfileScreen(
    onOpenAppearance: () -> Unit,
    onOpenPrivacy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val appearance = LocalGlassAppearance.current
    val accent = LocalGlassAccent.current
    var copied by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }
    val copyHaptic = rememberGlassHaptic()
    val titleStyle = type.screenTitle.copy(
        fontSize = glassDisplaySp(32f),
        lineHeight = glassDisplaySp(36f),
    )
    val relayColor = colors.onlineRingStart

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_700)
            copied = false
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = 18.dp,
            bottom = 200.dp,
        ),
    ) {
        item(key = "profile-title") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Profile",
                    style = titleStyle,
                    color = colors.ink,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                GlassIconButton(
                    icon = Icons.Rounded.Settings,
                    contentDescription = "Appearance settings",
                    onClick = onOpenAppearance,
                    iconSize = 19.dp,
                    onClickLabel = "Appearance settings",
                )
            }
        }

        item(key = "identity") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GlassAvatar(
                    initials = PreviewProfileInitials,
                    size = 88.dp,
                    online = true,
                )
                Spacer(modifier = Modifier.size(14.dp))
                Text(
                    text = PreviewProfileName,
                    style = type.name,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                )
                Row(
                    modifier = Modifier.padding(top = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = PreviewHandle,
                        style = type.mono,
                        color = colors.inkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    CopyIdButton(
                        copied = copied,
                        onClick = {
                            copyHaptic.confirm()
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("Syna ID", PreviewHandle),
                            )
                            copied = true
                        },
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SignalCellularAlt,
                        contentDescription = null,
                        tint = relayColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Amber Relay, 24 ms",
                        style = type.caption,
                        color = relayColor,
                    )
                }
            }
        }

        item(key = "preferences") {
            Spacer(modifier = Modifier.height(24.dp))
            GlassPanel(contentPadding = PaddingValues(vertical = 2.dp)) {
                GlassSettingRow(
                    icon = Icons.Rounded.Palette,
                    title = "Appearance",
                    subtitle = "${appearance.label}, ${accent.label}",
                    onClick = onOpenAppearance,
                )
                GlassDivider(modifier = Modifier.padding(horizontal = 16.dp))
                GlassSettingRow(
                    icon = Icons.Rounded.NotificationsNone,
                    title = "Notifications",
                    subtitle = "Mentions, messages and calls",
                    onClick = {},
                )
            }
        }

        item(key = "security") {
            Spacer(modifier = Modifier.height(12.dp))
            GlassPanel(contentPadding = PaddingValues(vertical = 2.dp)) {
                GlassSettingRow(
                    icon = Icons.Rounded.Shield,
                    title = "Privacy & security",
                    subtitle = "End-to-end, app lock on",
                    onClick = onOpenPrivacy,
                )
                GlassDivider(modifier = Modifier.padding(horizontal = 16.dp))
                GlassSettingRow(
                    icon = Icons.Rounded.Devices,
                    title = "Linked devices",
                    subtitle = "2 active, this phone",
                    onClick = {},
                )
                GlassDivider(modifier = Modifier.padding(horizontal = 16.dp))
                GlassSettingRow(
                    icon = Icons.Rounded.Storage,
                    title = "Data & storage",
                    subtitle = "1.2 GB local, auto-managed",
                    onClick = {},
                )
            }
        }
    }
}

@Composable
private fun CopyIdButton(
    copied: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val brush = rememberGlassAccentBrush(accent, colors.isDark)
    GlassIconButton(
        icon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
        contentDescription = if (copied) "Syna ID copied" else "Copy Syna ID",
        onClick = onClick,
        modifier = modifier,
        size = 36.dp,
        iconSize = 14.dp,
        tint = glassAccentInk(accent, colors.isDark),
        fillBrush = brush,
        onClickLabel = "Copy Syna ID",
    )
}

@Composable
fun PrivacySheetContent(onClose: () -> Unit) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Privacy & security",
                    style = type.heading,
                    color = colors.ink,
                )
                Text(
                    text = "Your conversations are yours.",
                    style = type.callout,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            GlassIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "Close privacy and security",
                onClick = onClose,
                size = 44.dp,
                iconSize = 18.dp,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(colors.accentSoft)
                .border(0.5.dp, colors.accent.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(colors.surface.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Protected",
                    style = type.label,
                    color = colors.ink,
                )
                Text(
                    text = "Every chat is end-to-end encrypted and the relay certificate is pinned.",
                    style = type.callout,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        GlassPanel(contentPadding = PaddingValues(vertical = 2.dp)) {
            PrivacyRow(
                icon = Icons.Rounded.Fingerprint,
                title = "Safety number",
                subtitle = "Verified on 14 October",
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 16.dp))
            PrivacyRow(
                icon = Icons.Rounded.Schedule,
                title = "Disappearing messages",
                subtitle = "Off, available per chat",
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 16.dp))
            PrivacyRow(
                icon = Icons.Rounded.Lock,
                title = "App lock",
                subtitle = "On, Face unlock",
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 16.dp))
            PrivacyRow(
                icon = Icons.Rounded.Key,
                title = "Recovery key",
                subtitle = "Backed up, 12 words",
            )
        }

        GlassActionButton(
            text = "Done",
            icon = Icons.Rounded.Check,
            onClick = onClose,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 18.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(11.dp),
            )
            Text(
                text = "Syna cannot read your conversations or keys.",
                style = type.caption,
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(start = 5.dp),
            )
        }
    }
}

@Composable
private fun PrivacyRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
) {
    GlassSettingRow(
        icon = icon,
        title = title,
        subtitle = subtitle,
        onClick = {},
        showChevron = false,
    )
}
