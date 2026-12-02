package com.syna.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Decodes a bitmap with power-of-two subsampling so large photos do not exhaust memory. */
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
