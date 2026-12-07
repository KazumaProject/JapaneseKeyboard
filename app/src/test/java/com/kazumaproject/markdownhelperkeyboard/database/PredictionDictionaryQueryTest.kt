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
}
