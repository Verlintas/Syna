package com.syna.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min

internal data class ViewerImage(
    val path: String,
    val name: String?,
    val mime: String,
    val timestamp: Long,
)

private data class DecodedImage(val bitmap: ImageBitmap?)

private data class PendingPhotoSave(val sourcePath: String, val suggestedName: String)

private const val MIN_PHOTO_SCALE = 1f
private const val MAX_PHOTO_SCALE = 5f
private const val DOUBLE_TAP_PHOTO_SCALE = 2.5f
private const val PHOTO_COPY_BUFFER_BYTES = 64 * 1024

/**
 * Full-screen, zoomable viewer for a decrypted image attachment.
 *
 * The image is decoded once and the same [DecodedImage] is reused for display.
 * Saving copies the already-materialized plaintext bytes to the document the
 * user picks, and sharing hands the app-private cache file to the system
 * chooser through the existing non-exported [FileProvider].
 */
@Composable
internal fun FullScreenImageViewer(
    target: ViewerImage,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val result by produceState<DecodedImage?>(initialValue = null, target.path) {
        value = withContext(Dispatchers.IO) {
            DecodedImage(decodeSampledBitmap(target.path, 2048, 2048)?.asImageBitmap())
        }
    }
    val bitmap = result?.bitmap
    val title = target.name?.takeIf { it.isNotBlank() } ?: "Photo"

    var scale by remember(target.path) { mutableFloatStateOf(MIN_PHOTO_SCALE) }
    var offset by remember(target.path) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }

    var pendingSave by remember { mutableStateOf<PendingPhotoSave?>(null) }
    var saveUri by remember { mutableStateOf<Uri?>(null) }
    var saving by remember { mutableStateOf(false) }

    // Rotation can shrink the viewport under an existing pan, so re-clamp it.
    LaunchedEffect(viewport, bitmap) {
        val image = bitmap ?: return@LaunchedEffect
        offset = clampPhotoOffset(offset, scale, image, viewport)
    }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("image/*"),
    ) { uri ->
        if (uri == null) {
            pendingSave = null
        } else {
            saveUri = uri
        }
    }

    LaunchedEffect(saveUri) {
        val uri = saveUri ?: return@LaunchedEffect
        val pending = pendingSave
        saveUri = null
        pendingSave = null
        if (pending != null) {
            saving = true
            val saved = withContext(Dispatchers.IO) {
                copyPhotoToDocument(context, pending.sourcePath, uri)
            }
            saving = false
            snackbar.showSnackbar(if (saved) "Photo saved" else "Could not save photo")
        }
    }

    Dialog(
        onDismissRequest = {
            // Back first leaves the zoomed view; a second back closes the viewer.
            if (scale > MIN_PHOTO_SCALE) {
                scale = MIN_PHOTO_SCALE
                offset = Offset.Zero
            } else {
                onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clipToBounds()
                .onSizeChanged { viewport = it }
                .pointerInput(bitmap, viewport) {
                    detectTapGestures(
                        onTap = {
                            if (scale <= MIN_PHOTO_SCALE) onDismiss()
                        },
                        onDoubleTap = { tap ->
                            val image = bitmap ?: return@detectTapGestures
                            val targetScale = if (scale > MIN_PHOTO_SCALE) {
                                MIN_PHOTO_SCALE
                            } else {
                                DOUBLE_TAP_PHOTO_SCALE
                            }
                            val focus = tap - viewportCenter(viewport)
                            val ratio = targetScale / scale
                            val candidate = if (targetScale == MIN_PHOTO_SCALE) {
                                Offset.Zero
                            } else {
                                focus - (focus - offset) * ratio
                            }
                            scale = targetScale
                            offset = clampPhotoOffset(candidate, targetScale, image, viewport)
                        },
                    )
                }
                .pointerInput(bitmap, viewport) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val image = bitmap ?: return@detectTransformGestures
                        val newScale = (scale * zoom).coerceIn(MIN_PHOTO_SCALE, MAX_PHOTO_SCALE)
                        val focus = centroid - viewportCenter(viewport)
                        val ratio = newScale / scale
                        val candidate = focus - (focus - offset) * ratio + pan
                        scale = newScale
                        offset = clampPhotoOffset(candidate, newScale, image, viewport)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            when {
                result == null -> Text(
                    text = "Opening photo…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.politeLiveRegion(),
                )
                bitmap == null -> Text(
                    text = "Photo could not be decoded",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.politeLiveRegion(),
                )
                else -> Image(
                    bitmap = bitmap,
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
            }

            ViewerTopBar(
                modifier = Modifier.align(Alignment.TopCenter),
                title = title,
                timestamp = target.timestamp,
                saving = saving,
                onClose = onDismiss,
                onSave = {
                    if (!saving && pendingSave == null) {
                        val suggested = defaultPhotoFileName(
                            name = target.name,
                            mime = target.mime,
                            nowMs = System.currentTimeMillis(),
                        )
                        val pending = PendingPhotoSave(target.path, suggested)
                        pendingSave = pending
                        runCatching { saveLauncher.launch(suggested) }
                            .onFailure {
                                pendingSave = null
                                scope.launch { snackbar.showSnackbar("Could not save photo") }
                            }
                    }
                },
                onShare = {
                    if (!sharePhoto(context, target)) {
                        scope.launch { snackbar.showSnackbar("Could not share photo") }
                    }
                },
            )

            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(16.dp)
                    .politeLiveRegion(),
            )
        }
    }
}

@Composable
private fun ViewerTopBar(
    modifier: Modifier = Modifier,
    title: String,
    timestamp: Long,
    saving: Boolean,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                ),
            )
            .statusBarsPadding()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onClose,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "Close photo",
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (timestamp > 0) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = formatMessageStamp(timestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onShare,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Share,
                contentDescription = "Share photo",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
        IconButton(
            onClick = onSave,
            enabled = !saving,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.FileDownload,
                contentDescription = "Save photo",
                tint = if (saving) Color.White.copy(alpha = 0.45f) else Color.White,
                modifier = Modifier.size(23.dp),
            )
        }
    }
}

private fun viewportCenter(viewport: IntSize): Offset =
    Offset(viewport.width / 2f, viewport.height / 2f)

private fun clampPhotoOffset(
    candidate: Offset,
    scale: Float,
    bitmap: ImageBitmap,
    viewport: IntSize,
): Offset {
    if (scale <= MIN_PHOTO_SCALE || viewport.width <= 0 || viewport.height <= 0) {
        return Offset.Zero
    }
    val fit = photoFitWithin(
        imageWidth = bitmap.width.toFloat(),
        imageHeight = bitmap.height.toFloat(),
        viewportWidth = viewport.width.toFloat(),
        viewportHeight = viewport.height.toFloat(),
    )
    val limitX = photoPanLimit(fit.width, viewport.width.toFloat(), scale)
    val limitY = photoPanLimit(fit.height, viewport.height.toFloat(), scale)
    return Offset(
        x = candidate.x.coerceIn(-limitX, limitX),
        y = candidate.y.coerceIn(-limitY, limitY),
    )
}

private fun sharePhoto(context: Context, target: ViewerImage): Boolean {
    val file = File(target.path)
    if (!file.isFile) return false
    return runCatching {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val mime = target.mime
            .takeIf { it.startsWith("image/", ignoreCase = true) }
            ?: "image/*"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, target.name ?: "Photo")
            clipData = ClipData.newUri(context.contentResolver, target.name ?: "Photo", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(send, "Share photo").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
        )
    }.isSuccess
}

/** Copies the decrypted cache file to the document the user picked, without buffering it all. */
private fun copyPhotoToDocument(context: Context, sourcePath: String, uri: Uri): Boolean {
    val source = File(sourcePath)
    if (!source.isFile) return false
    return try {
        context.contentResolver.openOutputStream(uri, "w")?.use { output ->
            FileInputStream(source).use { input ->
                val buffer = ByteArray(PHOTO_COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        } != null
    } catch (_: Exception) {
        false
    }
}

internal data class PhotoFitSize(val width: Float, val height: Float)

/** Size of an image after [ContentScale.Fit] inside [viewportWidth] x [viewportHeight]. */
internal fun photoFitWithin(
    imageWidth: Float,
    imageHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float,
): PhotoFitSize {
    if (imageWidth <= 0f || imageHeight <= 0f || viewportWidth <= 0f || viewportHeight <= 0f) {
        return PhotoFitSize(0f, 0f)
    }
    val factor = min(viewportWidth / imageWidth, viewportHeight / imageHeight)
    return PhotoFitSize(imageWidth * factor, imageHeight * factor)
}

/** Maximum translation along one axis so the scaled image still covers the viewport. */
internal fun photoPanLimit(contentSize: Float, viewportSize: Float, scale: Float): Float {
    if (contentSize <= 0f || viewportSize <= 0f || scale <= 1f) return 0f
    return ((contentSize * scale - viewportSize) / 2f).coerceAtLeast(0f)
}

private val PHOTO_FILE_EXTENSIONS = setOf(
    "jpg",
    "jpeg",
    "png",
    "webp",
    "gif",
    "heic",
    "heif",
    "bmp",
    "avif",
)

private val PHOTO_FILE_NAME_INVALID = setOf(
    '\\',
    '/',
    ':',
    '*',
    '?',
    '"',
    '<',
    '>',
    '|',
)

private const val PHOTO_FILE_NAME_MAX_BASE = 80

private val photoFileNameTime: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US).withZone(ZoneOffset.UTC)

/**
 * A safe `CreateDocument` suggestion based on the attachment name.
 *
 * Directory components, control characters and characters rejected by document
 * providers are removed. The extension follows the original image name, then
 * the MIME type, and finally falls back to `.png`.
 */
internal fun defaultPhotoFileName(name: String?, mime: String?, nowMs: Long): String {
    val cleaned = name?.let(::sanitizePhotoFileName).orEmpty()
    val dot = cleaned.lastIndexOf('.')
    val suffix = if (dot > 0) cleaned.substring(dot + 1).lowercase(Locale.US) else ""
    val hasImageSuffix = suffix in PHOTO_FILE_EXTENSIONS
    val base = if (hasImageSuffix) cleaned.substring(0, dot) else cleaned
    val extension = if (hasImageSuffix) {
        suffix
    } else {
        photoExtensionForMime(mime) ?: "png"
    }
    val safeBase = base
        .take(PHOTO_FILE_NAME_MAX_BASE)
        .trim { it == ' ' || it == '.' }
        .ifBlank {
            "syna-image-${photoFileNameTime.format(Instant.ofEpochMilli(nowMs))}"
        }
    return "$safeBase.$extension"
}

private fun sanitizePhotoFileName(raw: String): String {
    val leaf = raw.replace('\\', '/').substringAfterLast('/')
    val replaced = buildString(leaf.length) {
        for (char in leaf) {
            append(
                when {
                    char.isISOControl() -> '_'
                    char in PHOTO_FILE_NAME_INVALID -> '_'
                    else -> char
                },
            )
        }
    }
    return replaced.trim { it == ' ' || it == '.' }
}

private fun photoExtensionForMime(mime: String?): String? {
    val normalized = mime?.substringBefore(';')?.trim()?.lowercase(Locale.US) ?: return null
    if (!normalized.startsWith("image/")) return null
    return when (val subtype = normalized.substringAfter('/')) {
        "jpeg", "pjpeg" -> "jpg"
        "x-png" -> "png"
        in PHOTO_FILE_EXTENSIONS -> subtype
        else -> null
    }
}
