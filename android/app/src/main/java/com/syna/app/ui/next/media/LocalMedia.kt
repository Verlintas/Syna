package com.syna.app.ui.next.media

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.syna.app.data.LocalAttachmentStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Real local media for the new UI.
 *
 * Photos live in the encrypted attachment store and are only rendered after the
 * repository's store has decrypted a bounded local copy. One decode per path is
 * cached in composition; no screen paints a fake photo when a real blob exists.
 */
@Composable
fun rememberAvatarImage(path: String?, maxPx: Int = 384): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val state by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = path,
        key2 = maxPx,
    ) {
        // A changed path must never keep showing the previous avatar while the
        // new file decodes, so clear synchronously when the producer restarts.
        value = null
        value = withContext(Dispatchers.IO) {
            val file = path?.takeIf { it.isNotBlank() }?.let(::File)
            if (file == null || !file.isFile) {
                null
            } else {
                decodeSampledBitmap(file.absolutePath, maxPx, maxPx)?.asImageBitmap()
            }
        }
    }
    return state
}

@Composable
fun rememberAttachmentFile(
    blobId: String?,
    serverId: String,
): File? {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { LocalAttachmentStore.forContext(context) }
    val state by produceState<File?>(
        initialValue = null,
        key1 = blobId,
        key2 = serverId,
    ) {
        value = if (blobId.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching { store.materialize(blobId, serverId) }.getOrNull()
            }
        }
    }
    return state
}

@Composable
fun rememberAttachmentImage(
    blobId: String?,
    serverId: String,
    maxPx: Int = 1600,
): ImageBitmap? {
    val file = rememberAttachmentFile(blobId, serverId)
    val state by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = file?.absolutePath,
        key2 = maxPx,
    ) {
        value = if (file == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                decodeSampledBitmap(file.absolutePath, maxPx, maxPx)?.asImageBitmap()
            }
        }
    }
    return state
}

/** Opens a decrypted attachment with the system viewer, never a private path. */
fun openLocalAttachment(context: Context, file: File, mime: String): Boolean = runCatching {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime.ifBlank { "*/*" })
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(intent)
    true
}.getOrDefault(false)

/** Shares a decrypted attachment through the existing non-exported provider. */
fun shareLocalAttachment(context: Context, file: File, mime: String): Boolean = runCatching {
    val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime.ifBlank { "*/*" }
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Share attachment"))
    true
}.getOrDefault(false)

/** Power-of-two subsampling; the same bounded decode the production UI uses. */
fun decodeSampledBitmap(path: String, maxWidth: Int, maxHeight: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxWidth &&
        bounds.outHeight / (sample * 2) >= maxHeight
    ) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(path, options)
}
