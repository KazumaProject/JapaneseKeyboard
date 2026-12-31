package com.kazumaproject.markdownhelperkeyboard.kana_typo

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.lang.ref.WeakReference

/**
 * End-to-end JVM tests executing the real bundled `en_v2_15m` and `ro_v2_15m` INT8 `.bin`
 * models through `libkana_typo_neon`, plus cancellation and Dekker close / GC leak checks.
 */
class QwertyTypoCorrectorTest {

    companion object {
        private lateinit var enCorrector: QwertyTypoCorrector
        private lateinit var roCorrector: QwertyTypoCorrector

        private val enLexicon = setOf(
            "tomorrow", "because", "until", "hello", "receive", "definitely",
            "separate", "calendar", "meeting", "morning", "thanks", "please",
            "the", "and", "see", "you", "don't", "can't", "tomorrow", "address",
            "friend", "school", "world", "great", "good",
        )

        private fun assetFile(task: QwertyTypoTask, name: String): File {
            val candidates = listOf(
                File("src/full/assets/${task.assetDir}/$name"),
                File("app/src/full/assets/${task.assetDir}/$name"),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Asset not found: ${task.assetDir}/$name")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() {
            enCorrector = QwertyTypoCorrector.fromFiles(
                modelFile = assetFile(QwertyTypoTask.ENGLISH, QwertyTypoTask.ENGLISH.modelBinFilename),
                task = QwertyTypoTask.ENGLISH,
                configFile = assetFile(QwertyTypoTask.ENGLISH, "config.json"),
            )
            roCorrector = QwertyTypoCorrector.fromFiles(
                modelFile = assetFile(QwertyTypoTask.ROMAJI, QwertyTypoTask.ROMAJI.modelBinFilename),
                task = QwertyTypoTask.ROMAJI,
                configFile = assetFile(QwertyTypoTask.ROMAJI, "config.json"),
            )
            assertFalse("EN corrector must stay lazy before first inference", enCorrector.isInitialized)
            assertFalse("RO corrector must stay lazy before first inference", roCorrector.isInitialized)
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            enCorrector.close()
            roCorrector.close()
        }
    }

    @Test
    fun englishModelCorrectsRealTyposAndPreservesCleanWords() = runBlocking {
        val cases = listOf(
            "tomorow" to "tomorrow",
            "becase" to "because",
            "untill" to "until",
            "recieve" to "receive",
        )
        for ((typo, expected) in cases) {
            val res = enCorrector.correctEnglish(
                word = typo,
                leftContext = "see you",
                isWordInVocab = { it in enLexicon },
                isPrefixInVocab = { p -> enLexicon.any { it.startsWith(p) } },
            )
            assertTrue("Expected EN correction for $typo, got $res", res.hasCorrections)
            assertEquals("Wrong EN correction for $typo", expected, res.autoCorrect)
        }
        assertTrue(enCorrector.isInitialized)

        val clean = enCorrector.correctEnglish(
            word = "hello",
            leftContext = "",
            isWordInVocab = { it in enLexicon },
            isPrefixInVocab = { p -> enLexicon.any { it.startsWith(p) } },
        )
        assertFalse("Clean English word must not be rewritten: $clean", clean.hasCorrections)
    }

    @Test
    fun romajiModelCorrectsRealTyposAndPreservesCleanRomaji() = runBlocking {
        val cases = listOf(
            "arigatpu" to "ありがとう",
            "sumimasebn" to "すみません",
        )
        for ((typo, expectedKana) in cases) {
            val res = roCorrector.correctRomaji(typo)
            assertTrue("Expected RO correction for $typo, got $res", res.hasCorrections)
            assertTrue(
                "Expected $expectedKana in ${res.candidates.map { it.reading }} for $typo",
                res.candidates.any { it.reading == expectedKana },
            )
        }
        assertTrue(roCorrector.isInitialized)

        val clean = roCorrector.correctRomaji("arigatou")
        assertFalse("Clean romaji must not be rewritten: $clean", clean.hasCorrections)
    }

    @Test
    fun cancelRevisionSkipsStaleInference() = runBlocking {
        enCorrector.setCancelRevision(100L)
        val stale = enCorrector.correctEnglish(
            word = "tomorow",
            leftContext = "",
            isWordInVocab = { it in enLexicon },
            isPrefixInVocab = { p -> enLexicon.any { it.startsWith(p) } },
            expectedRevision = 99L,
        )
        assertEquals(0, stale.passesExecuted)
        assertFalse(stale.hasCorrections)
        enCorrector.setCancelRevision(0L)
    }

    @Test
    fun cancellationDuringDecodeDiscardsPartialCorrections() = runBlocking {
        val task = QwertyTypoTask.ENGLISH
        QwertyTypoCorrector.fromFiles(
            modelFile = assetFile(task, task.modelBinFilename),
            task = task,
            configFile = assetFile(task, "config.json"),
        ).use { corrector ->
            corrector.setCancelRevision(99L)
            suspend fun correct(revision: Long, onLookup: () -> Unit = {}) = corrector.correctEnglish(
                word = "tomorow",
                leftContext = "see you",
                isWordInVocab = {
                    onLookup()
                    it in enLexicon
                },
                isPrefixInVocab = { p -> enLexicon.any { it.startsWith(p) } },
                expectedRevision = revision,
            )

            // The initial lookup runs after native inference but before the second pass.
            val cancelled = correct(99L) { corrector.setCancelRevision(100L) }
            assertNull(cancelled.autoCorrect)
            assertTrue(cancelled.candidates.isEmpty())
            assertEquals("tomorrow", correct(100L).autoCorrect)

            val closed = correct(100L) { corrector.close() }
            assertNull(closed.autoCorrect)
            assertTrue(closed.candidates.isEmpty())
            assertFalse(corrector.isInitialized)
        }
    }

    @Test
    fun concurrentPrewarmAndCloseReleasesNativeRuntimeAndAllowsGc() = runBlocking {
        var corrector: QwertyTypoCorrector? = QwertyTypoCorrector.fromFiles(
            modelFile = assetFile(QwertyTypoTask.ENGLISH, QwertyTypoTask.ENGLISH.modelBinFilename),
            task = QwertyTypoTask.ENGLISH,
            configFile = assetFile(QwertyTypoTask.ENGLISH, "config.json"),
        )
        val ref = WeakReference(corrector)
        val jobs = listOf(
            async { corrector!!.prewarm() },
            async {
                Thread.sleep(5)
                corrector!!.close()
                true
            },
        )
        jobs.awaitAll()
        assertFalse("Closed corrector must not leave runtime initialized", corrector!!.isInitialized)
        // Calling close() twice must remain idempotent and safe.
        corrector!!.close()
        corrector = null
        repeat(10) {
            System.gc()
            System.runFinalization()
            if (ref.get() == null) return@repeat
            Thread.sleep(20)
        }
        assertNull("QwertyTypoCorrector must be garbage-collectable after close()", ref.get())
    }
}
