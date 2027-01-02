package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_LITERAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * End-to-end JVM tests verifying:
 * 1. Lazy initialization & 2-axis decoding (`tau=0.80`, QWERTY ASCII `0.60`, `P($KEEP)<=0.02 && top1>=0.45`).
 * 2. Top-K reading branching on ambiguous typo positions (e.g., `みつかろましたか`, `あしたのかいgは10じから`).
 * 3. `ViterbiCorrectionVerifier` hybrid ranking (rescuing true typos via Viterbi cost & rejecting spurious edits).
 * 4. Clean/numeric non-destruction & real-time latency.
 */
class KanaTypoCorrectorTest {

    companion object {
        private lateinit var corrector: KanaTypoCorrector

        private fun assetFile(name: String): File {
            val candidates = listOf(
                File("src/full/assets/kana_typo_flick_v4/$name"),
                File("app/src/full/assets/kana_typo_flick_v4/$name"),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Asset file not found: $name (checked ${candidates.map { it.absolutePath }})")
        }

        @BeforeClass
        @JvmStatic
        fun setUpClass() {
            corrector = KanaTypoCorrector.fromFiles(
                modelFile = assetFile(KanaTypoCorrector.MODEL_BIN_FILENAME),
                charVocabFile = assetFile("char_vocab.json"),
                tagVocabFile = assetFile("tag_vocab.json"),
            )
            assertFalse("KanaTypoCorrector must stay lazy before first inference", corrector.isInitialized)
        }

        @AfterClass
        @JvmStatic
        fun tearDownClass() {
            corrector.close()
        }
    }

    @Test
    fun flickCorrectsRealWorldOmissionsExtrasTranspositionsAndContext() = runBlocking {
        // Leading omission (<BOS> + $APPEND)
        val rLead = corrector.correct("りがとう", KanaTypoMode.FLICK)
        assertTrue(corrector.isInitialized)
        assertTrue(rLead.changed)
        assertEquals("ありがとう", rLead.correctedReading)

        // Internal omissions
        val omit1 = corrector.correct("きょうのゆうはんはかれーをつくます", KanaTypoMode.FLICK)
        assertTrue(omit1.changed)
        assertEquals("きょうのゆうはんはかれーをつくります", omit1.correctedReading)

        val omit2 = corrector.correct("こんちは", KanaTypoMode.FLICK)
        assertTrue(omit2.changed)
        assertEquals("こんにちは", omit2.correctedReading)

        // Trailing omission
        val omitTrail = corrector.correct("ごめんなさ", KanaTypoMode.FLICK)
        assertTrue(omitTrail.changed)
        assertEquals("ごめんなさい", omitTrail.correctedReading)

        // Extra char ($DELETE bounce)
        val bounce = corrector.correct("ありりがとう", KanaTypoMode.FLICK)
        assertTrue(bounce.changed)
        assertEquals("ありがとう", bounce.correctedReading)

        // Transposition ($SWAP_NEXT in Top-K for downstream Viterbi verification)
        val swap = corrector.correctTopK("およはう", KanaTypoMode.FLICK)
        assertTrue(swap.hasCorrections)
        assertTrue(
            "Expected おはよう in Top-K for およはう, got ${swap.candidates}",
            swap.candidates.any { it.reading == "おはよう" },
        )

        // Context valid-word slip ($REPLACE)
        val ctx = corrector.correctTopK("きょうはあめかふってろ", KanaTypoMode.FLICK)
        assertTrue(ctx.hasCorrections)
        assertTrue(
            "Expected きょうはあめがふってる or きょうはあめかふってる in Top-K, got ${ctx.candidates}",
            ctx.candidates.any { it.reading == "きょうはあめがふってる" || it.reading == "きょうはあめかふってる" },
        )
    }

    @Test
    fun viterbiVerifierEvaluatesTopKBranches() {
        val branchA = ReadingCandidate(
            reading = "あした15じにしぶやのかふぇでまってるよ",
            confidence = 0.72f,
            maxKeepProbAtEdits = 0.05f,
            isPrimary = true,
            viaTwoAxis = false,
            viaBranch = false,
            editCount = 1,
        )
        val branchB = ReadingCandidate(
            reading = "あした15じにしぶやのかふぇでもってるよ",
            confidence = 0.25f,
            maxKeepProbAtEdits = 0.05f,
            isPrimary = false,
            viaTwoAxis = false,
            viaBranch = true,
            editCount = 1,
        )
        val evaluated = listOf(
            ViterbiCorrectionVerifier.EvaluatedReading(
                branchA,
                listOf(Candidate("明日15時に渋谷のカフェで待ってるよ", CANDIDATE_TYPE_CONVERSION, 20u, 4800)),
            ),
            ViterbiCorrectionVerifier.EvaluatedReading(
                branchB,
                listOf(Candidate("明日15時に渋谷のカフェで持ってるよ", CANDIDATE_TYPE_CONVERSION, 20u, 6200)),
            ),
        )
        val original = Candidate("明日15時に渋谷のカフェでmってるよ", CANDIDATE_TYPE_CONVERSION, 20u, 15200)
        fun verify(base: Candidate, edits: List<ViterbiCorrectionVerifier.EvaluatedReading>) =
            ViterbiCorrectionVerifier.verifyAndSelect(
                originalInput = "あした15じにしぶやのかふぇでmってるよ",
                originalNormalized = "あした15じにしぶやのかふぇでmってるよ",
                originalConverted = listOf(base),
                evaluatedReadings = edits,
            )
        val verified = verify(original, evaluated)
        assertTrue(verified.isNotEmpty())
        assertEquals("明日15時に渋谷のカフェで待ってるよ", verified[0].candidate.string)
        assertEquals(CANDIDATE_TYPE_KANA_TYPO_CORRECTION, verified[0].candidate.type)

        // A cached copy must compare identically when either path received a search discount.
        val discounted = original.copy(score = original.score - 300, initialParticleDiscount = 300)
        assertEquals(verified, verify(discounted.copy(), evaluated))
        val edited = evaluated.map { branch ->
            branch.copy(convertedCandidates = branch.convertedCandidates.map {
                it.copy(score = it.score - 500, initialParticleDiscount = 500)
            })
        }
        assertEquals(verified, verify(original, edited))
        assertEquals(verified, verify(discounted, edited))
        // A discounted alternative can arrive first even though its raw
        // dictionary cost would not pass the automatic repair gate.
        val first = evaluated.first()
        val better = first.convertedCandidates.single()
        val rival = better.copy(string = "明日15時に渋谷のカフェで待ってるよ！", score = 4600)
        val raw = first.copy(convertedCandidates = listOf(better, rival.copy(score = 5800)))
        val reordered = first.copy(convertedCandidates = listOf(rival.copy(initialParticleDiscount = 1200), better))
        assertEquals(verify(original, listOf(raw)), verify(original, listOf(reordered)))
        assertEquals(original.score - 300, discounted.score)
        val high = original.copy(score = Int.MAX_VALUE - 1, initialParticleDiscount = 65535)
        assertEquals(verify(original.copy(score = Int.MAX_VALUE), evaluated), verify(high, evaluated))
    }

    @Test
    fun weakTouchExtensionMustImproveOnTheRepairItExtends() {
        val input = "かみををかう"
        val primary = ReadingCandidate(
            reading = "かみをかう", confidence = 0.91f, maxKeepProbAtEdits = 0.08f,
            isPrimary = true, viaTwoAxis = false, viaBranch = false, editCount = 1,
            lengthDelta = -1, hasDeleteEdit = true,
        )
        val extended = primary.copy(
            reading = "きみをかう", confidence = 0.21f, maxKeepProbAtEdits = 0.99f,
            isPrimary = false, viaBranch = true, viaSpatialRescue = true, editCount = 2,
        )
        fun surface(value: String, cost: Int) =
            Candidate(value, CANDIDATE_TYPE_CONVERSION, input.length.toUByte(), cost)
        fun verify(extraCost: Int) = ViterbiCorrectionVerifier.verifyAndSelect(
            input, input, listOf(surface("紙をを買う", 14500)),
            listOf(
                ViterbiCorrectionVerifier.EvaluatedReading(extended, listOf(surface("黄身を買う", extraCost))),
                ViterbiCorrectionVerifier.EvaluatedReading(primary, listOf(surface("紙を買う", 6200))),
            ),
        ).map { it.readingCandidate.reading }
        assertEquals(listOf(primary.reading), verify(6800))
        assertEquals(extended.reading, verify(4800).first())
    }

    @Test
    fun viterbiVerifierRejectsCostWorseningSpuriousEditsOnCleanText() {
        val spuriousBranch = ReadingCandidate(
            reading = "かれがくるまてまつ",
            confidence = 0.62f,
            maxKeepProbAtEdits = 0.01f,
            isPrimary = false,
            viaTwoAxis = true,
            viaBranch = true,
            editCount = 1,
        )
        val verified = ViterbiCorrectionVerifier.verifyAndSelect(
            originalInput = "かれがくるまでまつ",
            originalNormalized = "かれがくるまでまつ",
            originalConverted = listOf(Candidate("彼が車で待つ", CANDIDATE_TYPE_CONVERSION, 9u, 4100)),
            evaluatedReadings = listOf(
                ViterbiCorrectionVerifier.EvaluatedReading(
                    readingCandidate = spuriousBranch,
                    convertedCandidates = listOf(Candidate("彼が車て待つ", CANDIDATE_TYPE_CONVERSION, 9u, 9400)),
                )
            ),
        )
        assertTrue("Spurious edit that worsens Viterbi cost must be rejected", verified.isEmpty())
    }

    @Test
    fun preservesCleanAndNumericReadingsAndStaysFast() = runBlocking {
        val cleanCases = listOf(
            "かれがくるまでまつ",
            "こんにちは",
            "ありがとうございます",
            "あしたのかいぎはよていどおりかいさいされます",
            "2026ねん11がつ28にちの15じ30ふん",
            "あした15じにしぶやのかふぇでまってるよ",
        )
        for (text in cleanCases) {
            val res = corrector.correct(text, KanaTypoMode.FLICK)
            assertFalse("Clean text must stay unchanged: $text -> $res", res.changed)
        }

        // Measure warmed-up pure-C++ Top-K latency (must stay well within real-time IME budget)
        val t0 = System.nanoTime()
        val runs = 20
        repeat(runs) {
            corrector.correctTopK("きょうのゆうはんはかれーをつくます", KanaTypoMode.FLICK)
        }
        val avgMs = (System.nanoTime() - t0) / 1_000_000.0 / runs
        assertTrue("Expected real-time latency < 15ms on CPU, got ${avgMs}ms", avgMs < 15.0)
    }

    @Test
    fun skipsTooShortAndTooLongInputsSafely() = runBlocking {
        val shortRes = corrector.correctTopK("あい", KanaTypoMode.FLICK)
        assertFalse(shortRes.hasCorrections)
        assertEquals(0, shortRes.passesExecuted)

        val longText = "あしたのかいぎはよていどおりかいさいされます".repeat(7)
        val longRes = corrector.correctTopK(longText, KanaTypoMode.FLICK)
        assertFalse(longRes.hasCorrections)
        assertEquals(0, longRes.passesExecuted)
    }

    @Test
    fun candidateMergerPrependsCorrectionsWhileKeepingAllOriginals() {
        val original = listOf(
            Candidate("彼か車て待つ", CANDIDATE_TYPE_CONVERSION, 9u, 100),
            Candidate("かれかくるまてまつ", CANDIDATE_TYPE_KANA_LITERAL, 9u, 200),
        )
        val convertedFromCorrected = listOf(
            Candidate("彼が車で待つ", CANDIDATE_TYPE_CONVERSION, 9u, 50),
            Candidate("かれが車で待つ", CANDIDATE_TYPE_CONVERSION, 9u, 80),
        )

        val corrections = KanaTypoCandidateMerger.buildCorrectionCandidates(
            originalInput = "かれかくるまてまつ",
            correctedReading = "かれがくるまでまつ",
            convertedFromCorrectedReading = convertedFromCorrected,
        )
        assertEquals(2, corrections.size)
        val merged = KanaTypoCandidateMerger.mergeWithOriginal(original, corrections)
        assertEquals(
            listOf("彼が車で待つ", "かれが車で待つ", "彼か車て待つ", "かれかくるまてまつ"),
            merged.map { it.string },
        )
    }
}
