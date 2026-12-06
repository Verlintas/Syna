package com.syna.app.ui.glass

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shield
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.delay

/**
 * Profile: typographic identity, neutral grouped settings, and a single
 * floating glass relay/status card above the navigation. The privacy sheet is
 * the one showcase for the lens material.
 */
@Composable
fun GlassProfileScreen(
    dark: Boolean,
    onToggleTheme: () -> Unit,
    onOpenPrivacy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    var copied by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }
    val copyHaptic = rememberGlassHaptic()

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
            top = 14.dp,
            bottom = 236.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        item(key = "profile-title") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    GlassEyebrow(text = "YOUR SPACE")
                    Spacer(modifier = Modifier.size(7.dp))
                    Text(
                        text = "Profile",
                        style = type.screenTitle,
                        color = colors.ink,
                        maxLines = 1,
                    )
                }
                GlassThemeToggle(
                    dark = dark,
                    onToggle = onToggleTheme,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }

        item(key = "identity") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GlassAvatar(
                    initials = PreviewProfileInitials,
                    size = 86.dp,
                )
                Spacer(modifier = Modifier.size(13.dp))
                Text(
                    text = PreviewProfileName,
                    style = type.name,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = PreviewHandle,
                    style = type.callout,
                    color = colors.inkSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(
                    modifier = Modifier.padding(top = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GlassPresenceDot()
                    Text(
                        text = "Available · Paris",
                        style = type.caption,
                        color = colors.inkSecondary,
                    )
                }
            }
        }

        item(key = "syna-id") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(colors.surface)
                    .border(1.dp, colors.hairline, RoundedCornerShape(15.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Copy Syna ID",
                        onClick = {
                            copyHaptic.confirm()
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("Syna ID", PreviewSynaId),
                            )
                            copied = true
                        },
                    )
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Fingerprint,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(17.dp),
                )
                Text(
                    text = PreviewSynaId,
                    style = type.micro.copy(letterSpacing = 0.7.sp),
                    color = colors.inkSecondary,
                    maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
                AnimatedContent(
                    targetState = copied,
                    transitionSpec = {
                        fadeIn(androidx.compose.animation.core.tween(160)) togetherWith
                            fadeOut(androidx.compose.animation.core.tween(120))
                    },
                    label = "copy-state",
                ) { isCopied ->
                    if (isCopied) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = "Copied",
                                style = type.caption,
                                color = colors.accent,
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = colors.inkTertiary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }

        item(key = "preferences-label") { GlassSectionLabel("Preferences") }
        item(key = "preferences-card") {
            NeutralCard(
                contentPadding = PaddingValues(6.dp),
            ) {
                GlassSettingRow(
                    icon = Icons.Rounded.Palette,
                    title = "Appearance",
                    subtitle = if (dark) "Midnight · dark canvas" else "Porcelain · light canvas",
                    onClick = onToggleTheme,
                )
                GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
                GlassSettingRow(
                    icon = Icons.Rounded.NotificationsNone,
                    title = "Notifications",
                    subtitle = "Mentions, messages and calls",
                    onClick = {},
                )
            }
        }

        item(key = "security-label") { GlassSectionLabel("Security") }
        item(key = "security-card") {
            NeutralCard(
                contentPadding = PaddingValues(6.dp),
            ) {
                GlassSettingRow(
                    icon = Icons.Rounded.Shield,
                    title = "Privacy & security",
                    subtitle = "End-to-end · App lock on",
                    onClick = onOpenPrivacy,
                )
                GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
                GlassSettingRow(
                    icon = Icons.Rounded.Devices,
                    title = "Linked devices",
                    subtitle = "2 active · this phone",
                    onClick = {},
                )
                GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
                GlassSettingRow(
                    icon = Icons.Rounded.Storage,
                    title = "Data & storage",
                    subtitle = "1.2 GB local · auto-managed",
                    onClick = {},
                )
            }
        }

        item(key = "footer") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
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
                        text = "Messages are sealed on this device",
                        style = type.caption,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(start = 5.dp),
                    )
                }
                Text(
                    text = "LIQUID GLASS PREVIEW · V0.2.1",
                    style = type.overline,
                    color = colors.inkTertiary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/**
 * The profile's one glass card: a floating relay status. It is placed by the
 * root above the nav so the profile list can scroll behind the lens.
 */
@Composable
fun GlassRelayStatus(
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    GlassSurface(
        backdrop = backdrop,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        surfaceTint = colors.glassFillStrong,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(colors.glassLens)
                    .border(1.dp, colors.glassLensEdge, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Dns,
                    contentDescription = null,
                    tint = colors.ink,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Amber Relay",
                    style = type.title,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    GlassPresenceDot()
                    Text(
                        text = "Connected · 24 ms",
                        style = type.caption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = "TLS 1.3",
                style = type.micro,
                color = colors.inkTertiary,
                maxLines = 1,
            )
        }
    }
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
                GlassEyebrow(text = "SECURITY")
                Spacer(modifier = Modifier.size(6.dp))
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
            NeutralIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "Close privacy and security",
                onClick = onClose,
                size = 38.dp,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(colors.accentSoft)
                .border(1.dp, colors.accent.copy(alpha = 0.18f), RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(colors.canvas.copy(alpha = 0.18f)),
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
                    style = type.title,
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

        Column(modifier = Modifier.padding(top = 10.dp)) {
            PrivacyRow(
                icon = Icons.Rounded.Fingerprint,
                title = "Safety number",
                subtitle = "Verified on 14 October",
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
            PrivacyRow(
                icon = Icons.Rounded.Schedule,
                title = "Disappearing messages",
                subtitle = "Off · available per chat",
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
            PrivacyRow(
                icon = Icons.Rounded.Lock,
                title = "App lock",
                subtitle = "On · Face unlock",
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
            PrivacyRow(
                icon = Icons.Rounded.Key,
                title = "Recovery key",
                subtitle = "Backed up · 12 words",
            )
        }

        AccentButton(
            text = "Done",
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
