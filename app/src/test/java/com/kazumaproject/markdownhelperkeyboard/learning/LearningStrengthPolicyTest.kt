package com.kazumaproject.markdownhelperkeyboard.learning

import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.PersonalCandidateMerger
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy
import com.kazumaproject.markdownhelperkeyboard.repository.LearnBigramRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class LearningStrengthPolicyTest {

    private val dayMs = 86_400_000L

    @Test
    fun resolvePreservesBackwardCompatibilityAndDefaultsFreshInstallToMedium() {
        assertEquals(
            LearningStrength.MEDIUM,
            LearningStrength.resolve(
                storedStrength = null,
                hasLegacyEnabledKey = false,
                legacyEnabled = true,
                isExistingStore = false,
            ),
        )
        assertEquals(
            LearningStrength.HIGH,
            LearningStrength.resolve(
                storedStrength = null,
                hasLegacyEnabledKey = true,
                legacyEnabled = true,
                isExistingStore = true,
            ),
        )
        assertEquals(
            LearningStrength.HIGH,
            LearningStrength.resolve(
                storedStrength = null,
                hasLegacyEnabledKey = false,
                legacyEnabled = true,
                isExistingStore = true,
            ),
        )
        assertEquals(
            LearningStrength.OFF,
            LearningStrength.resolve(
                storedStrength = null,
                hasLegacyEnabledKey = true,
                legacyEnabled = false,
                isExistingStore = true,
            ),
        )
        assertEquals(
            LearningStrength.OFF,
            LearningStrength.resolve(
                storedStrength = "high",
                hasLegacyEnabledKey = true,
                legacyEnabled = false,
                isExistingStore = true,
            ),
        )
        assertEquals(
            LearningStrength.LOW,
            LearningStrength.resolve(
                storedStrength = "low",
                hasLegacyEnabledKey = true,
                legacyEnabled = true,
                isExistingStore = true,
            ),
        )
    }

    @Test
    fun effectiveCostScalesMonotonicallyAcrossStrengthLevels() {
        val now = 100L * dayMs
        val entity = LearnEntity(
            input = "こうせい",
            out = "校正",
            baseScore = 5000,
            usageCount = 2,
            explicitCount = 1,
            lastUsedAt = now,
        )

        val highCost = LearningScorePolicy.effectiveCost(entity, nowMs = now, strength = LearningStrength.HIGH)
        val mediumCost = LearningScorePolicy.effectiveCost(entity, nowMs = now, strength = LearningStrength.MEDIUM)
        val lowCost = LearningScorePolicy.effectiveCost(entity, nowMs = now, strength = LearningStrength.LOW)

        assertTrue("Expected HIGH ($highCost) < MEDIUM ($mediumCost)", highCost < mediumCost)
        assertTrue("Expected MEDIUM ($mediumCost) < LOW ($lowCost)", mediumCost < lowCost)
        assertTrue("Expected LOW ($lowCost) < baseScore (5000)", lowCost < 5000)
    }

    @Test
    fun mediumSuppresses24hRecencyBonusForOneShotSelectionAndLowDisablesIt() {
        val t0 = 100L * dayMs
        val oneShot = LearnEntity(
            input = "こうせい",
            out = "校正",
            baseScore = 5000,
            usageCount = 1,
            explicitCount = 1,
            lastUsedAt = t0,
        )
        val established = oneShot.copy(usageCount = 2)

        val oneShotNowMedium = LearningScorePolicy.effectiveCost(oneShot, nowMs = t0, strength = LearningStrength.MEDIUM)
        val oneShotAfter12hMedium = LearningScorePolicy.effectiveCost(
            oneShot,
            nowMs = t0 + dayMs / 2,
            strength = LearningStrength.MEDIUM,
        )
        // Without 24h bonus, 12h elapsed only increases cost slightly by normal half-life decay.
        assertTrue(oneShotAfter12hMedium - oneShotNowMedium < 60)

        val establishedNowMedium = LearningScorePolicy.effectiveCost(established, nowMs = t0, strength = LearningStrength.MEDIUM)
        val establishedAfter1DayMedium = LearningScorePolicy.effectiveCost(
            established,
            nowMs = t0 + dayMs,
            strength = LearningStrength.MEDIUM,
        )
        assertTrue(establishedAfter1DayMedium > establishedNowMedium)

        val establishedNowLow = LearningScorePolicy.effectiveCost(established, nowMs = t0, strength = LearningStrength.LOW)
        val establishedAfter12hLow = LearningScorePolicy.effectiveCost(
            established,
            nowMs = t0 + dayMs / 2,
            strength = LearningStrength.LOW,
        )
        assertTrue(establishedAfter12hLow - establishedNowLow < 50)
    }

    @Test
    fun strongLearnedAndExactPinningRespectStrengthLevelsAndManualScores() {
        val oneShotExplicit = LearnEntity(input = "こうせい", out = "校正", usageCount = 1, explicitCount = 1)
        val established = LearnEntity(input = "こうせい", out = "構成", usageCount = 3, explicitCount = 2)
        val manual = LearnEntity(input = "すみれ", out = "スミレ", score = 900, usageCount = 1, explicitCount = 0, isManualScore = true)

        assertTrue(LearningScorePolicy.isStrongLearned(oneShotExplicit, LearningStrength.HIGH))
        assertFalse(LearningScorePolicy.isStrongLearned(oneShotExplicit, LearningStrength.MEDIUM))
        assertFalse(LearningScorePolicy.isStrongLearned(oneShotExplicit, LearningStrength.LOW))

        assertTrue(LearningScorePolicy.isStrongLearned(established, LearningStrength.MEDIUM))
        assertFalse(LearningScorePolicy.isStrongLearned(established, LearningStrength.LOW))
        assertTrue(PersonalCandidateMerger.shouldPinExactLearned(established, LearningStrength.MEDIUM))
        assertFalse(PersonalCandidateMerger.shouldPinExactLearned(oneShotExplicit, LearningStrength.MEDIUM))
        assertFalse(PersonalCandidateMerger.shouldPinExactLearned(established, LearningStrength.LOW))

        assertTrue(LearningScorePolicy.isStrongLearned(manual, LearningStrength.HIGH))
        assertTrue(LearningScorePolicy.isStrongLearned(manual, LearningStrength.MEDIUM))
        assertTrue(LearningScorePolicy.isStrongLearned(manual, LearningStrength.LOW))
        assertFalse(LearningScorePolicy.isStrongLearned(manual, LearningStrength.OFF))
        assertTrue(PersonalCandidateMerger.shouldPinExactLearned(manual, LearningStrength.LOW))
        assertFalse(PersonalCandidateMerger.shouldPinExactLearned(manual, LearningStrength.OFF))
    }

    @Test
    fun filterLearnedPredictionsAppliesStrengthSpecificRules() {
        val entries = listOf(
            LearnEntity(input = "きょう", out = "今日", usageCount = 1, explicitCount = 1, isPhrase = false),
            LearnEntity(input = "きょう", out = "京", usageCount = 3, explicitCount = 2, isPhrase = false),
            LearnEntity(input = "きょうと", out = "京都", usageCount = 1, explicitCount = 1, isPhrase = false),
            LearnEntity(input = "きょうかい", out = "協会", usageCount = 2, explicitCount = 1, isPhrase = false),
            LearnEntity(input = "きょうかしょ", out = "教科書", usageCount = 3, explicitCount = 2, isPhrase = false),
            LearnEntity(input = "きょうはいいてんき", out = "今日は良い天気", usageCount = 1, explicitCount = 1, isPhrase = true),
            LearnEntity(input = "きょうもよろしく", out = "今日もよろしく", usageCount = 3, explicitCount = 2, isPhrase = true),
        )

        val high = PersonalCandidateMerger.filterLearnedPredictions("きょう", entries, LearningStrength.HIGH)
        assertEquals(
            listOf("今日", "京", "京都", "協会", "教科書", "今日もよろしく"),
            high.map { it.out },
        )

        // MEDIUM: exact pinning only for established ("京"), prefix allows usage>=2 or explicit with input>=3 ("京都"),
        // one-shot phrases are suppressed.
        val medium = PersonalCandidateMerger.filterLearnedPredictions("きょう", entries, LearningStrength.MEDIUM)
        assertEquals(
            listOf("京", "京都", "協会", "教科書", "今日もよろしく"),
            medium.map { it.out },
        )

        // MEDIUM with short 2-char input does NOT show 1-shot explicit prefix ("京都").
        val mediumShort = PersonalCandidateMerger.filterLearnedPredictions("きょ", entries, LearningStrength.MEDIUM)
        assertEquals(
            listOf("京", "協会", "教科書", "今日もよろしく"),
            mediumShort.map { it.out },
        )

        // LOW: no non-manual exact pinning, no phrases, only words with usage>=3.
        val low = PersonalCandidateMerger.filterLearnedPredictions("きょう", entries, LearningStrength.LOW)
        assertEquals(listOf("教科書"), low.map { it.out })

        // OFF: nothing.
        assertTrue(PersonalCandidateMerger.filterLearnedPredictions("きょう", entries, LearningStrength.OFF).isEmpty())
    }

    @Test
    fun bigramBonusAndZeroQueryRespectStrengthLevels() {
        val now = 100L * dayMs
        val oneShot = LearnBigramEntity(prevOut = "今日", nextInput = "は", nextOut = "は", usageCount = 1, lastUsedAt = now)
        val twice = oneShot.copy(usageCount = 2)
        val thrice = oneShot.copy(usageCount = 3)

        assertTrue(LearnBigramRepository.isEligibleForZeroQuery(oneShot, now, LearningStrength.HIGH))
        assertFalse(LearnBigramRepository.isEligibleForZeroQuery(oneShot, now, LearningStrength.MEDIUM))
        assertTrue(LearnBigramRepository.isEligibleForZeroQuery(twice, now, LearningStrength.MEDIUM))
        assertFalse(LearnBigramRepository.isEligibleForZeroQuery(twice, now, LearningStrength.LOW))
        assertTrue(LearnBigramRepository.isEligibleForZeroQuery(thrice, now, LearningStrength.LOW))
        assertFalse(LearnBigramRepository.isEligibleForZeroQuery(thrice, now, LearningStrength.OFF))

        val highBonus = LearnBigramRepository.contextBonus(thrice, now, LearningStrength.HIGH)
        val mediumBonus = LearnBigramRepository.contextBonus(thrice, now, LearningStrength.MEDIUM)
        val lowBonus = LearnBigramRepository.contextBonus(thrice, now, LearningStrength.LOW)
        val offBonus = LearnBigramRepository.contextBonus(thrice, now, LearningStrength.OFF)

        assertTrue(highBonus > mediumBonus)
        assertTrue(mediumBonus > lowBonus)
        assertTrue(lowBonus > 0)
        assertEquals(0, offBonus)
    }

    @Test
    fun predictiveSearchFiltersByStrengthBeforeApplyingDisplayLimit() = runBlocking {
        val now = 100L * dayMs
        val backing = listOf(
            // Higher-ranked exact/prefix candidate with usageCount = 1 (ineligible under LOW).
            LearnEntity(
                id = 1,
                input = "きょう",
                out = "今日",
                score = 2000,
                usageCount = 1,
                explicitCount = 1,
                lastUsedAt = now,
                baseScore = 3000,
            ),
            // Next candidate with usageCount = 3 (eligible under LOW).
            LearnEntity(
                id = 2,
                input = "きょうかしょ",
                out = "教科書",
                score = 3200,
                usageCount = 3,
                explicitCount = 2,
                lastUsedAt = now - dayMs,
                baseScore = 4000,
            ),
        )
        val dao = mock<LearnDao>()
        whenever(dao.findByInputPrefix(any(), any())).doAnswer { backing }
        whenever(
            dao.predictiveSearchByInputForStrength(any(), any(), any(), any(), any(), any())
        ).doAnswer { invocation ->
            val limit = invocation.getArgument<Int>(5)
            backing.take(limit)
        }

        val repo = LearnRepository(dao)
        val results = repo.predictiveSearchByInput(
            prefix = "きょう",
            limit = 1,
            nowMs = now,
            strength = LearningStrength.LOW,
        )
        assertEquals(listOf("教科書"), results.map { it.out })
    }
}
