package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HenkanCandidateStabilityTest {

    private val service = IMEService()

    @After
    fun closeDispatcher() {
        ReflectionHelpers.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
    }

    @Test
    fun syncBunsetsuSnapshotUpdatesCandidatesAndSegmentsAfterNazunaRerank() {
        val input = "かぜぐすりがよくききます"
        val layerA1 = Candidate("風邪薬がよく聞きます", CANDIDATE_TYPE_CONVERSION, input.length.toUByte(), 1000)
        val nazunaWinner = Candidate("風邪薬がよく効きます", CANDIDATE_TYPE_CONVERSION, input.length.toUByte(), 1200)
        val engineResult = BunsetsuCandidateResult(
            candidates = listOf(layerA1, nazunaWinner),
            splitPatterns = listOf(listOf(6)),
            splitPatternByCandidateString = mapOf(
                layerA1.string to listOf(6),
                nazunaWinner.string to listOf(6),
            ),
        )
        val paths = mapOf(
            layerA1.string to listOf(
                CandidateConversionSegment(0, 6, "風邪薬が"),
                CandidateConversionSegment(6, 12, "よく聞きます"),
            ),
            nazunaWinner.string to listOf(
                CandidateConversionSegment(0, 6, "風邪薬が"),
                CandidateConversionSegment(6, 12, "よく効きます"),
            ),
        )

        ReflectionHelpers.setField(service, "bunsetsuSeparation", true)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "updateBunsetsuStateAfterCandidateMerge",
            ReflectionHelpers.ClassParameter.from(String::class.java, input),
            ReflectionHelpers.ClassParameter.from(List::class.java, listOf(layerA1, nazunaWinner)),
            ReflectionHelpers.ClassParameter.from(BunsetsuCandidateResult::class.java, engineResult),
            ReflectionHelpers.ClassParameter.from(Map::class.java, paths),
        )

        // Simulate Nazuna promoting nazunaWinner to Rank #1 before user presses 変換.
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "syncBunsetsuSnapshotWithDisplayedCandidates",
            ReflectionHelpers.ClassParameter.from(String::class.java, input),
            ReflectionHelpers.ClassParameter.from(List::class.java, listOf(nazunaWinner, layerA1)),
        )

        val snapshot = ReflectionHelpers.getField<BunsetsuConversionSnapshot>(service, "latestBunsetsuConversionSnapshot")
        assertEquals(listOf("風邪薬がよく効きます", "風邪薬がよく聞きます"), snapshot.candidates.map { it.string })
        val segments = buildConvertedBunsetsuSegments(input, snapshot.initialSplitPositions, snapshot)
        assertEquals(listOf("風邪薬が", "よく効きます"), segments.map { it.displayText })
    }

    @Test
    fun singleSegmentBunsetsuLoadPreservesDisplayedNazunaAndLayerBCandidates() = runBlocking {
        val input = "こんちは"
        val layerBTypo = Candidate("こんにちは", CANDIDATE_TYPE_KANA_TYPO_CORRECTION, 5u, 500, yomi = "こんにちは")
        val layerA1 = Candidate("こん血は", CANDIDATE_TYPE_CONVERSION, 4u, 2000, yomi = input)
        val layerA2 = Candidate("コンチハ", CANDIDATE_TYPE_CONVERSION, 4u, 3000, yomi = input)
        val snapshot = BunsetsuConversionSnapshot(
            input = input,
            candidates = listOf(layerBTypo, layerA1, layerA2),
            paths = emptyMap(),
            splitPatterns = listOf(emptyList()),
            initialSplitPositions = emptyList(),
        )
        val initialSegments = buildConvertedBunsetsuSegments(input, emptyList(), snapshot)
        val session = IMEService.BunsetsuConversionSession(
            rawInput = input,
            generation = 1L,
            conversionSnapshot = snapshot,
            conversionInput = input,
            segments = initialSegments,
            tailText = "",
            focusedIndex = 0,
            splitPatterns = listOf(emptyList()),
            activeSplitPatternIndex = 0,
        )

        val loaded = service.loadCandidatesForBunsetsuSegment(session, 0)
        val seg = loaded.segments.single()
        assertEquals("こんにちは", seg.displayText)
        assertEquals(listOf("こんにちは", "こん血は", "コンチハ"), seg.candidates.map { it.string })
        assertTrue(seg.candidatesLoaded)
    }

    @Test
    fun shouldApplyCandidateResultBlocksOverwriteDuringActiveHenkanSelection() {
        val input = "いっしゅうかん"
        ReflectionHelpers.getField<MutableStateFlow<String>>(service, "_inputString").value = input
        ReflectionHelpers.setField(
            service,
            "currentCandidateStripCandidates",
            listOf(Candidate("1週間", CANDIDATE_TYPE_CONVERSION, input.length.toUByte(), 1000)),
        )
        ReflectionHelpers.setField(service, "suppressSuggestions", false)

        // Before pressing 変換: updates are allowed.
        ReflectionHelpers.getField<AtomicBoolean>(service, "isHenkan").set(false)
        ReflectionHelpers.setField(service, "suggestionClickNum", 0)
        assertTrue(callShouldApply(input))

        // During bunsetsu head split (isHenkan=true, suggestionClickNum=0): updates are still allowed.
        ReflectionHelpers.getField<AtomicBoolean>(service, "isHenkan").set(true)
        ReflectionHelpers.setField(service, "suggestionClickNum", 0)
        assertTrue(callShouldApply(input))

        // After pressing 変換 to highlight candidate #1 (isHenkan=true, suggestionClickNum=1):
        // in-flight pre-Henkan refreshes MUST NOT overwrite the strip.
        ReflectionHelpers.setField(service, "suggestionClickNum", 1)
        assertFalse(callShouldApply(input))
    }

    private fun callShouldApply(input: String): Boolean =
        ReflectionHelpers.callInstanceMethod(
            service,
            "shouldApplyCandidateResult",
            ReflectionHelpers.ClassParameter.from(String::class.java, input),
            ReflectionHelpers.ClassParameter.from(
                com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestToken::class.java,
                null,
            ),
        )
}
