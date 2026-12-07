package com.kazumaproject.markdownhelperkeyboard.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PredictionDictionaryQueryTest {

    private lateinit var database: AppDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun userDictionaryAppliesLimitAfterOrderingByConversionCost() = runBlocking {
        database.userWordDao().insertAll(
            listOf(
                UserWord(word = "low", reading = "かなa", posIndex = 0, posScore = 100),
                UserWord(word = "high", reading = "かなb", posIndex = 0, posScore = 900),
                UserWord(word = "middle", reading = "かなc", posIndex = 0, posScore = 300),
            )
        )

        val result = database.userWordDao().searchByReadingPrefixSuspend("かな", limit = 2)

        assertEquals(listOf("low", "middle"), result.map { it.word })
    }

    @Test
    fun learningDictionaryTreatsLowerScoresAsHigherPriorityBeforeLimit() = runBlocking {
        database.learnDao().insertAll(
            listOf(
                LearnEntity(input = "かなa", out = "low", score = 100),
                LearnEntity(input = "かなb", out = "high", score = 900),
                LearnEntity(input = "かなc", out = "middle", score = 300),
            )
        )

        val result = database.learnDao().predictiveSearchByInput(
            prefix = "かな",
            prefixUpperBound = "かな\uFFFF",
            limit = 2,
        )

        assertEquals(listOf("low", "middle"), result.map { it.out })
    }

    @Test
    fun lowStrengthPredictionIsNotCrowdedOutBy24SingleUseCandidates() = runBlocking {
        val now = 1_700_000_000_000L
        val singleUseCrowders = (1..24).map { idx ->
            LearnEntity(
                input = "ごじゅう%02d".format(idx),
                out = "単発候補$idx",
                score = 1000 + idx,
                usageCount = 1,
                explicitCount = 1,
                lastUsedAt = now,
                baseScore = 2000,
            )
        }
        val eligibleTarget = LearnEntity(
            input = "ごじゅうおん",
            out = "五十音",
            score = 3500,
            usageCount = 3,
            explicitCount = 2,
            lastUsedAt = now - 60_000L,
            baseScore = 4000,
        )
        database.learnDao().insertAll(singleUseCrowders + eligibleTarget)

        val repo = LearnRepository(database.learnDao())
        val lowResults = repo.predictiveSearchByInput(
            prefix = "ごじゅう",
            limit = 4,
            nowMs = now,
            strength = LearningStrength.LOW,
        )
        assertEquals(listOf("五十音"), lowResults.map { it.out })

        val mediumResults = repo.predictiveSearchByInput(
            prefix = "ごじゅう",
            limit = 4,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
        )
        // Under MEDIUM with 4-char prefix, explicitCount>=1 non-phrase words ARE eligible,
        // while a 2-char prefix filters single-use entries in SQL before LIMIT.
        assertEquals(4, mediumResults.size)

        val mediumShortResults = repo.predictiveSearchByInput(
            prefix = "ごじ",
            limit = 4,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
        )
        assertEquals(listOf("五十音"), mediumShortResults.map { it.out })
    }

    @Test
    fun lowStrengthManualCandidateIsNotDroppedBy24AutoCandidatesWithLowerStoredScore() = runBlocking {
        val now = 1_700_000_000_000L
        // 24 eligible auto candidates whose stored HIGH-strength score is lower (2600),
        // but whose LOW-strength predictionRankCost is worse (~3809).
        val autoEligible = (1..24).map { idx ->
            LearnEntity(
                input = "ごじゅう%02d".format(idx),
                out = "自動候補$idx",
                score = 2600 + idx,
                usageCount = 3,
                explicitCount = 1,
                lastUsedAt = now,
                baseScore = 4000,
            )
        }
        // Manual candidate with higher stored score (3000 -> predictionRankCost 3180 with 2 extra chars),
        // which MUST rank #1 under LOW strength instead of being truncated by SQL LIMIT 24.
        val manualBest = LearnEntity(
            input = "ごじゅうおん",
            out = "手動五十音",
            score = 3000,
            usageCount = 1,
            explicitCount = 0,
            lastUsedAt = now - 60_000L,
            baseScore = 4000,
            isManualScore = true,
        )
        database.learnDao().insertAll(autoEligible + manualBest)

        val repo = LearnRepository(database.learnDao())
        val lowResults = repo.predictiveSearchByInput(
            prefix = "ごじゅう",
            limit = 4,
            nowMs = now,
            strength = LearningStrength.LOW,
        )
        assertEquals("手動五十音", lowResults.firstOrNull()?.out)
    }

    @Test
    fun largePrefixMatchSetSelectsExactTopKMatchesWithoutFullSortDivergence() = runBlocking {
        val now = 1_700_000_000_000L
        val entries = ArrayList<LearnEntity>(2_003)
        for (idx in 1..2_000) {
            entries.add(
                LearnEntity(
                    input = "ごじゅう%04d".format(idx),
                    out = "候補$idx",
                    score = 2600 + (idx % 500),
                    usageCount = 2 + (idx % 4),
                    explicitCount = 1,
                    lastUsedAt = now - idx * 1_000L,
                    baseScore = 4200,
                ),
            )
        }
        entries.add(
            LearnEntity(
                input = "ごじゅう",
                out = "五十",
                score = 2400,
                usageCount = 5,
                explicitCount = 3,
                lastUsedAt = now,
                baseScore = 4000,
            ),
        )
        entries.add(
            LearnEntity(
                input = "ごじゅうおん",
                out = "手動最優先",
                score = 1800,
                usageCount = 1,
                explicitCount = 0,
                lastUsedAt = now,
                baseScore = 4000,
                isManualScore = true,
            ),
        )
        entries.add(
            LearnEntity(
                input = "ごじゅうだい",
                out = "手動次点",
                score = 2000,
                usageCount = 1,
                explicitCount = 0,
                lastUsedAt = now,
                baseScore = 4000,
                isManualScore = true,
            ),
        )
        database.learnDao().insertAll(entries)

        val repo = LearnRepository(database.learnDao())
        val mediumTop4 = repo.predictiveSearchByInput(
            prefix = "ごじゅう",
            limit = 4,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
        )
        assertEquals(4, mediumTop4.size)
        assertEquals(listOf("五十", "手動最優先", "手動次点"), mediumTop4.take(3).map { it.out })

        val lowTop4 = repo.predictiveSearchByInput(
            prefix = "ごじゅう",
            limit = 4,
            nowMs = now,
            strength = LearningStrength.LOW,
        )
        assertEquals(listOf("手動最優先", "手動次点"), lowTop4.map { it.out })
    }
}
