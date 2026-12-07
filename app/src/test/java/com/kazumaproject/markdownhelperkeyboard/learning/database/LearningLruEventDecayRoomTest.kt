package com.kazumaproject.markdownhelperkeyboard.learning.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LearningLruEventDecayRoomTest {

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
    fun importingOldAndRecentEntriesAfterOneLocalCommitPreservesRelativeFreshnessOnRoom() = runBlocking {
        val now = 1_700_000_000_000L
        val repo = LearnRepository(database.learnDao())

        // 1 local commit on new device (localSeq = 1).
        repo.upsertLearnedDataBatchWithResult(
            learnDataList = listOf(
                LearnEntity(
                    input = "しんたんまつ",
                    out = "新端末",
                    baseScore = 4500,
                    usageCount = 2,
                    explicitCount = 1,
                    lastUsedAt = now,
                ),
            ),
            allowJapaneseWithSymbolsAndNumbers = true,
            nowMs = now,
        )
        assertEquals(1L, repo.currentEventSeq)

        val oldImported = LearnEntity(
            input = "ふるいご",
            out = "古い語",
            baseScore = 4500,
            usageCount = 2,
            explicitCount = 1,
            lastUsedAt = now,
            lastUsedEventSeq = 1L,
        )
        val recentImported = LearnEntity(
            input = "さいしんご",
            out = "最新語",
            baseScore = 4500,
            usageCount = 2,
            explicitCount = 1,
            lastUsedAt = now,
            lastUsedEventSeq = 10_000L,
        )
        val oldCostBefore = LearningScorePolicy.effectiveCost(
            oldImported,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = 10_000L,
        )
        val recentCostBefore = LearningScorePolicy.effectiveCost(
            recentImported,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = 10_000L,
        )
        assertTrue("Expected oldCost ($oldCostBefore) > recentCost ($recentCostBefore)", oldCostBefore > recentCostBefore)

        repo.mergeImportedEntries(listOf(oldImported, recentImported))

        assertEquals(10_000L, repo.currentEventSeq)
        val storedLocal = database.learnDao().findByInputAndOutput("しんたんまつ", "新端末")!!
        val storedOld = database.learnDao().findByInputAndOutput("ふるいご", "古い語")!!
        val storedRecent = database.learnDao().findByInputAndOutput("さいしんご", "最新語")!!

        assertEquals(10_000L, storedLocal.lastUsedEventSeq)
        assertEquals(1L, storedOld.lastUsedEventSeq)
        assertEquals(10_000L, storedRecent.lastUsedEventSeq)

        val oldCostAfter = LearningScorePolicy.effectiveCost(
            storedOld,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )
        val recentCostAfter = LearningScorePolicy.effectiveCost(
            storedRecent,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )
        val localCostAfter = LearningScorePolicy.effectiveCost(
            storedLocal,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )

        assertEquals(oldCostBefore, oldCostAfter)
        assertEquals(recentCostBefore, recentCostAfter)
        assertEquals(recentCostBefore, localCostAfter)
    }

    @Test
    fun concurrentFirstImportAndNormalCommitDoesNotAgeNewlyCommittedWordOnRoom() = runBlocking {
        val now = 1_700_000_000_000L
        val importReadBaseline = CompletableDeferred<Unit>()
        val allowImportWrite = CompletableDeferred<Unit>()
        val realDao = database.learnDao()

        val pausingDao = object : LearnDao by realDao {
            override suspend fun maxLastUsedEventSeq(): Long {
                val value = realDao.maxLastUsedEventSeq()
                if (!importReadBaseline.isCompleted) {
                    importReadBaseline.complete(Unit)
                    allowImportWrite.await()
                }
                return value
            }
        }
        val repo = LearnRepository(pausingDao)

        val importJob = async(Dispatchers.Default) {
            repo.mergeImportedEntries(
                listOf(
                    LearnEntity(
                        input = "さいしんご",
                        out = "最新語",
                        baseScore = 4500,
                        usageCount = 2,
                        explicitCount = 1,
                        lastUsedAt = now,
                        lastUsedEventSeq = 10_000L,
                    ),
                ),
            )
        }
        importReadBaseline.await()

        val commitJob = async(Dispatchers.Default) {
            repo.upsertLearnedDataBatchWithResult(
                learnDataList = listOf(
                    LearnEntity(
                        input = "ちょくご",
                        out = "直後",
                        baseScore = 4500,
                        usageCount = 2,
                        explicitCount = 1,
                        lastUsedAt = now,
                    ),
                ),
                allowJapaneseWithSymbolsAndNumbers = true,
                nowMs = now,
            )
        }

        // Release import while normal commit is waiting on the same eventSeqMutex.
        allowImportWrite.complete(Unit)
        importJob.await()
        commitJob.await()

        val committed = realDao.findByInputAndOutput("ちょくご", "直後")!!
        val expectedFreshCost = LearningScorePolicy.effectiveCost(
            committed.copy(lastUsedEventSeq = repo.currentEventSeq),
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )
        val actualCost = LearningScorePolicy.effectiveCost(
            committed,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )
        assertEquals(
            "Newly committed word must stay fresh (seq=${committed.lastUsedEventSeq}, current=${repo.currentEventSeq})",
            expectedFreshCost,
            actualCost,
        )
        assertEquals(repo.currentEventSeq, committed.lastUsedEventSeq)
    }
}
