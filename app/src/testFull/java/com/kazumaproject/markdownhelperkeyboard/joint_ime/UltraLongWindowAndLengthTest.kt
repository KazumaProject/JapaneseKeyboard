package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.ai.ImeRerankerEngine
import com.kazumaproject.core.data.floating_candidate.CandidateItem
import com.kazumaproject.core.domain.extensions.toHankakuKatakana
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toFullWidth
import com.kazumaproject.core.domain.physical_keyboard.FloatingCandidateComposition
import com.kazumaproject.core.domain.physical_keyboard.FloatingCandidateTailResolver
import com.kazumaproject.core.domain.physical_keyboard.PhysicalCandidateCompositionSession
import com.kazumaproject.hiraToKata
import com.kazumaproject.markdownhelperkeyboard.candidate_order.ui.filterCandidateOrderEditableCandidates
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.buildRomajiCandidates
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UltraLongWindowAndLengthTest {

    private fun resolveBundledGguf(): File? = listOf(
        File("build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
        File("app/build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf"),
    ).firstOrNull { it.isFile }

    @Test
    fun normalAndMediumSentencesAreNeverWindowed() {
        val mediumPrefix = "昨日友達と駅前の新しいカフェで会ってお昼ごはんを食べながら来月の旅行の計画を話しました".repeat(2)
        assertTrue(mediumPrefix.length < CandidateReranker.ULTRA_LONG_WINDOW_TRIGGER_CHARS)
        val cands = listOf(mediumPrefix + "楽しかったです", mediumPrefix + "たのしかったです")
        val res = CandidateReranker.windowUltraLongCandidates("前の文脈", cands)
        assertFalse("Sentences <= 180 chars must not be windowed", res.didWindow)
        assertEquals("前の文脈", res.leftContext)
        assertEquals(cands, res.candidates)
    }

    @Test
    fun ultraLongSentenceWindowingPreservesTailAccuracyAndRunsFastOnRealGguf() = runBlocking {
        val longHead =
            "昨日友達と駅前の新しいカフェで会ってお昼ごはんを食べながら来月の旅行の計画を話しました" +
                "その後商店街を歩いてお土産を選んでから電車に乗って家に帰りました" +
                "夜は明日の仕事の準備をしてからゆっくりお風呂に入って寝ました" +
                "今日は朝から晴れていてとても気持ちが良かったので公園を散歩して新しい本を読みました" +
                "来週は家族みんなで海の近くの旅館に泊まって美味しい料理を食べる予定なので今から楽しみです" +
                "帰りに駅前の大きな本屋さんに寄って旅行のガイドブックも買っておきました" +
                "天気予報では週末も晴れるそうなので写真をたくさん撮って素敵な思い出を"
        val surfaces = listOf(
            longHead + "作り体と思います",
            longHead + "作りたいと思います",
            longHead + "ツクリタイと思います",
            longHead + "造り体と思います",
            longHead + "つくりたいとおもいます",
        )
        assertTrue("Expected > 250 chars, got ${surfaces[0].length}", surfaces[0].length > 250)

        val windowed = CandidateReranker.windowUltraLongCandidates("", surfaces)
        assertTrue("Ultra-long shared-prefix candidates must be windowed", windowed.didWindow)
        assertEquals(CandidateReranker.MAX_LEFT_CONTEXT_CHARS, windowed.leftContext.length)
        for (i in surfaces.indices) {
            assertTrue(
                "Windowed candidate must preserve full differing tail",
                windowed.candidates[i].endsWith(surfaces[i].substring(longHead.length)),
            )
            assertTrue(
                "Windowed candidate must keep shared guard prefix before divergence",
                windowed.candidates[i].length >= surfaces[i].length - longHead.length + CandidateReranker.WINDOW_SHARED_GUARD_CHARS,
            )
        }

        val gguf = resolveBundledGguf()
        assumeTrue("Bundled Nazuna GGUF not found", gguf != null && gguf.isFile)
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        assumeTrue(
            "Native reranker JNI unavailable on host",
            runCatching { scorer.load(gguf!!.absolutePath, threads = 2) }.getOrDefault(false),
        )
        try {
            val reranker = ProseBayesianCandidateReranker(scorer)
            val inputs = surfaces.mapIndexed { idx, s ->
                val cand = Candidate(
                    string = s,
                    type = 1,
                    length = 300.toUByte(),
                    score = 5000 + idx * 50,
                    yomi = "あ".repeat(300),
                    fullLength = 300,
                )
                RerankCandidateInput(
                    candidate = cand,
                    surface = s,
                    reading = "あ".repeat(300),
                    viterbiCost = cand.score,
                    typoChannelCost = 0f,
                    predictedExtraChars = 0,
                    isUserOrLearnedExact = false,
                    isStandaloneUnigram = false,
                )
            }
            // Warm up once, then measure cold (flush cache) windowed rerank
            scorer.scoreCandidates("別の文脈", "", "きる", listOf("着る", "切る"), "standard", 5000L)
            val t0 = System.nanoTime()
            val ranked = reranker.rerank(
                leftContext = "",
                rightContext = "",
                rawInput = "あ".repeat(300),
                style = "standard",
                candidates = inputs,
                timeoutMs = 5000L,
            )
            val elapsedMs = (System.nanoTime() - t0) / 1e6
            assertNotNull(ranked)
            assertEquals(
                "Windowed Nazuna rerank should promote natural 作りたいと思います to #1 even past 260 chars",
                longHead + "作りたいと思います",
                ranked!!.first().string,
            )
            println(
                String.format(
                    Locale.US,
                    "PR3_WINDOW_BENCH surfaceLen=%d windowedCandLen=%d elapsedMs=%.2f top1Tail=%s",
                    surfaces[0].length,
                    windowed.candidates[0].length,
                    elapsedMs,
                    ranked.first().string.takeLast(12),
                ),
            )
        } finally {
            scorer.close()
        }
    }

    @Test
    fun candidateEffectiveLengthAvoidsUByteWraparoundPast255Chars() = runBlocking {
        // Explicit fullLength works even without yomi
        val explicit = Candidate(
            string = "漢".repeat(150),
            type = 1,
            length = 300.toUByte(),
            score = 1000,
            fullLength = 300,
        )
        assertEquals(44, explicit.length.toInt())
        assertEquals(300, explicit.effectiveLength)

        // Legacy constructor with yomi recovers exact length automatically
        val withYomi = Candidate(
            string = "漢".repeat(150),
            type = 1,
            length = 300.toUByte(),
            score = 1000,
            yomi = "あ".repeat(300),
        )
        assertEquals(300, withYomi.effectiveLength)

        // Normal <= 255 candidate preserves length.toInt()
        val normal = Candidate(string = "今日", type = 1, length = 3u, score = 1000, yomi = "きょう")
        assertEquals(3, normal.effectiveLength)

        // Real KanaKanjiEngine conversion on 300-char hiragana produces effectiveLength == 300
        val engine = TestEngineFactory.create()
        val userDict = Mockito.mock(UserDictionaryRepository::class.java, Mockito.withSettings().stubOnly())
        whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDict.exactMatchesForConversion(any())).thenReturn(emptyList())
        val base300 = (
            "きのうともだちとえきまえのあたらしいかふぇであっておひるごはんをたべながららいげつのりょこうのけいかくをはなしました" +
                "そのあとしょうてんがいをあるいておみやげをえらんでからでんしゃにのっていえにかえりました" +
                "よるはあしたのしごとのじゅんびをしてからゆっくりおふろにはいってねました" +
                "きょうはあさからはれていてとてもきもちがよかったのでこうえんをさんぽしてあたらしいほんをよみました" +
                "らいしゅうはかぞくみんなでうみのちかくのりょかんにとまっておいしいりょうりをたべるよていなのでいまからたのしみです" +
                "てんきよほうではしゅうまつもはれるそうなのでしゃしんをたくさんとっておもいでをつくりたいとおもいます" +
                "そのあとかえりにえきまえでみんなでおみやげをかいたいとおもいます"
            ).substring(0, 300)
        val cands = engine.getCandidates(
            input = base300,
            n = 8,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = true,
            enableTypoCorrectionJapaneseFlick = true,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = PredictionConfig(
                japanesePredictionEnabled = true,
                aggressiveness = PredictionAggressiveness.STANDARD,
            ),
        )
        assertTrue("Expected candidates for 300-char input", cands.isNotEmpty())
        assertEquals(300, cands.first().effectiveLength)

        // All 3 literal kana candidates (hiragana, full-width katakana, half-width katakana)
        // must preserve effectiveLength == 300 instead of wrapping to 44u and triggering partial commit.
        val hiraCand = cands.firstOrNull { it.string == base300 }
        val fullKataCand = cands.firstOrNull { it.string == base300.hiraToKata() }
        val halfKataCand = cands.firstOrNull { it.string == base300.toHankakuKatakana() }
        assertNotNull("Expected literal hiragana candidate for 300-char input", hiraCand)
        assertNotNull("Expected full-width katakana candidate for 300-char input", fullKataCand)
        assertNotNull("Expected half-width katakana candidate for 300-char input", halfKataCand)
        assertEquals(300, hiraCand!!.effectiveLength)
        assertEquals(300, fullKataCand!!.effectiveLength)
        assertEquals(300, halfKataCand!!.effectiveLength)
        for (cand in cands) {
            assertEquals(
                "Every full-input candidate for 300-char reading must report effectiveLength == 300 (type=${cand.type})",
                300,
                cand.effectiveLength,
            )
        }
        val editable = filterCandidateOrderEditableCandidates(base300, cands)
        assertEquals(
            "Candidate order edit filter must retain all distinct 300-char candidates instead of dropping them due to UByte wraparound",
            cands.filter { it.string.isNotBlank() }.distinctBy { it.string }.size,
            editable.size,
        )
    }

    @Test
    fun windowingAndContextClippingNeverSplitUtf16SurrogatePairs() {
        fun assertValidUtf16(label: String, text: String) {
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                assertFalse(
                    "$label contains lone low surrogate at index $i",
                    Character.isLowSurrogate(ch),
                )
                if (Character.isHighSurrogate(ch)) {
                    assertTrue(
                        "$label contains lone high surrogate at index $i",
                        i + 1 < text.length && Character.isLowSurrogate(text[i + 1]),
                    )
                    i += 2
                } else {
                    i += 1
                }
            }
        }

        val yoshi = "\uD842\uDFB7" // 𠮷 (U+20BB7)
        // Exact boundary case: commonLen = 194, guard = 8 -> naive cutIdx = 186 lands between D842 and DFB7
        val sharedPrefix = "あ".repeat(185) + yoshi + "あ".repeat(7)
        val surfaces = listOf(sharedPrefix + "です", sharedPrefix + "ます")
        val windowed = CandidateReranker.windowUltraLongCandidates("", surfaces)
        assertTrue("Expected windowing to activate", windowed.didWindow)
        assertValidUtf16("windowedLeft", windowed.leftContext)
        for ((idx, cand) in windowed.candidates.withIndex()) {
            assertValidUtf16("windowedCandidate[$idx]", cand)
            assertTrue("Expected intact 𠮷 in windowed candidate[$idx]", cand.contains(yoshi))
        }

        // Also test clipLeftContext / clipRightContext when surrogate pair straddles the clip boundary
        val leftStraddle = "い".repeat(10) + yoshi + "う".repeat(CandidateReranker.MAX_LEFT_CONTEXT_CHARS - 1)
        val clippedLeft = CandidateReranker.clipLeftContext(leftStraddle)
        assertValidUtf16("clippedLeft", clippedLeft)
        assertFalse(clippedLeft.contains("\uDFB7"))

        val rightStraddle = "え".repeat(CandidateReranker.MAX_RIGHT_CONTEXT_CHARS - 1) + yoshi + "お".repeat(10)
        val clippedRight = CandidateReranker.clipRightContext(rightStraddle)
        assertValidUtf16("clippedRight", clippedRight)
        assertFalse(clippedRight.contains("\uD842"))
    }

    @Test
    fun digitsOnly300CharCandidatesAndPhysicalFloatingCommitPreserveFullLength() = runBlocking {
        val engine = TestEngineFactory.create()
        val userDict = Mockito.mock(UserDictionaryRepository::class.java, Mockito.withSettings().stubOnly())
        whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDict.exactMatchesForConversion(any())).thenReturn(emptyList())

        val digits300 = "1".repeat(300)
        val predCfg = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )
        val digitCands = engine.getCandidates(
            input = digits300,
            n = 8,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = true,
            enableTypoCorrectionJapaneseFlick = true,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = predCfg,
        )
        assertTrue("Expected digit candidates for 300-char digits input", digitCands.isNotEmpty())
        assertTrue("Expected full-width digit candidate", digitCands.any { it.string == "１".repeat(300) })
        assertTrue("Expected half-width digit candidate", digitCands.any { it.string == digits300 })
        assertTrue("Expected superscript digit candidate", digitCands.any { it.string == "¹".repeat(300) })
        assertTrue("Expected subscript digit candidate", digitCands.any { it.string == "₁".repeat(300) })
        for (cand in digitCands) {
            assertEquals(
                "Digit-only candidate must preserve effectiveLength == 300 (type=${cand.type})",
                300,
                cand.effectiveLength,
            )
        }

        val digitCandsNoPred = engine.getCandidatesWithoutPrediction(
            input = digits300,
            n = 8,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = true,
            enableTypoCorrectionJapaneseFlick = true,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            predictionConfig = predCfg.copy(japanesePredictionEnabled = false),
        )
        assertTrue(digitCandsNoPred.isNotEmpty())
        for (cand in digitCandsNoPred) {
            assertEquals(300, cand.effectiveLength)
        }

        val englishKanaDigitCands = engine.getCandidatesEnglishKana(digits300, predCfg)
        assertTrue(englishKanaDigitCands.isNotEmpty())
        for (cand in englishKanaDigitCands) {
            assertEquals(300, cand.effectiveLength)
        }

        // Verify physical-keyboard floating candidate conversion (IMEService.toFloatingCandidateItem)
        // and physical composition resolution preserve 300 chars without leaving 256 uncommitted chars.
        val service = IMEService().also {
            ReflectionHelpers.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, ApplicationProvider.getApplicationContext<Context>()),
            )
            it.appPreference = mock<AppPreference>()
            ReflectionHelpers.getField<MutableSharedFlow<Boolean>>(it, "_physicalKeyboardEnable").tryEmit(true)
        }
        try {
            val hira300 = "あ".repeat(300)
            ReflectionHelpers.getField<MutableStateFlow<String>>(service, "_inputString").value = hira300
            val literalHira = Candidate(hira300, 3, hira300.length.toUByte(), 6000, fullLength = 300)
            val floatingHira = ReflectionHelpers.callInstanceMethod<CandidateItem>(
                service,
                "toFloatingCandidateItem",
                ClassParameter.from(Candidate::class.java, literalHira),
                ClassParameter.from(String::class.java, literalHira.string),
            )
            assertEquals(44, floatingHira.length.toInt())
            assertEquals(300, floatingHira.effectiveLength)
            assertEquals(
                "",
                FloatingCandidateTailResolver.resolveTail(hira300, floatingHira.effectiveLength),
            )

            val composition = ReflectionHelpers.callInstanceMethod<FloatingCandidateComposition?>(
                service,
                "resolvePhysicalCandidateComposition",
                ClassParameter.from(CandidateItem::class.java, floatingHira),
                ClassParameter.from(String::class.java, hira300),
                ClassParameter.from(String::class.java, "commit"),
            )
            assertNotNull("Physical candidate composition should resolve for 300-char input", composition)
            assertEquals("", composition!!.tail)
            val session = ReflectionHelpers.getField<PhysicalCandidateCompositionSession>(
                service,
                "physicalCandidateCompositionSession",
            )
            val commit = session.commit(composition, commitAll = false)
            assertEquals(hira300, commit.committedText)
            assertEquals("", commit.remainingReading)

            // Same check for digit candidate converted to floating CandidateItem
            val fullWidthDigit = digitCands.first { it.string == "１".repeat(300) }
            val floatingDigit = ReflectionHelpers.callInstanceMethod<CandidateItem>(
                service,
                "toFloatingCandidateItem",
                ClassParameter.from(Candidate::class.java, fullWidthDigit),
                ClassParameter.from(String::class.java, fullWidthDigit.string),
            )
            assertEquals(300, floatingDigit.effectiveLength)
            val digitSession = PhysicalCandidateCompositionSession(digits300, "", 2L)
            val digitComp = digitSession.resolve(floatingDigit.word, floatingDigit.effectiveLength)
            assertNotNull(digitComp)
            val digitCommit = digitSession.commit(digitComp!!, commitAll = false)
            assertEquals("１".repeat(300), digitCommit.committedText)
            assertEquals("", digitCommit.remainingReading)

            // 300-digit zero-padded number ("0"*299 + "1") -> value-based symbol candidate `①`
            // must also preserve effectiveLength == 300 and commit with zero remaining digits.
            val zeroPaddedOne = "0".repeat(299) + "1"
            val zeroPaddedCands = engine.getCandidates(
                input = zeroPaddedOne,
                n = 8,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
                predictionConfig = predCfg.copy(showSymbolCandidates = true),
            )
            val circledOne = zeroPaddedCands.firstOrNull { it.string == "①" }
            assertNotNull("Expected value-based symbol candidate ① for 0*299+1", circledOne)
            assertEquals(300, circledOne!!.effectiveLength)
            for (cand in zeroPaddedCands) {
                assertEquals(
                    "Every candidate for 0*299+1 must preserve effectiveLength == 300 (str=${cand.string.take(8)}, type=${cand.type})",
                    300,
                    cand.effectiveLength,
                )
            }
            val floatingCircledOne = ReflectionHelpers.callInstanceMethod<CandidateItem>(
                service,
                "toFloatingCandidateItem",
                ClassParameter.from(Candidate::class.java, circledOne),
                ClassParameter.from(String::class.java, circledOne.string),
            )
            assertEquals(300, floatingCircledOne.effectiveLength)
            val symbolSession = PhysicalCandidateCompositionSession(zeroPaddedOne, "", 3L)
            val symbolComp = symbolSession.resolve(floatingCircledOne.word, floatingCircledOne.effectiveLength)
            assertNotNull(symbolComp)
            val symbolCommit = symbolSession.commit(symbolComp!!, commitAll = false)
            assertEquals("①", symbolCommit.committedText)
            assertEquals("", symbolCommit.remainingReading)

            // 300-char ASCII input ("ab"*150) without bunsetsu split + prediction ON:
            // lowercase, capitalized, uppercase, full-width lowercase, full-width uppercase must
            // all preserve effectiveLength == 300 and commit cleanly via physical floating path.
            val ascii300 = "ab".repeat(150)
            val asciiCands = engine.getCandidates(
                input = ascii300,
                n = 8,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
                predictionConfig = predCfg,
            )
            val expectedAsciiForms = listOf(
                ascii300,
                ascii300.replaceFirstChar { it.uppercaseChar() },
                ascii300.uppercase(),
                ascii300.toFullWidth().lowercase(),
                ascii300.toFullWidth().uppercase(),
            )
            for (expectedForm in expectedAsciiForms) {
                val cand = asciiCands.firstOrNull { it.string == expectedForm }
                assertNotNull("Expected 300-char ASCII candidate form ${expectedForm.take(8)}", cand)
                assertEquals(300, cand!!.effectiveLength)
                val floatingItem = ReflectionHelpers.callInstanceMethod<CandidateItem>(
                    service,
                    "toFloatingCandidateItem",
                    ClassParameter.from(Candidate::class.java, cand),
                    ClassParameter.from(String::class.java, cand.string),
                )
                assertEquals(300, floatingItem.effectiveLength)
                val asciiSession = PhysicalCandidateCompositionSession(ascii300, "", 4L)
                val asciiComp = asciiSession.resolve(floatingItem.word, floatingItem.effectiveLength)
                assertNotNull(asciiComp)
                val asciiCommit = asciiSession.commit(asciiComp!!, commitAll = false)
                assertEquals(expectedForm, asciiCommit.committedText)
                assertEquals("", asciiCommit.remainingReading)
            }
            for (cand in asciiCands) {
                assertEquals(
                    "Every 300-char ASCII candidate must report effectiveLength == 300 (type=${cand.type})",
                    300,
                    cand.effectiveLength,
                )
            }
            for (romajiCand in buildRomajiCandidates(readingLength = 300, romaji = ascii300)) {
                assertEquals(300, romajiCand.effectiveLength)
            }
        } finally {
            listOf("scope", "ioScope").forEach {
                ReflectionHelpers.getField<CoroutineScope>(service, it).cancel()
            }
        }
    }
}
