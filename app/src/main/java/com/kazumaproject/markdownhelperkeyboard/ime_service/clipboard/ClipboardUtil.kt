package com.kazumaproject.markdownhelperkeyboard.ime_service.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.net.Uri
import com.kazumaproject.core.data.clipboard.ClipboardItem
import timber.log.Timber

/**
 * クリップボードの操作を補助するユーティリティクラス。
 *
 * @property context アプリケーションコンテキスト
 */
class ClipboardUtil(private val context: Context) {

    companion object {
        private const val AUTO_CLEAR_DELAY_MS = 5_000L
        private const val LEGACY_IS_SENSITIVE_KEY = "android.content.extra.IS_SENSITIVE"
        private const val APP_CLIP_TOKEN_KEY =
            "com.kazumaproject.markdownhelperkeyboard.CLIPBOARD_TOKEN"
    }

    private val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingAutoClearRunnable: Runnable? = null
    private var nextClipToken = 0L

    data class PrimaryClipSnapshot(
        val item: ClipboardItem,
        val isSensitive: Boolean,
        val metadataSignature: PrimaryClipMetadataSignature? = null,
    )

    data class PrimaryClipMetadataSignature(
        val timestamp: Long,
        val mimeTypes: List<String>,
        val label: String?,
        val isSensitive: Boolean,
        val clipToken: Long?,
    ) {
        fun hasReliableIdentity(): Boolean = timestamp > 0L || clipToken != null
    }

    /**
     * クリップボード本体を読み出さずにメタデータのみから軽量な変更検知シグネチャを返します。
     * クリップボードが空の場合は null を返します。
     */
    fun getPrimaryClipMetadataSignature(): PrimaryClipMetadataSignature? {
        if (!clipboard.hasPrimaryClip()) return null
        val description = clipboard.primaryClipDescription ?: return null
        return buildMetadataSignature(description)
    }

    private fun buildMetadataSignature(description: ClipDescription): PrimaryClipMetadataSignature {
        val timestamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            description.timestamp
        } else {
            0L
        }
        val mimeTypes = List(description.mimeTypeCount) { index ->
            description.getMimeType(index)
        }
        return PrimaryClipMetadataSignature(
            timestamp = timestamp,
            mimeTypes = mimeTypes,
            label = description.label?.toString(),
            isSensitive = isClipDescriptionSensitive(description),
            clipToken = getClipToken(description),
        )
    }

    /**
     * クリップボードの主要なコンテンツとセンシティブフラグを同一の [ClipData] から原子的に取得します。
     * [maxImageDimension] が null の場合、通常画像・機密画像ともに元解像度を保持します（貼り付け用途）。
     * [sensitiveImageMaxDimension] はプレビュー監視用途など、機密画像の元解像度が不要な場合のみ明示指定します。
     */
    fun getPrimaryClipSnapshot(
        maxImageDimension: Int? = null,
        sensitiveImageMaxDimension: Int? = null,
    ): PrimaryClipSnapshot {
        if (!clipboard.hasPrimaryClip()) {
            return PrimaryClipSnapshot(ClipboardItem.Empty, isSensitive = false)
        }
        val clipData = clipboard.primaryClip
            ?: return PrimaryClipSnapshot(
                item = ClipboardItem.Empty,
                isSensitive = isPrimaryClipSensitive(),
                // Leave metadataSignature null when primaryClip is unreadable (e.g. Android 10+
                // before IME window focus) so callers do not cache Empty under the real clip's signature.
                metadataSignature = null,
            )
        return extractPrimaryClipSnapshot(
            clipData = clipData,
            maxImageDimension = maxImageDimension,
            sensitiveImageMaxDimension = sensitiveImageMaxDimension,
        )
    }

    fun getPrimaryClipPreviewSnapshot(maxImageDimension: Int = 256): PrimaryClipSnapshot {
        return getPrimaryClipSnapshot(
            maxImageDimension = maxImageDimension,
            sensitiveImageMaxDimension = minOf(maxImageDimension, 64),
        )
    }

    internal fun extractPrimaryClipSnapshot(
        clipData: ClipData,
        maxImageDimension: Int? = null,
        sensitiveImageMaxDimension: Int? = null,
    ): PrimaryClipSnapshot {
        val description = clipData.description
        val metadataSignature = description?.let(::buildMetadataSignature)
        val isSensitive = metadataSignature?.isSensitive ?: isClipDescriptionSensitive(description)
        val effectiveMaxDimension = if (isSensitive && sensitiveImageMaxDimension != null) {
            maxImageDimension?.let { minOf(it, sensitiveImageMaxDimension) } ?: sensitiveImageMaxDimension
        } else {
            maxImageDimension
        }

        // 1. 画像の取得を最優先で試みる
        decodeImageBitmapFromClipData(clipData, effectiveMaxDimension)?.let { bitmap ->
            return PrimaryClipSnapshot(
                item = ClipboardItem.Image(id = 0, bitmap = bitmap),
                isSensitive = isSensitive,
                metadataSignature = metadataSignature,
            )
        }

        // 2. 画像が取得できなかった場合、テキストの取得を試みる
        extractFirstTextFromClipData(clipData)?.let { text ->
            return PrimaryClipSnapshot(
                item = ClipboardItem.Text(id = 0, text = text),
                isSensitive = isSensitive,
                metadataSignature = metadataSignature,
            )
        }

        // 3. 画像も有効なテキストも見つからなかった場合
        return PrimaryClipSnapshot(
            item = ClipboardItem.Empty,
            isSensitive = isSensitive,
            metadataSignature = metadataSignature,
        )
    }

    /**
     * 既に取得済みの [ClipboardItem] から、クリップボードを再読込せずにプレビュー用アイテムを生成します。
     */
    fun createPreviewItem(item: ClipboardItem, maxImageDimension: Int = 256): ClipboardItem {
        if (item !is ClipboardItem.Image || maxImageDimension <= 0) {
            return item
        }
        val source = item.bitmap
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) {
            return item
        }
        val largest = maxOf(width, height)
        if (largest <= maxImageDimension) {
            return item
        }
        val scale = maxImageDimension.toFloat() / largest.toFloat()
        val targetWidth = (width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
        return item.copy(bitmap = scaled)
    }

    /**
     * クリップボードの主要なコンテンツを取得します。
     * 画像の取得を最優先で試み、失敗した場合にテキストの取得を試みます。
     * これにより、画像とテキストが混在している場合でも、画像を優先的に扱うことができます。
     *
     * @return 取得したコンテンツを表す [ClipboardItem]。（[ClipboardItem.Image]、[ClipboardItem.Text]、または [ClipboardItem.Empty]）
     */
    fun getPrimaryClipContent(): ClipboardItem {
        return getPrimaryClipContent(maxImageDimension = null)
    }

    /**
     * クリップボードの主要なコンテンツを取得します。
     * [maxImageDimension] が指定された場合、画像は指定サイズ以下になるよう縮小します。
     * 候補欄のプレビューなど、元画像の解像度を必要としない用途で使用します。
     */
    fun getPrimaryClipContent(maxImageDimension: Int?): ClipboardItem {
        return getPrimaryClipSnapshot(maxImageDimension = maxImageDimension).item
    }

    fun getPrimaryClipPreviewContent(maxImageDimension: Int = 256): ClipboardItem {
        return getPrimaryClipPreviewSnapshot(maxImageDimension = maxImageDimension).item
    }

    /**
     * クリップボードにテキストが存在するかどうかを確認します。
     * @return テキストが存在しない場合はtrue、存在する場合はfalse。
     */
    fun isClipboardTextEmpty(): Boolean {
        if (!clipboard.hasPrimaryClip()) return true
        val clipData = clipboard.primaryClip ?: return true
        for (i in 0 until clipData.itemCount) {
            val text = clipData.getItemAt(i).text
            if (!text.isNullOrBlank()) return false
        }
        return true
    }

    /**
     * 指定されたテキストをクリップボードにコピーします。
     * @param text コピーするテキスト。
     */
    fun setClipBoard(text: String, isSensitive: Boolean = true) {
        val clip = ClipData.newPlainText("copied text", text)
        setPrimaryClip(clip, isSensitive)
    }

    /**
     * 指定されたURIをクリップボードにコピーします。
     * @param uri コピーするURI。
     * @param label クリップボードに表示するラベル。
     */
    fun setClipBoardUri(uri: Uri, label: String = "Image", isSensitive: Boolean = true) {
        val clip = ClipData.newUri(context.contentResolver, label, uri)
        setPrimaryClip(clip, isSensitive)
    }

    /**
     * クリップボードの内容を消去します。
     */
    fun clearClipboard() {
        cancelPendingAutoClear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }

    /**
     * クリップボードから最初のテキスト項目を取得します。
     * @return クリップボードのテキスト。存在しない場合はnull。
     */
    fun getFirstClipboardTextOrNull(): String? {
        if (!clipboard.hasPrimaryClip()) return null
        val clipData = clipboard.primaryClip ?: return null
        return extractFirstTextFromClipData(clipData)
    }

    private fun extractFirstTextFromClipData(clipData: ClipData): String? {
        for (i in 0 until clipData.itemCount) {
            val text = clipData.getItemAt(i).text?.toString()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    /**
     * クリップボードから画像を取得します。
     * アプリによってはMIMEタイプが正しく設定されていない場合があるため、
     * MIMEタイプのチェックは参考程度とし、URIからのデコードを試みます。
     *
     * @return 成功した場合はBitmapオブジェクト、失敗した場合はnull。
     */
    fun getClipboardImageBitmap(maxImageDimension: Int? = null): Bitmap? {
        if (!clipboard.hasPrimaryClip()) {
            return null
        }
        val clipData = clipboard.primaryClip ?: return null
        return decodeImageBitmapFromClipData(clipData, maxImageDimension)
    }

    private fun decodeImageBitmapFromClipData(
        clipData: ClipData,
        maxImageDimension: Int? = null,
    ): Bitmap? {
        if (clipData.itemCount == 0) {
            return null
        }

        for (i in 0 until clipData.itemCount) {
            val item = clipData.getItemAt(i)
            val uri = item.uri
            if (uri != null) {
                try {
                    if (maxImageDimension == null || maxImageDimension <= 0) {
                        context.contentResolver.openInputStream(uri)?.use { inputStream ->
                            return BitmapFactory.decodeStream(inputStream)
                        }
                    }

                    val bounds = BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    context.contentResolver.openInputStream(uri)?.use { inputStream ->
                        BitmapFactory.decodeStream(inputStream, null, bounds)
                    }
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) continue

                    var sampleSize = 1
                    val largestDimension = maxOf(bounds.outWidth, bounds.outHeight)
                    val targetDimension = checkNotNull(maxImageDimension)
                    while (largestDimension / sampleSize > targetDimension) {
                        sampleSize = sampleSize shl 1
                    }
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                    }
                    context.contentResolver.openInputStream(uri)?.use { inputStream ->
                        return BitmapFactory.decodeStream(inputStream, null, options)
                    }
                } catch (e: Exception) {
                    Timber.e("ClipboardUtil", "URIからのBitmapデコードに失敗しました: $uri", e)
                    continue // 次のアイテムを試す
                }
            }
        }

        return null
    }

    /**
     * 現在のクリップボードがセンシティブ扱いかを返します。
     */
    fun isPrimaryClipSensitive(): Boolean {
        return isClipDescriptionSensitive(clipboard.primaryClipDescription)
    }

    internal fun isClipDescriptionSensitive(description: ClipDescription?): Boolean {
        val extras = description?.extras ?: return false
        return extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) ||
            extras.getBoolean(LEGACY_IS_SENSITIVE_KEY, false)
    }

    private fun setPrimaryClip(clip: ClipData, isSensitive: Boolean) {
        cancelPendingAutoClear()
        val clipToken = nextManagedClipToken()
        val extras = PersistableBundle(clip.description.extras ?: PersistableBundle()).apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, isSensitive)
            putBoolean(LEGACY_IS_SENSITIVE_KEY, isSensitive)
            putLong(APP_CLIP_TOKEN_KEY, clipToken)
        }
        clip.description.extras = extras
        clipboard.setPrimaryClip(clip)

        if (isSensitive && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            scheduleAutoClear(clipToken)
        }
    }

    private fun scheduleAutoClear(clipToken: Long) {
        val runnable = Runnable {
            if (getPrimaryClipToken() == clipToken) {
                clearClipboard()
            }
        }
        pendingAutoClearRunnable = runnable
        mainHandler.postDelayed(runnable, AUTO_CLEAR_DELAY_MS)
    }

    private fun cancelPendingAutoClear() {
        pendingAutoClearRunnable?.let(mainHandler::removeCallbacks)
        pendingAutoClearRunnable = null
    }

    @Synchronized
    private fun nextManagedClipToken(): Long {
        nextClipToken += 1L
        return nextClipToken
    }

    private fun getPrimaryClipToken(): Long? =
        getClipToken(clipboard.primaryClipDescription)

    private fun getClipToken(description: ClipDescription?): Long? {
        val extras = description?.extras ?: return null
        if (!extras.containsKey(APP_CLIP_TOKEN_KEY)) {
            return null
        }
        return extras.getLong(APP_CLIP_TOKEN_KEY)
    }
}
