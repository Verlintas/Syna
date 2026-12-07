package com.syna.app.ui.next.state.chat

import androidx.compose.runtime.Immutable

/** Media viewer, transfer and QR state shared by the secondary screens. */

enum class MediaItemKind {
    PHOTO,
    VIDEO,
    FILE,
}

enum class MediaTransferState {
    /** Available locally; open and save work immediately. */
    READY,

    /** Remote only, no transfer running. */
    IDLE,

    DOWNLOADING,
    SAVING,
    SAVED,
    FAILED,
}

@Immutable
data class MediaItemUi(
    val id: String,
    val kind: MediaItemKind,
    val title: String,
    val subtitle: String,
    val senderName: String,
    val timestampMs: Long,
    val bytes: Long,
    val mime: String,
    val width: Int = 1_600,
    val height: Int = 1_200,
    val durationMs: Long? = null,
    val seed: Int = 0,
    val isFavorite: Boolean = false,
    val availableLocally: Boolean = true,
    val blobId: String? = null,
    val serverId: String = "",
) {
    val aspectRatio: Float
        get() = if (width <= 0 || height <= 0) 4f / 3f else width.toFloat() / height.toFloat()

    val isPhoto: Boolean get() = kind == MediaItemKind.PHOTO
    val isVideo: Boolean get() = kind == MediaItemKind.VIDEO
    val isFile: Boolean get() = kind == MediaItemKind.FILE
}

@Immutable
data class MediaTransferUi(
    val state: MediaTransferState,
    val progress: Float = 0f,
    val message: String? = null,
) {
    val busy: Boolean
        get() = state == MediaTransferState.DOWNLOADING || state == MediaTransferState.SAVING

    val canSave: Boolean
        get() = state == MediaTransferState.READY || state == MediaTransferState.SAVED

    val isError: Boolean get() = state == MediaTransferState.FAILED
}

@Immutable
data class MediaViewerUiState(
    val title: String,
    val items: List<MediaItemUi>,
    val initialIndex: Int = 0,
    val transfers: Map<String, MediaTransferUi> = emptyMap(),
    val favedIds: Set<String> = emptySet(),
    val error: String? = null,
    val loading: Boolean = false,
    val canDelete: Boolean = true,
    val canShare: Boolean = true,
) {
    val initialPage: Int
        get() = initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))

    val isEmpty: Boolean get() = items.isEmpty()

    fun transferFor(item: MediaItemUi): MediaTransferUi =
        transfers[item.id] ?: MediaTransferUi(
            state = if (item.availableLocally) {
                MediaTransferState.READY
            } else {
                MediaTransferState.IDLE
            },
        )

    fun isFavorite(item: MediaItemUi): Boolean = item.isFavorite || item.id in favedIds
}

@Immutable
data class MediaGalleryUiState(
    val title: String,
    val photos: List<MediaItemUi> = emptyList(),
    val files: List<MediaItemUi> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val selectedTab: Int = 0,
) {
    val isEmpty: Boolean get() = photos.isEmpty() && files.isEmpty()
    val itemCount: Int get() = photos.size + files.size
}

@Immutable
data class MediaViewerActions(
    val onBack: () -> Unit = {},
    val onPageChange: (Int) -> Unit = {},
    val onDownload: (MediaItemUi) -> Unit = {},
    val onOpen: (MediaItemUi) -> Unit = {},
    val onSave: (MediaItemUi) -> Unit = {},
    val onShare: (MediaItemUi) -> Unit = {},
    val onDelete: (MediaItemUi) -> Unit = {},
    val onToggleFavorite: (MediaItemUi) -> Unit = {},
    val onRetry: (MediaItemUi) -> Unit = {},
    val onMore: (MediaItemUi) -> Unit = {},
    val onOpenGallery: () -> Unit = {},
)

// ---------------------------------------------------------------------------
// QR
// ---------------------------------------------------------------------------

enum class QrViewerKind {
    IDENTITY,
    GROUP_INVITE,
    DEVICE_LINK,
}

@Immutable
data class QrViewerUiState(
    val kind: QrViewerKind,
    val title: String,
    val subtitle: String,
    val payload: String,
    val displayName: String,
    val initials: String,
    val synaId: String,
    val verified: Boolean = false,
    val expiresAtMs: Long? = null,
    val canCopy: Boolean = true,
    val canShare: Boolean = true,
    val error: String? = null,
    val avatarSeed: Int = 0,
) {
    val hasPayload: Boolean get() = payload.isNotBlank()
}

enum class QrScannerStatus {
    REQUESTING_PERMISSION,
    SCANNING,
    FOUND,
    ERROR,
    UNAVAILABLE,
}

@Immutable
data class QrScannerUiState(
    val status: QrScannerStatus = QrScannerStatus.SCANNING,
    val hint: String = "Point the camera at a Syna invite code",
    val error: String? = null,
    val permissionPermanentlyDenied: Boolean = false,
    val torchOn: Boolean = false,
    val lastPayload: String? = null,
    val galleryAvailable: Boolean = true,
) {
    val canScan: Boolean get() = status == QrScannerStatus.SCANNING
}

@Immutable
data class QrActions(
    val onBack: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onShowScanner: () -> Unit = {},
    val onScanAgain: () -> Unit = {},
    val onOpenGallery: () -> Unit = {},
    val onToggleTorch: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onRequestPermission: () -> Unit = {},
    val onManualEntry: () -> Unit = {},
    val onResult: (String) -> Unit = {},
    val onOpenViewer: () -> Unit = {},
)
