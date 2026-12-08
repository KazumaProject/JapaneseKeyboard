package com.kazumaproject.markdownhelperkeyboard.converter.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.extensions.toHankakuAlphabet
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EnglishEngineNonBlockingGrammarTest {

    @Test
    fun interactiveQueriesDoNotLoadGrammarSynchronouslyWithBundledDictionary() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = DictionarySourceResolver(context, store)
        val reader = spy(DictionaryBinaryReader(resolver, store))

        val callerThread = Thread.currentThread().name
        val grammarLoaderThread = AtomicReference<String?>(null)
        val grammarStarted = CountDownLatch(1)
        val allowGrammarFinish = CountDownLatch(1)
        val listenerFired = CountDownLatch(1)
        val grammarLoads = AtomicInteger()

        doAnswer { invocation ->
            grammarLoads.incrementAndGet()
            grammarLoaderThread.set(Thread.currentThread().name)
            grammarStarted.countDown()
            check(allowGrammarFinish.await(10, TimeUnit.SECONDS))
            invocation.callRealMethod()
        }.`when`(reader).loadBundledEnglishGrammar()

        val engine = EnglishEngine().apply {
            configureLazyDictionaryLoading(reader)
            setInteractiveGrammarWarmupListener { listenerFired.countDown() }
        }

        // Warm dictionary trie/index only; grammar remains cold.
        engine.warmUpDictionariesAsync(includeGrammar = false)
        engine.awaitDictionaryWarmup()
        assertTrue(engine.isDictionaryWarm(includeGrammar = false))
        assertFalse(engine.isDictionaryWarm(includeGrammar = true))

        // Interactive IME queries opt into blockForGrammar = false; real bundled trie has prefix
        // hits for all of these and must not synchronously load grammar on the query thread.
        for (query in listOf("he", "He", "HE", "head")) {
            val conversionCandidates = engine.getConversionCandidates(
                input = query,
                legacyInput = query,
                enableTypoCorrection = false,
                enablePrediction = true,
                prefixMode = true,
                fallback = emptyList(),
                blockForGrammar = false,
            )
            assertTrue("Expected immediate candidates for '$query'", conversionCandidates.any { it.string == query })
            assertTrue(
                "Expected real trie predictions for '$query', got=${conversionCandidates.map { it.string }}",
                conversionCandidates.size > 3,
            )

            val directCandidates = engine.getCandidates(
                input = query,
                enableTypoCorrection = false,
                enablePrediction = true,
                blockForGrammar = false,
            )
            assertTrue("Expected direct trie candidates for '$query'", directCandidates.any { it.string == query })
        }

        assertTrue("Background grammar warmup should start", grammarStarted.await(5, TimeUnit.SECONDS))
        assertNotEquals(
            "Grammar dictionary must not load synchronously on the query thread",
            callerThread,
            grammarLoaderThread.get(),
        )

        allowGrammarFinish.countDown()
        assertTrue("Listener must fire once grammar warmup finishes", listenerFired.await(10, TimeUnit.SECONDS))
        engine.awaitDictionaryWarmup()
        assertTrue(engine.isDictionaryWarm(includeGrammar = true))
        assertTrue("Grammar should only be loaded once", grammarLoads.get() == 1)
    }

    @Test
    fun nonImeQueryLoadsGrammarSynchronouslyEvenWhenInteractiveListenerIsRegistered() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = DictionarySourceResolver(context, store)
        val reader = DictionaryBinaryReader(resolver, store)

        val engine = EnglishEngine().apply {
            configureLazyDictionaryLoading(reader)
            // Simulates an active IMEService having registered its refresh listener on the shared engine.
            setInteractiveGrammarWarmupListener { }
        }
        engine.warmUpDictionariesAsync(includeGrammar = false)
        engine.awaitDictionaryWarmup()
        assertFalse(engine.isDictionaryWarm(includeGrammar = true))
        assertTrue(PredictionConfig().blockForEnglishGrammar)

        // Default blockForGrammar = true (used by settings screens such as CandidateOrderOverrideViewModel)
        // must still return English phrase candidates on the very first search.
        val candidates = engine.getConversionCandidates(
            input = "goodmorning",
            legacyInput = null,
            enableTypoCorrection = false,
            enablePrediction = true,
            prefixMode = true,
            fallback = emptyList(),
        )
        assertTrue(
            "Non-IME query must include 'good morning' on first search, got=${candidates.map { it.string }}",
            candidates.any { it.string == "good morning" },
        )
    }

    @Test
    fun fullWidthEnglishInputYieldsPhraseCandidateOnceGrammarWarmupCompletes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = DictionarySourceResolver(context, store)
        val reader = spy(DictionaryBinaryReader(resolver, store))

        val allowGrammarFinish = CountDownLatch(1)
        val listenerFired = CountDownLatch(1)
        doAnswer { invocation ->
            check(allowGrammarFinish.await(10, TimeUnit.SECONDS))
            invocation.callRealMethod()
        }.`when`(reader).loadBundledEnglishGrammar()

        val engine = EnglishEngine().apply {
            configureLazyDictionaryLoading(reader)
            setInteractiveGrammarWarmupListener { listenerFired.countDown() }
        }
        engine.warmUpDictionariesAsync(includeGrammar = false)
        engine.awaitDictionaryWarmup()

        // Matches IMEService.queryEnglishEngineWhileCoreStarting for full-width ASCII ("ｇｏｏｄｍｏｒｎｉｎｇ"):
        // isAllEnglishLetters() is false so legacyInput is null and input is normalized via toHankakuAlphabet().
        val normalizedInput = "ｇｏｏｄｍｏｒｎｉｎｇ".toHankakuAlphabet()
        val coldCandidates = engine.getConversionCandidates(
            input = normalizedInput,
            legacyInput = null,
            enableTypoCorrection = false,
            enablePrediction = true,
            prefixMode = true,
            fallback = emptyList(),
            blockForGrammar = false,
        )
        assertFalse(
            "Cold query should return immediately without waiting for phrase converter",
            coldCandidates.any { it.string == "good morning" },
        )

        allowGrammarFinish.countDown()
        assertTrue(listenerFired.await(10, TimeUnit.SECONDS))
        engine.awaitDictionaryWarmup()

        val warmCandidates = engine.getConversionCandidates(
            input = normalizedInput,
            legacyInput = null,
            enableTypoCorrection = false,
            enablePrediction = true,
            prefixMode = true,
            fallback = emptyList(),
            blockForGrammar = false,
        )
        assertTrue(
            "Re-query after grammar warmup must include 'good morning', got=${warmCandidates.map { it.string }}",
            warmCandidates.any { it.string == "good morning" },
        )
    }
}
