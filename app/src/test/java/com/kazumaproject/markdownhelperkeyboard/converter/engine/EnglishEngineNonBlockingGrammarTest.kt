package com.kazumaproject.markdownhelperkeyboard.converter.engine

import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactEnglishDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.EnglishLoudsLabels
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.LOUDS
import com.kazumaproject.markdownhelperkeyboard.converter.english.louds.louds_with_term_id.LOUDSWithTermId
import com.kazumaproject.markdownhelperkeyboard.converter.english.phrase.GrammarRoles
import com.kazumaproject.markdownhelperkeyboard.converter.english.tokenArray.TokenArray
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.BitSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EnglishEngineNonBlockingGrammarTest {

    @Test
    fun interactiveTwoCharQueryDoesNotBlockOnColdGrammarAndNotifiesListenerWhenReady() = runBlocking {
        val grammarStarted = CountDownLatch(1)
        val allowGrammarFinish = CountDownLatch(1)
        val listenerFired = CountDownLatch(1)
        val grammarLoads = AtomicInteger()

        val reader = mock<DictionaryBinaryReader>()
        whenever(reader.loadBundledEnglishForEngine()).doAnswer { emptyCompactDictionary() }
        whenever(reader.loadBundledEnglishGrammar()).doAnswer {
            grammarLoads.incrementAndGet()
            grammarStarted.countDown()
            check(allowGrammarFinish.await(5, TimeUnit.SECONDS))
            GrammarRoles { _, _ -> emptySet() }
        }

        val engine = EnglishEngine().apply {
            configureLazyDictionaryLoading(reader)
            setInteractiveGrammarWarmupListener { listenerFired.countDown() }
        }

        // Pre-warm dictionary only (grammar still cold).
        engine.warmUpDictionariesAsync(includeGrammar = false)
        engine.awaitDictionaryWarmup()
        assertTrue(engine.isDictionaryWarm(includeGrammar = false))
        assertFalse(engine.isDictionaryWarm(includeGrammar = true))

        // 2+ char interactive query must return immediately without waiting for grammar.
        val candidates = engine.getConversionCandidates(
            input = "he",
            legacyInput = "he",
            enableTypoCorrection = false,
            enablePrediction = true,
            prefixMode = true,
            fallback = emptyList(),
        )
        assertTrue("Expected immediate fallback/trie candidates", candidates.any { it.string == "he" })
        assertTrue("Background grammar warmup should start", grammarStarted.await(5, TimeUnit.SECONDS))

        // Release grammar load and verify listener fires once warm.
        allowGrammarFinish.countDown()
        assertTrue("Listener must be invoked once grammar warmup finishes", listenerFired.await(5, TimeUnit.SECONDS))
        engine.awaitDictionaryWarmup()
        assertTrue(engine.isDictionaryWarm(includeGrammar = true))
        assertTrue(grammarLoads.get() == 1)
    }

    private fun emptyCompactDictionary(): CompactEnglishDictionary {
        val lbs = BitSet().apply {
            set(0)
            set(1)
        }
        val leaves = BitSet()
        val tokenBits = BitSet()
        return CompactEnglishDictionary(
            readingTrie = LOUDSWithTermId(lbs, EnglishLoudsLabels.Chars(charArrayOf(' ')), leaves, IntArray(0)),
            wordTrie = LOUDS(lbs, EnglishLoudsLabels.Chars(charArrayOf(' ')), leaves),
            tokenArray = TokenArray.fromArrays(ShortArray(0), IntArray(0), tokenBits),
            readingLbsIndex = SuccinctBitVector(lbs),
            readingLeafIndex = SuccinctBitVector(leaves),
            wordLbsIndex = SuccinctBitVector(lbs),
            tokenIndex = SuccinctBitVector(tokenBits),
        )
    }
}
