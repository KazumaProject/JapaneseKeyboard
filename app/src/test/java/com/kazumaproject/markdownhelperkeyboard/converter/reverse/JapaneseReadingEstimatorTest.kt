package com.kazumaproject.markdownhelperkeyboard.converter.reverse

import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryKind
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

class JapaneseReadingEstimatorTest {

    private fun repoFile(relative: String): File? {
        val candidates = listOf(
            File(relative),
            File("app/$relative"),
            File("../$relative"),
        )
        return candidates.firstOrNull { it.isFile }
    }

    private fun mapReadOnly(file: File): ByteBuffer =
        FileInputStream(file).channel.use { ch ->
            ch.map(FileChannel.MapMode.READ_ONLY, 0L, ch.size())
        }

    private fun loadEstimator(): Pair<ReverseDictionaryIndex, JapaneseReadingEstimator>? {
        val kds2 = repoFile("build/generated/bundledDictionary/assets/system/system.compact.kdict") ?: return null
        val kdr1 = repoFile("build/generated/bundledDictionary/assets/system/system_reverse.kdr1") ?: return null
        val connData = repoFile("build/generated/compactConnectionMatrix/assets/connection/connection.compact")
        val connIdx = repoFile("build/generated/compactConnectionMatrix/assets/connection/connection.compact.index")

        val sysDict = CompactSystemDictionaryReader.read(mapReadOnly(kds2)).get(CompactDictionaryKind.SYSTEM)
        val revIdx = ReverseDictionaryIndexReader.read(mapReadOnly(kdr1))
        val costTable = if (connData != null && connIdx != null) {
            FileInputStream(connData).use { d ->
                FileInputStream(connIdx).use { ix ->
                    ConnectionMatrix.fromCompactInputStreams(d, ix)
                }
            }
        } else {
            null
        }
        return revIdx to JapaneseReadingEstimator(
            systemDict = sysDict,
            reverseIndex = revIdx,
            connectionCostTable = costTable,
        )
    }

    @Test
    fun reverseIndexMatchesBundledSystemDictionaryAndRoundTripsSurfaces() {
        val kds2 = repoFile("build/generated/bundledDictionary/assets/system/system.compact.kdict")
        val kdr1 = repoFile("build/generated/bundledDictionary/assets/system/system_reverse.kdr1")
        assumeTrue("Generated KDS2/KDR1 assets required", kds2 != null && kdr1 != null)

        val sysDict = CompactSystemDictionaryReader.read(mapReadOnly(kds2!!)).get(CompactDictionaryKind.SYSTEM)
        val revIdx = ReverseDictionaryIndexReader.read(mapReadOnly(kdr1!!))

        assertTrue("KDR1 fingerprint must match KDS2 SYSTEM dictionary", revIdx.matchesSystem(sysDict))
        assertTrue(revIdx.uniqueSurfaceCount > 500_000)
        assertTrue(revIdx.postingCount > 700_000)

        // Verify binary prefix search + reverse postings for "科学"
        var foundKagaku = false
        sysDict.tangoTrie.commonPrefixSearchBinary("科学を学ぶ", 0, sysDict.tangoLbsIndex) { endExcl, rank ->
            if (endExcl == 2) {
                revIdx.forEachTokenIndex(rank) { tokenIdx ->
                    val bitPos = sysDict.tokenIndex.select1(tokenIdx + 1)
                    val yomiTermId = bitPos - tokenIdx
                    val reading = sysDict.yomiTrie.getLetterByTermId(
                        yomiTermId,
                        sysDict.yomiLbsIndex,
                        sysDict.yomiLeafIndex,
                    )
                    if (reading == "かがく") foundKagaku = true
                }
            }
        }
        assertTrue("Reverse lookup for '科学' must recover reading 'かがく'", foundKagaku)
    }

    @Test
    fun estimatesReadingsForJapaneseSentencesKatakanaAsciiAndUserOverrides() {
        val loaded = loadEstimator()
        assumeTrue("Generated KDS2/KDR1 assets required", loaded != null)
        val (_, estimator) = loaded!!

        val r1 = estimator.estimate("科学を学ぶ")
        assertEquals("かがくをまなぶ", r1.reading)
        assertTrue(r1.containsEstimatedKanji)
        assertFalse(r1.hadUnknownKanji)

        val r2 = estimator.estimate("日本語の音声入力")
        assertEquals("にほんごのおんせいにゅうりょく", r2.reading)

        val r3 = estimator.estimate("明日の会議では、AIアプリを使う。")
        assertEquals("あしたのかいぎでは、AIあぷりをつかう。", r3.reading)

        val r4 = estimator.estimate("カタカナとひらがな")
        assertEquals("かたかなとひらがな", r4.reading)

        // User dictionary custom reading override
        val r5 = estimator.estimate(
            text = "山田太郎に連絡する",
            userSurfaceToReading = mapOf("山田太郎" to listOf("やまだたろう")),
        )
        assertEquals("やまだたろうにれんらくする", r5.reading)
    }

    @Test
    fun detectsKanjiAndEstimatesReadingsForKanjiOnlyWords() {
        assertTrue(JapaneseReadingEstimator.containsKanji("漢字"))
        assertTrue(JapaneseReadingEstimator.containsKanji("科学を学ぶ"))
        assertFalse(JapaneseReadingEstimator.containsKanji("かんじ"))
        assertFalse(JapaneseReadingEstimator.containsKanji("カタカナ"))
        assertFalse(JapaneseReadingEstimator.containsKanji("hello123"))

        val loaded = loadEstimator()
        assumeTrue("Generated KDS2/KDR1 assets required", loaded != null)
        val (_, estimator) = loaded!!

        val expected = mapOf(
            "漢字" to "かんじ",
            "科学" to "かがく",
            "東京" to "とうきょう",
            "変換" to "へんかん",
            "音声入力" to "おんせいにゅうりょく",
            "山" to "やま",
        )
        for ((surface, expectedReading) in expected) {
            val result = estimator.estimate(surface)
            assertEquals("Unexpected reading for $surface", expectedReading, result.reading)
            assertTrue(result.containsEstimatedKanji)
            assertFalse(result.hadUnknownKanji)
        }
    }

    @Test
    fun engineEstimateReadingFromSurfaceStillWorksWhenSystemDictionaryOverrideIsActive() {
        val kds2 = repoFile("build/generated/bundledDictionary/assets/system/system.compact.kdict")
        val kdr1 = repoFile("build/generated/bundledDictionary/assets/system/system_reverse.kdr1")
        assumeTrue("Generated KDS2/KDR1 assets required", kds2 != null && kdr1 != null)

        val compact = CompactSystemDictionaryReader.read(mapReadOnly(kds2!!))
        val sysDict = compact.get(CompactDictionaryKind.SYSTEM)
        val singleKanjiDict = compact.get(CompactDictionaryKind.SINGLE_KANJI)
        val revIdx = ReverseDictionaryIndexReader.read(mapReadOnly(kdr1!!))

        val reader = org.mockito.Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader::class.java,
        )
        // Simulate an external system dictionary override active: loadCompactBundledSystemTriple returns null,
        // while the bundled reading-estimation accessors still provide the paired bundled KDS2/KDR1.
        org.mockito.Mockito.`when`(reader.loadCompactBundledSystemTriple()).thenReturn(null)
        org.mockito.Mockito.`when`(reader.loadCompactReverseSystemIndex()).thenReturn(null)
        org.mockito.Mockito.`when`(reader.loadBundledSystemTripleForReadingEstimation()).thenReturn(sysDict)
        org.mockito.Mockito.`when`(reader.loadBundledReverseSystemIndexForReadingEstimation()).thenReturn(revIdx)
        org.mockito.Mockito.`when`(reader.loadBundledSingleKanjiTripleForReadingEstimation()).thenReturn(singleKanjiDict)

        val engine = com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine()
        engine.setDictionaryBinaryReader(reader)

        val estimated = kotlinx.coroutines.runBlocking {
            engine.estimateReadingFromSurface("漢字")
        }
        assertNotNull(estimated)
        assertEquals("かんじ", estimated!!.reading)
        assertTrue(estimated.containsEstimatedKanji)
        assertFalse(estimated.hadUnknownKanji)

        // Also verify lazy single-kanji fallback map builds cleanly from bundled SINGLE_KANJI
        // even when reverseIndex is unavailable.
        val readerNoReverse = org.mockito.Mockito.mock(
            com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader::class.java,
        )
        org.mockito.Mockito.`when`(readerNoReverse.loadBundledSystemTripleForReadingEstimation()).thenReturn(sysDict)
        org.mockito.Mockito.`when`(readerNoReverse.loadBundledReverseSystemIndexForReadingEstimation()).thenReturn(null)
        org.mockito.Mockito.`when`(readerNoReverse.loadBundledSingleKanjiTripleForReadingEstimation()).thenReturn(singleKanjiDict)

        val fallbackEngine = com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine()
        fallbackEngine.setDictionaryBinaryReader(readerNoReverse)
        val fallbackEstimated = kotlinx.coroutines.runBlocking {
            fallbackEngine.estimateReadingFromSurface("山")
        }
        assertNotNull(fallbackEstimated)
        assertFalse(fallbackEstimated!!.hadUnknownKanji)
        assertTrue(
            "Single-kanji fallback must yield hiragana reading for 山, got=${fallbackEstimated.reading}",
            fallbackEstimated.reading.all { JapaneseReadingEstimator.isHiragana(it) },
        )
    }
}
