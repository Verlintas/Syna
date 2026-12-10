package com.syna.app.ui.next.state.chat

import androidx.compose.runtime.Immutable
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance

/**
 * Settings, appearance, privacy, notification, device, storage and about state.
 *
 * Settings are a projection of repository settings, not a second settings store.
 * The callbacks return typed values; milestone 4 maps them onto `Settings` and
 * the existing persistence path. Nothing here writes a preference.
 */

enum class NotificationLevel(val label: String) {
    ALL("All messages"),
    MENTIONS("Mentions only"),
    NOTHING("Nothing"),
}

enum class WallpaperStyle(val label: String) {
    NONE("None"),
    WARM("Warm"),
    COOL("Cool"),
    SAGE("Sage"),
    MIDNIGHT("Midnight"),
    CUSTOM("Custom"),
}

@Immutable
data class WallpaperUi(
    val style: WallpaperStyle = WallpaperStyle.NONE,
    val intensity: Float = 0.5f,
    val seed: Int = 0,
    val customName: String? = null,
    val path: String? = null,
) {
    val isNone: Boolean get() = style == WallpaperStyle.NONE
}

@Immutable
data class PrivacySettingsUi(
    val readReceipts: Boolean = true,
    val typingIndicators: Boolean = true,
    val shareLastSeen: Boolean = true,
    val screenshotProtection: Boolean = true,
    val appLockEnabled: Boolean = true,
    val appLockTimeoutMs: Long = 60_000L,
    val blockUnknown: Boolean = false,
    val linkPreviews: Boolean = true,
    val disappearingDefaultMs: Long = 0L,
    val blockedCount: Int = 0,
    val deviceSecure: Boolean = true,
)

@Immutable
data class NotificationSettingsUi(
    val enabled: Boolean = true,
    val messageLevel: NotificationLevel = NotificationLevel.ALL,
    val groupLevel: NotificationLevel = NotificationLevel.MENTIONS,
    val previews: Boolean = true,
    val sound: Boolean = true,
    val vibration: Boolean = true,
    val quietHoursEnabled: Boolean = false,
    val quietStart: String = "22:00",
    val quietEnd: String = "07:00",
    val pushHealthy: Boolean = true,
    val pushStatus: String = "Connected through UnifiedPush",
)

@Immutable
data class LinkedDeviceUi(
    val id: String,
    val name: String,
    val platform: String,
    val lastActiveMs: Long,
    val location: String,
    val current: Boolean = false,
    val verified: Boolean = false,
)

@Immutable
data class StorageUsageUi(
    val messagesBytes: Long = 0L,
    val mediaBytes: Long = 0L,
    val filesBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val attachmentCount: Int = 0,
) {
    val totalBytes: Long get() = messagesBytes + mediaBytes + filesBytes + cacheBytes

    fun fraction(value: Long): Float =
        if (totalBytes <= 0L) 0f else (value.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)

    val messageFraction: Float get() = fraction(messagesBytes)
    val mediaFraction: Float get() = fraction(mediaBytes)
    val filesFraction: Float get() = fraction(filesBytes)
    val cacheFraction: Float get() = fraction(cacheBytes)
}

enum class SettingsSection {
    APPEARANCE,
    NOTIFICATIONS,
    PRIVACY,
    SECURITY,
    WALLPAPER,
    DEVICES,
    STORAGE,
}

@Immutable
data class SettingsUiState(
    val displayName: String,
    val initials: String,
    val synaId: String,
    val serverName: String,
    val appearance: SynaAppearance = SynaAppearance.default,
    val accent: SynaAccent = SynaAccent.default,
    val interfaceScale: Float = 0.9f,
    val messageScale: Float = 1f,
    val reducedMotion: Boolean = false,
    val wallpaper: WallpaperUi = WallpaperUi(),
    val privacy: PrivacySettingsUi = PrivacySettingsUi(),
    /** Read-only at-rest key / posture diagnostics (CLI-01, CLI-04, CLI-11). */
    val security: com.syna.app.security.SecurityDiagnosticsUi =
        com.syna.app.security.SecurityDiagnosticsUi(),
    val notifications: NotificationSettingsUi = NotificationSettingsUi(),
    val devices: List<LinkedDeviceUi> = emptyList(),
    val storage: StorageUsageUi = StorageUsageUi(),
    val storageAction: StorageActionUi = StorageActionUi(),
    val versionName: String = "0.1.3",
    val versionCode: Long = 1L,
    val buildType: String = "debug",
    val lastBackupMs: Long? = null,
    val avatarSeed: Int = 0,
    /** Active server's cached photo, or blank when none. */
    val avatarPath: String = "",
) {
    val currentDevice: LinkedDeviceUi? get() = devices.firstOrNull { it.current }

    val otherDeviceCount: Int get() = devices.count { !it.current }
}

@Immutable
data class AboutLinkUi(
    val label: String,
    val detail: String,
    val url: String,
)

@Immutable
data class AboutLibraryUi(
    val name: String,
    val purpose: String,
    val license: String,
)

@Immutable
data class SecuritySummaryUi(
    val endToEndEncryption: Boolean = true,
    val forwardSecrecy: Boolean = true,
    val metadataMinimised: Boolean = true,
    val openSourceClients: Boolean = true,
    val serverOperator: String = "This server",
    val protocolVersion: String = "Syna MLS · v1",
    val safetyNumber: String = "",
    val verifiedDevices: Int = 1,
    val totalDevices: Int = 1,
)

@Immutable
data class AboutUiState(
    val appName: String = "Syna",
    val versionName: String,
    val versionCode: Long,
    val buildType: String,
    val channel: String,
    val synaId: String,
    val serverName: String,
    val security: SecuritySummaryUi = SecuritySummaryUi(),
    val libraries: List<AboutLibraryUi> = emptyList(),
    val links: List<AboutLinkUi> = emptyList(),
    val diagnosticId: String = "",
    val buildTimestamp: String = "",
    /** Active server's cached photo, or blank when none. */
    val avatarPath: String = "",
)

@Immutable
data class StorageActionUi(
    val clearing: Boolean = false,
    val progress: Float = 0f,
    val message: String? = null,
)

@Immutable
data class SettingsActions(
    val onBack: () -> Unit = {},
    val onOpenProfile: () -> Unit = {},
    val onCopyId: () -> Unit = {},
    val onOpenQr: () -> Unit = {},
    val onAppearanceChange: (SynaAppearance) -> Unit = {},
    val onAccentChange: (SynaAccent) -> Unit = {},
    val onInterfaceScaleChange: (Float) -> Unit = {},
    val onMessageScaleChange: (Float) -> Unit = {},
    val onReducedMotionChange: (Boolean) -> Unit = {},
    val onWallpaperChange: (WallpaperUi) -> Unit = {},
    val onReadReceiptsChange: (Boolean) -> Unit = {},
    val onTypingIndicatorsChange: (Boolean) -> Unit = {},
    val onShareLastSeenChange: (Boolean) -> Unit = {},
    val onScreenshotProtectionChange: (Boolean) -> Unit = {},
    val onAppLockChange: (Boolean) -> Unit = {},
    val onAppLockTimeoutChange: (Long) -> Unit = {},
    val onBlockUnknownChange: (Boolean) -> Unit = {},
    val onLinkPreviewsChange: (Boolean) -> Unit = {},
    val onDisappearingDefaultChange: (Long) -> Unit = {},
    val onOpenBlockedContacts: () -> Unit = {},
    val onOpenSystemNotifications: () -> Unit = {},
    val onNotificationsEnabledChange: (Boolean) -> Unit = {},
    val onMessageLevelChange: (NotificationLevel) -> Unit = {},
    val onGroupLevelChange: (NotificationLevel) -> Unit = {},
    val onPreviewsChange: (Boolean) -> Unit = {},
    val onSoundChange: (Boolean) -> Unit = {},
    val onVibrationChange: (Boolean) -> Unit = {},
    val onQuietHoursChange: (Boolean) -> Unit = {},
    val onRemoveDevice: (LinkedDeviceUi) -> Unit = {},
    val onVerifyDevice: (LinkedDeviceUi) -> Unit = {},
    val onLinkDevice: () -> Unit = {},
    val onClearCache: () -> Unit = {},
    val onManageStorage: () -> Unit = {},
    val onReset: () -> Unit = {},
    val onSignOut: () -> Unit = {},
    val onOpenAbout: () -> Unit = {},
    val onCopyDiagnostics: () -> Unit = {},
    val onOpenServer: () -> Unit = {},
)

@Immutable
data class AboutActions(
    val onBack: () -> Unit = {},
    val onCopyDiagnostics: () -> Unit = {},
    val onOpenLink: (AboutLinkUi) -> Unit = {},
    val onOpenLicenses: () -> Unit = {},
    val onOpenPrivacy: () -> Unit = {},
    val onOpenSecurity: () -> Unit = {},
    val onCopyVersion: () -> Unit = {},
)
