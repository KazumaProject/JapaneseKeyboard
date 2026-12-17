package com.kazumaproject.markdownhelperkeyboard.converter.session

import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toFullWidth
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuConversionSnapshot
import com.kazumaproject.markdownhelperkeyboard.ime_service.buildConvertedBunsetsuSegments
import com.kazumaproject.markdownhelperkeyboard.ime_service.mergeBunsetsuCandidates
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateDisplayMerger
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_HALF_WIDTH_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.date.DateCandidateConfig
import com.kazumaproject.markdownhelperkeyboard.converter.date.DateCandidateFormat
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidateFusion
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KanaKanjiConversionSessionParityTest {

    @Test fun kanaTypesAreConsistentAcrossConversionModesAndBackends() = runBlocking {
        for (input in listOf("ぺ", "ぺんをかう")) {
            for (bunsetsu in listOf(false, true)) for (mode in CandidateQueryMode.entries) {
                val results = ConversionBackend.entries.map { backend ->
                    KanaKanjiConversionSession(engine, backend).query(request(input, mode, bunsetsu)).candidates
                }
                val context = "$input/$mode/bunsetsu=$bunsetsu"
                assertEquals(context, results[0].fingerprint(), results[1].fingerprint())
                for (candidates in results) {
                    assertTrue(context, candidates.any { it.type == CANDIDATE_TYPE_KATAKANA && it.string.contains("ペ") })
                    assertTrue(context, candidates.any { it.type == CANDIDATE_TYPE_HALF_WIDTH_KATAKANA && it.string.contains("ﾍﾟ") })
                    if (input == "ぺ" && mode == CandidateQueryMode.NO_TAB_DEFAULT && !bunsetsu) {
                        assertEquals(context, CANDIDATE_TYPE_KATAKANA,
                            CandidateDisplayMerger.merge(candidates).first { it.string == "ペ" }.type)
                    }
                }
            }
        }
    }

    @Test
    fun asciiInputKeepsHalfWidthUppercaseAcrossQueryModes() = runBlocking {
        for (backend in ConversionBackend.entries) for (bunsetsu in listOf(false, true)) {
            val session = KanaKanjiConversionSession(engine, backend)
            for (mode in CandidateQueryMode.entries) for (englishPrediction in listOf(false, true)) {
                for (input in listOf(
                    "h8", "ab12", "8ab", "H8", "aB12",
                    ":a", ":abc", "@ab", "#ab", "(abc)", "h-8", "a-b", "ab:", "a.b2", " ab", "ab c",
                )) {
                    val result = session.query(request(input, mode, bunsetsu).copy(
                        predictionConfig = PredictionConfig(englishPredictionEnabled = englishPrediction),
                    ))
                    val context = "$backend/$bunsetsu/$mode/$englishPrediction/$input"
                    val uppercase = result.candidates.firstOrNull { it.string == input.uppercase() }
                    assertTrue("$context: ${result.candidates.map { it.string }}", uppercase != null)
                    assertEquals("$context: committed uppercase", input.uppercase(), uppercase!!.commitText)
                    assertEquals("$context: consumed input", input.length, uppercase.length.toInt())
                    assertTrue("$context: capitalized input", result.candidates.any {
                        it.string == input.replaceFirstChar { char -> char.uppercaseChar() }
                    })
                    assertTrue("$context: original input", result.candidates.any { it.string == input })
                    assertTrue("$context: full-width lowercase", result.candidates.any {
                        it.string == input.toFullWidth().lowercase()
                    })
                    assertTrue("$context: full-width uppercase", result.candidates.any {
                        it.string == input.toFullWidth().uppercase()
                    })
                }
            }
        }
    }

    @Test
    fun literalAsciiVariantsExcludeInputsWithoutAsciiLettersAndNonAsciiInput() {
        for (input in listOf("", "1234", ":", ":123", "()", "h８", "h8あ", "é1", "a\n", "a\t", "a\u007f")) {
            val candidates = engine.getCandidatesEnglishKana(input)
            assertFalse("$input: $candidates", candidates.any { it.type == 29.toByte() })
        }
    }

    @Test fun defaultScoreFlickCorrectionKeepsWholeWordCandidatesInConversion() = runBlocking {
        for (backend in ConversionBackend.entries) {
            val session = KanaKanjiConversionSession(engine, backend)
            for (mode in listOf(CandidateQueryMode.NO_TAB_DEFAULT, CandidateQueryMode.PREDICTION,
                CandidateQueryMode.CONVERSION)) {
                val result = session.query(request("せんせあ", mode, true).copy(
                    typoCorrectionJapaneseFlickEnabled = true,
                ))
                val teacher = result.candidates.first { it.string == "先生" && it.yomi == "せんせい" }
                assertEquals(4, teacher.length.toInt())
                val path = result.candidateSegmentsByString.getValue(teacher.string)
                assertEquals(1, path.size)
                assertEquals(0, path.single().inputStart)
                assertEquals(4, path.single().inputEnd)
            }
        }
    }

    @Test
    fun conversionRetainsOmissionAndFlickCorrectedLatticeCandidates() = runBlocking {
        val cases = listOf(Triple("かつこう", "がっこう", true), Triple("とえけい", "とうけい", false))
        for (backend in ConversionBackend.entries) for (bunsetsu in listOf(false, true)) {
            for ((input, correctedReading, omission) in cases) {
                val session = KanaKanjiConversionSession(engine, backend)
                val base = request(input, CandidateQueryMode.PREDICTION, bunsetsu).copy(n = 64, beamWidth = 64)
                for (both in listOf(false, true)) {
                    val corrected = base.copy(
                        omissionSearchEnabled = omission || both,
                        typoCorrectionJapaneseFlickEnabled = !omission || both,
                    )
                    for (mode in listOf(CandidateQueryMode.NO_TAB_DEFAULT, CandidateQueryMode.PREDICTION,
                        CandidateQueryMode.CONVERSION)) {
                        val result = session.query(corrected.copy(mode = mode))
                        val candidate = result.candidates.firstOrNull {
                            it.yomi == correctedReading && it.length.toInt() == input.length
                        }
                        assertTrue("Missing $correctedReading: $backend/$bunsetsu/$mode/both=$both: " +
                            result.candidates.map { it.string to it.yomi }, candidate != null)
                        val expectedMask = if (omission) ConversionCorrection.OMISSION else ConversionCorrection.JAPANESE_FLICK
                        assertTrue("Missing correction provenance: $candidate", candidate!!.correctionMask and expectedMask != 0)
                        assertTrue("N-best metadata must be captured", result.bestNBestCandidate != null)
                        val path = result.candidateSegmentsByString[candidate.string].orEmpty()
                        assertTrue("Corrected candidate needs a full input path", path.isNotEmpty())
                        assertEquals(0, path.first().inputStart)
                        assertEquals(input.length, path.last().inputEnd)
                        assertEquals(candidate.string, path.joinToString("") { it.output })
                    }
                    // A settings change must rebuild a reused graph even with the same input.
                    val disabled = session.query(base.copy(mode = CandidateQueryMode.CONVERSION))
                    assertFalse(disabled.candidates.any { it.yomi == correctedReading })
                }
            }
        }
    }

    @Test
    fun correctedConversionMatchesBackendsAcrossEditsAndModeChanges() = runBlocking {
        for (bunsetsu in listOf(false, true)) for (omission in listOf(false, true)) {
            for (typo in listOf(false, true)) {
                val legacy = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
                val incremental = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                for ((input, mode) in listOf(
                    "かつ" to CandidateQueryMode.PREDICTION,
                    "かつこう" to CandidateQueryMode.PREDICTION,
                    "かつこう" to CandidateQueryMode.CONVERSION,
                    "かつこうにいく" to CandidateQueryMode.CONVERSION,
                    "かつこう" to CandidateQueryMode.CONVERSION,
                    "とえけい" to CandidateQueryMode.CONVERSION,
                    "とえけい" to CandidateQueryMode.NO_TAB_DEFAULT,
                )) {
                    val query = request(input, mode, bunsetsu).copy(
                        omissionSearchEnabled = omission, typoCorrectionJapaneseFlickEnabled = typo,
                    )
                    val expected = legacy.query(query)
                    val actual = incremental.query(query)
                    assertEquals("$input/$mode/$bunsetsu/$omission/$typo", expected.candidates.fingerprint(),
                        actual.candidates.fingerprint())
                    assertEquals(expected.candidateSegmentsByString, actual.candidateSegmentsByString)
                    assertEquals(expected.bunsetsuResult?.splitPatterns, actual.bunsetsuResult?.splitPatterns)
                }
            }
        }
    }

    @Test
    fun correctedSentenceKeepsItsDisplayAcrossSegmentLoadingAndBoundaryChanges() = runBlocking {
        for (backend in ConversionBackend.entries) {
            val session = KanaKanjiConversionSession(engine, backend)
            val query = request("かつこうにいく", CandidateQueryMode.PREDICTION, true).copy(
                n = 64, omissionSearchEnabled = true,
            )
            val result = session.query(query)
            val selected = result.candidates.first { it.string == "学校に行く" && it.yomi == "がっこうにいく" }
            val snapshot = BunsetsuConversionSnapshot(query.input, listOf(selected), result.candidateSegmentsByString)
            for (boundaries in listOf(emptyList(), listOf(4), listOf(4, 5))) {
                val segments = buildConvertedBunsetsuSegments(query.input, boundaries, snapshot)
                assertEquals(selected.string, segments.joinToString("") { it.displayText })
                for (index in segments.indices.reversed()) {
                    val segment = segments[index]
                    val alternatives = session.query(query.copy(input = segment.reading, mode = CandidateQueryMode.CONVERSION))
                    assertTrue("Conversion must not add predictive completions",
                        alternatives.candidates.all { it.length.toInt() <= segment.reading.length })
                    val loaded = mergeBunsetsuCandidates(segment,
                        alternatives.candidates.filter { it.length.toInt() == segment.reading.length })
                    assertEquals(segment.displayText, loaded.candidates[loaded.selectedIndex].string)
                    if (segment.reading == "かつこう") {
                        assertTrue("Moving to the corrected segment must load its alternatives",
                            loaded.candidates.any { it.string == "学校" && it.yomi == "がっこう" })
                    }
                }
            }
        }
    }

    @Test
    fun correctedBunsetsuCandidatesRemainSelectableWithoutReplacingInitialDisplay() = runBlocking {
        for (backend in ConversionBackend.entries) {
            val session = KanaKanjiConversionSession(engine, backend)
            val query = request("かつこう", CandidateQueryMode.PREDICTION, true).copy(
                n = 64, beamWidth = 64, omissionSearchEnabled = true, omissionSearchOffsetScore = 0,
            )
            val prediction = session.query(query)
            val corrected = prediction.candidates.first { it.yomi == "がっこう" }
            val snapshot = BunsetsuConversionSnapshot(query.input, listOf(corrected), prediction.candidateSegmentsByString)
            val original = buildConvertedBunsetsuSegments(query.input, emptyList(), snapshot).single()
            val alternatives = session.query(query.copy(mode = CandidateQueryMode.CONVERSION))
            val merged = mergeBunsetsuCandidates(original,
                alternatives.candidates.filter { it.length.toInt() == query.input.length })
            assertEquals(corrected.string, merged.displayText)
            assertEquals(corrected.string, merged.candidates[merged.selectedIndex].string)
            assertTrue(merged.candidates.any { it.yomi == "がっこう" })
            assertTrue(merged.candidates.all { it.length.toInt() == query.input.length })
            // Cancel to raw input, then re-enter: a prior segment query cannot drop corrections.
            session.query(query.copy(input = "かつ", mode = CandidateQueryMode.NO_TAB_DEFAULT))
            val reentered = session.query(query.copy(mode = CandidateQueryMode.CONVERSION))
            assertEquals(alternatives.candidates.fingerprint(), reentered.candidates.fingerprint())
        }
    }

    @Test
    fun bunsetsuDisplayPreservesFullLatticeResultAcrossBackendsAndCandidateLoading() = runBlocking {
        val input = "あしたはとうきょうにいきます"
        for (backend in ConversionBackend.entries) {
            val session = KanaKanjiConversionSession(engine, backend)
            for (mode in listOf(CandidateQueryMode.NO_TAB_DEFAULT, CandidateQueryMode.PREDICTION, CandidateQueryMode.CONVERSION)) {
                val query = request(input, mode, bunsetsu = true)
                val result = session.query(query)
                val first = result.candidates.first()
                val splits = result.bunsetsuResult!!.primarySplitPositions
                assertTrue("$backend/$mode must have multiple bunsetsu", splits.size >= 2)
                val segments = buildConvertedBunsetsuSegments(
                    input, splits,
                    BunsetsuConversionSnapshot(input, result.candidates, result.candidateSegmentsByString),
                )
                assertTrue("$backend/$mode must provide exact paths", segments.all { it.hasConvertedDisplay })
                assertEquals(first.string, segments.joinToString("") { it.displayText })
                for (segment in segments) {
                    val alternatives = session.query(request(segment.reading, CandidateQueryMode.CONVERSION, true))
                    val loaded = mergeBunsetsuCandidates(segment, alternatives.candidates.filter {
                        it.length.toInt() == segment.reading.length
                    })
                    assertEquals(segment.displayText, loaded.displayText)
                    assertEquals(segment.displayText, loaded.candidates[loaded.selectedIndex].string)
                }
                // Collection changes metadata only, not the converter's scores or ordering.
                val withoutPaths = session.query(query.copy(collectCandidateSegments = false))
                assertEquals(result.candidates.fingerprint(), withoutPaths.candidates.fingerprint())
            }
        }
    }

    @Test
    fun incrementalSessionMatchesLegacyAcrossModesAndBunsetsu() = runBlocking {
        val legacy = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
        val incremental = KanaKanjiConversionSession(
            engine,
            ConversionBackend.INCREMENTAL_SESSION,
        )
        val transitions = listOf(
            "き" to CandidateQueryMode.PREDICTION,
            "きょ" to CandidateQueryMode.PREDICTION,
            "きょう" to CandidateQueryMode.PREDICTION,
            "きょう" to CandidateQueryMode.CONVERSION,
            "きょう" to CandidateQueryMode.NO_TAB_DEFAULT,
            "きょう" to CandidateQueryMode.EISUKANA,
            "きょうは" to CandidateQueryMode.PREDICTION,
        )

        for (bunsetsu in listOf(false, true)) {
            for ((input, mode) in transitions) {
                val request = request(input, mode, bunsetsu)
                val legacyResult = legacy.query(request)
                val incrementalResult = incremental.query(request)

                assertEquals(
                    "$input/$mode/bunsetsu=$bunsetsu candidates",
                    legacyResult.candidates.fingerprint(),
                    incrementalResult.candidates.fingerprint(),
                )
                assertEquals(
                    "$input/$mode/bunsetsu=$bunsetsu splits",
                    legacyResult.bunsetsuResult?.splitPatterns,
                    incrementalResult.bunsetsuResult?.splitPatterns,
                )
                assertEquals(
                    "$input/$mode/bunsetsu=$bunsetsu split map",
                    legacyResult.bunsetsuResult?.splitPatternByCandidateString,
                    incrementalResult.bunsetsuResult?.splitPatternByCandidateString,
                )
                assertEquals(
                    "$input/$mode/bunsetsu=$bunsetsu conversion segments",
                    legacyResult.candidateSegmentsByString,
                    incrementalResult.candidateSegmentsByString,
                )
            }
        }
    }

    @Test
    fun requestDateCandidateConfigIsAppliedToFlatAndBunsetsuResults() = runBlocking {
        val config = DateCandidateConfig(
            order = listOf(DateCandidateFormat.WEEKDAY_LONG, DateCandidateFormat.YEAR_MONTH_DAY),
            enabledFormats = setOf(DateCandidateFormat.WEEKDAY_LONG, DateCandidateFormat.YEAR_MONTH_DAY),
        )
        val expectedOrder = listOf(DateCandidateFormat.WEEKDAY_LONG, DateCandidateFormat.YEAR_MONTH_DAY)
        val japaneseModes = listOf(
            CandidateQueryMode.NO_TAB_DEFAULT,
            CandidateQueryMode.PREDICTION,
            CandidateQueryMode.CONVERSION,
        )

        for (backend in ConversionBackend.entries) {
            val session = KanaKanjiConversionSession(engine, backend)
            for (mode in japaneseModes) {
                for (bunsetsu in listOf(false, true)) {
                    val result = session.query(
                        request("きょう", mode, bunsetsu).copy(dateCandidateConfig = config),
                    )

                    assertEquals("$backend/$mode/bunsetsu=$bunsetsu flat", expectedOrder,
                        result.candidates.mapNotNull { it.dateFormat })
                    if (bunsetsu) {
                        assertEquals("$backend/$mode bunsetsu result", expectedOrder,
                            result.bunsetsuResult?.candidates.orEmpty().mapNotNull { it.dateFormat })
                    } else {
                        assertEquals("$backend/$mode no bunsetsu result", null, result.bunsetsuResult)
                    }
                }
            }

            val englishKanaResult = session.query(
                request("きょう", CandidateQueryMode.EISUKANA, bunsetsu = false)
                    .copy(dateCandidateConfig = config),
            )
            assertEquals(expectedOrder, englishKanaResult.candidates.mapNotNull { it.dateFormat })
            assertEquals(null, englishKanaResult.bunsetsuResult)
        }

        val incremental = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        val firstResult = incremental.query(
            request("きょう", CandidateQueryMode.PREDICTION, bunsetsu = false)
                .copy(dateCandidateConfig = config),
        )
        assertEquals(expectedOrder, firstResult.candidates.mapNotNull { it.dateFormat })

        val changedConfig = DateCandidateConfig(
            order = listOf(DateCandidateFormat.MONTH_DAY),
            enabledFormats = setOf(DateCandidateFormat.MONTH_DAY),
        )
        val changedResult = incremental.query(
            request("きょう", CandidateQueryMode.PREDICTION, bunsetsu = false)
                .copy(dateCandidateConfig = changedConfig),
        )
        assertEquals(
            listOf(DateCandidateFormat.MONTH_DAY),
            changedResult.candidates.mapNotNull { it.dateFormat },
        )
    }

    @Test
    fun segmentCollectionUsesExactPathNodesWhenBunsetsuDisplayIsDisabled() = runBlocking {
        val result = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY).query(
            request("ひを", CandidateQueryMode.CONVERSION, bunsetsu = false),
        )

        assertEquals(
            listOf(Triple(0, 1, "火"), Triple(1, 2, "を")),
            result.candidateSegmentsByString.getValue("火を").map {
                Triple(it.inputStart, it.inputEnd, it.output)
            },
        )
        assertEquals(null, result.bunsetsuResult)
    }

    @Test
    fun conversionKeepsExactSymbolEmojiEmoticonAndValueBasedNumberCandidates() = runBlocking {
        val session = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)

        val neko = session.query(request("ねこ", CandidateQueryMode.CONVERSION, bunsetsu = false))
        assertTrue(neko.candidates.map { it.string }.any { it.contains("🐈") })

        val niko = session.query(request("にこ", CandidateQueryMode.CONVERSION, bunsetsu = false))
        assertTrue(niko.candidates.map { it.string }.contains("(^o^)"))

        val ichi = session.query(request("いち", CandidateQueryMode.CONVERSION, bunsetsu = false))
        assertTrue(ichi.candidates.map { it.string }.contains("①"))
    }

    @Test
    fun predictionIncludesExactSymbolEmojiEmoticonCandidates() = runBlocking {
        val session = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)

        val exactEmoji = session.query(
            request("ねこ", CandidateQueryMode.PREDICTION, bunsetsu = false),
        )
        assertTrue(exactEmoji.candidates.map { it.string }.any { it.contains("🐈") })

        val exactEmojiWithBunsetsu = session.query(
            request("ねこ", CandidateQueryMode.PREDICTION, bunsetsu = true),
        )
        assertTrue(exactEmojiWithBunsetsu.candidates.map { it.string }.any { it.contains("🐈") })

        val exactEmoticon = session.query(
            request("にこ", CandidateQueryMode.PREDICTION, bunsetsu = false),
        )
        assertTrue(exactEmoticon.candidates.map { it.string }.contains("(^o^)"))

        val exactEmoticonWithBunsetsu = session.query(
            request("にこ", CandidateQueryMode.PREDICTION, bunsetsu = true),
        )
        assertTrue(exactEmoticonWithBunsetsu.candidates.map { it.string }.contains("(^o^)"))

        val exactSymbol = session.query(
            request("さんかく", CandidateQueryMode.PREDICTION, bunsetsu = false),
        )
        assertTrue(exactSymbol.candidates.any { it.type.toInt() == 13 })

        val prefixEmoji = session.query(
            request("うれし", CandidateQueryMode.PREDICTION, bunsetsu = false),
        )
        assertTrue(prefixEmoji.candidates.any { it.type.toInt() == 11 })

        val prefixEmoticon = session.query(
            request("にこに", CandidateQueryMode.PREDICTION, bunsetsu = false),
        )
        assertTrue(prefixEmoticon.candidates.any { it.type.toInt() == 12 })

        val prefixSymbol = session.query(
            request("さんか", CandidateQueryMode.PREDICTION, bunsetsu = false),
        )
        assertTrue(prefixSymbol.candidates.any { it.type.toInt() == 13 })

        val disabledConfig = PredictionConfig(symbolEmojiEnabled = false)
        val disabledPrefixEmoji = session.query(
            request("うれし", CandidateQueryMode.PREDICTION, bunsetsu = false).copy(
                predictionConfig = disabledConfig,
            ),
        )
        assertTrue(disabledPrefixEmoji.candidates.none { it.type.toInt() == 11 })

        val disabledPrefixEmoticon = session.query(
            request("にこに", CandidateQueryMode.PREDICTION, bunsetsu = false).copy(
                predictionConfig = disabledConfig,
            ),
        )
        assertTrue(disabledPrefixEmoticon.candidates.none { it.type.toInt() == 12 })

        val disabledPrefixSymbol = session.query(
            request("さんか", CandidateQueryMode.PREDICTION, bunsetsu = false).copy(
                predictionConfig = disabledConfig,
            ),
        )
        assertTrue(disabledPrefixSymbol.candidates.none { it.type.toInt() == 13 })
    }

    @Test
    fun symbolEmojiCandidateDisplaySettingsHideCandidatesInEveryMode() = runBlocking {
        val session = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
        val hiddenConfig = PredictionConfig(
            showSymbolCandidates = false,
            showEmojiCandidates = false,
            showEmoticonCandidates = false,
        )

        for (mode in listOf(
            CandidateQueryMode.PREDICTION,
            CandidateQueryMode.CONVERSION,
            CandidateQueryMode.NO_TAB_DEFAULT,
        )) {
            for (bunsetsu in listOf(false, true)) {
                val neko = session.query(
                    request("ねこ", mode, bunsetsu).copy(predictionConfig = hiddenConfig),
                )
                assertFalse(
                    "$mode/bunsetsu=$bunsetsu emoji",
                    neko.candidates.any { it.string.contains("🐈") },
                )

                val niko = session.query(
                    request("にこ", mode, bunsetsu).copy(predictionConfig = hiddenConfig),
                )
                assertFalse(
                    "$mode/bunsetsu=$bunsetsu emoticon",
                    niko.candidates.any { it.string == "(^o^)" },
                )

                val ichi = session.query(
                    request("いち", mode, bunsetsu).copy(predictionConfig = hiddenConfig),
                )
                assertFalse(
                    "$mode/bunsetsu=$bunsetsu value-based symbol",
                    ichi.candidates.any { it.string == "①" },
                )
            }
        }
    }

    @Test
    fun symbolEmojiCandidateDisplaySettingsAreIndependent() = runBlocking {
        val session = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)

        val emojiHidden = session.query(
            request("ねこ", CandidateQueryMode.PREDICTION, bunsetsu = false).copy(
                predictionConfig = PredictionConfig(showEmojiCandidates = false),
            ),
        )
        assertFalse(emojiHidden.candidates.any { it.string.contains("🐈") })
        assertTrue(
            session.query(request("にこ", CandidateQueryMode.PREDICTION, false))
                .candidates.any { it.string == "(^o^)" },
        )
        assertTrue(
            session.query(request("さんかく", CandidateQueryMode.PREDICTION, false))
                .candidates.any { it.type.toInt() == 13 },
        )

        val emoticonHidden = session.query(
            request("にこ", CandidateQueryMode.PREDICTION, bunsetsu = false).copy(
                predictionConfig = PredictionConfig(showEmoticonCandidates = false),
            ),
        )
        assertFalse(emoticonHidden.candidates.any { it.string == "(^o^)" })
        assertTrue(
            session.query(request("ねこ", CandidateQueryMode.PREDICTION, false))
                .candidates.any { it.string.contains("🐈") },
        )

        val symbolHidden = session.query(
            request("さんかく", CandidateQueryMode.PREDICTION, bunsetsu = false).copy(
                predictionConfig = PredictionConfig(showSymbolCandidates = false),
            ),
        )
        assertTrue(symbolHidden.candidates.none { it.type.toInt() == 13 })
        assertFalse(
            session.query(
                request("いち", CandidateQueryMode.CONVERSION, false).copy(
                    predictionConfig = PredictionConfig(showSymbolCandidates = false),
                ),
            )
                .candidates.any { it.string == "①" },
        )
        assertTrue(
            session.query(request("ねこ", CandidateQueryMode.PREDICTION, false))
                .candidates.any { it.string.contains("🐈") },
        )
    }

    @Test
    fun fullWidthBracketsReturnRelatedSymbolCandidatesInEveryJapaneseMode() = runBlocking {
        val expectedByInput = mapOf(
            "（" to listOf("（", "(", "「", "『", "【", "［", "〈", "《"),
            "）" to listOf("）", ")", "」", "』", "】", "］", "〉", "》"),
            "［" to listOf("［", "[", "（", "「"),
            "］" to listOf("］", "]", "）", "」"),
            "（）" to listOf("（）", "()", "「」", "『』", "【】"),
            "－＞" to listOf("→"),
            "！＝" to listOf("≠"),
        )
        val modes = listOf(
            CandidateQueryMode.NO_TAB_DEFAULT,
            CandidateQueryMode.PREDICTION,
            CandidateQueryMode.CONVERSION,
        )

        for (backend in ConversionBackend.entries) {
            val session = KanaKanjiConversionSession(engine, backend)
            try {
                for ((input, expectedSymbols) in expectedByInput) {
                    for (bunsetsu in listOf(false, true)) {
                        val mergedStringsByMode = LinkedHashMap<CandidateQueryMode, List<String>>()
                        for (mode in modes) {
                            val result = session.query(request(input, mode, bunsetsu))
                            val merged = CandidateDisplayMerger.merge(result.candidates)
                            val strings = merged.map { it.string }
                            val context = "$backend/input=$input/mode=$mode/bunsetsu=$bunsetsu -> $strings"
                            for (expected in expectedSymbols) {
                                assertTrue("Missing '$expected' for $context", expected in strings)
                            }
                            if (input == "（" || input == "）") {
                                assertEquals(
                                    "Top candidate must stay the typed full-width bracket for $context",
                                    input,
                                    strings.firstOrNull(),
                                )
                            }
                            assertTrue(
                                "All non-partial candidates must preserve input length for $context",
                                result.candidates
                                    .filter { it.type != CANDIDATE_TYPE_PARTIAL }
                                    .all { it.effectiveLength == input.length },
                            )
                            mergedStringsByMode[mode] = strings
                        }
                        assertEquals(
                            "PREDICTION must match NO_TAB_DEFAULT for $backend/input=$input/bunsetsu=$bunsetsu",
                            mergedStringsByMode.getValue(CandidateQueryMode.NO_TAB_DEFAULT),
                            mergedStringsByMode.getValue(CandidateQueryMode.PREDICTION),
                        )
                    }
                }

                // Already half-width brackets stay consistent between NO_TAB_DEFAULT and PREDICTION.
                for (input in listOf("(", ")")) {
                    for (bunsetsu in listOf(false, true)) {
                        val original = CandidateDisplayMerger.merge(
                            session.query(request(input, CandidateQueryMode.NO_TAB_DEFAULT, bunsetsu)).candidates,
                        ).map { it.string }
                        val prediction = CandidateDisplayMerger.merge(
                            session.query(request(input, CandidateQueryMode.PREDICTION, bunsetsu)).candidates,
                        ).map { it.string }
                        assertEquals(
                            "$backend/input=$input/bunsetsu=$bunsetsu PREDICTION must match NO_TAB_DEFAULT",
                            original,
                            prediction,
                        )
                    }
                }

                // Exact bracket symbols still appear in PREDICTION when completion settings are OFF
                // as long as showSymbolCandidates remains ON.
                val completionOffConfig = PredictionConfig(
                    japanesePredictionEnabled = false,
                    symbolEmojiEnabled = false,
                    showSymbolCandidates = true,
                )
                for (input in listOf("（", "）")) {
                    for (bunsetsu in listOf(false, true)) {
                        val result = session.query(
                            request(input, CandidateQueryMode.PREDICTION, bunsetsu)
                                .copy(predictionConfig = completionOffConfig),
                        )
                        val expectedHalf = if (input == "（") "(" else ")"
                        assertTrue(
                            "$backend/input=$input/bunsetsu=$bunsetsu expected $expectedHalf",
                            result.candidates.any { it.string == expectedHalf },
                        )
                    }
                }
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun fullWidthBracketsSurviveIncrementalEditsAndNonSymbolEdgeInputs() = runBlocking {
        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            for (bunsetsu in listOf(false, true)) {
                // Append "（" -> "（）", then backspace back to "（".
                val firstOpen = session.query(request("（", CandidateQueryMode.PREDICTION, bunsetsu))
                assertTrue(firstOpen.candidates.any { it.string == "(" })

                val pair = session.query(request("（）", CandidateQueryMode.PREDICTION, bunsetsu))
                assertTrue(pair.candidates.any { it.string == "()" })
                assertTrue(pair.candidates.any { it.string == "「」" })

                val backToOpen = session.query(request("（", CandidateQueryMode.PREDICTION, bunsetsu))
                assertTrue(backToOpen.candidates.any { it.string == "(" })
                assertTrue(backToOpen.candidates.any { it.string == "「" })

                // Transition from kana -> mixed kana+bracket -> standalone bracket.
                session.query(request("あ", CandidateQueryMode.PREDICTION, bunsetsu))
                val mixed = session.query(request("あ（", CandidateQueryMode.PREDICTION, bunsetsu))
                assertFalse(mixed.candidates.any { it.string == "「" })

                val afterMixed = session.query(request("（", CandidateQueryMode.PREDICTION, bunsetsu))
                assertTrue(afterMixed.candidates.any { it.string == "(" })

                // Whitespace-containing and surrogate-pair inputs must not crash or leak bracket lists.
                val withSpace = session.query(request("（ ", CandidateQueryMode.PREDICTION, bunsetsu))
                assertFalse(withSpace.candidates.any { it.string == "「" })

                val emoji = session.query(request("😀", CandidateQueryMode.PREDICTION, bunsetsu))
                assertFalse(emoji.candidates.any { it.string == "(" })
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun fullWidthBracketsRespectShowSymbolCandidatesSettingAndInputLength() = runBlocking {
        val session = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
        val hiddenConfig = PredictionConfig(showSymbolCandidates = false)
        try {
            for (mode in listOf(
                CandidateQueryMode.NO_TAB_DEFAULT,
                CandidateQueryMode.PREDICTION,
                CandidateQueryMode.CONVERSION,
            )) {
                for (bunsetsu in listOf(false, true)) {
                    val open = session.query(
                        request("（", mode, bunsetsu).copy(predictionConfig = hiddenConfig),
                    )
                    assertFalse(
                        "$mode/bunsetsu=$bunsetsu should hide related open brackets",
                        open.candidates.any { it.string == "(" || it.string == "「" },
                    )

                    val close = session.query(
                        request("）", mode, bunsetsu).copy(predictionConfig = hiddenConfig),
                    )
                    assertFalse(
                        "$mode/bunsetsu=$bunsetsu should hide related close brackets",
                        close.candidates.any { it.string == ")" || it.string == "」" },
                    )

                    // NFKC-expanding symbols (e.g. "…" -> "...") must still report input length (1),
                    // not the expanded NFKC string length (3), so tail filtering stays consistent.
                    val ellipsis = session.query(request("…", mode, bunsetsu))
                    assertTrue(
                        "$mode/bunsetsu=$bunsetsu ellipsis should include related symbol candidates",
                        ellipsis.candidates.any { it.string == "…" || it.string == "..." },
                    )
                    assertTrue(
                        "$mode/bunsetsu=$bunsetsu ellipsis effectiveLength must match input length",
                        ellipsis.candidates.all { it.effectiveLength == 1 },
                    )
                }
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun cancelledInPlaceAppendIsDiscardedBeforeNextRequest() = runBlocking {
        val localEngine = TestEngineFactory.create()
        val repository = mock<UserDictionaryRepository>()
        var failDuringAppend = false
        var lookupCount = 0
        whenever(repository.commonPrefixSearchInUserDict(any())).thenAnswer {
            lookupCount++
            if (failDuringAppend && lookupCount == 3) {
                throw kotlinx.coroutines.CancellationException("controlled partial append")
            }
            emptyList<UserWord>()
        }
        whenever(repository.exactMatchesForConversion(any())).thenAnswer {
            lookupCount++
            if (failDuringAppend && lookupCount == 3) {
                throw kotlinx.coroutines.CancellationException("controlled partial append")
            }
            emptyList<UserWord>()
        }
        val incremental = KanaKanjiConversionSession(
            localEngine,
            ConversionBackend.INCREMENTAL_SESSION,
        )
        incremental.query(
            request("きょ", CandidateQueryMode.PREDICTION, true).copy(
                userDictionaryRepository = repository,
            ),
        )

        failDuringAppend = true
        lookupCount = 0
        var cancellationObserved = false
        try {
            incremental.query(
                request("きょう", CandidateQueryMode.PREDICTION, true).copy(
                    userDictionaryRepository = repository,
                ),
            )
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancellationObserved = true
        }
        assertTrue(cancellationObserved)
        assertEquals("きょ", incremental.committedInput())

        failDuringAppend = false
        lookupCount = 0
        val recovered = incremental.query(
            request("きょうは", CandidateQueryMode.PREDICTION, true).copy(
                userDictionaryRepository = repository,
            ),
        )
        val rebuilt = KanaKanjiConversionSession(localEngine, ConversionBackend.LEGACY).query(
            request("きょうは", CandidateQueryMode.PREDICTION, true).copy(
                userDictionaryRepository = repository,
            ),
        )
        assertEquals(rebuilt.candidates.fingerprint(), recovered.candidates.fingerprint())
        assertEquals(rebuilt.bunsetsuResult?.splitPatterns, recovered.bunsetsuResult?.splitPatterns)
        assertEquals("きょうは", incremental.committedInput())
    }

    @Test
    fun completedGraphSurvivesCancellationAfterForwardDp() = runBlocking {
        val localEngine = TestEngineFactory.create()
        val incremental = KanaKanjiConversionSession(
            localEngine,
            ConversionBackend.INCREMENTAL_SESSION,
        )
        incremental.query(request("きょ", CandidateQueryMode.PREDICTION, true))

        var cancelAfterForwardDp = true
        incremental.setAfterForwardDpForTest {
            if (cancelAfterForwardDp) {
                cancelAfterForwardDp = false
                throw kotlinx.coroutines.CancellationException("controlled post-forward cancellation")
            }
        }
        var cancellationObserved = false
        try {
            incremental.query(request("きょう", CandidateQueryMode.PREDICTION, true))
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancellationObserved = true
        }

        assertTrue(cancellationObserved)
        assertEquals("きょう", incremental.committedInput())

        incremental.setAfterForwardDpForTest(null)
        val recovered = incremental.query(request("きょうは", CandidateQueryMode.PREDICTION, true))
        val rebuilt = KanaKanjiConversionSession(localEngine, ConversionBackend.LEGACY).query(
            request("きょうは", CandidateQueryMode.PREDICTION, true),
        )
        assertEquals(rebuilt.candidates.fingerprint(), recovered.candidates.fingerprint())
        assertEquals(rebuilt.bunsetsuResult?.splitPatterns, recovered.bunsetsuResult?.splitPatterns)
        assertEquals("きょうは", incremental.committedInput())
    }

    @Test
    fun oneCharacterAppendReusesCommittedForwardDpAndMatchesLegacy() = runBlocking {
        val localEngine = TestEngineFactory.create()
        val incremental = KanaKanjiConversionSession(
            localEngine,
            ConversionBackend.INCREMENTAL_SESSION,
        ).also { it.enablePerformanceProbe() }
        val legacy = KanaKanjiConversionSession(localEngine, ConversionBackend.LEGACY)

        incremental.query(request("きょう", CandidateQueryMode.PREDICTION, true))
        val incrementalResult = incremental.query(
            request("きょうは", CandidateQueryMode.PREDICTION, true),
        )
        val legacyResult = legacy.query(
            request("きょうは", CandidateQueryMode.PREDICTION, true),
        )

        assertTrue(incremental.performanceSnapshot()?.forwardDpReused == true)
        assertEquals(legacyResult.candidates.fingerprint(), incrementalResult.candidates.fingerprint())
        assertEquals(
            legacyResult.bunsetsuResult?.splitPatterns,
            incrementalResult.bunsetsuResult?.splitPatterns,
        )
    }

    @Test
    fun tailDakutenSubstitutionReusesPrefixAndMatchesLegacy() = runBlocking {
        for (bunsetsu in listOf(false, true)) {
            for (omissionAndFlick in listOf(false, true)) {
                val legacy = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
                val incremental = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                incremental.enablePerformanceProbe()

                val sequence = listOf(
                    "わたしのなま",
                    "わたしのなまえ",
                    "わたしのなまえは",
                    "わたしのなまえはな",
                    "わたしのなまえはなか",
                    "わたしのなまえはなかの",
                    "わたしのなまえはなかのて",
                    "わたしのなまえはなかので", // dakuten swap て->で must reuse len=11 prefix & forwardDp
                    "わたしのなまえはなかのです",
                    "わたしのなまえはなかので", // 1-char backspace
                    "わたしのなまえはなかのて", // swap back
                )
                for ((stepIndex, input) in sequence.withIndex()) {
                    val req = request(input, CandidateQueryMode.NO_TAB_DEFAULT, bunsetsu).copy(
                        n = 8,
                        omissionSearchEnabled = omissionAndFlick,
                        typoCorrectionJapaneseFlickEnabled = omissionAndFlick,
                    )
                    val legacyRes = legacy.query(req)
                    val incRes = incremental.query(req)
                    assertEquals(
                        "Parity mismatch for '$input' (bunsetsu=$bunsetsu, corr=$omissionAndFlick)",
                        legacyRes.candidates.fingerprint(),
                        incRes.candidates.fingerprint(),
                    )
                    if (stepIndex == 7 && !bunsetsu) {
                        val snap = incremental.performanceSnapshot()!!
                        assertTrue("Expected graph append reuse on dakuten swap ($input)", snap.graphAppendReused)
                        assertTrue("Expected forwardDp reuse on dakuten swap ($input)", snap.forwardDpReused)
                    }
                }

                // Double-cycle は -> ば -> ぱ must keep reusing the len-1 prefix on both taps.
                val haSeq = listOf(
                    "わたしのなまえ",
                    "わたしのなまえは",
                    "わたしのなまえはは",
                    "わたしのなまえはば",
                    "わたしのなまえはぱ",
                )
                for (input in haSeq) {
                    val req = request(input, CandidateQueryMode.NO_TAB_DEFAULT, bunsetsu).copy(
                        n = 8,
                        omissionSearchEnabled = omissionAndFlick,
                        typoCorrectionJapaneseFlickEnabled = omissionAndFlick,
                    )
                    val legacyRes = legacy.query(req)
                    val incRes = incremental.query(req)
                    assertEquals(
                        "Double-cycle parity mismatch for '$input' (bunsetsu=$bunsetsu, corr=$omissionAndFlick)",
                        legacyRes.candidates.fingerprint(),
                        incRes.candidates.fingerprint(),
                    )
                    if (input == "わたしのなまえはば" || input == "わたしのなまえはぱ") {
                        val snap = incremental.performanceSnapshot()!!
                        assertTrue("Expected graph reuse on '$input'", snap.graphAppendReused)
                        assertTrue("Expected forwardDp reuse on '$input'", snap.forwardDpReused)
                    }
                }
            }
        }
    }

    @Test fun manualLearnedScoreFlagSurvivesBunsetsuConversionAcrossBothBackends() = runBlocking {
        val manualEntry = LearnEntity(
            id = 1,
            input = "きしょう",
            out = "徽章",
            score = 500,
            baseScore = 500,
            usageCount = 1,
            explicitCount = 1,
            isManualScore = true,
        )
        val learnRepo = mock<LearnRepository>()
        whenever(learnRepo.findExactMatchesForConversion("きしょう")).thenReturn(listOf(manualEntry))
        whenever(learnRepo.findCommonPrefixes("きしょう")).thenReturn(listOf(manualEntry))
        whenever(learnRepo.findSuffixMatchesForConversion("きしょう", 4)).thenReturn(listOf(0 to manualEntry))
        whenever(learnRepo.findSuffixMatchesForConversion("きしょう", 1)).thenReturn(emptyList())
        whenever(learnRepo.findSuffixMatchesForConversion("きしょう", 2)).thenReturn(emptyList())
        whenever(learnRepo.findSuffixMatchesForConversion("きしょう", 3)).thenReturn(emptyList())

        for (backend in ConversionBackend.entries) {
            val session = KanaKanjiConversionSession(engine, backend)
            try {
                val result = session.query(
                    request("きしょう", CandidateQueryMode.CONVERSION, bunsetsu = false).copy(
                        learnRepository = learnRepo,
                        learningStrength = LearningStrength.LOW,
                    ),
                )
                val emblem = result.candidates.firstOrNull { it.string == "徽章" }
                assertTrue("Expected 徽章 candidate for $backend", emblem != null)
                assertTrue(
                    "Expected isManualLearnedScore=true for $backend in bunsetsu conversion path",
                    emblem!!.isManualLearnedScore,
                )

                val pool = JointCandidatePoolBuilder.buildPool(
                    rawInput = "きしょう",
                    layerACandidates = result.candidates,
                    learningStrength = LearningStrength.LOW,
                    hasExternalContext = true,
                )
                val emblemInput = pool.first { it.surface == "徽章" }
                assertTrue("Expected 徽章 pinned in Nazuna under LOW for $backend", emblemInput.isUserOrLearnedExact)
                assertFalse(emblemInput.isLearnedExactOnly)

                val lmScores = FloatArray(pool.size) { idx ->
                    if (pool[idx].surface == "徽章") -9.0f else -1.0f
                }
                val fused = JointCandidateFusion.fuseAndRank(
                    candidates = pool,
                    lmScores = lmScores,
                    hasExternalContext = true,
                    rawInputLength = 4,
                    learningStrength = LearningStrength.LOW,
                )!!
                assertEquals("Expected 徽章 to remain Rank #1 for $backend", "徽章", fused.first().input.surface)
            } finally {
                session.close()
            }
        }
    }

    @Test fun cancellationDuringManualScoreLookupPropagatesAndRollsBackIncrementalSession() = runBlocking {
        val lookupEntered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val exactCallsForTarget = java.util.concurrent.atomic.AtomicInteger(0)

        val learnRepo = mock<LearnRepository>()
        whenever(learnRepo.findCommonPrefixes(any())).thenReturn(emptyList())
        whenever(learnRepo.findSuffixMatchesForConversion(any(), any())).thenReturn(emptyList())
        whenever(learnRepo.findExactMatchesForConversion(any())).doSuspendableAnswer { invocation ->
            val queryInput = invocation.getArgument<String>(0)
            // First call for "きしょう" happens during graph build; the second happens in
            // resolveManualLearnedOutputs() right before commitQueryTransaction().
            if (queryInput == "きしょう" && exactCallsForTarget.incrementAndGet() >= 2) {
                lookupEntered.complete(Unit)
                gate.await()
            }
            emptyList()
        }

        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            // Prime incremental session at "きしょ".
            session.query(
                request("きしょ", CandidateQueryMode.CONVERSION, bunsetsu = false).copy(
                    learnRepository = learnRepo,
                    learningStrength = LearningStrength.MEDIUM,
                ),
            )
            assertEquals("きしょ", session.committedInput())

            var queryReturnedNormally = false
            var queryThrewCancellation = false
            val job = async(Dispatchers.Default) {
                try {
                    session.query(
                        request("きしょう", CandidateQueryMode.CONVERSION, bunsetsu = false).copy(
                            learnRepository = learnRepo,
                            learningStrength = LearningStrength.MEDIUM,
                        ),
                    )
                    queryReturnedNormally = true
                } catch (e: CancellationException) {
                    queryThrewCancellation = true
                    throw e
                }
            }
            lookupEntered.await()
            job.cancelAndJoin()
            assertFalse(
                "Expected query() not to return normally when cancelled during manual score lookup",
                queryReturnedNormally,
            )
            assertTrue(
                "Expected query() to propagate CancellationException instead of swallowing it",
                queryThrewCancellation,
            )

            // Verify rollback left the incremental session transaction clean for subsequent queries.
            exactCallsForTarget.set(Int.MIN_VALUE)
            val followUp = session.query(
                request("きしょう", CandidateQueryMode.CONVERSION, bunsetsu = false).copy(
                    learnRepository = learnRepo,
                    learningStrength = LearningStrength.MEDIUM,
                ),
            )
            assertTrue(followUp.candidates.isNotEmpty())
        } finally {
            gate.cancel()
            session.close()
        }
    }

    private fun request(
        input: String,
        mode: CandidateQueryMode,
        bunsetsu: Boolean,
    ) = KanaKanjiQueryRequest(
        input = input,
        mode = mode,
        bunsetsuSeparation = bunsetsu,
        n = 4,
        enabledDictionaryCategories = emptySet(),
        userDictionaryRepository = userDictionaryRepository,
        learnRepository = null,
        omissionSearchEnabled = false,
        typoCorrectionJapaneseFlickEnabled = false,
        typoCorrectionQwertyEnglishEnabled = false,
        typoCorrectionOffsetScore = 3000,
        omissionSearchOffsetScore = 1900,
        beamWidth = 20,
        collectCandidateSegments = true,
    )

    private fun List<Candidate>.fingerprint(): List<List<Any?>> = map { candidate ->
        listOf(
            candidate.string,
            candidate.type,
            candidate.length,
            candidate.score,
            candidate.yomi,
            candidate.leftId,
            candidate.rightId,
        )
    }

    companion object {
        private lateinit var engine: com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
        private lateinit var userDictionaryRepository: UserDictionaryRepository

        @JvmStatic
        @BeforeClass
        fun setUp() {
            engine = TestEngineFactory.create()
            userDictionaryRepository = mock()
            runBlocking {
                whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any()))
                    .thenReturn(emptyList())
                whenever(userDictionaryRepository.exactMatchesForConversion(any()))
                    .thenReturn(emptyList())
            }
        }
    }
}
