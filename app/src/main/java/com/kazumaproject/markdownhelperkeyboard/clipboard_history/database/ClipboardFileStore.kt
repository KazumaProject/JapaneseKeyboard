package com.kazumaproject.markdownhelperkeyboard.clipboard_history.database

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ClipboardFileStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val rootDir = File(context.filesDir, "clipboard_history")
    private val textDir = File(rootDir, "text")
    private val imageDir = File(rootDir, "image")

    private val thumbnailCache = object : LruCache<String, Bitmap>(MAX_THUMBNAIL_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount.coerceAtLeast(1)
        }
    }

    init {
        if (!textDir.exists()) textDir.mkdirs()
        if (!imageDir.exists()) imageDir.mkdirs()
    }

    fun saveText(content: String): String {
        val fileName = "clipboard_${UUID.randomUUID()}.txt"
        val file = File(textDir, fileName)
        file.writeText(content)
        return file.absolutePath
    }

    fun readText(path: String): String? {
        val file = File(path)
        return if (file.exists()) file.readText() else null
    }

    fun saveImage(bitmap: Bitmap): String {
        val fileName = "clipboard_${UUID.randomUUID()}.png"
        val file = File(imageDir, fileName)
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return file.absolutePath
    }

    fun readImage(path: String): Bitmap? {
        val file = File(path)
        return if (file.exists()) BitmapFactory.decodeFile(path) else null
    }

    fun deleteFile(path: String?) {
        if (path == null) return
        evictThumbnailsForPath(path)
        val file = File(path)
        if (file.exists()) file.delete()
    }

    fun deleteAllFiles() {
        clearThumbnailCache()
        textDir.deleteRecursively()
        imageDir.deleteRecursively()
        textDir.mkdirs()
        imageDir.mkdirs()
    }

    fun clearThumbnailCache() {
        thumbnailCache.evictAll()
    }

    private fun evictThumbnailsForPath(path: String) {
        val prefix = "$path:"
        val snapshot = thumbnailCache.snapshot()
        for (key in snapshot.keys) {
            if (key.startsWith(prefix)) {
                thumbnailCache.remove(key)
            }
        }
    }


    /**
     * 【新規】指定したサイズに収まるように縮小して読み込む (一覧表示用)
     */
    fun readImageThumbnail(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        val cacheKey = "$path:${reqWidth}x$reqHeight"
        thumbnailCache.get(cacheKey)?.takeUnless { it.isRecycled }?.let { return it }
        val decoded = decodeImageThumbnail(path, reqWidth, reqHeight) ?: return null
        thumbnailCache.put(cacheKey, decoded)
        return decoded
    }

    companion object {
        private const val MAX_THUMBNAIL_CACHE_BYTES = 8 * 1024 * 1024 // 8 MiB

        fun decodeImageThumbnail(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
            val file = File(path)
            if (!file.exists()) return null

            return try {
                val options = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(path, options)
                if (options.outWidth <= 0 || options.outHeight <= 0) return null

                options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
                options.inJustDecodeBounds = false
                BitmapFactory.decodeFile(path, options)
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }

        /**
         * 縦長・横長画像でも指定バウンディングボックス内に収まる縮小率を計算する。
         */
        internal fun calculateInSampleSize(
            options: BitmapFactory.Options,
            reqWidth: Int,
            reqHeight: Int
        ): Int {
            val height = options.outHeight
            val width = options.outWidth
            if (reqWidth <= 0 || reqHeight <= 0) return 1
            var inSampleSize = 1
            while (height / inSampleSize > reqHeight || width / inSampleSize > reqWidth) {
                inSampleSize = inSampleSize shl 1
            }
            return inSampleSize
        }
    }
}
