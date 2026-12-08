package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryPrewarmCoordinatorTest {

    @Test
    fun prewarmAllRunsCoreEnglishAndNazunaInPriorityOrder() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = {
                events += "core"
                true
            },
            shouldPrewarmEnglish = { true },
            prepareEnglishCache = {
                events += "english"
                true
            },
            shouldPrewarmNazuna = { true },
            prepareNazunaModel = {
                events += "nazuna"
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val outcome = coordinator.prewarmAll()

        assertEquals(listOf("core", "english", "nazuna"), events)
        assertTrue(outcome.corePrepared)
        assertTrue(outcome.englishPrepared)
        assertTrue(outcome.nazunaPrepared)
        assertFalse(outcome.timedOut)
    }

    @Test
    fun prewarmAllSkipsDisabledEnglishAndNazunaSteps() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = {
                events += "core"
                true
            },
            shouldPrewarmEnglish = { false },
            prepareEnglishCache = {
                events += "english"
                true
            },
            shouldPrewarmNazuna = { false },
            prepareNazunaModel = {
                events += "nazuna"
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val outcome = coordinator.prewarmAll()

        assertEquals(listOf("core"), events)
        assertTrue(outcome.corePrepared)
        assertFalse(outcome.englishPrepared)
        assertFalse(outcome.nazunaPrepared)
        assertFalse(outcome.timedOut)
    }

    @Test
    fun prewarmAllIsolatesStepFailuresSoRemainingCachesStillPrepare() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = {
                events += "core"
                error("simulated core I/O error")
            },
            shouldPrewarmEnglish = { true },
            prepareEnglishCache = {
                events += "english"
                true
            },
            shouldPrewarmNazuna = { true },
            prepareNazunaModel = {
                events += "nazuna"
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val outcome = coordinator.prewarmAll()

        assertEquals(listOf("core", "english", "nazuna"), events)
        assertFalse(outcome.corePrepared)
        assertTrue(outcome.englishPrepared)
        assertTrue(outcome.nazunaPrepared)
        assertFalse(outcome.timedOut)
    }

    @Test
    fun prewarmAllReturnsTimedOutSafelyWhenExtractionExceedsBudget() = runBlocking {
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = {
                delay(1_000L)
                true
            },
            shouldPrewarmEnglish = { true },
            prepareEnglishCache = { true },
            shouldPrewarmNazuna = { false },
            prepareNazunaModel = {},
            ioDispatcher = Dispatchers.Default,
        )

        val outcome = coordinator.prewarmAll(timeoutMs = 50L)

        assertTrue(outcome.timedOut)
        assertFalse(outcome.corePrepared)
    }
}
