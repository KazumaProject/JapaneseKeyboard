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
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactEnglishDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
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

    @Volatile
    private var posTableCache: PosTableCache? = null

    @Volatile
    private var connectionMatrixCache: ConnectionMatrixCache? = null

    @Volatile
    private var compactSystemDictionaryCache: CompactSystemDictionary? = null

    @Volatile
    private var compactSystemDictionaryLoadAttempted = false

    @Volatile
    private var compactEnglishDictionaryCache: CompactEnglishDictionary? = null

    @Volatile
    private var compactEnglishDictionaryLoadAttempted = false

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

        return synchronized(this) {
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
        resolver.readBundledAssetBuffer(ENGLISH_READING_ASSET, BundledEnglishDictionaryReader::readReading)

    private fun readBundledEnglishWord(): EnglishWordTrie =
        resolver.readBundledAssetBuffer(ENGLISH_WORD_ASSET, BundledEnglishDictionaryReader::readWord)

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

        return synchronized(this) {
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
        compactSystemDictionaryCache?.let { return it }
        if (compactSystemDictionaryLoadAttempted) return null
        return synchronized(this) {
            compactSystemDictionaryCache?.let { return@synchronized it }
            if (compactSystemDictionaryLoadAttempted) return@synchronized null
            compactSystemDictionaryLoadAttempted = true
            runCatching {
                resolver.readBundledAssetBuffer(COMPACT_SYSTEM_DICTIONARY_ASSET,
                    CompactSystemDictionaryReader::read,
                )
            }.onFailure { error ->
                Timber.w(
                    error,
                    "Compact system dictionary is unavailable. Falling back to serialized assets.",
                )
            }.getOrNull()?.also { compactSystemDictionaryCache = it }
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
        compactEnglishDictionaryCache?.let { return it }
        if (compactEnglishDictionaryLoadAttempted) return null
        return synchronized(this) {
            compactEnglishDictionaryCache?.let { return@synchronized it }
            if (compactEnglishDictionaryLoadAttempted) return@synchronized null
            val loaded = runCatching {
                resolver.readBundledAssetBuffer(ENGLISH_LOOKUP_INDEX_ASSET) { index ->
                    val reading = readBundledEnglishReading()
                    val word = readBundledEnglishWord()
                    val token = readBundledEnglishToken()
                    BundledEnglishDictionaryReader.readIndex(index, reading, word, token)
                }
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

    private fun compactKindForCategory(category: DictionaryCategory): CompactDictionaryKind? =
        when (category) {
            DictionaryCategory.SYSTEM -> CompactDictionaryKind.SYSTEM
            DictionaryCategory.SINGLE_KANJI -> CompactDictionaryKind.SINGLE_KANJI
            DictionaryCategory.EMOJI -> CompactDictionaryKind.EMOJI
            DictionaryCategory.EMOTICON -> CompactDictionaryKind.EMOTICON
            DictionaryCategory.SYMBOL -> CompactDictionaryKind.SYMBOL
            DictionaryCategory.READING_CORRECTION -> CompactDictionaryKind.READING_CORRECTION
            DictionaryCategory.KOTOWAZA -> CompactDictionaryKind.KOTOWAZA
            else -> null
        }

    private fun bundledCompactDictionary(key: DictionaryFileKey): CompactDictionaryTriple? {
        val kind = compactKindForCategory(DictionaryFileSpecs.get(key).category) ?: return null
        val triple = compactBundledSystemDictionary()?.get(kind) ?: return null
        if (kind == CompactDictionaryKind.SYSTEM) {
            registerNativeSystemMmapOpener(triple)
        }
        return triple
    }

    private fun compactBundledDictionary(key: DictionaryFileKey): CompactDictionaryTriple? {
        val category = DictionaryFileSpecs.get(key).category
        val kind = compactKindForCategory(category) ?: return null
        if (resolver.shouldUseOverrideCategory(category)) return null
        val triple = compactBundledSystemDictionary()?.get(kind) ?: return null
        if (kind == CompactDictionaryKind.SYSTEM) {
            registerNativeSystemMmapOpener(triple)
        }
        return triple
    }

    private fun registerNativeSystemMmapOpener(triple: CompactDictionaryTriple) {
        ConverterNativeBridge.registerBundledSystemMmapOpener(triple.yomiTrie) {
            resolver.openBundledAssetMmapDescriptor(COMPACT_SYSTEM_DICTIONARY_ASSET)?.use { desc ->
                ConverterNativeBridge.nativeOpenMappedSystemDictionary(
                    fd = desc.fd,
                    offset = desc.offset,
                    length = desc.length,
                )
            } ?: 0L
        }
    }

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
        private const val ENGLISH_LOOKUP_INDEX_ASSET = "english/english.lookup.index"
        private const val ENGLISH_READING_ASSET = "english/reading.compact"
        private const val ENGLISH_WORD_ASSET = "english/word.compact"
        private const val ENGLISH_TOKEN_ASSET = "english/token.compact"
        private const val ENGLISH_GRAMMAR_ASSET = "english/grammar/categories.erol"
        private val ENGLISH_CACHE_ASSETS = listOf(
            ENGLISH_LOOKUP_INDEX_ASSET, ENGLISH_READING_ASSET, ENGLISH_WORD_ASSET,
            ENGLISH_TOKEN_ASSET, ENGLISH_GRAMMAR_ASSET,
        )
        private val ZIP_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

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
