package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryKind
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTableReader
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChunkLatticeAdaptiveTest {

    @After
    fun restoreFlags() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.disableResidentSessionForTest = false
    }

    @Test
    fun maxChunksScalesAdaptivelyAndPreservesShortSentenceCap() {
        assertEquals(3, ChunkLatticeExtractor.maxChunksForLength(8))
        assertEquals(3, ChunkLatticeExtractor.maxChunksForLength(15))
        assertEquals(3, ChunkLatticeExtractor.maxChunksForLength(18))
        assertEquals(4, ChunkLatticeExtractor.maxChunksForLength(22))
        assertEquals(4, ChunkLatticeExtractor.maxChunksForLength(28))
        assertEquals(5, ChunkLatticeExtractor.maxChunksForLength(42))
        assertEquals(5, ChunkLatticeExtractor.maxChunksForLength(44))
        assertEquals(6, ChunkLatticeExtractor.maxChunksForLength(50))
        assertEquals(6, ChunkLatticeExtractor.maxChunksForLength(60))
        assertEquals(6, ChunkLatticeExtractor.maxChunksForLength(85))
        assertEquals(6, ChunkLatticeExtractor.maxChunksForLength(117))
    }

    @Test
    fun punctuationBoundariesSplitCleanly() {
        fun node(tango: String, sPos: Int, len: Int) = Node(
            l = 1851,
            r = 1851,
            score = 3000,
            f = 3000,
            g = 3000,
            tango = tango,
            yomiUsed = tango,
            len = len.toShort(),
            sPos = sPos,
        )
        val nodes = listOf(
            node(tango = "きょうは", sPos = 0, len = 4),
            node(tango = "、", sPos = 4, len = 1),
            node(tango = "あめが", sPos = 5, len = 3),
            node(tango = "ふっている", sPos = 8, len = 5),
            node(tango = "。", sPos = 13, len = 1),
            node(tango = "なので", sPos = 14, len = 3),
            node(tango = "いえにいる", sPos = 17, len = 5),
        )
        val cuts = ChunkLatticeExtractor.computeChunkBoundaries(nodes, 22)
        assertTrue("Expected cut right after comma (5), got $cuts", 5 in cuts)
        assertTrue("Expected cut right after period (14), got $cuts", 14 in cuts)
        assertTrue("Expected <= 4 chunks for length 22, got ${cuts.size - 1} ($cuts)", cuts.size - 1 <= 4)
        assertEquals(0, cuts.first())
        assertEquals(22, cuts.last())
    }

    @Test
    fun beamCandidatesPairKanjiAndArabicNumeralsInPoolBuilder() {
        val beam = listOf(
            Candidate(
                string = "千九百九十一年に大改修した",
                type = CANDIDATE_TYPE_CONVERSION,
                length = 22.toUByte(),
                score = 5200,
                yomi = "せんきゅうひゃくきゅうじゅういちねんにだいかいしゅうした",
            ),
        )
        val layerA = listOf(
            Candidate(
                string = "船級百級中1年に大改修した",
                type = CANDIDATE_TYPE_CONVERSION,
                length = 22.toUByte(),
                score = 5100,
                yomi = "せんきゅうひゃくきゅうじゅういちねんにだいかいしゅうした",
            ),
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "せんきゅうひゃくきゅうじゅういちねんにだいかいしゅうした",
            layerACandidates = layerA,
            beamCandidates = beam,
            maxPoolSize = 12,
        )
        val surfaces = pool.map { it.surface }
        assertTrue("Expected Arabic beam sibling '1991年に大改修した' in pool: $surfaces", "1991年に大改修した" in surfaces)
        assertTrue("Expected Kanji beam candidate '千九百九十一年に大改修した' in pool: $surfaces", "千九百九十一年に大改修した" in surfaces)
    }

    @Test
    fun beamCandidatesPromoteAuthoritativeLayerAMatchAndClampBrandNewCleanEntries() {
        val layerA = listOf(
            Candidate(string = "構成が終わったら印刷に回します。", type = CANDIDATE_TYPE_CONVERSION, length = 16.toUByte(), score = 24771, yomi = "こうせいがおわったらいんさつにまわします"),
            Candidate(string = "厚生が終わったら印刷に回します。", type = CANDIDATE_TYPE_CONVERSION, length = 16.toUByte(), score = 25100, yomi = "こうせいがおわったらいんさつにまわします"),
            Candidate(string = "公正が終わったら印刷に回します。", type = CANDIDATE_TYPE_CONVERSION, length = 16.toUByte(), score = 25300, yomi = "こうせいがおわったらいんさつにまわします"),
            Candidate(string = "更生が終わったら印刷に回します。", type = CANDIDATE_TYPE_CONVERSION, length = 16.toUByte(), score = 25500, yomi = "こうせいがおわったらいんさつにまわします"),
            Candidate(string = "鋼製が終わったら印刷に回します。", type = CANDIDATE_TYPE_CONVERSION, length = 16.toUByte(), score = 25700, yomi = "こうせいがおわったらいんさつにまわします"),
            Candidate(
                string = "校正が終わったら印刷に回します。",
                type = CANDIDATE_TYPE_CONVERSION,
                length = 16.toUByte(),
                score = 26412,
                yomi = "こうせいがおわったらいんさつにまわします",
                standaloneUnigramMatched = true,
                dictionaryOrigins = setOf(CandidateDictionaryOrigin.USER_DICTIONARY),
            ),
        )
        val beam = listOf(
            // Matches Rank #6 in Layer A with wildly inflated beam score — must promote Layer A's Candidate.
            Candidate(string = "校正が終わったら印刷に回します。", type = CANDIDATE_TYPE_CONVERSION, length = 16.toUByte(), score = 35513, yomi = "こうせいがおわったらいんさつにまわします"),
            // Brand-new clean surface cheaper than Layer A #1 — must clamp to 24771 (never drop minActiveVit).
            Candidate(string = "校正が終わったら印刷にまわします。", type = CANDIDATE_TYPE_CONVERSION, length = 16.toUByte(), score = 20000, yomi = "こうせいがおわったらいんさつにまわします"),
            // Brand-new clean surface >= Layer A #1 — must keep exact ChunkLattice cost (no shift distortion).
            Candidate(string = "校正が終ったら印刷に回します。", type = CANDIDATE_TYPE_CONVERSION, length = 16.toUByte(), score = 28609, yomi = "こうせいがおわったらいんさつにまわします"),
        )
        val pool = JointCandidatePoolBuilder.buildPool(
            rawInput = "こうせいがおわったらいんさつにまわします",
            layerACandidates = layerA,
            beamCandidates = beam,
            maxPoolSize = 12,
        )
        val bySurf = pool.associateBy { it.surface }
        val rank6 = bySurf.getValue("校正が終わったら印刷に回します。")
        assertEquals(26412, rank6.viterbiCost)
        assertTrue(rank6.isStandaloneUnigram)
        assertTrue(CandidateDictionaryOrigin.USER_DICTIONARY in rank6.candidate.dictionaryOrigins)
        assertEquals(24771, bySurf.getValue("校正が終わったら印刷にまわします。").viterbiCost)
        assertEquals(28609, bySurf.getValue("校正が終ったら印刷に回します。").viterbiCost)
    }

    @Test
    fun boundaryAnchoredExtractionSelectsTruePosAtChunkStart() {
        val raw = "あいうえにさしすせ"
        val prev = Node(l = 10, r = 10, score = 1000, f = 1000, g = 0, tango = "あいうえ", yomiUsed = "あいうえ", len = 4, sPos = 0)
        // Two homograph nodes for "に" at start of chunk 1: wrong POS has lower internal cost but huge boundary cost.
        val niWrong = Node(l = 20, r = 20, score = 100, f = 16100, g = 0, tango = "に", yomiUsed = "に", len = 1, sPos = 4)
        val niTrue = Node(l = 30, r = 30, score = 500, f = 1700, g = 0, tango = "に", yomiUsed = "に", len = 1, sPos = 4)
        val tail = Node(l = 40, r = 40, score = 1000, f = 2700, g = 0, tango = "さしすせ", yomiUsed = "さしすせ", len = 4, sPos = 5)
        // Second option in chunk 0 so hasMultiChunkAmbiguity() is true.
        val prevAlt = Node(l = 11, r = 10, score = 1500, f = 1500, g = 0, tango = "愛上", yomiUsed = "あいうえ", len = 4, sPos = 0)
        // Second option in chunk 1 so hasMultiChunkAmbiguity() is true.
        val tailAlt = Node(l = 40, r = 40, score = 1400, f = 3100, g = 0, tango = "差指せ", yomiUsed = "さしすせ", len = 4, sPos = 5)

        val graph = mapOf(
            4 to listOf(prev, prevAlt),
            5 to listOf(niWrong, niTrue),
            9 to listOf(tail, tailAlt),
        )
        val costs = mapOf(
            (0 to 10) to 100,
            (0 to 11) to 100,
            (10 to 20) to 15000,
            (10 to 30) to 200,
            (20 to 40) to 100,
            (30 to 40) to 100,
            (40 to 0) to 50,
        )
        val conn = object : ConnectionMatrix.CostTable {
            override val matrixSize: Int = 51
            override val entryCount: Int = 51 * 51
            override fun cost(rid: Int, lid: Int): Int = costs[rid to lid] ?: 1000
        }
        val lattice = ChunkLatticeExtractor.extract(
            graph = graph,
            length = raw.length,
            connectionMatrix = conn,
            topPathNodes = listOf(prev, niTrue, tail),
            tailPredActive = false,
            originalInput = raw,
        )
        requireNotNull(lattice)
        // Chunk 1 must pick niTrue (l=30) rather than niWrong (l=20) because boundary cost (10->20)=15000 is anchored.
        val niOpt = lattice.chunks[1].first { it.surface == "にさしすせ" }
        assertEquals(30.toShort(), niOpt.leftId)
        assertEquals(1600, niOpt.internalCost) // 500 (niTrue) + 100 (30->40) + 1000 (tail) — excludes leftAdd!
        val exactTotal = lattice.bosCosts[0] + lattice.chunks[0][0].internalCost + lattice.boundaryCost(0, 0, 0) + niOpt.internalCost + lattice.eosCosts[0]
        assertEquals(100 + 1000 + 200 + 1600 + 50, exactTotal)
    }

    private fun ChunkLattice?.fingerprint(): String {
        if (this == null) return "NULL"
        return buildString {
            append(length).append('|').append(tailPredActive).append('|')
            append(bosCosts.joinToString(",")).append('|')
            append(eosCosts.joinToString(",")).append('|')
            append(chunks.size).append('#')
            for (cands in chunks) {
                for (c in cands) {
                    append(c.surface).append(':').append(c.yomi).append(':').append(c.internalCost)
                    append(':').append(c.leftId).append(':').append(c.rightId)
                    append(':').append(c.correctionMask).append(':').append(c.sourceMask)
                    append(':').append(c.tailIncompleteSignal).append(':').append(c.isTailPred).append(';')
                }
                append('/')
            }
            for (t in boundaryCosts) {
                append(t.joinToString(",")).append('|')
            }
        }
    }

    @Test
    fun kotlinAndNativeChunkLatticeMaintainExactParityAcrossLengths() = runBlocking {
        assertTrue("Host libconverter_native required", ConverterNativeBridge.isAvailable)
        val assetsDir = listOf(File("app/src/main/assets"), File("src/main/assets")).first { it.exists() }
        val kds2File = listOf(
            File("build/generated/bundledDictionary/assets/system/system.compact.kdict"),
            File("app/build/generated/bundledDictionary/assets/system/system.compact.kdict"),
        ).first { it.isFile }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val posClassTable = FileInputStream(File(assetsDir, "mozc/pos_class_table.dat")).use {
            PosClassTableReader().read(it)
        }
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val reader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val compact = FileInputStream(kds2File).channel.use { ch ->
            CompactSystemDictionaryReader.read(ch.map(FileChannel.MapMode.READ_ONLY, 0L, ch.size()))
        }
        val sysOverride = compact.get(CompactDictionaryKind.SYSTEM)
        ConverterNativeBridge.registerBundledSystemMmapOpener(sysOverride.yomiTrie) {
            ConverterNativeBridge.nativeOpenMappedSystemDictionaryPath(kds2File.absolutePath)
        }
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemOverride = sysOverride,
            posClassTable = posClassTable,
        )
        val lexFile = listOf(
            File("src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
            File("app/src/full/assets/${Int8BilinearLexicalEdgeScorer.ASSET_PATH}"),
        ).firstOrNull { it.isFile }
        if (lexFile != null) {
            engine.configureLexicalEdgeScorer(Int8BilinearLexicalEdgeScorer.fromFile(lexFile))
        }
        val emptyUserDict = UserDictionaryRepository(EmptyUserWordDao()).also { it.warmConversionSnapshot() }
        val inputs = listOf(
            "きょうはいいてんき",
            "あしたのかいぎのしりょうをかくにんします",
            "うんどうかいでぜんいんがこうていをこうしんした。",
            "せんきゅうひゃくきゅうじゅういちねんにだいかいしゅうをほどこし、げんざいにいたる。",
            "これはながいぶんしょうのへんかんてすとであり、ふくすうのぶんせつやとうくてんがはいっているばあいにも、ただしくちゃくくぶんかつされるかをけんしょうする。",
            "しょうげんではしんぴょうせいにかけると",
            "をしゃげきようにもちいるじゅんびをしたが、にど",
            "こうせいがおわったらいんさつにまわします。",
        )
        val top1CostExactCheckInputs = setOf(
            "しょうげんではしんぴょうせいにかけると",
            "をしゃげきようにもちいるじゅんびをしたが、にど",
            "こうせいがおわったらいんさつにまわします。",
        )
        try {
            for (input in inputs) {
                ConverterNativeBridge.forceKotlinFallbackForTest = true
                val ks = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                val kRes = try {
                    ks.query(
                        KanaKanjiQueryRequest(
                            input = input,
                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                            bunsetsuSeparation = true,
                            n = 16,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = emptyUserDict,
                            learnRepository = null,
                            omissionSearchEnabled = false,
                            typoCorrectionJapaneseFlickEnabled = false,
                            typoCorrectionQwertyEnglishEnabled = false,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            collectChunkLattice = true,
                        )
                    )
                } finally {
                    ks.close()
                }
                val kLat = kRes.chunkLattice

                ConverterNativeBridge.forceKotlinFallbackForTest = false
                val ns = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                val nRes = try {
                    ns.query(
                        KanaKanjiQueryRequest(
                            input = input,
                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                            bunsetsuSeparation = true,
                            n = 16,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = emptyUserDict,
                            learnRepository = null,
                            omissionSearchEnabled = false,
                            typoCorrectionJapaneseFlickEnabled = false,
                            typoCorrectionQwertyEnglishEnabled = false,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            collectChunkLattice = true,
                        )
                    )
                } finally {
                    ns.close()
                }
                val nLat = nRes.chunkLattice

                assertEquals("ChunkLattice parity mismatch for L=${input.length} '$input'", kLat.fingerprint(), nLat.fingerprint())
                if (input.length > 28 && nLat != null) {
                    assertTrue("Expected > 3 chunks for L=${input.length}, got ${nLat.chunks.size}", nLat.chunks.size > 3)
                }
                if (input in top1CostExactCheckInputs && nLat != null) {
                    val la0 = nRes.candidates.first()
                    val expectedSurface = if (input == "をしゃげきようにもちいるじゅんびをしたが、にど") {
                        "を射撃用に用いる準備をしたが、二度"
                    } else {
                        la0.string
                    }
                    val bestBySurface = HashMap<String, Int>()
                    fun dfs(t: Int, prevIdx: Int, accCost: Int, accSurf: String) {
                        val opts = nLat.chunks[t]
                        for (j in opts.indices) {
                            val opt = opts[j]
                            val edge = if (t == 0) nLat.bosCosts[j] else nLat.boundaryCost(t - 1, prevIdx, j)
                            val eos = if (t == nLat.chunks.lastIndex) nLat.eosCosts[j] else 0
                            val nextCost = accCost + edge + opt.internalCost + eos
                            val nextSurf = accSurf + opt.surface
                            if (t == nLat.chunks.lastIndex) {
                                val prevBest = bestBySurface[nextSurf]
                                if (prevBest == null || nextCost < prevBest) {
                                    bestBySurface[nextSurf] = nextCost
                                }
                            } else {
                                dfs(t + 1, j, nextCost, nextSurf)
                            }
                        }
                    }
                    dfs(0, -1, 0, "")
                    val latticeCost = bestBySurface[expectedSurface]
                    assertEquals(
                        "ChunkLattice must reproduce exact LA[0] Viterbi cost for '$input' ('$expectedSurface')",
                        la0.score,
                        latticeCost,
                    )
                }
            }
        } finally {
            posClassTable.releaseNativeHandle()
        }
    }

    private class EmptyUserWordDao : UserWordDao {
        private val liveData = MutableLiveData<List<UserWord>>(emptyList())
        override suspend fun editEntry(entry: UserWord): Int = 0
        override suspend fun insertStrict(entry: UserWord) = Unit
        override fun getAll(): LiveData<List<UserWord>> = liveData
        override suspend fun getAllSuspend(): List<UserWord> = emptyList()
        override fun searchByReadingPrefix(prefix: String): LiveData<List<UserWord>> = liveData
        override suspend fun searchByReadingPrefixSuspend(prefix: String, limit: Int): List<UserWord> = emptyList()
        override suspend fun searchByReadingExactSuspend(reading: String): List<UserWord> = emptyList()
        override suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean = false
        override suspend fun commonPrefixSearchInUserDict(inputStr: String): List<UserWord> = emptyList()
        override suspend fun insert(userWord: UserWord) = Unit
        override suspend fun insertAll(words: List<UserWord>) = Unit
        override suspend fun update(userWord: UserWord) = Unit
        override suspend fun delete(id: Int) = Unit
        override suspend fun deleteAll() = Unit
    }
}
