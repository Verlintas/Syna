package com.syna.app.ui.glass

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Profile: oversized identity, Syna ID, pinned relay and grouped glass
 * settings. Privacy & security demonstrates the modal glass sheet.
 */
@Composable
fun GlassProfileScreen(
    dark: Boolean,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }
    val copyHaptic = rememberGlassHaptic()
    val mia = MockConversations.first()
    val titleStyle = type.display.copy(
        fontSize = glassDisplaySp(56f),
        lineHeight = glassDisplaySp(59f),
    )
    val nameStyle = type.name.copy(
        fontSize = glassDisplaySp(37f),
        lineHeight = glassDisplaySp(40f),
    )

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_700)
            copied = false
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 132.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            item(key = "profile-title") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        GlassEyebrow(text = "SYNA / YOUR SPACE", tint = colors.violet)
                        Spacer(modifier = Modifier.size(9.dp))
                        Text(
                            text = "Profile",
                            style = titleStyle,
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
                GlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = GlassLargeShape,
                    tint = colors.violet,
                    secondaryTint = colors.cyan,
                    intensity = 1.15f,
                    refract = true,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 22.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        GlassAvatar(
                            initials = PreviewProfileInitials,
                            colors = mia.avatarColors,
                            size = 104.dp,
                            online = true,
                            selected = true,
                        )
                        Spacer(modifier = Modifier.size(14.dp))
                        Text(
                            text = PreviewProfileName,
                            style = nameStyle,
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
                            modifier = Modifier.padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            GlassPresenceDot(color = colors.mint)
                            Text(
                                text = "Available · Paris",
                                style = type.caption,
                                color = colors.mint,
                            )
                        }
                        Spacer(modifier = Modifier.size(16.dp))
                        GlassSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = CircleShape,
                            tint = colors.cyan,
                            secondaryTint = colors.violet,
                            intensity = 0.75f,
                            elevated = false,
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 42.dp)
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
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Fingerprint,
                                    contentDescription = null,
                                    tint = colors.mint,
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
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = colors.mint,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Text(
                                                text = "Copied",
                                                style = type.caption,
                                                color = colors.mint,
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
                    }
                }
            }

            item(key = "server") {
                ServerCard()
            }

            item(key = "preferences-label") { GlassSectionLabel("Preferences") }
            item(key = "preferences-card") {
                GlassCard(
                    tint = colors.violet,
                    contentPadding = PaddingValues(6.dp),
                ) {
                    GlassSettingRow(
                        icon = Icons.Rounded.Palette,
                        title = "Appearance",
                        subtitle = if (dark) "Midnight glass selected" else "Porcelain glass selected",
                        tint = colors.violet,
                        onClick = onToggleTheme,
                    )
                    GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
                    GlassSettingRow(
                        icon = Icons.Rounded.NotificationsNone,
                        title = "Notifications",
                        subtitle = "Mentions, messages and calls",
                        tint = colors.cyan,
                        onClick = {},
                    )
                }
            }

            item(key = "security-label") { GlassSectionLabel("Security") }
            item(key = "security-card") {
                GlassCard(
                    tint = colors.mint,
                    contentPadding = PaddingValues(6.dp),
                ) {
                    GlassSettingRow(
                        icon = Icons.Rounded.Shield,
                        title = "Privacy & security",
                        subtitle = "End-to-end · App lock on",
                        tint = colors.mint,
                        onClick = { showPrivacy = true },
                    )
                    GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
                    GlassSettingRow(
                        icon = Icons.Rounded.Devices,
                        title = "Linked devices",
                        subtitle = "2 active · this phone",
                        tint = colors.cyan,
                        onClick = {},
                    )
                    GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
                    GlassSettingRow(
                        icon = Icons.Rounded.Storage,
                        title = "Data & storage",
                        subtitle = "1.2 GB local · auto-managed",
                        tint = colors.peach,
                        onClick = {},
                    )
                }
            }

            item(key = "footer") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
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
                        text = "LIQUID GLASS PREVIEW · V0.2",
                        style = type.overline,
                        color = colors.inkTertiary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }

        if (showPrivacy) {
            GlassSheet(onDismissRequest = { showPrivacy = false }) {
                PrivacySheetContent(onClose = { showPrivacy = false })
            }
        }
    }
}

@Composable
private fun ServerCard() {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val largeFont = isLargeGlassFont()
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = GlassCardShape,
        tint = colors.mint,
        secondaryTint = colors.cyan,
        intensity = 1.05f,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 15.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    colors.mint.copy(alpha = 0.25f),
                                    colors.cyan.copy(alpha = 0.10f),
                                ),
                            ),
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = colors.mint,
                        modifier = Modifier.size(20.dp),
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
                    Text(
                        text = "relay.amber.syna.chat",
                        style = type.caption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    if (largeFont) {
                        Spacer(modifier = Modifier.size(7.dp))
                        ServerStatusPill()
                    }
                }
                if (!largeFont) {
                    ServerStatusPill()
                }
            }
            GlassDivider(modifier = Modifier.padding(top = 12.dp, bottom = 10.dp))
            if (largeFont) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = colors.inkTertiary,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "TLS 1.3 · Certificate pinned",
                            style = type.caption,
                            color = colors.inkSecondary,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                    Text(
                        text = "24 ms · relay latency",
                        style = type.caption,
                        color = colors.mint,
                        modifier = Modifier.padding(start = 18.dp, top = 4.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = colors.inkTertiary,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = "TLS 1.3 · Certificate pinned",
                        style = type.caption,
                        color = colors.inkSecondary,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "24 ms",
                        style = type.caption,
                        color = colors.mint,
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerStatusPill() {
    val colors = LocalGlassColors.current
    Row(
        modifier = Modifier
            .background(colors.mint.copy(alpha = 0.13f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        GlassPresenceDot(color = colors.mint)
        Text(
            text = "Connected",
            style = LocalGlassType.current.micro,
            color = colors.mint,
            maxLines = 1,
        )
    }
}

@Composable
private fun PrivacySheetContent(onClose: () -> Unit) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                GlassEyebrow(text = "SECURITY", tint = colors.mint)
                Spacer(modifier = Modifier.size(7.dp))
                Text(
                    text = "Privacy & security",
                    style = type.displaySmall.copy(
                        fontSize = glassDisplaySp(31f),
                        lineHeight = glassDisplaySp(35f),
                    ),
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
                size = 40.dp,
                tint = colors.cyan,
            )
        }

        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
            shape = GlassCardShape,
            tint = colors.mint,
            secondaryTint = colors.cyan,
            contentPadding = PaddingValues(horizontal = 15.dp, vertical = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(colors.mint.copy(alpha = 0.17f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = colors.mint,
                        modifier = Modifier.size(20.dp),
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
        }

        Column(modifier = Modifier.padding(top = 10.dp)) {
            PrivacyRow(
                icon = Icons.Rounded.Fingerprint,
                title = "Safety number",
                subtitle = "Verified on 14 October",
                tint = colors.coral,
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
            PrivacyRow(
                icon = Icons.Rounded.Schedule,
                title = "Disappearing messages",
                subtitle = "Off · available per chat",
                tint = colors.cyan,
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
            PrivacyRow(
                icon = Icons.Rounded.Lock,
                title = "App lock",
                subtitle = "On · Face unlock",
                tint = colors.mint,
            )
            GlassDivider(modifier = Modifier.padding(horizontal = 14.dp))
            PrivacyRow(
                icon = Icons.Rounded.Key,
                title = "Recovery key",
                subtitle = "Backed up · 12 words",
                tint = colors.violet,
            )
        }

        GlassButton(
            text = "Done",
            onClick = onClose,
            modifier = Modifier.padding(top = 16.dp),
            prominent = true,
            fillWidth = true,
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
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
) {
    GlassSettingRow(
        icon = icon,
        title = title,
        subtitle = subtitle,
        tint = tint,
        onClick = {},
    )
}
