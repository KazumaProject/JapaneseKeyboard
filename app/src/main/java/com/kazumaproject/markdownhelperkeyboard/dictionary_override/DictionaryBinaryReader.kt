package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.connection_id.ConnectionIdBuilder
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryKind
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryTriple
import com.kazumaproject.markdownhelperkeyboard.converter.english.phrase.GrammarRoles
import com.kazumaproject.markdownhelperkeyboard.converter.english.phrase.RuntimeGrammarRoles
import com.kazumaproject.markdownhelperkeyboard.converter.compact.BundledEnglishDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactClassifiedDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactClassifiedDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactEnglishDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.reverse.ReverseDictionaryIndex
import com.kazumaproject.markdownhelperkeyboard.converter.reverse.ReverseDictionaryIndexReader
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcNodeAttributeTable
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcNodeAttributeTableReader
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTableReader
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenterDataReader
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.LOUDS as EnglishWordTrie
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.louds_with_term_id.LOUDSWithTermId as EnglishReadingTrie
import com.kazumaproject.markdownhelperkeyboard.converter.english.tokenArray.TokenArray as EnglishTokenArray
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.ObjectInputStream
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DictionaryBinaryReader @Inject constructor(
    private val resolver: DictionarySourceResolver,
    private val store: DictionaryOverrideStore,
) {
    // Browsing reports damaged files without changing their validity or falling back silently.
    private var browsingOnly = false

    fun forBrowsing(): DictionaryBinaryReader = DictionaryBinaryReader(resolver, store).also {
        it.browsingOnly = true
    }

    private val posTableLock = Any()
    private val connectionMatrixLock = Any()
    private val compactSystemLock = Any()
    private val compactReverseSystemLock = Any()
    private val compactClassifiedLock = Any()
    private val compactEnglishLock = Any()
    private val mozcSegmenterLock = Any()
    private val mozcNodeAttributeTableLock = Any()
    private val mozcPosClassTableLock = Any()

    @Volatile
    private var posTableCache: PosTableCache? = null

    @Volatile
    private var connectionMatrixCache: ConnectionMatrixCache? = null

    @Volatile
    private var compactSystemDictionaryCache: CompactSystemDictionary? = null

    @Volatile
    private var compactSystemDictionaryLoadAttempted = false

    @Volatile
    private var compactReverseSystemIndexCache: ReverseDictionaryIndex? = null

    @Volatile
    private var compactReverseSystemIndexLoadAttempted = false

    @Volatile
    private var compactClassifiedBufferCache: ByteBuffer? = null

    @Volatile
    private var compactClassifiedBufferLoadAttempted = false

    @Volatile
    private var compactClassifiedCache: CompactClassifiedCache? = null

    @Volatile
    private var compactEnglishDictionaryCache: CompactEnglishDictionary? = null

    @Volatile
    private var compactEnglishDictionaryLoadAttempted = false

    @Volatile
    private var mozcSegmenterCache: MozcSegmenter? = null

    @Volatile
    private var mozcSegmenterLoadAttempted = false

    @Volatile
    private var mozcNodeAttributeTableCache: MozcNodeAttributeTable? = null

    @Volatile
    private var mozcNodeAttributeTableLoadAttempted = false

    @Volatile
    private var mozcPosClassTableCache: PosClassTable? = null

    @Volatile
    private var mozcPosClassTableLoadAttempted = false

    fun openZipAwareObjectInputStream(input: InputStream, debugName: String): ObjectInputStream =
        openZipAwareObject(input, debugName)

    fun openZipAwareRawInputStream(input: InputStream, debugName: String): InputStream {
        return openZipAwareRaw(input, debugName)
    }

    fun openZipAwareTextReader(input: InputStream, debugName: String): BufferedReader =
        openZipAwareText(input, debugName)

    fun resolveCategoryLoadState(category: DictionaryCategory): DictionaryCategoryLoadState =
        resolver.resolveCategoryLoadState(category)

    val currentRevision: Long get() = store.currentRevision

    private val bundledLiteralSurfaces: JsonObject by lazy {
        runCatching {
            resolver.openBundledAsset("categories/surface-overrides.json").bufferedReader().use {
                JsonParser.parseReader(it).asJsonObject.getAsJsonObject("categories")
            }
        }.getOrElse { JsonObject() }
    }

    /** Repairs only the pinned triple; another external dictionary must keep its own spelling. */
    fun loadLiteralSurfaces(category: DictionaryCategory): Map<String, String> {
        val id = ClassifiedDictionaries.find(category)?.id ?: return emptyMap()
        val repair = bundledLiteralSurfaces.getAsJsonObject(id) ?: return emptyMap()
        return runCatching {
            val files = DictionaryFileSpecs.forCategory(category)
            val hashes = repair.getAsJsonObject("assets")
            if (hashes.size() != files.size || files.any { spec ->
                    val expected = hashes.get(spec.bundledAssetPath)?.asString
                    val actual = resolver.openForKey(spec.key).use { input ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(8192)
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            digest.update(buffer, 0, size)
                        }
                        digest.digest().joinToString("") { "%02x".format(it) }
                    }
                    expected != actual
                }) emptyMap()
            else repair.getAsJsonObject("surfaces").entrySet().associate { it.key to it.value.asString }
        }.getOrElse { emptyMap() }
    }

    fun loadLouds(key: DictionaryFileKey): LOUDS {
        compactBundledDictionary(key)?.tangoTrie?.let { return it }
        return loadWithBundledFallback(key, { bundledCompactDictionary(key)?.tangoTrie }) { input ->
            openZipAwareObjectInputStream(input, key.name).use {
                LOUDS().readExternalNotCompress(it)
            }
        }
    }

    fun loadLoudsWithTermId(key: DictionaryFileKey): LOUDSWithTermId {
        compactBundledDictionary(key)?.yomiTrie?.let { return it }
        return loadWithBundledFallback(key, { bundledCompactDictionary(key)?.yomiTrie }) { input ->
            openZipAwareObjectInputStream(input, key.name).use {
                LOUDSWithTermId().readExternalNotCompress(it)
            }
        }
    }

    fun loadTokenArray(key: DictionaryFileKey): TokenArray {
        compactBundledDictionary(key)?.tokenArray?.let { return it }
        val (tokenArray, needsPosTable) = loadWithBundledFallback(
            key,
            { bundledCompactDictionary(key)?.tokenArray?.let { it to false } },
        ) { input ->
            TokenArray().also { tokenArray ->
                openZipAwareObjectInputStream(input, key.name).use(tokenArray::readExternal)
            } to true
        }
        if (needsPosTable) readPosTableInto(tokenArray)
        return tokenArray
    }

    internal fun loadBundledSystemTokenArray(): TokenArray? =
        bundledCompactDictionary(DictionaryFileKey.SYSTEM_TOKEN)?.tokenArray

    internal fun loadBundledCompactTokenArray(key: DictionaryFileKey): TokenArray? =
        bundledCompactDictionary(key)?.tokenArray

    internal fun loadBundledPosTable(): Pair<ShortArray, ShortArray>? =
        compactBundledSystemDictionary()?.let {
            it.sharedLeftIds to it.sharedRightIds
        }

    internal fun loadBundledConnectionMatrixSize(): Int? =
        runCatching {
            resolver.openBundledAsset(COMPACT_CONNECTION_MATRIX_ASSET).use { data ->
                resolver.openBundledAsset(COMPACT_CONNECTION_MATRIX_INDEX_ASSET).use { index ->
                    ConnectionMatrix.fromCompactInputStreams(data, index).matrixSize
                }
            }
        }.getOrNull()

    fun loadSystemYomiLbsIndex(yomiTrie: LOUDSWithTermId): SuccinctBitVector =
        loadYomiLbsIndex(DictionaryFileKey.SYSTEM_YOMI, yomiTrie)

    fun loadSystemYomiLeafIndex(yomiTrie: LOUDSWithTermId): SuccinctBitVector =
        loadYomiLeafIndex(DictionaryFileKey.SYSTEM_YOMI, yomiTrie)

    fun loadSystemTokenIndex(tokenArray: TokenArray): SuccinctBitVector =
        loadTokenIndex(DictionaryFileKey.SYSTEM_TOKEN, tokenArray)

    fun loadSystemTangoLbsIndex(tangoTrie: LOUDS): SuccinctBitVector =
        loadTangoLbsIndex(DictionaryFileKey.SYSTEM_TANGO, tangoTrie)

    fun loadYomiLbsIndex(key: DictionaryFileKey, yomiTrie: LOUDSWithTermId): SuccinctBitVector =
        compactBundledDictionary(key)?.yomiLbsIndex ?: SuccinctBitVector(yomiTrie.LBS)

    fun loadYomiLeafIndex(key: DictionaryFileKey, yomiTrie: LOUDSWithTermId): SuccinctBitVector =
        compactBundledDictionary(key)?.yomiLeafIndex ?: SuccinctBitVector(yomiTrie.isLeaf)

    fun loadTokenIndex(key: DictionaryFileKey, tokenArray: TokenArray): SuccinctBitVector =
        compactBundledDictionary(key)?.tokenIndex ?: SuccinctBitVector(tokenArray.bitvector)

    fun loadTangoLbsIndex(key: DictionaryFileKey, tangoTrie: LOUDS): SuccinctBitVector =
        compactBundledDictionary(key)?.tangoLbsIndex ?: SuccinctBitVector(tangoTrie.LBS)

    fun readPosTableInto(tokenArray: TokenArray) {
        val posTable = loadPosTable()
        tokenArray.setPOSTable(posTable.leftIds, posTable.rightIds)
    }

    fun loadConnectionIds(key: DictionaryFileKey = DictionaryFileKey.CONNECTION_ID): ShortArray =
        loadWithBundledFallback(key) { input ->
            openZipAwareRaw(input, key.name) { raw, byteSize ->
                raw.use {
                    ConnectionIdBuilder().readShortArrayFromBytes(
                        inputStream = it,
                        expectedByteSize = byteSize,
                    )
                }
            }
        }

    fun loadConnectionMatrix(key: DictionaryFileKey = DictionaryFileKey.CONNECTION_ID): ConnectionMatrix.CostTable {
        val revision = store.currentRevision
        connectionMatrixCache
            ?.takeIf { it.revision == revision && it.key == key }
            ?.let { return it.costTable }

        return synchronized(connectionMatrixLock) {
            connectionMatrixCache
                ?.takeIf { it.revision == revision && it.key == key }
                ?.costTable
                ?: createConnectionMatrix(key)
                    .also { connectionMatrixCache = ConnectionMatrixCache(revision, key, it) }
        }
    }

    fun openIdDefReader(key: DictionaryFileKey = DictionaryFileKey.ID_DEF): BufferedReader {
        val bytes = loadWithBundledFallback(key) { input ->
            openZipAwareRawInputStream(input, key.name).use { it.readBytes() }
        }
        return BufferedReader(InputStreamReader(ByteArrayInputStream(bytes), Charsets.UTF_8))
    }

    fun loadEnglishReading(key: DictionaryFileKey): EnglishReadingTrie =
        compactBundledEnglishDictionaryIfActive()?.readingTrie ?: loadWithBundledFallback(
            key,
            bundledValue = ::readBundledEnglishReading,
            loader = ::readEnglishReading,
        )

    fun loadEnglishWord(key: DictionaryFileKey): EnglishWordTrie =
        compactBundledEnglishDictionaryIfActive()?.wordTrie ?: loadWithBundledFallback(
            key,
            bundledValue = ::readBundledEnglishWord,
            loader = ::readEnglishWord,
        )

    fun loadEnglishToken(key: DictionaryFileKey): EnglishTokenArray =
        compactBundledEnglishDictionaryIfActive()?.tokenArray ?: loadWithBundledFallback(
            key,
            bundledValue = ::readBundledEnglishToken,
            loader = ::readEnglishToken,
        )

    private fun readBundledEnglishReading(): EnglishReadingTrie =
        resolver.readBundledAssetBuffer(ENGLISH_READING_ASSET) { buffer ->
            BundledEnglishDictionaryReader.readReading(buffer, validateLabelIndices = false)
        }

    private fun readBundledEnglishWord(): EnglishWordTrie =
        resolver.readBundledAssetBuffer(ENGLISH_WORD_ASSET) { buffer ->
            BundledEnglishDictionaryReader.readWord(buffer, validateLabelIndices = false)
        }

    private fun readBundledEnglishToken(): EnglishTokenArray =
        resolver.readBundledAssetBuffer(ENGLISH_TOKEN_ASSET, BundledEnglishDictionaryReader::readToken)

    private fun readEnglishReading(input: InputStream): EnglishReadingTrie =
        openZipAwareObjectInputStream(input, DictionaryFileKey.ENGLISH_READING.name).use {
            EnglishReadingTrie().readExternalNotCompress(it)
        }

    private fun readEnglishWord(input: InputStream): EnglishWordTrie =
        openZipAwareObjectInputStream(input, DictionaryFileKey.ENGLISH_WORD.name).use {
            EnglishWordTrie().readExternalNotCompress(it)
        }

    private fun readEnglishToken(input: InputStream): EnglishTokenArray =
        openZipAwareObjectInputStream(input, DictionaryFileKey.ENGLISH_TOKEN.name).use {
            EnglishTokenArray().readExternal(it)
        }

    fun loadEnglishReadingLbsIndex(
        trie: EnglishReadingTrie,
    ): SuccinctBitVector =
        compactBundledEnglishDictionaryIfActive()?.readingLbsIndex ?: SuccinctBitVector(trie.LBS)

    fun loadEnglishReadingLeafIndex(
        trie: EnglishReadingTrie,
    ): SuccinctBitVector =
        compactBundledEnglishDictionaryIfActive()?.readingLeafIndex ?: SuccinctBitVector(trie.isLeaf)

    fun loadEnglishWordLbsIndex(
        trie: EnglishWordTrie,
    ): SuccinctBitVector =
        compactBundledEnglishDictionaryIfActive()?.wordLbsIndex ?: SuccinctBitVector(trie.LBS)

    fun loadEnglishTokenIndex(
        tokenArray: EnglishTokenArray,
    ): SuccinctBitVector =
        compactBundledEnglishDictionaryIfActive()?.tokenIndex ?: SuccinctBitVector(tokenArray.bitvector)

    private fun <T> loadWithBundledFallback(
        key: DictionaryFileKey,
        bundledValue: () -> T? = { null },
        loader: (InputStream) -> T,
    ): T {
        val shouldUseOverride = resolver.shouldUseOverride(key)
        if (shouldUseOverride) {
            runCatching {
                resolver.openOverrideForKey(key).use(loader)
            }.onSuccess { return it }
                .onFailure { error ->
                    Timber.w(error, "External dictionary override failed for %s. Falling back to bundled asset.", key)
                    if (browsingOnly) throw error
                    store.markInvalid(key, error.message ?: error::class.java.simpleName)
                }
        }
        return bundledValue() ?: resolver.openBundledForKey(key).use(loader)
    }

    private fun loadPosTable(): PosTableCache {
        val revision = store.currentRevision
        posTableCache
            ?.takeIf { it.revision == revision }
            ?.let { return it }

        return synchronized(posTableLock) {
            posTableCache
                ?.takeIf { it.revision == revision }
                ?: loadWithBundledFallback(
                    DictionaryFileKey.POS_TABLE,
                    bundledValue = {
                        loadBundledPosTable()?.let { (leftIds, rightIds) ->
                            PosTableCache(
                                revision = revision,
                                leftIds = leftIds,
                                rightIds = rightIds,
                            )
                        }
                    },
                ) { input ->
                    openZipAwareObjectInputStream(input, DictionaryFileKey.POS_TABLE.name).use { objectInput ->
                        PosTableCache(
                            revision = revision,
                            leftIds = objectInput.readObject() as ShortArray,
                            rightIds = objectInput.readObject() as ShortArray,
                        )
                    }
                }.also { posTableCache = it }
        }
    }

    private data class PosTableCache(
        val revision: Long,
        val leftIds: ShortArray,
        val rightIds: ShortArray,
    )

    private fun createConnectionMatrix(key: DictionaryFileKey): ConnectionMatrix.CostTable {
        if (key == DictionaryFileKey.CONNECTION_ID && !resolver.shouldUseOverride(key)) {
            runCatching {
                resolver.openBundledAsset(COMPACT_CONNECTION_MATRIX_ASSET).use { data ->
                    resolver.openBundledAsset(COMPACT_CONNECTION_MATRIX_INDEX_ASSET).use { index ->
                        ConnectionMatrix.fromCompactInputStreams(data, index)
                    }
                }
            }.onSuccess { return it }
                .onFailure { error ->
                    Timber.w(
                        error,
                        "Exact compact connection matrix is unavailable. Falling back to dense matrix.",
                    )
                }
        }
        return ConnectionMatrix.fromShortArray(loadConnectionIds(key))
    }

    private fun compactBundledSystemDictionary(): CompactSystemDictionary? {
        if (compactSystemDictionaryLoadAttempted) return compactSystemDictionaryCache
        return synchronized(compactSystemLock) {
            if (compactSystemDictionaryLoadAttempted) return@synchronized compactSystemDictionaryCache
            val loaded = runCatching {
                resolver.readBundledAssetBuffer(
                    COMPACT_SYSTEM_DICTIONARY_ASSET,
                    CompactSystemDictionaryReader::read,
                )
            }.onFailure { error ->
                Timber.w(
                    error,
                    "Compact system dictionary is unavailable. Falling back to serialized assets.",
                )
            }.getOrNull()
            compactSystemDictionaryCache = loaded
            compactSystemDictionaryLoadAttempted = true
            loaded
        }
    }

    fun loadCompactBundledSystemTriple(): CompactDictionaryTriple? {
        if (resolver.shouldUseOverride(DictionaryFileKey.SYSTEM_TANGO) ||
            resolver.shouldUseOverride(DictionaryFileKey.SYSTEM_YOMI) ||
            resolver.shouldUseOverride(DictionaryFileKey.SYSTEM_TOKEN)
        ) {
            return null
        }
        return loadBundledSystemTripleForReadingEstimation()
    }

    /**
     * Loads the bundled compact `SYSTEM` triple for reverse reading estimation even when an
     * external system dictionary override is active, because `system_reverse.kdr1` is paired with
     * the bundled `system.compact.kdict`.
     */
    fun loadBundledSystemTripleForReadingEstimation(): CompactDictionaryTriple? =
        compactBundledSystemDictionary()?.get(CompactDictionaryKind.SYSTEM)

    fun loadBundledSingleKanjiTripleForReadingEstimation(): CompactDictionaryTriple? =
        compactBundledSystemDictionary()?.get(CompactDictionaryKind.SINGLE_KANJI)

    fun loadCompactReverseSystemIndex(): ReverseDictionaryIndex? {
        if (resolver.shouldUseOverride(DictionaryFileKey.SYSTEM_TANGO) ||
            resolver.shouldUseOverride(DictionaryFileKey.SYSTEM_YOMI) ||
            resolver.shouldUseOverride(DictionaryFileKey.SYSTEM_TOKEN)
        ) {
            return null
        }
        return loadBundledReverseSystemIndexForReadingEstimation()
    }

    fun loadBundledReverseSystemIndexForReadingEstimation(): ReverseDictionaryIndex? {
        if (compactReverseSystemIndexLoadAttempted) return compactReverseSystemIndexCache
        return synchronized(compactReverseSystemLock) {
            if (compactReverseSystemIndexLoadAttempted) return@synchronized compactReverseSystemIndexCache
            val loaded = runCatching {
                resolver.readBundledAssetBuffer(
                    ReverseDictionaryIndex.ASSET_PATH,
                    ReverseDictionaryIndexReader::read,
                )
            }.onFailure { error ->
                Timber.w(
                    error,
                    "Compact reverse system index is unavailable. Falling back to N-best voice candidates.",
                )
            }.getOrNull()
            compactReverseSystemIndexCache = loaded
            compactReverseSystemIndexLoadAttempted = true
            loaded
        }
    }

    private fun compactBundledClassifiedDictionary(): CompactClassifiedDictionary? {
        val posTable = loadPosTable()
        val cached = compactClassifiedCache
        if (cached != null &&
            cached.leftIds === posTable.leftIds &&
            cached.rightIds === posTable.rightIds
        ) {
            return cached.dictionary
        }
        return synchronized(compactClassifiedLock) {
            val current = compactClassifiedCache
            if (current != null &&
                current.leftIds === posTable.leftIds &&
                current.rightIds === posTable.rightIds
            ) {
                return@synchronized current.dictionary
            }
            val buffer = if (compactClassifiedBufferLoadAttempted) {
                compactClassifiedBufferCache
            } else {
                val loadedBuffer = runCatching {
                    resolver.readBundledAssetBuffer(COMPACT_CLASSIFIED_DICTIONARY_ASSET) { it }
                }.onFailure { error ->
                    Timber.w(
                        error,
                        "Compact classified dictionary is unavailable. Falling back to serialized assets.",
                    )
                }.getOrNull()
                compactClassifiedBufferCache = loadedBuffer
                compactClassifiedBufferLoadAttempted = true
                loadedBuffer
            } ?: return@synchronized null

            val dictionary = runCatching {
                CompactClassifiedDictionaryReader.read(
                    source = buffer,
                    sharedLeftIds = posTable.leftIds,
                    sharedRightIds = posTable.rightIds,
                )
            }.onFailure { error ->
                Timber.w(
                    error,
                    "Compact classified dictionary failed to bind POS table. Falling back to serialized assets.",
                )
            }.getOrNull() ?: return@synchronized null

            compactClassifiedCache = CompactClassifiedCache(
                leftIds = posTable.leftIds,
                rightIds = posTable.rightIds,
                dictionary = dictionary,
            )
            dictionary
        }
    }

    internal fun hasActiveBundledCoreCategory(): Boolean =
        CORE_COMPACT_CATEGORIES.any { category ->
            !resolver.shouldUseOverrideCategory(category) &&
                (!category.isDisableableBundledDictionary() || resolver.isOptionalBundledEnabled(category))
        }

    internal fun hasEnabledOptionalBundledCategories(): Boolean =
        ClassifiedDictionaries.categories.any { category ->
            resolveCategoryLoadState(category) == DictionaryCategoryLoadState.Bundled
        }

    internal fun isBundledClassifiedCacheReadyForFastMmap(): Boolean =
        !hasEnabledOptionalBundledCategories() ||
            resolver.isBundledAssetReadyForFastMmap(COMPACT_CLASSIFIED_DICTIONARY_ASSET)

    internal fun openBundledSystemMmapDescriptor(): DictionarySourceResolver.MappedAssetDescriptor? =
        resolver.openBundledAssetMmapDescriptor(COMPACT_SYSTEM_DICTIONARY_ASSET)

    internal fun openBundledClassifiedMmapDescriptor(
        requireFastMmapReady: Boolean = false,
    ): DictionarySourceResolver.MappedAssetDescriptor? {
        if (requireFastMmapReady && !isBundledClassifiedCacheReadyForFastMmap()) return null
        return resolver.openBundledAssetMmapDescriptor(COMPACT_CLASSIFIED_DICTIONARY_ASSET)
    }

    internal fun shouldUseOverrideCategory(category: DictionaryCategory): Boolean =
        resolver.shouldUseOverrideCategory(category)

    internal fun loadCustomPosTableOverrideOrNull(): Pair<ShortArray, ShortArray>? {
        if (!resolver.shouldUseOverride(DictionaryFileKey.POS_TABLE)) return null
        val pt = loadPosTable()
        return pt.leftIds to pt.rightIds
    }

    internal fun releaseClassifiedCache() {
        synchronized(compactClassifiedLock) {
            compactClassifiedCache = null
            compactClassifiedBufferCache = null
            compactClassifiedBufferLoadAttempted = false
        }
    }

    internal suspend fun prepareBundledClassifiedCache(): Boolean {
        if (!hasEnabledOptionalBundledCategories()) return false
        resolver.prepareBundledAssetCache(listOf(COMPACT_CLASSIFIED_DICTIONARY_ASSET))
        return true
    }

    internal suspend fun prepareBundledCoreCache(): Boolean {
        if (!hasActiveBundledCoreCategory()) return false
        resolver.prepareBundledAssetCache(
            listOf(
                COMPACT_SYSTEM_DICTIONARY_ASSET,
                ReverseDictionaryIndex.ASSET_PATH,
            ),
        )
        return true
    }

    internal suspend fun prewarmJapaneseCoreInputs(
        context: Context,
        systemNgramEnabled: Boolean,
    ) {
        val bundledSystemActive =
            resolveCategoryLoadState(DictionaryCategory.SYSTEM) == DictionaryCategoryLoadState.Bundled
        val bundledCorePackActive = hasActiveBundledCoreCategory()
        coroutineScope {
            if (bundledCorePackActive) {
                launch(Dispatchers.IO) {
                    compactBundledSystemDictionary()
                }
            }
            launch(Dispatchers.IO) {
                loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
                SystemNgramRuntime.initialize(context, systemNgramEnabled)
                if (bundledSystemActive) {
                    loadBundledMozcSegmenter()
                    loadBundledMozcNodeAttributeTable()
                    loadBundledPosClassTable()
                }
            }
        }
    }

    internal fun loadBundledMozcSegmenter(): MozcSegmenter? {
        if (mozcSegmenterLoadAttempted) return mozcSegmenterCache
        return synchronized(mozcSegmenterLock) {
            if (mozcSegmenterLoadAttempted) return@synchronized mozcSegmenterCache
            val loaded = runCatching {
                resolver.openBundledAsset(MOZC_SEGMENTER_ASSET).use { input ->
                    MozcSegmenter(MozcSegmenterDataReader().read(input))
                }
            }.onFailure {
                Timber.w(it, "Mozc segmenter asset is unavailable. Falling back to legacy conversion path.")
            }.getOrNull()
            mozcSegmenterCache = loaded
            mozcSegmenterLoadAttempted = true
            loaded
        }
    }

    internal fun loadBundledMozcNodeAttributeTable(): MozcNodeAttributeTable? {
        if (mozcNodeAttributeTableLoadAttempted) return mozcNodeAttributeTableCache
        return synchronized(mozcNodeAttributeTableLock) {
            if (mozcNodeAttributeTableLoadAttempted) return@synchronized mozcNodeAttributeTableCache
            val loaded = runCatching {
                resolver.openBundledAsset(MOZC_NODE_ATTRIBUTE_ASSET).use { input ->
                    MozcNodeAttributeTableReader().read(input)
                }
            }.onFailure {
                Timber.w(it, "Mozc node attribute asset is unavailable. Falling back to legacy conversion path.")
            }.getOrNull()
            mozcNodeAttributeTableCache = loaded
            mozcNodeAttributeTableLoadAttempted = true
            loaded
        }
    }

    internal fun loadBundledPosClassTable(): PosClassTable? {
        if (mozcPosClassTableLoadAttempted) return mozcPosClassTableCache
        return synchronized(mozcPosClassTableLock) {
            if (mozcPosClassTableLoadAttempted) return@synchronized mozcPosClassTableCache
            val loaded = runCatching {
                resolver.openBundledAsset(MOZC_POS_CLASS_TABLE_ASSET).use { input ->
                    PosClassTableReader().read(input)
                }
            }.onFailure {
                Timber.w(it, "POS class table asset is unavailable. Falling back to POS-agnostic filtering.")
            }.getOrNull()
            mozcPosClassTableCache = loaded
            mozcPosClassTableLoadAttempted = true
            loaded
        }
    }

    internal suspend fun prepareBundledEnglishCache(): Boolean {
        if (resolver.shouldUseOverrideCategory(DictionaryCategory.ENGLISH)) return false
        resolver.prepareBundledAssetCache(ENGLISH_CACHE_ASSETS)
        return true
    }

    internal fun loadBundledEnglishForEngine(): CompactEnglishDictionary? =
        compactBundledEnglishDictionaryIfActive()

    internal fun loadBundledEnglishGrammar(): GrammarRoles? =
        runCatching {
            resolver.readBundledAssetBuffer(ENGLISH_GRAMMAR_ASSET, RuntimeGrammarRoles::readBundled)
        }.onFailure { error ->
            Timber.w(error, "Bundled English grammar is unavailable")
        }.getOrNull()

    private fun compactBundledEnglishDictionaryIfActive(): CompactEnglishDictionary? {
        if (resolver.shouldUseOverrideCategory(DictionaryCategory.ENGLISH)) return null
        if (compactEnglishDictionaryLoadAttempted) return compactEnglishDictionaryCache
        return synchronized(compactEnglishLock) {
            if (compactEnglishDictionaryLoadAttempted) return@synchronized compactEnglishDictionaryCache
            val loaded = runCatching {
                loadBundledEnglishParallel()
            }.onFailure { error ->
                Timber.w(
                    error,
                    "English lookup index is unavailable. Falling back to the unindexed dictionary.",
                )
            }.getOrNull()
            compactEnglishDictionaryCache = loaded
            compactEnglishDictionaryLoadAttempted = true
            loaded
        }
    }

    private fun loadBundledEnglishParallel(): CompactEnglishDictionary = runBlocking {
        val readingDeferred = async(Dispatchers.IO) { readBundledEnglishReading() }
        val wordDeferred = async(Dispatchers.IO) { readBundledEnglishWord() }
        val tokenDeferred = async(Dispatchers.IO) { readBundledEnglishToken() }
        val indexBufferDeferred = async(Dispatchers.IO) {
            resolver.readBundledAssetBuffer(ENGLISH_LOOKUP_INDEX_ASSET) { it }
        }
        val reading = readingDeferred.await()
        val word = wordDeferred.await()
        val token = tokenDeferred.await()
        val indexBuffer = indexBufferDeferred.await()
        BundledEnglishDictionaryReader.readIndex(indexBuffer, reading, word, token)
    }

    private fun compactKindForCategory(category: DictionaryCategory): CompactDictionaryKind? =
        when (category) {
            DictionaryCategory.SYSTEM -> CompactDictionaryKind.SYSTEM
            DictionaryCategory.SINGLE_KANJI -> CompactDictionaryKind.SINGLE_KANJI
            DictionaryCategory.EMOJI -> CompactDictionaryKind.EMOJI
            DictionaryCategory.EMOTICON -> CompactDictionaryKind.EMOTICON
            DictionaryCategory.SYMBOL -> CompactDictionaryKind.SYMBOL
            DictionaryCategory.READING_CORRECTION -> CompactDictionaryKind.READING_CORRECTION
            DictionaryCategory.KOTOWAZA -> CompactDictionaryKind.KOTOWAZA
            DictionaryCategory.ENGLISH_READING -> CompactDictionaryKind.ENGLISH_READING
            else -> null
        }

    private fun classifiedIdForCategory(category: DictionaryCategory): String? =
        ClassifiedDictionaries.find(category)?.id

    private fun bundledCompactDictionary(key: DictionaryFileKey): CompactDictionaryTriple? {
        val category = DictionaryFileSpecs.get(key).category
        val kind = compactKindForCategory(category)
        if (kind != null) {
            val dict = compactBundledSystemDictionary() ?: return null
            val triple = if (resolver.shouldUseOverride(DictionaryFileKey.POS_TABLE)) {
                val posTable = loadPosTable()
                dict.get(kind, posTable.leftIds, posTable.rightIds)
            } else {
                dict.get(kind)
            }
            if (kind == CompactDictionaryKind.SYSTEM &&
                triple.tokenArray.leftIds === dict.sharedLeftIds &&
                triple.tokenArray.rightIds === dict.sharedRightIds
            ) {
                registerNativeSystemMmapOpener(triple)
            }
            return triple
        }
        val classifiedId = classifiedIdForCategory(category) ?: return null
        return compactBundledClassifiedDictionary()?.get(classifiedId)
    }

    private fun compactBundledDictionary(key: DictionaryFileKey): CompactDictionaryTriple? {
        val category = DictionaryFileSpecs.get(key).category
        val kind = compactKindForCategory(category)
        if (kind != null) {
            if (resolver.shouldUseOverrideCategory(category)) return null
            val dict = compactBundledSystemDictionary() ?: return null
            val triple = if (resolver.shouldUseOverride(DictionaryFileKey.POS_TABLE)) {
                val posTable = loadPosTable()
                dict.get(kind, posTable.leftIds, posTable.rightIds)
            } else {
                dict.get(kind)
            }
            if (kind == CompactDictionaryKind.SYSTEM &&
                triple.tokenArray.leftIds === dict.sharedLeftIds &&
                triple.tokenArray.rightIds === dict.sharedRightIds
            ) {
                registerNativeSystemMmapOpener(triple)
            }
            return triple
        }
        val classifiedId = classifiedIdForCategory(category) ?: return null
        if (resolver.shouldUseOverrideCategory(category)) return null
        return compactBundledClassifiedDictionary()?.get(classifiedId)
    }

    private fun registerNativeSystemMmapOpener(triple: CompactDictionaryTriple) {
        ConverterNativeBridge.registerBundledSystemMmapOpener(
            triple.yomiTrie,
            buildSystemMmapOpener(resolver),
        )
    }

    private data class CompactClassifiedCache(
        val leftIds: ShortArray,
        val rightIds: ShortArray,
        val dictionary: CompactClassifiedDictionary,
    )

    private data class ConnectionMatrixCache(
        val revision: Long,
        val key: DictionaryFileKey,
        val costTable: ConnectionMatrix.CostTable,
    )

    companion object {
        private const val COMPACT_CONNECTION_MATRIX_ASSET = "connection/connection.compact"
        private const val COMPACT_CONNECTION_MATRIX_INDEX_ASSET =
            "connection/connection.compact.index"
        private const val COMPACT_SYSTEM_DICTIONARY_ASSET = "system/system.compact.kdict"
        private const val COMPACT_CLASSIFIED_DICTIONARY_ASSET = "categories/classified.compact.kdict"
        private const val MOZC_SEGMENTER_ASSET = "mozc/segmenter.dat"
        private const val MOZC_NODE_ATTRIBUTE_ASSET = "mozc/node_attribute_by_lid.dat"
        private const val MOZC_POS_CLASS_TABLE_ASSET = "mozc/pos_class_table.dat"
        private const val ENGLISH_LOOKUP_INDEX_ASSET = "english/english.lookup.index"
        private const val ENGLISH_READING_ASSET = "english/reading.compact"
        private const val ENGLISH_WORD_ASSET = "english/word.compact"
        private const val ENGLISH_TOKEN_ASSET = "english/token.compact"
        private const val ENGLISH_GRAMMAR_ASSET = "english/grammar/categories.erol"
        private val CORE_COMPACT_CATEGORIES = listOf(
            DictionaryCategory.SYSTEM,
            DictionaryCategory.SINGLE_KANJI,
            DictionaryCategory.EMOJI,
            DictionaryCategory.EMOTICON,
            DictionaryCategory.SYMBOL,
            DictionaryCategory.READING_CORRECTION,
            DictionaryCategory.KOTOWAZA,
            DictionaryCategory.ENGLISH_READING,
        )
        private val ENGLISH_CACHE_ASSETS = listOf(
            ENGLISH_LOOKUP_INDEX_ASSET, ENGLISH_READING_ASSET, ENGLISH_WORD_ASSET,
            ENGLISH_TOKEN_ASSET, ENGLISH_GRAMMAR_ASSET,
        )
        private val ZIP_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

        private fun buildSystemMmapOpener(resolver: DictionarySourceResolver): () -> Long = {
            resolver.openBundledAssetMmapDescriptor(COMPACT_SYSTEM_DICTIONARY_ASSET)?.use { desc ->
                ConverterNativeBridge.nativeOpenMappedSystemDictionary(
                    fd = desc.fd,
                    offset = desc.offset,
                    length = desc.length,
                )
            } ?: 0L
        }

        fun openZipAwareObject(input: InputStream, debugName: String): ObjectInputStream =
            ObjectInputStream(BufferedInputStream(openZipAwareRaw(input, debugName)))

        fun openZipAwareText(input: InputStream, debugName: String): BufferedReader =
            BufferedReader(InputStreamReader(openZipAwareRaw(input, debugName), Charsets.UTF_8))

        fun openZipAwareRaw(input: InputStream, debugName: String): InputStream {
            return openZipAwareRaw(input, debugName) { raw, _ -> raw }
        }

        fun <T> openZipAwareRaw(
            input: InputStream,
            debugName: String,
            block: (InputStream, Long?) -> T,
        ): T {
            val rawByteSize = input.rawByteSizeOrNull()
            val buffered = if (input.markSupported()) input else BufferedInputStream(input)
            buffered.mark(ZIP_SIGNATURE.size)
            val header = ByteArray(ZIP_SIGNATURE.size)
            val read = buffered.read(header)
            buffered.reset()
            if (read == ZIP_SIGNATURE.size && header.contentEquals(ZIP_SIGNATURE)) {
                val zipInputStream = ZipInputStream(buffered)
                var entry = zipInputStream.nextEntry
                while (entry != null && entry.isDirectory) {
                    entry = zipInputStream.nextEntry
                }
                require(entry != null) { "No readable entry found in $debugName" }
                return block(zipInputStream, entry.size.takeIf { it >= 0L })
            }
            return block(buffered, rawByteSize)
        }

        private fun InputStream.rawByteSizeOrNull(): Long? {
            val fileInputStream = this as? FileInputStream ?: return null
            return runCatching {
                fileInputStream.channel.size() - fileInputStream.channel.position()
            }.getOrNull()?.takeIf { it >= 0L }
        }
    }
}
