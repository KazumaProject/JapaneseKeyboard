package com.kazumaproject.markdownhelperkeyboard.converter.engine

import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactEnglishDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.EnglishLoudsLabels
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.LOUDS
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.louds_with_term_id.LOUDSWithTermId
import com.kazumaproject.markdownhelperkeyboard.converter.english.phrase.GrammarRoles
import com.kazumaproject.markdownhelperkeyboard.converter.english.tokenArray.TokenArray
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import java.util.BitSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class EnglishEngineWarmupTest {

    @Test
    fun warmUpDictionariesAsyncLoadsDictionaryAndGrammarOnce() = runBlocking {
        val dictionaryLoads = AtomicInteger()
        val grammarLoads = AtomicInteger()
        val reader = mock<DictionaryBinaryReader>()
        whenever(reader.loadBundledEnglishForEngine()).doAnswer {
            dictionaryLoads.incrementAndGet()
            emptyCompactDictionary()
        }
        whenever(reader.loadBundledEnglishGrammar()).doAnswer {
            grammarLoads.incrementAndGet()
            GrammarRoles { _, _ -> emptySet() }
        }

        val engine = EnglishEngine().apply { configureLazyDictionaryLoading(reader) }
        assertFalse(engine.isDictionaryWarm(includeGrammar = false))
        assertFalse(engine.isDictionaryWarm(includeGrammar = true))

        engine.warmUpDictionariesAsync(includeGrammar = true)
        engine.warmUpDictionariesAsync(includeGrammar = true)
        engine.awaitDictionaryWarmup()

        assertTrue(engine.isDictionaryWarm(includeGrammar = false))
        assertTrue(engine.isDictionaryWarm(includeGrammar = true))
        assertEquals(1, dictionaryLoads.get())
        assertEquals(1, grammarLoads.get())

        // Subsequent warmup calls are no-ops once already warm.
        engine.warmUpDictionariesAsync(includeGrammar = true)
        engine.awaitDictionaryWarmup()
        assertEquals(1, dictionaryLoads.get())
        assertEquals(1, grammarLoads.get())
    }

    @Test
    fun warmUpUpgradesFromDictionaryOnlyToIncludeGrammarWithoutReloadingDictionary() = runBlocking {
        val dictionaryLoads = AtomicInteger()
        val grammarLoads = AtomicInteger()
        val dictStarted = CountDownLatch(1)
        val allowDictFinish = CountDownLatch(1)
        val reader = mock<DictionaryBinaryReader>()
        whenever(reader.loadBundledEnglishForEngine()).doAnswer {
            dictionaryLoads.incrementAndGet()
            dictStarted.countDown()
            check(allowDictFinish.await(5, TimeUnit.SECONDS))
            emptyCompactDictionary()
        }
        whenever(reader.loadBundledEnglishGrammar()).doAnswer {
            grammarLoads.incrementAndGet()
            GrammarRoles { _, _ -> emptySet() }
        }

        val engine = EnglishEngine().apply { configureLazyDictionaryLoading(reader) }
        engine.warmUpDictionariesAsync(includeGrammar = false)
        assertTrue(dictStarted.await(5, TimeUnit.SECONDS))

        // Upgrade in-flight warmup to also load grammar before the dictionary load finishes.
        engine.warmUpDictionariesAsync(includeGrammar = true)
        allowDictFinish.countDown()
        engine.awaitDictionaryWarmup()

        assertTrue(engine.isDictionaryWarm(includeGrammar = true))
        assertEquals(1, dictionaryLoads.get())
        assertEquals(1, grammarLoads.get())
    }

    @Test
    fun reloadDictionariesResetsWarmState() = runBlocking {
        val dictionaryLoads = AtomicInteger()
        val reader = mock<DictionaryBinaryReader>()
        whenever(reader.loadBundledEnglishForEngine()).doAnswer {
            dictionaryLoads.incrementAndGet()
            emptyCompactDictionary()
        }
        whenever(reader.loadBundledEnglishGrammar()).doAnswer {
            GrammarRoles { _, _ -> emptySet() }
        }

        val engine = EnglishEngine().apply { configureLazyDictionaryLoading(reader) }
        engine.warmUpDictionariesAsync(includeGrammar = true)
        engine.awaitDictionaryWarmup()
        assertTrue(engine.isDictionaryWarm(includeGrammar = true))
        assertEquals(1, dictionaryLoads.get())

        engine.reloadDictionariesFromCurrentSources(reader)
        assertFalse(engine.isDictionaryWarm(includeGrammar = false))

        engine.warmUpDictionariesAsync(includeGrammar = true)
        engine.awaitDictionaryWarmup()
        assertTrue(engine.isDictionaryWarm(includeGrammar = true))
        assertEquals(2, dictionaryLoads.get())
    }

    private fun emptyCompactDictionary(): CompactEnglishDictionary {
        val reading = LOUDSWithTermId(
            LBS = BitSet(),
            labels = EnglishLoudsLabels.Chars(charArrayOf()),
            isLeaf = BitSet(),
            termIdsList = intArrayOf(),
        )
        val word = LOUDS(
            LBS = BitSet(),
            labels = EnglishLoudsLabels.Chars(charArrayOf()),
            isLeaf = BitSet(),
        )
        val token = TokenArray.fromArrays(shortArrayOf(), intArrayOf(), BitSet())
        return CompactEnglishDictionary(
            readingTrie = reading,
            wordTrie = word,
            tokenArray = token,
            readingLbsIndex = SuccinctBitVector(BitSet()),
            readingLeafIndex = SuccinctBitVector(BitSet()),
            wordLbsIndex = SuccinctBitVector(BitSet()),
            tokenIndex = SuccinctBitVector(BitSet()),
        )
    }
}
