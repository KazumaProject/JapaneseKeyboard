package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DictionarySourceResolver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: DictionaryOverrideStore,
) {
    private val mappedDictionaryCache: MappedDictionaryAssetCache? by lazy {
        val manifest = try {
            context.assets.open("dictionary-assets.json").bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            null // Debug builds retain the uncompressed, directly mappable assets.
        }
        manifest?.let {
            MappedDictionaryAssetCache(File(context.noBackupFilesDir, "bundled-dictionaries"), it) { path ->
                context.assets.open(path)
            }
        }
    }

    internal fun isBundledAssetReadyForFastMmap(path: String): Boolean {
        val cache = mappedDictionaryCache ?: return true
        if (!cache.contains(path)) return true
        return cache.isCached(path)
    }

    internal suspend fun prepareBundledAssetCache(paths: List<String>) {
        val cache = mappedDictionaryCache ?: return
        val targets = paths.filter(cache::contains)
        if (targets.isEmpty()) return
        if (targets.size == 1) {
            val ctx = currentCoroutineContext()
            cache.fileFor(targets[0], checkCancelled = ctx::ensureActive)
            return
        }
        coroutineScope {
            targets.map { path ->
                async(Dispatchers.IO) {
                    val ctx = currentCoroutineContext()
                    cache.fileFor(path, checkCancelled = ctx::ensureActive)
                }
            }.awaitAll()
        }
    }

    internal class MappedAssetDescriptor(
        private val closeable: java.io.Closeable,
        val fd: Int,
        val offset: Long,
        val length: Long,
    ) : java.io.Closeable {
        override fun close() = closeable.close()
    }

    internal fun openBundledAssetMmapDescriptor(path: String): MappedAssetDescriptor? {
        val cache = mappedDictionaryCache
        if (cache != null && cache.contains(path)) {
            val file = try {
                cache.fileFor(path)
            } catch (error: IOException) {
                Timber.w(error, "Cannot cache bundled dictionary for mmap: %s", path)
                return null
            }
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            return MappedAssetDescriptor(
                closeable = pfd,
                fd = pfd.fd,
                offset = 0L,
                length = file.length(),
            )
        }
        val afd = runCatching { openBundledAssetFileDescriptor(path) }.getOrNull() ?: return null
        if (afd.length <= 0L) {
            runCatching { afd.close() }
            return null
        }
        return MappedAssetDescriptor(
            closeable = afd,
            fd = afd.parcelFileDescriptor.fd,
            offset = afd.startOffset,
            length = afd.length,
        )
    }

    internal fun <T> readBundledAssetBuffer(path: String, read: (ByteBuffer) -> T): T {
        val cache = mappedDictionaryCache
        if (cache != null && cache.contains(path)) {
            val file = try {
                cache.fileFor(path)
            } catch (error: IOException) {
                Timber.w(error, "Cannot cache bundled dictionary; decoding in memory: %s", path)
                null
            }
            if (file == null) return read(ByteBuffer.wrap(cache.readBytes(path)))
            return FileInputStream(file).channel.use { channel ->
                read(channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length()))
            }
        }
        return openBundledAssetFileDescriptor(path).use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).channel.use { channel ->
                read(channel.map(FileChannel.MapMode.READ_ONLY, descriptor.startOffset, descriptor.length))
            }
        }
    }

    fun openForKey(key: DictionaryFileKey): InputStream =
        if (shouldUseOverride(key)) openOverrideForKey(key) else openBundledForKey(key)

    fun openForKeyInPlan(
        key: DictionaryFileKey,
        forceOverrideKeys: Set<DictionaryFileKey> = emptySet(),
        forceOverrideCategories: Set<DictionaryCategory> = emptySet(),
    ): InputStream =
        if (shouldUseOverrideInPlan(key, forceOverrideKeys, forceOverrideCategories)) {
            openOverrideForKey(key)
        } else {
            openBundledForKey(key)
        }

    fun openBundledForKey(key: DictionaryFileKey): InputStream =
        context.assets.open(DictionaryFileSpecs.get(key).bundledAssetPath)

    fun openBundledAsset(assetPath: String): InputStream = context.assets.open(assetPath)

    fun openBundledAssetFileDescriptor(assetPath: String): AssetFileDescriptor =
        context.assets.openFd(assetPath)

    fun openOverrideForKey(key: DictionaryFileKey): InputStream = store.openOverride(key)

    fun shouldUseOverride(key: DictionaryFileKey): Boolean {
        val spec = DictionaryFileSpecs.get(key)
        if (!store.isValidOverride(key)) return false
        return if (spec.partOfTripleDictionary) {
            shouldUseOverrideCategory(spec.category)
        } else {
            store.isExternalEnabledForKey(key)
        }
    }

    fun shouldUseOverrideInPlan(
        key: DictionaryFileKey,
        forceOverrideKeys: Set<DictionaryFileKey> = emptySet(),
        forceOverrideCategories: Set<DictionaryCategory> = emptySet(),
    ): Boolean {
        val spec = DictionaryFileSpecs.get(key)
        if (!store.isValidOverride(key)) return false
        if (key in forceOverrideKeys) return true
        return if (spec.partOfTripleDictionary) {
            spec.category in forceOverrideCategories || shouldUseOverrideCategory(spec.category)
        } else {
            store.isExternalEnabledForKey(key)
        }
    }

    fun shouldUseOverrideCategory(category: DictionaryCategory): Boolean =
        store.isExternalEnabledForCategory(category) && isTripleComplete(category)

    fun isTripleComplete(category: DictionaryCategory): Boolean =
        DictionaryFileSpecs.forCategory(category).all { store.isValidOverride(it.key) }

    fun hasValidOverride(key: DictionaryFileKey): Boolean = store.isValidOverride(key)

    fun isOptionalBundledEnabled(category: DictionaryCategory): Boolean =
        store.isOptionalBundledEnabled(category)

    fun resolveCategoryLoadState(category: DictionaryCategory): DictionaryCategoryLoadState {
        val specs = DictionaryFileSpecs.forCategory(category)
        if (specs.all { !it.partOfTripleDictionary }) {
            return DictionaryCategoryLoadState.Bundled
        }
        if (category.isDisableableBundledDictionary() &&
            !store.isOptionalBundledEnabled(category)
        ) {
            return DictionaryCategoryLoadState.Disabled
        }

        // Fast path: if the override directory does not exist, no override files can exist.
        if (!store.directory.exists()) {
            return DictionaryCategoryLoadState.Bundled
        }

        var hasAny = false
        var hasAll = true
        var validAll = true
        var hasInvalid = false
        for (spec in specs) {
            val exists = store.hasOverride(spec.key)
            if (exists) {
                hasAny = true
                val meta = store.getOverrideMetadata(spec.key)
                if (meta?.validationStatus == ValidationStatus.INVALID) {
                    hasInvalid = true
                }
                if (meta?.validationStatus != ValidationStatus.VALID) {
                    validAll = false
                }
            } else {
                hasAll = false
                validAll = false
            }
        }

        // An enabled classified dictionary remains usable while an external
        // replacement is incomplete or invalid; the reader opens the bundled triple.
        if (category in ClassifiedDictionaries.categories &&
            (hasInvalid || (hasAny && (!hasAll || !validAll)))
        ) return DictionaryCategoryLoadState.Bundled
        if (hasInvalid) return DictionaryCategoryLoadState.Invalid
        if (hasAny && (!hasAll || !validAll)) return DictionaryCategoryLoadState.Partial
        if (validAll && store.isExternalEnabledForCategory(category)) return DictionaryCategoryLoadState.User
        return DictionaryCategoryLoadState.Bundled
    }
}
