package com.kazumaproject.markdownhelperkeyboard.keyboard_presentation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.lang.ref.WeakReference
import java.security.MessageDigest

/** Shares decoded image pixels between the IME and previews without retaining unused images. */
internal object KeyboardBackgroundImages {
    private val images = LinkedHashMap<String, WeakReference<Bitmap>>()
    fun load(context: Context, uri: String): Bitmap? {
        val bytes = context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() } ?: return null
        val dm = context.resources.displayMetrics
        val maxDim = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1080)
        // Content identity also handles providers which replace an image at the same URI.
        val key = "${MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }}:$maxDim"
        return synchronized(images) {
            images[key]?.get()?.takeUnless { it.isRecycled } ?: decodeBounded(bytes, maxDim)?.also {
                images[key] = WeakReference(it)
                while (images.size > 2) images.remove(images.keys.first())
            }
        }
    }

    private fun decodeBounded(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (largest / sampleSize > maxDim) {
            sampleSize = sampleSize shl 1
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}
