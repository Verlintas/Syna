package com.syna.app.ui.next.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import com.syna.app.ui.next.state.chat.ChatFixtures
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme

/**
 * The settings preview is a real theme switch: choosing an appearance or accent
 * updates [DemoSettingsScreen]'s local state, re-wraps SynaTheme and repaints the
 * whole sheet. That is the same contract milestone 4 must satisfy with the
 * persisted repository settings.
 */
@Composable
fun DemoSettingsScreen(initial: SettingsUiState = ChatFixtures.settings()) {
    var state by remember { mutableStateOf(initial) }
    val actions = SettingsActions(
        onAppearanceChange = { state = state.copy(appearance = it) },
        onAccentChange = { state = state.copy(accent = it) },
        onInterfaceScaleChange = { state = state.copy(interfaceScale = it) },
        onMessageScaleChange = { state = state.copy(messageScale = it) },
        onReducedMotionChange = { state = state.copy(reducedMotion = it) },
        onWallpaperChange = { state = state.copy(wallpaper = it) },
        onReadReceiptsChange = {
            state = state.copy(privacy = state.privacy.copy(readReceipts = it))
        },
        onTypingIndicatorsChange = {
            state = state.copy(privacy = state.privacy.copy(typingIndicators = it))
        },
        onShareLastSeenChange = {
            state = state.copy(privacy = state.privacy.copy(shareLastSeen = it))
        },
        onScreenshotProtectionChange = {
            state = state.copy(privacy = state.privacy.copy(screenshotProtection = it))
        },
        onAppLockChange = {
            state = state.copy(privacy = state.privacy.copy(appLockEnabled = it))
        },
        onAppLockTimeoutChange = {
            state = state.copy(privacy = state.privacy.copy(appLockTimeoutMs = it))
        },
        onBlockUnknownChange = {
            state = state.copy(privacy = state.privacy.copy(blockUnknown = it))
        },
        onLinkPreviewsChange = {
            state = state.copy(privacy = state.privacy.copy(linkPreviews = it))
        },
        onDisappearingDefaultChange = {
            state = state.copy(privacy = state.privacy.copy(disappearingDefaultMs = it))
        },
        onNotificationsEnabledChange = {
            state = state.copy(notifications = state.notifications.copy(enabled = it))
        },
        onMessageLevelChange = {
            state = state.copy(notifications = state.notifications.copy(messageLevel = it))
        },
        onGroupLevelChange = {
            state = state.copy(notifications = state.notifications.copy(groupLevel = it))
        },
        onPreviewsChange = {
            state = state.copy(notifications = state.notifications.copy(previews = it))
        },
        onSoundChange = {
            state = state.copy(notifications = state.notifications.copy(sound = it))
        },
        onVibrationChange = {
            state = state.copy(notifications = state.notifications.copy(vibration = it))
        },
        onQuietHoursChange = {
            state = state.copy(notifications = state.notifications.copy(quietHoursEnabled = it))
        },
    )
    SynaTheme(
        appearance = state.appearance,
        accent = state.accent,
        reducedMotion = state.reducedMotion,
    ) {
        SettingsScreen(state = state, actions = actions)
    }
}

@Preview(name = "Settings · deep grey · 412", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun SettingsPreviewDark() {
    DemoSettingsScreen()
}

@Preview(name = "Settings · paper · 320 · 200%", widthDp = 320, heightDp = 900, fontScale = 2f, showBackground = true)
@Composable
private fun SettingsPreviewPaperLarge() {
    DemoSettingsScreen(
        ChatFixtures.settings().copy(
            appearance = SynaAppearance.PURE_PAPER,
            accent = SynaAccent.AURORA,
        ),
    )
}

@Preview(name = "Appearance sheet · 360", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun AppearanceSheetPreview() {
    val state = ChatFixtures.settings()
    SynaTheme(appearance = state.appearance, accent = state.accent) {
        AppearanceSettingsSheet(
            visible = true,
            state = state,
            actions = SettingsActions(),
            onDismiss = {},
        )
    }
}

@Preview(name = "Privacy sheet · 360 · 200%", widthDp = 360, heightDp = 920, fontScale = 2f, showBackground = true)
@Composable
private fun PrivacySheetPreview() {
    val state = ChatFixtures.settings()
    SynaTheme(appearance = state.appearance, accent = state.accent) {
        PrivacySettingsSheet(
            visible = true,
            state = state,
            actions = SettingsActions(),
            onDismiss = {},
        )
    }
}

@Preview(name = "Notifications sheet · 360", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun NotificationsSheetPreview() {
    val state = ChatFixtures.settings()
    SynaTheme(appearance = state.appearance, accent = state.accent) {
        NotificationSettingsSheet(
            visible = true,
            state = state,
            actions = SettingsActions(),
            onDismiss = {},
        )
    }
}

@Preview(name = "Wallpaper sheet · 360", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun WallpaperSheetPreview() {
    val state = ChatFixtures.settings()
    SynaTheme(appearance = state.appearance, accent = state.accent) {
        WallpaperSettingsSheet(
            visible = true,
            state = state,
            actions = SettingsActions(),
            onDismiss = {},
        )
    }
}

@Preview(name = "Devices sheet · 360", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun DevicesSheetPreview() {
    val state = ChatFixtures.settings()
    SynaTheme(appearance = state.appearance, accent = state.accent) {
        DevicesSettingsSheet(
            visible = true,
            state = state,
            actions = SettingsActions(),
            onDismiss = {},
        )
    }
}

@Preview(name = "Storage sheet · 360", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun StorageSheetPreview() {
    val state = ChatFixtures.settings()
    SynaTheme(appearance = state.appearance, accent = state.accent) {
        StorageSettingsSheet(
            visible = true,
            state = state,
            actions = SettingsActions(),
            onDismiss = {},
        )
    }
}
