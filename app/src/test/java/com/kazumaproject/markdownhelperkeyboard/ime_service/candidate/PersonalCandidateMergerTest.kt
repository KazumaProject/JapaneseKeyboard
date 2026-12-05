package com.kazumaproject.markdownhelperkeyboard.ime_service.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_TEMPLATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class PersonalCandidateMergerTest {

    @Test
    fun predictionModeProtectsTopEngineCandidatesFromPrefixLearnedDisplacement() {
        val merged = PersonalCandidateMerger.merge(
            input = "あり",
            isPredictionMode = true,
            learnedCandidates = listOf(
                Candidate(
                    string = "ありがとうございます",
                    type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
                    length = 10u,
                    score = 0,
                    yomi = "ありがとうございます",
                )
            ),
            userTemplates = emptyList(),
            userDictionaryCandidates = emptyList(),
            engineCandidates = listOf(
                Candidate("有り", CANDIDATE_TYPE_CONVERSION, 2u, 3000, yomi = "あり"),
                Candidate("蟻", CANDIDATE_TYPE_CONVERSION, 2u, 3500, yomi = "あり"),
                Candidate("あり", CANDIDATE_TYPE_CONVERSION, 2u, 4000, yomi = "あり"),
            ),
        )

        assertEquals(
            listOf("有り", "蟻", "ありがとうございます", "あり"),
            merged.map { it.string },
        )
    }

    @Test
    fun exactLearnedAndUserDictionaryStayAheadOfEngineTopAndPrefixPredictions() {
        val merged = PersonalCandidateMerger.merge(
            input = "すみれ",
            isPredictionMode = true,
            learnedCandidates = listOf(
                Candidate("スミレ", CANDIDATE_TYPE_LEARNED_DICTIONARY, 3u, 1000, yomi = "すみれ"),
                Candidate("スミレキーボード", CANDIDATE_TYPE_LEARNED_DICTIONARY, 8u, 0, yomi = "すみれきーぼーど"),
            ),
            userTemplates = listOf(
                Candidate("定型文", CANDIDATE_TYPE_USER_TEMPLATE, 3u, 0, yomi = "すみれ"),
            ),
            userDictionaryCandidates = listOf(
                Candidate("菫", CANDIDATE_TYPE_USER_DICTIONARY, 3u, 2000),
                Candidate("菫色", CANDIDATE_TYPE_USER_DICTIONARY, 5u, 1500),
            ),
            engineCandidates = listOf(
                Candidate("すみれ", CANDIDATE_TYPE_CONVERSION, 3u, 2500, yomi = "すみれ"),
                Candidate("紫", CANDIDATE_TYPE_CONVERSION, 3u, 4000, yomi = "すみれ"),
            ),
        )

        assertEquals(
            listOf("定型文", "菫", "スミレ", "すみれ", "スミレキーボード", "菫色", "紫"),
            merged.map { it.string },
        )
    }

    @Test
    fun conversionModeExcludesPrefixLearnedAndPrefixUserDictionaryCandidates() {
        val merged = PersonalCandidateMerger.merge(
            input = "あり",
            isPredictionMode = false,
            learnedCandidates = listOf(
                Candidate("有り", CANDIDATE_TYPE_LEARNED_DICTIONARY, 2u, 1000, yomi = "あり"),
                Candidate("ありがとうございます", CANDIDATE_TYPE_LEARNED_DICTIONARY, 10u, 0, yomi = "ありがとうございます"),
            ),
            userTemplates = emptyList(),
            userDictionaryCandidates = listOf(
                Candidate("有明", CANDIDATE_TYPE_USER_DICTIONARY, 4u, 1000),
            ),
            engineCandidates = listOf(
                Candidate("蟻", CANDIDATE_TYPE_CONVERSION, 2u, 3000, yomi = "あり"),
            ),
        )

        assertEquals(listOf("有り", "蟻"), merged.map { it.string })
    }

    @Test
    fun filterLearnedPredictionsSuppressesOneShotPhrasesOnShortPrefix() {
        val entries = listOf(
            LearnEntity(input = "きょう", out = "今日", usageCount = 1, isPhrase = false),
            LearnEntity(input = "きょうはいいてんき", out = "今日は良い天気", usageCount = 1, isPhrase = true),
            LearnEntity(input = "きょうもよろしく", out = "今日もよろしく", usageCount = 2, isPhrase = true),
            LearnEntity(input = "きょう", out = "きょう確定フレーズ", usageCount = 1, isPhrase = true),
        )

        val shortFiltered = PersonalCandidateMerger.filterLearnedPredictions("きょう", entries)
        assertEquals(
            listOf("今日", "今日もよろしく", "きょう確定フレーズ"),
            shortFiltered.map { it.out },
        )

        val longFiltered = PersonalCandidateMerger.filterLearnedPredictions("きょうは", entries)
        assertEquals(
            listOf("今日", "今日は良い天気", "今日もよろしく", "きょう確定フレーズ"),
            longFiltered.map { it.out },
        )
    }
}
