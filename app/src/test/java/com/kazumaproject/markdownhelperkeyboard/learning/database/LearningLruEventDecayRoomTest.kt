package com.kazumaproject.markdownhelperkeyboard.learning.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.learning.LearningEligibilityPolicy
import com.kazumaproject.markdownhelperkeyboard.learning.LearningMode
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.SpecialCandidateKind
import com.kazumaproject.markdownhelperkeyboard.learning.backup.LearnDictionaryBackupCodec
import com.kazumaproject.markdownhelperkeyboard.learning.session.ConversionLearningSession
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearningFragment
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

    @Test
    fun standaloneWritesOnlyEligibleReadingsAndCanBeQueriedAgain() = runBlocking {
        val repository = LearnRepository(database.learnDao())
        val policy = LearningEligibilityPolicy(modes = mapOf(SpecialCandidateKind.SYMBOL to LearningMode.STANDALONE))
        val session = ConversionLearningSession().apply {
            beginIfNeeded("きょうほしえがお")
            record(LearningFragment("きょう", "今日", 3000, 1))
            record(LearningFragment("ほし", "★", 3000, 1))
            record(LearningFragment("えがお", "😀", 3000, 1))
        }.finishWithContext(learnFirstCandidate = true, policy = policy)!!
        repository.upsertCompletedSession(session, nowMs = System.currentTimeMillis())
        assertEquals("★", repository.findExactMatchesForConversion("ほし").single().out)
        assertEquals(setOf("今日", "★"), database.learnDao().getAllSuspend().map { it.out }.toSet())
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

    @Test
    fun deletingLatestLearnedWordDoesNotRewindEventSeqCounterAfterRestartOnRoom() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "learn-event-seq-persist-${System.nanoTime()}.db"
        val now = 1_700_000_000_000L
        var db1: AppDatabase? = null
        var db2: AppDatabase? = null
        var db3: AppDatabase? = null
        try {
            db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val repo1 = LearnRepository(db1.learnDao())
            val umbrella = LearnEntity(
                input = "かさ",
                out = "傘",
                baseScore = 4500,
                usageCount = 2,
                explicitCount = 1,
                lastUsedAt = now,
                lastUsedEventSeq = 1L,
            )
            val latest = LearnEntity(
                input = "さいしん",
                out = "最新",
                baseScore = 4500,
                usageCount = 2,
                explicitCount = 1,
                lastUsedAt = now,
                lastUsedEventSeq = 10_000L,
            )
            repo1.mergeImportedEntries(listOf(umbrella, latest))
            assertEquals(10_000L, repo1.currentEventSeq)
            val umbrellaCostBefore = LearningScorePolicy.effectiveCost(
                db1.learnDao().findByInputAndOutput("かさ", "傘")!!,
                nowMs = now,
                strength = LearningStrength.MEDIUM,
                currentEventSeq = repo1.currentEventSeq,
            )

            // Delete the latest entry (seq 10_000) and close the database to simulate process restart.
            repo1.deleteByInputAndOutput("さいしん", "最新")
            db1.close()
            db1 = null

            // Reopen the same Room DB with a fresh LearnRepository instance.
            db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val repo2 = LearnRepository(db2.learnDao())
            val loadedUmbrella = repo2.findExactMatchesForConversion("かさ").single()
            assertEquals(10_000L, repo2.currentEventSeq)
            val umbrellaCostAfterRestart = LearningScorePolicy.effectiveCost(
                loadedUmbrella,
                nowMs = now,
                strength = LearningStrength.MEDIUM,
                currentEventSeq = repo2.currentEventSeq,
            )
            assertEquals(
                "Deleting newest entry must not lower older entry's conversion cost after restart",
                umbrellaCostBefore,
                umbrellaCostAfterRestart,
            )

            // Clearing all learned entries resets the persisted counter cleanly across restarts.
            repo2.deleteAll()
            db2.close()
            db2 = null

            db3 = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val repo3 = LearnRepository(db3.learnDao())
            repo3.findExactMatchesForConversion("かさ")
            assertEquals(0L, repo3.currentEventSeq)
        } finally {
            db1?.close()
            db2?.close()
            db3?.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun reimportingSameBackupAfterLocalCommitsPreservesUnchangedEntryEventSeqOnRoom() = runBlocking {
        val now = 1_700_000_000_000L
        val repo = LearnRepository(database.learnDao())

        val backup = listOf(
            LearnEntity(
                input = "ほし",
                out = "星",
                baseScore = 4500,
                usageCount = 2,
                explicitCount = 1,
                lastUsedAt = now,
                lastUsedEventSeq = 8_000L,
            ),
            LearnEntity(
                input = "さいしん",
                out = "最新",
                baseScore = 4500,
                usageCount = 2,
                explicitCount = 1,
                lastUsedAt = now,
                lastUsedEventSeq = 10_000L,
            ),
        )
        repo.mergeImportedEntries(backup)
        assertEquals(10_000L, repo.currentEventSeq)

        // Learn another word 401 times so currentEventSeq reaches 10_401 and "星" decays beyond grace.
        repeat(401) {
            repo.upsertLearnedDataBatchWithResult(
                learnDataList = listOf(
                    LearnEntity(
                        input = "つき",
                        out = "月",
                        baseScore = 4500,
                        usageCount = 1,
                        explicitCount = 1,
                        lastUsedAt = now,
                    ),
                ),
                allowJapaneseWithSymbolsAndNumbers = true,
                nowMs = now,
            )
        }
        assertEquals(10_401L, repo.currentEventSeq)

        val starBeforeReimport = database.learnDao().findByInputAndOutput("ほし", "星")!!
        assertEquals(8_000L, starBeforeReimport.lastUsedEventSeq)
        val starCostBefore = LearningScorePolicy.effectiveCost(
            starBeforeReimport,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )
        val freshStarCost = LearningScorePolicy.effectiveCost(
            starBeforeReimport.copy(lastUsedEventSeq = repo.currentEventSeq),
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )
        assertTrue(
            "Expected star cost ($starCostBefore) to be decayed above fresh cost ($freshStarCost)",
            starCostBefore > freshStarCost,
        )

        // Re-importing the exact same backup must NOT refresh unchanged "星" from 8000 to 8401.
        repo.mergeImportedEntries(backup)
        assertEquals(10_401L, repo.currentEventSeq)
        val starAfterReimport = database.learnDao().findByInputAndOutput("ほし", "星")!!
        assertEquals(8_000L, starAfterReimport.lastUsedEventSeq)
        val starCostAfter = LearningScorePolicy.effectiveCost(
            starAfterReimport,
            nowMs = now,
            strength = LearningStrength.MEDIUM,
            currentEventSeq = repo.currentEventSeq,
        )
        assertEquals(starCostBefore, starCostAfter)

        // Importing a backup with genuinely newer usage for "星" DOES advance its eventSeq.
        val newerBackup = listOf(
            LearnEntity(
                input = "ほし",
                out = "星",
                baseScore = 4500,
                usageCount = 3,
                explicitCount = 2,
                lastUsedAt = now + 60_000L,
                lastUsedEventSeq = 10_000L,
            ),
        )
        repo.mergeImportedEntries(newerBackup)
        val starAfterNewerImport = database.learnDao().findByInputAndOutput("ほし", "星")!!
        assertEquals(10_401L, starAfterNewerImport.lastUsedEventSeq)
    }

    @Test
    fun backupAfterDeletingLatestWordPreservesEventSeqCounterWhenRestoredToEmptyDb() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceDbName = "learn-backup-source-${System.nanoTime()}.db"
        val targetDbName = "learn-backup-target-${System.nanoTime()}.db"
        val now = 1_700_000_000_000L
        var sourceDb: AppDatabase? = null
        var targetDb: AppDatabase? = null
        var reopenedTargetDb: AppDatabase? = null
        try {
            sourceDb = Room.databaseBuilder(context, AppDatabase::class.java, sourceDbName)
                .allowMainThreadQueries()
                .build()
            val sourceRepo = LearnRepository(sourceDb.learnDao())
            val umbrella = LearnEntity(
                input = "かさ",
                out = "傘",
                baseScore = 4500,
                usageCount = 2,
                explicitCount = 1,
                lastUsedAt = now,
                lastUsedEventSeq = 1L,
            )
            val latest = LearnEntity(
                input = "さいしん",
                out = "最新",
                baseScore = 4500,
                usageCount = 2,
                explicitCount = 1,
                lastUsedAt = now,
                lastUsedEventSeq = 10_000L,
            )
            sourceRepo.mergeImportedEntries(listOf(umbrella, latest))
            val umbrellaCostBefore = LearningScorePolicy.effectiveCost(
                sourceDb.learnDao().findByInputAndOutput("かさ", "傘")!!,
                nowMs = now,
                strength = LearningStrength.MEDIUM,
                currentEventSeq = sourceRepo.getCurrentEventSeq(),
            )

            // Delete the latest word (seq 10_000), then export backup JSON.
            sourceRepo.deleteByInputAndOutput("さいしん", "最新")
            val exportedJson = LearnDictionaryBackupCodec.encode(
                entries = sourceRepo.allSuspend(),
                lastEventSeq = sourceRepo.getCurrentEventSeq(),
            )
            sourceDb.close()
            sourceDb = null

            // Restore into a completely empty target Room DB.
            targetDb = Room.databaseBuilder(context, AppDatabase::class.java, targetDbName)
                .allowMainThreadQueries()
                .build()
            val targetRepo = LearnRepository(targetDb.learnDao())
            val decoded = LearnDictionaryBackupCodec.decode(exportedJson)
            assertEquals(10_000L, decoded.lastEventSeq)
            assertEquals(1, decoded.entries.size)

            targetRepo.mergeImportedEntries(
                learnDataList = decoded.entries,
                importedEventSeqBaseline = decoded.lastEventSeq,
            )
            assertEquals(10_000L, targetRepo.currentEventSeq)
            val restoredUmbrella = targetRepo.findExactMatchesForConversion("かさ").single()
            assertEquals(1L, restoredUmbrella.lastUsedEventSeq)
            assertEquals(
                umbrellaCostBefore,
                LearningScorePolicy.effectiveCost(
                    restoredUmbrella,
                    nowMs = now,
                    strength = LearningStrength.MEDIUM,
                    currentEventSeq = targetRepo.currentEventSeq,
                ),
            )
            targetDb.close()
            targetDb = null

            // Reopen the restored Room DB and verify counter & cost remain intact after restart.
            reopenedTargetDb = Room.databaseBuilder(context, AppDatabase::class.java, targetDbName)
                .allowMainThreadQueries()
                .build()
            val reopenedRepo = LearnRepository(reopenedTargetDb.learnDao())
            val reopenedUmbrella = reopenedRepo.findExactMatchesForConversion("かさ").single()
            assertEquals(10_000L, reopenedRepo.currentEventSeq)
            assertEquals(
                umbrellaCostBefore,
                LearningScorePolicy.effectiveCost(
                    reopenedUmbrella,
                    nowMs = now,
                    strength = LearningStrength.MEDIUM,
                    currentEventSeq = reopenedRepo.currentEventSeq,
                ),
            )
        } finally {
            sourceDb?.close()
            targetDb?.close()
            reopenedTargetDb?.close()
            context.deleteDatabase(sourceDbName)
            context.deleteDatabase(targetDbName)
        }
    }

    @Test
    fun legacyArrayBackupJsonDecodesAndRestoresCleanly() = runBlocking {
        val now = 1_700_000_000_000L
        val legacyEntries = listOf(
            LearnEntity(
                input = "かさ",
                out = "傘",
                baseScore = 4500,
                usageCount = 2,
                explicitCount = 1,
                lastUsedAt = now,
                lastUsedEventSeq = 1L,
            ),
            LearnEntity(
                input = "さいしん",
                out = "最新",
                baseScore = 4500,
                usageCount = 2,
                explicitCount = 1,
                lastUsedAt = now,
                lastUsedEventSeq = 10_000L,
            ),
        )
        val legacyJson = Gson().toJson(legacyEntries)
        val decoded = LearnDictionaryBackupCodec.decode(legacyJson)
        assertEquals(2, decoded.entries.size)
        assertEquals(10_000L, decoded.lastEventSeq)

        val repo = LearnRepository(database.learnDao())
        repo.mergeImportedEntries(
            learnDataList = decoded.entries,
            importedEventSeqBaseline = decoded.lastEventSeq,
        )
        assertEquals(10_000L, repo.currentEventSeq)
        assertEquals(1L, database.learnDao().findByInputAndOutput("かさ", "傘")!!.lastUsedEventSeq)
        assertEquals(10_000L, database.learnDao().findByInputAndOutput("さいしん", "最新")!!.lastUsedEventSeq)
    }
}
